package ai.voxnexus.mt.demo.txt

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExportStats
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM plain text exporter supporting `BILINGUAL` and `TRANSLATION_ONLY` modes.
 */
class TxtOutputAdapter {
    data class RenderOutcome(
        val content: String,
        val translatedApplied: Int,
        val flaggedIncluded: Int,
        val originalKept: Int,
    )

    fun renderToString(
        document: TranslationDocument,
        model: TxtDocumentModel,
        records: Collection<TranslationRecord>,
        options: EpubExportOptions = EpubExportOptions(),
    ): RenderOutcome {
        val recordsByBlockId = LinkedHashMap<BlockId, TranslationRecord>(records.size)
        for (record in records) {
            require(recordsByBlockId.put(record.blockId, record) == null) {
                "Duplicate block translation record: ${record.blockId.value}"
            }
        }
        val blockById = document.blocks.associateBy { it.id }

        var translatedApplied = 0
        var flaggedIncluded = 0
        var originalKept = 0
        val renderedBlocks = ArrayList<String>(model.paragraphs.size)

        for (para in model.paragraphs) {
            val block = blockById[para.blockId]
            val record = recordsByBlockId[para.blockId]
            val usableTranslation = if (block != null &&
                record != null &&
                record.documentId == document.id &&
                record.sourceRevision == document.sourceRevision &&
                record.sourceHash == block.sourceHash &&
                record.status == BlockStatus.COMPLETED &&
                !record.translatedText.isNullOrBlank() &&
                record.failure == null
            ) {
                record.translatedText.trim()
            } else {
                null
            }

            if (usableTranslation != null) {
                translatedApplied++
                if (para.blockId in options.flaggedBlockIds) {
                    flaggedIncluded++
                }
                if (options.mode == EpubOutputMode.BILINGUAL) {
                    renderedBlocks += "${para.originalText}\n\n$usableTranslation"
                } else {
                    renderedBlocks += usableTranslation
                }
            } else {
                originalKept++
                renderedBlocks += para.originalText
            }
        }

        val content = if (renderedBlocks.isEmpty()) "" else renderedBlocks.joinToString("\n\n") + "\n"
        return RenderOutcome(
            content = content,
            translatedApplied = translatedApplied,
            flaggedIncluded = flaggedIncluded,
            originalKept = originalKept,
        )
    }

    fun export(
        document: TranslationDocument,
        model: TxtDocumentModel,
        records: Collection<TranslationRecord>,
        outputFile: File,
        options: EpubExportOptions = EpubExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): EpubExportResult {
        if (isCancelled()) {
            return EpubExportResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Text export cancelled"),
            )
        }
        return try {
            val outcome = renderToString(document, model, records, options)
            if (isCancelled()) {
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Text export cancelled"),
                )
            }
            val bytes = outcome.content.toByteArray(StandardCharsets.UTF_8)
            outputFile.parentFile?.mkdirs()
            val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
            tmpFile.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (outputFile.exists() && !outputFile.delete()) {
                tmpFile.delete()
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to replace text export file"),
                )
            }
            if (!tmpFile.renameTo(outputFile)) {
                tmpFile.delete()
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to finalize text export file"),
                )
            }
            EpubExportResult.Success(
                outputFile = outputFile,
                mode = options.mode,
                stats = EpubExportStats(
                    totalBlocks = document.blocks.size,
                    translatedBlocksApplied = outcome.translatedApplied,
                    plainFallbackBlocks = 0,
                    originalKeptBlocks = outcome.originalKept,
                    chaptersModified = model.chapters.size,
                    entriesWritten = 1,
                    outputCompressedBytes = bytes.size.toLong(),
                    outputUncompressedBytes = bytes.size.toLong(),
                    embeddedFontPath = null,
                    flaggedBlocksIncluded = outcome.flaggedIncluded,
                ),
                warnings = emptyList(),
            )
        } catch (e: IOException) {
            EpubExportResult.Failure(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "I/O failure during text export: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        }
    }
}
