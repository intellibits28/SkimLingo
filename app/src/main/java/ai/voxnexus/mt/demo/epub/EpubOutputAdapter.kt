package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import java.io.File
import java.io.IOException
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

                val replacementsByKey = LinkedHashMap<String, ByteArray>()
                var translatedBlocksApplied = 0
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
                    val chapterBytes = packageParser.readBounded(sourceZip, chapterEntry, chapter.resolvedPath)
                    val chapterOutcome = XhtmlChapterReconstructor.reconstruct(
                        chapterBytes = chapterBytes,
                        chapterPath = chapter.resolvedPath,
                        document = document,
                        chapterBlocks = chapterBlocks,
                        metaByBlockId = reconstruction.blocksById,
                        recordsByBlockId = recordsByBlockId,
                        options = options,
                        maxOutputBytes = config.maxSingleTextEntryBytes,
                    )
                    translatedBlocksApplied += chapterOutcome.appliedBlocks
                    plainFallbackBlocks += chapterOutcome.plainFallbackBlocks
                    originalKeptBlocks += chapterOutcome.originalKeptBlocks
                    warnings += chapterOutcome.warnings

                    if (chapterOutcome.modifiedBytes != null) {
                        val key = EpubPathValidator.normalizedCollisionKey(chapter.resolvedPath)
                        replacementsByKey[key] = chapterOutcome.modifiedBytes
                        chaptersModified++
                    }
                }

                if (options.chapterTitleTranslations.isNotEmpty()) {
                    val translatedLabelsByKey = LinkedHashMap<String, String>(options.chapterTitleTranslations.size)
                    for ((chapterPath, label) in options.chapterTitleTranslations) {
                        val validated = EpubPathValidator.validateEntryPath(chapterPath)
                        translatedLabelsByKey[EpubPathValidator.normalizedCollisionKey(validated)] = label
                    }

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
                                translatedLabelsByNormalizedPath = translatedLabelsByKey,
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
                                translatedLabelsByNormalizedPath = translatedLabelsByKey,
                                maxBytes = config.maxSingleTextEntryBytes,
                            )?.let { updatedNcx ->
                                replacementsByKey[ncxKey] = updatedNcx
                            }
                        }
                    }
                }

                val targetLang = options.targetLanguageTag?.trim()?.takeIf { it.isNotEmpty() }
                if (options.updateOpfLanguage && targetLang != null) {
                    sourceZip.getEntry(reconstruction.opfPath)?.let { opfEntry ->
                        val opfBytes = packageParser.readBounded(sourceZip, opfEntry, reconstruction.opfPath)
                        OpfAndTocUpdater.updateOpfLanguage(
                            opfBytes = opfBytes,
                            opfPath = reconstruction.opfPath,
                            mode = options.mode,
                            targetLanguageTag = targetLang,
                            maxBytes = config.maxSingleTextEntryBytes,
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
}
