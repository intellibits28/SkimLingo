package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.DocumentMetadata
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.document.PreservedBlockNote
import ai.voxnexus.mt.demo.document.SectionInfo
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Adapter-owned per-block reconstruction metadata; never embedded inside [TranslationDocument]. */
data class EpubBlockReconstructionMeta(
    val blockId: BlockId,
    val chapterPath: String,
    val elementPath: String,
    val tagName: String,
    val placeholders: List<InlinePlaceholderMeta>,
    val inlineTagsUsed: Set<String>,
)

/** Adapter-owned Stage 2 extraction map retained for Stage 4 reconstruction. */
data class EpubExtractionMetadata(
    val opfPath: String,
    val navPath: String?,
    val ncxPath: String?,
    val spineChapters: List<EpubSpineChapter>,
    val blocksById: Map<BlockId, EpubBlockReconstructionMeta>,
    val importNotes: List<PreservedBlockNote> = emptyList(),
)

sealed interface EpubExtractionResult {
    data class Success(
        val document: TranslationDocument,
        val reconstruction: EpubExtractionMetadata,
    ) : EpubExtractionResult

    data class Failure(
        val issue: EpubValidationIssue,
    ) : EpubExtractionResult
}

/**
 * Pure-JVM Stage 2 EPUB input adapter producing the frozen Stage 0 [TranslationDocument] contract.
 *
 * Streams one spine XHTML chapter at a time (never retaining full-book DOMs in memory), resolves
 * EPUB 3 `nav.xhtml` and EPUB 2 `NCX` chapter labels, enforces canonical spine + DOM reading order,
 * and emits deterministic structural [BlockId] values paired with [ContentBlock.sourceHash].
 */
class EpubInputAdapter(
    private val config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    private val packageParser = EpubPackageParser(config)

    fun extract(
        workspace: ValidatedEpubWorkspace,
        isCancelled: () -> Boolean = { false },
    ): EpubExtractionResult = extract(
        archiveFile = workspace.sourceCopyFile,
        sourceRevision = workspace.sourceRevision,
        documentId = DocumentId("epub:${workspace.workspaceId}"),
        isCancelled = isCancelled,
    )

    fun extract(
        archiveFile: File,
        sourceRevision: SourceRevision,
        documentId: DocumentId,
        isCancelled: () -> Boolean = { false },
    ): EpubExtractionResult = try {
        ZipFile(archiveFile).use { zip ->
            if (isCancelled()) {
                return EpubExtractionResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB extraction cancelled"),
                )
            }
            val pkg = packageParser.parse(zip)
            val sections = pkg.spineChapters.map { chapter ->
                SectionInfo(
                    key = chapter.resolvedPath,
                    order = chapter.index,
                    label = chapter.label,
                )
            }
            val metadata = DocumentMetadata(
                title = pkg.title,
                author = pkg.author,
                declaredLanguage = pkg.declaredLanguage,
                sections = sections,
            )

            val blocks = mutableListOf<ContentBlock>()
            val reconstructionById = LinkedHashMap<BlockId, EpubBlockReconstructionMeta>()
            val importNotes = mutableListOf<PreservedBlockNote>()
            var globalOrder = 0

            for (chapter in pkg.spineChapters) {
                if (isCancelled()) {
                    return EpubExtractionResult.Failure(
                        EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB extraction cancelled"),
                    )
                }
                val manifestItem = pkg.manifestById[chapter.idref]
                if (manifestItem != null && manifestItem.mediaType !in READABLE_MEDIA_TYPES) {
                    importNotes += PreservedBlockNote(
                        chapterKey = chapter.resolvedPath,
                        kind = PreservedBlockKind.SVG_OR_MEDIA,
                        location = chapter.resolvedPath,
                        tagOrSyntax = manifestItem.mediaType,
                        preview = chapter.label,
                    )
                    continue
                }
                val entry = zip.getEntry(chapter.resolvedPath)
                    ?: throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.CORRUPT_ARCHIVE,
                            "Missing spine chapter: ${chapter.resolvedPath}",
                            chapter.resolvedPath,
                        ),
                    )
                val chapterBytes = packageParser.readBounded(zip, entry, chapter.resolvedPath)
                val chapterOutcome = XhtmlBlockExtractor.extractChapterWithReport(chapterBytes, chapter.resolvedPath)
                val extracted = chapterOutcome.blocks
                importNotes += chapterOutcome.preservedNotes
                val chapterHashPrefix = ContentHashes
                    .sha256Hex(chapter.resolvedPath.toByteArray(StandardCharsets.UTF_8))
                    .take(12)

                for ((ordinalInChapter, item) in extracted.withIndex()) {
                    val blockId = BlockId("epub-v1:$chapterHashPrefix:${item.elementPath}")
                    val location = SourceLocation("${chapter.resolvedPath}#${item.elementPath}")
                    val sourceHash = ContentHashes.canonicalBlockHash(
                        locationKey = location.key,
                        sourceText = item.sourceText,
                        expectedPlaceholders = item.expectedPlaceholders,
                    )
                    blocks += ContentBlock(
                        id = blockId,
                        order = globalOrder++,
                        kind = item.kind,
                        sourceText = item.sourceText,
                        sourceLocation = location,
                        structure = BlockStructure(
                            separation = item.separation,
                            parentKey = chapter.resolvedPath,
                            ordinalWithinParent = ordinalInChapter,
                        ),
                        sourceHash = sourceHash,
                        expectedPlaceholders = item.expectedPlaceholders,
                    )
                    reconstructionById[blockId] = EpubBlockReconstructionMeta(
                        blockId = blockId,
                        chapterPath = chapter.resolvedPath,
                        elementPath = item.elementPath,
                        tagName = item.tagName,
                        placeholders = item.placeholders,
                        inlineTagsUsed = item.inlineTagsUsed,
                    )
                }
            }

            val document = TranslationDocument(
                id = documentId,
                sourceRevision = sourceRevision,
                sourceFormat = FORMAT_ID,
                blocks = blocks,
                metadata = metadata,
            )
            EpubExtractionResult.Success(
                document = document,
                reconstruction = EpubExtractionMetadata(
                    opfPath = pkg.opfPath,
                    navPath = pkg.navPath,
                    ncxPath = pkg.ncxPath,
                    spineChapters = pkg.spineChapters,
                    blocksById = reconstructionById,
                    importNotes = importNotes.toList(),
                ),
            )
        }
    } catch (e: EpubValidationException) {
        EpubExtractionResult.Failure(e.issue)
    } catch (e: ZipException) {
        EpubExtractionResult.Failure(
            EpubValidationIssue(
                EpubValidationErrorCode.CORRUPT_ARCHIVE,
                "Corrupt ZIP archive during extraction: ${e.message?.take(120) ?: "invalid archive"}",
            ),
        )
    } catch (e: IOException) {
        EpubExtractionResult.Failure(
            EpubValidationIssue(
                EpubValidationErrorCode.IO_ERROR,
                "I/O failure during EPUB extraction: ${e.message?.take(120) ?: "I/O error"}",
            ),
        )
    }

    companion object {
        const val FORMAT_ID = "epub"
        private val READABLE_MEDIA_TYPES = setOf("application/xhtml+xml", "text/html")
    }
}
