package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Pure-JVM Stage 4 EPUB output adapter.
 *
 * Reconstructs translated EPUB archives in `BILINGUAL` or `TRANSLATION_ONLY` mode from a
 * Stage 1 validated archive copy, Stage 2 [EpubExtractionMetadata], and Stage 3 [TranslationRecord]s,
 * preserving untouched resources, updating OPF/TOC metadata consistently, and writing a valid
 * `mimetype`-first `STORED` EPUB via atomic temp staging.
 */
class EpubOutputAdapter(
    private val config: EpubSafetyConfig = EpubSafetyConfig(),
    private val freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
) {
    private val packageParser = EpubPackageParser(config)
    private val packager = EpubArchivePackager(config, freeSpaceProvider)
    private var postWriteTempHook: ((File) -> Unit)? = null

    internal constructor(
        config: EpubSafetyConfig = EpubSafetyConfig(),
        freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
        postWriteTempHook: (File) -> Unit,
    ) : this(config, freeSpaceProvider) {
        this.postWriteTempHook = postWriteTempHook
    }

    fun export(
        workspace: ValidatedEpubWorkspace,
        document: TranslationDocument,
        reconstruction: EpubExtractionMetadata,
        records: Collection<TranslationRecord>,
        outputFile: File,
        options: EpubExportOptions = EpubExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): EpubExportResult = export(
        sourceArchiveFile = workspace.sourceCopyFile,
        document = document,
        reconstruction = reconstruction,
        records = records,
        outputFile = outputFile,
        options = options,
        isCancelled = isCancelled,
    )

    fun export(
        sourceArchiveFile: File,
        document: TranslationDocument,
        reconstruction: EpubExtractionMetadata,
        records: Collection<TranslationRecord>,
        outputFile: File,
        options: EpubExportOptions = EpubExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): EpubExportResult {
        val recordsByBlockId = LinkedHashMap<BlockId, TranslationRecord>(records.size)
        for (record in records) {
            require(recordsByBlockId.put(record.blockId, record) == null) {
                "Duplicate block translation record: ${record.blockId.value}"
            }
        }

        val warnings = mutableListOf<EpubExportWarning>()
        return try {
            if (isCancelled()) {
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB export cancelled"),
                )
            }
            if (!sourceArchiveFile.isFile) {
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Source EPUB copy does not exist"),
                )
            }

            ZipFile(sourceArchiveFile).use { sourceZip ->
                val blocksByChapter = LinkedHashMap<String, MutableList<ContentBlock>>()
                for (block in document.blocks) {
                    val chapterPath = reconstruction.blocksById[block.id]?.chapterPath
                        ?: block.structure.parentKey
                    if (chapterPath != null) {
                        blocksByChapter.getOrPut(chapterPath) { mutableListOf() } += block
                    } else {
                        warnings += EpubExportWarning(
                            code = EpubExportWarningCode.BLOCK_TARGET_NOT_FOUND,
                            message = "Block has no chapter path in reconstruction metadata",
                            blockId = block.id,
                        )
                    }
                }

                val targetLang = options.targetLanguageTag?.trim()?.takeIf { it.isNotEmpty() }
                val effectiveTitlesByKey = buildEffectiveChapterTitles(
                    document = document,
                    blocksByChapter = blocksByChapter,
                    recordsByBlockId = recordsByBlockId,
                    explicitTitles = options.chapterTitleTranslations,
                )
                val fontCandidate = options.embeddedFont?.takeIf {
                    options.embedBurmeseFont && isBurmeseLanguageTag(targetLang) && it.bytes.isNotEmpty()
                }
                val fontPlan = if (fontCandidate != null && targetLang != null) {
                    planEmbeddedFontLocation(
                        sourceZip = sourceZip,
                        opfPath = reconstruction.opfPath,
                        font = fontCandidate,
                    )
                } else {
                    null
                }

                val replacementsByKey = LinkedHashMap<String, ByteArray>()
                var translatedBlocksApplied = 0
                var flaggedBlocksIncluded = 0
                var plainFallbackBlocks = 0
                var originalKeptBlocks = 0
                var chaptersModified = 0

                for (chapter in reconstruction.spineChapters) {
                    if (isCancelled()) {
                        return EpubExportResult.Failure(
                            EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB export cancelled"),
                            warnings.toList(),
                        )
                    }
                    val chapterBlocks = blocksByChapter[chapter.resolvedPath].orEmpty()
                    if (chapterBlocks.isEmpty()) continue

                    val chapterEntry = sourceZip.getEntry(chapter.resolvedPath)
                        ?: throw EpubValidationException(
                            EpubValidationIssue(
                                EpubValidationErrorCode.CORRUPT_ARCHIVE,
                                "Missing spine chapter in source EPUB: ${chapter.resolvedPath}",
                                chapter.resolvedPath,
                            ),
                        )
                    val chapterKey = EpubPathValidator.normalizedCollisionKey(chapter.resolvedPath)
                    val chapterFontCss = if (fontPlan != null && targetLang != null) {
                        ChapterFontCssConfig(
                            fontFamily = fontPlan.font.fontFamily,
                            relativeFontHref = EpubPathValidator.relativizePath(
                                fromFilePath = chapter.resolvedPath,
                                toFilePath = fontPlan.resolvedZipPath,
                            ),
                            cssFormat = fontPlan.font.cssFormat,
                            targetLanguageTag = targetLang,
                        )
                    } else {
                        null
                    }
                    val chapterBytes = packageParser.readBounded(sourceZip, chapterEntry, chapter.resolvedPath)
                    try {
                        val chapterOutcome = XhtmlChapterReconstructor.reconstruct(
                            chapterBytes = chapterBytes,
                            chapterPath = chapter.resolvedPath,
                            document = document,
                            chapterBlocks = chapterBlocks,
                            metaByBlockId = reconstruction.blocksById,
                            recordsByBlockId = recordsByBlockId,
                            options = options,
                            maxOutputBytes = config.maxSingleTextEntryBytes,
                            translatedChapterTitle = effectiveTitlesByKey[chapterKey],
                            updateHeadTitle = options.updateChapterHeadTitles,
                            fontCss = chapterFontCss,
                        )
                        if (chapterOutcome.modifiedBytes != null) {
                            ExportArtifactValidator.validateXmlEntryBytes(
                                entryBytes = chapterOutcome.modifiedBytes,
                                entryPath = chapter.resolvedPath,
                            )
                            replacementsByKey[chapterKey] = chapterOutcome.modifiedBytes
                            chaptersModified++
                        }
                        translatedBlocksApplied += chapterOutcome.appliedBlocks
                        flaggedBlocksIncluded += chapterOutcome.flaggedAppliedBlocks
                        plainFallbackBlocks += chapterOutcome.plainFallbackBlocks
                        originalKeptBlocks += chapterOutcome.originalKeptBlocks
                        warnings += chapterOutcome.warnings
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: EpubValidationException) {
                        if (e.issue.code == EpubValidationErrorCode.CANCELLED) throw e
                        originalKeptBlocks += chapterBlocks.size
                        warnings += EpubExportWarning(
                            code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                            message = "Chapter export fallback (${e.issue.message.take(100)}); original chapter preserved",
                            chapterPath = chapter.resolvedPath,
                        )
                    } catch (e: Exception) {
                        originalKeptBlocks += chapterBlocks.size
                        warnings += EpubExportWarning(
                            code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                            message = "Chapter export fallback (${e.message?.take(100) ?: "error"}); original chapter preserved",
                            chapterPath = chapter.resolvedPath,
                        )
                    }
                }

                if (effectiveTitlesByKey.isNotEmpty()) {
                    reconstruction.navPath?.let { navPath ->
                        val navKey = EpubPathValidator.normalizedCollisionKey(navPath)
                        val existingNavBytes = replacementsByKey[navKey] ?: sourceZip.getEntry(navPath)?.let { entry ->
                            packageParser.readBounded(sourceZip, entry, navPath)
                        }
                        if (existingNavBytes != null) {
                            OpfAndTocUpdater.updateNavToc(
                                navBytes = existingNavBytes,
                                navPath = navPath,
                                mode = options.mode,
                                translatedLabelsByNormalizedPath = effectiveTitlesByKey,
                                maxBytes = config.maxSingleTextEntryBytes,
                            )?.let { updatedNav ->
                                replacementsByKey[navKey] = updatedNav
                            }
                        }
                    }

                    reconstruction.ncxPath?.let { ncxPath ->
                        val ncxKey = EpubPathValidator.normalizedCollisionKey(ncxPath)
                        val existingNcxBytes = replacementsByKey[ncxKey] ?: sourceZip.getEntry(ncxPath)?.let { entry ->
                            packageParser.readBounded(sourceZip, entry, ncxPath)
                        }
                        if (existingNcxBytes != null) {
                            OpfAndTocUpdater.updateNcxToc(
                                ncxBytes = existingNcxBytes,
                                ncxPath = ncxPath,
                                mode = options.mode,
                                translatedLabelsByNormalizedPath = effectiveTitlesByKey,
                                maxBytes = config.maxSingleTextEntryBytes,
                            )?.let { updatedNcx ->
                                replacementsByKey[ncxKey] = updatedNcx
                            }
                        }
                    }
                }

                val activeFontPlan = fontPlan?.takeIf { chaptersModified > 0 }
                val additionalEntries = if (activeFontPlan != null) {
                    mapOf(activeFontPlan.resolvedZipPath to activeFontPlan.font.bytes)
                } else {
                    emptyMap()
                }
                val manifestFontItem = activeFontPlan?.let {
                    ManifestFontItem(
                        id = DEFAULT_FONT_MANIFEST_ID,
                        href = it.opfRelativeHref,
                        mediaType = it.font.mediaType,
                    )
                }

                if ((targetLang != null && (options.updateOpfLanguage || options.updateOpfTitle)) ||
                    manifestFontItem != null
                ) {
                    sourceZip.getEntry(reconstruction.opfPath)?.let { opfEntry ->
                        val opfBytes = packageParser.readBounded(sourceZip, opfEntry, reconstruction.opfPath)
                        OpfAndTocUpdater.updateOpfPackage(
                            opfBytes = opfBytes,
                            opfPath = reconstruction.opfPath,
                            mode = options.mode,
                            targetLanguageTag = targetLang,
                            updateLanguage = options.updateOpfLanguage,
                            updateTitle = options.updateOpfTitle,
                            maxBytes = config.maxSingleTextEntryBytes,
                            manifestFontItem = manifestFontItem,
                        )?.let { updatedOpf ->
                            val opfKey = EpubPathValidator.normalizedCollisionKey(reconstruction.opfPath)
                            replacementsByKey[opfKey] = updatedOpf
                        }
                    }
                }

                val packagingSummary = packager.packageArchive(
                    sourceZip = sourceZip,
                    sourceArchiveFile = sourceArchiveFile,
                    replacementsByCollisionKey = replacementsByKey,
                    outputFile = outputFile,
                    isCancelled = isCancelled,
                    additionalEntries = additionalEntries,
                    expectedSpinePaths = reconstruction.spineChapters.map { it.resolvedPath },
                    postWriteTempHook = postWriteTempHook,
                )

                EpubExportResult.Success(
                    outputFile = outputFile,
                    mode = options.mode,
                    stats = EpubExportStats(
                        totalBlocks = document.blocks.size,
                        translatedBlocksApplied = translatedBlocksApplied,
                        plainFallbackBlocks = plainFallbackBlocks,
                        originalKeptBlocks = originalKeptBlocks,
                        chaptersModified = chaptersModified,
                        entriesWritten = packagingSummary.entriesWritten,
                        outputCompressedBytes = packagingSummary.outputCompressedBytes,
                        outputUncompressedBytes = packagingSummary.outputUncompressedBytes,
                        embeddedFontPath = activeFontPlan?.resolvedZipPath,
                        flaggedBlocksIncluded = flaggedBlocksIncluded,
                    ),
                    warnings = warnings.toList(),
                )
            }
        } catch (e: EpubValidationException) {
            EpubExportResult.Failure(e.issue, warnings.toList())
        } catch (e: ZipException) {
            EpubExportResult.Failure(
                EpubValidationIssue(
                    EpubValidationErrorCode.CORRUPT_ARCHIVE,
                    "Corrupt ZIP archive during EPUB export: ${e.message?.take(120) ?: "invalid archive"}",
                ),
                warnings.toList(),
            )
        } catch (e: IOException) {
            EpubExportResult.Failure(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "I/O failure during EPUB export: ${e.message?.take(120) ?: "I/O error"}",
                ),
                warnings.toList(),
            )
        }
    }

    private fun buildEffectiveChapterTitles(
        document: TranslationDocument,
        blocksByChapter: Map<String, List<ContentBlock>>,
        recordsByBlockId: Map<BlockId, TranslationRecord>,
        explicitTitles: Map<String, String>,
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for ((chapterPath, blocks) in blocksByChapter) {
            val headingBlock = blocks
                .asSequence()
                .filter { it.kind == ContentKind.HEADING }
                .sortedBy { it.order }
                .firstOrNull { block ->
                    val record = recordsByBlockId[block.id]
                    record != null &&
                        record.documentId == document.id &&
                        record.sourceRevision == document.sourceRevision &&
                        record.sourceHash == block.sourceHash &&
                        record.status == BlockStatus.COMPLETED &&
                        !record.translatedText.isNullOrBlank() &&
                        record.failure == null
                } ?: continue
            val translatedHeading = recordsByBlockId[headingBlock.id]?.translatedText.orEmpty()
                .replace(PLACEHOLDER_TOKEN_REGEX, " ")
                .replace(WHITESPACE_RUN, " ")
                .trim()
            if (translatedHeading.isNotEmpty()) {
                val validated = EpubPathValidator.validateEntryPath(chapterPath)
                result[EpubPathValidator.normalizedCollisionKey(validated)] = translatedHeading
            }
        }
        for ((chapterPath, label) in explicitTitles) {
            val cleanLabel = label.trim()
            if (cleanLabel.isNotEmpty()) {
                val validated = EpubPathValidator.validateEntryPath(chapterPath)
                result[EpubPathValidator.normalizedCollisionKey(validated)] = cleanLabel
            }
        }
        return result
    }

    private fun planEmbeddedFontLocation(
        sourceZip: ZipFile,
        opfPath: String,
        font: EmbeddedEpubFont,
    ): PlannedEmbeddedFont {
        val existingKeys = HashSet<String>()
        val entries = sourceZip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (entry.isDirectory) continue
            val validated = EpubPathValidator.validateEntryPath(entry.name)
            existingKeys += EpubPathValidator.normalizedCollisionKey(validated)
        }

        val candidates = sequence {
            yield("fonts/${font.fileName}")
            yield("fonts/skimlingo_${font.fileName}")
            var index = 2
            while (true) {
                yield("fonts/skimlingo_${index}_${font.fileName}")
                index++
            }
        }
        for (href in candidates) {
            val resolvedZipPath = EpubPathValidator.resolveRelativePath(opfPath, href)
            val collisionKey = EpubPathValidator.normalizedCollisionKey(resolvedZipPath)
            if (collisionKey !in existingKeys) {
                return PlannedEmbeddedFont(
                    font = font,
                    opfRelativeHref = href,
                    resolvedZipPath = resolvedZipPath,
                )
            }
        }
        error("Unreachable")
    }

    private data class PlannedEmbeddedFont(
        val font: EmbeddedEpubFont,
        val opfRelativeHref: String,
        val resolvedZipPath: String,
    )

    companion object {
        private const val DEFAULT_FONT_MANIFEST_ID = "skimlingo-font-myanmar"
        private val PLACEHOLDER_TOKEN_REGEX = Regex("X[A-Z]+(?:END)?\\d+X")
        private val WHITESPACE_RUN = Regex("\\s+")
    }
}
