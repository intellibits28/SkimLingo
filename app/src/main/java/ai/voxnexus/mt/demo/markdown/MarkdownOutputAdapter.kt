package ai.voxnexus.mt.demo.markdown

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import ai.voxnexus.mt.demo.epub.AtomicFileReplacer
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExportStats
import ai.voxnexus.mt.demo.epub.EpubExportWarning
import ai.voxnexus.mt.demo.epub.EpubExportWarningCode
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationException
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.epub.ExportArtifactValidator
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Pure-JVM Markdown exporter supporting `BILINGUAL`, `TRANSLATION_ONLY`, and untranslated roundtrips.
 */
class MarkdownOutputAdapter() {
    private var postWriteTempHook: ((File) -> Unit)? = null

    internal constructor(postWriteTempHook: (File) -> Unit) : this() {
        this.postWriteTempHook = postWriteTempHook
    }
    data class RenderOutcome(
        val content: String,
        val translatedApplied: Int,
        val flaggedIncluded: Int,
        val originalKept: Int,
        val warnings: List<EpubExportWarning>,
    )

    fun renderToString(
        document: TranslationDocument,
        model: MarkdownDocumentModel,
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
        val warnings = mutableListOf<EpubExportWarning>()
        var translatedApplied = 0
        var flaggedIncluded = 0
        var originalKept = 0

        fun resolveTranslation(
            blockId: BlockId?,
            protectedText: MarkdownProtectedText?,
            chapterKey: String,
        ): String? {
            if (blockId == null || protectedText == null) return null
            val block = blockById[blockId] ?: return null
            val record = recordsByBlockId[blockId]
            if (record == null ||
                record.documentId != document.id ||
                record.sourceRevision != document.sourceRevision ||
                record.sourceHash != block.sourceHash ||
                record.status != BlockStatus.COMPLETED ||
                record.translatedText.isNullOrBlank() ||
                record.failure != null
            ) {
                originalKept++
                return null
            }
            val candidate = record.translatedText.trim()
            val allowDroppedEmphasis = TranslationWarning.INLINE_MARKUP_DROPPED in record.warnings ||
                blockId in options.flaggedBlockIds
            return when (
                val restored = MarkdownPlaceholderProtector.restore(
                    translatedText = candidate,
                    meta = protectedText,
                    allowDroppedEmphasis = allowDroppedEmphasis,
                )
            ) {
                is MarkdownRestoreOutcome.Restored -> {
                    translatedApplied++
                    if (blockId in options.flaggedBlockIds) {
                        flaggedIncluded++
                    }
                    restored.text
                }
                is MarkdownRestoreOutcome.Repaired -> {
                    translatedApplied++
                    if (blockId in options.flaggedBlockIds) {
                        flaggedIncluded++
                    }
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.INLINE_MARKUP_DROPPED_PLAIN_FALLBACK,
                        message = buildString {
                            if (restored.repairedTokens.isNotEmpty()) {
                                append("Repaired dropped marker(s): ")
                                append(restored.repairedTokens.joinToString())
                            } else {
                                append("Emphasis markers dropped during fallback translation")
                            }
                        },
                        chapterPath = chapterKey,
                        blockId = blockId,
                    )
                    restored.text
                }
                is MarkdownRestoreOutcome.Failed -> {
                    originalKept++
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.PLACEHOLDER_MISMATCH_ORIGINAL_KEPT,
                        message = restored.reason,
                        chapterPath = chapterKey,
                        blockId = blockId,
                    )
                    null
                }
            }
        }

        val renderedParts = ArrayList<String>(model.elements.size)
        for (element in model.elements) {
            val rendered = when (element) {
                is MarkdownElement.BlankLines -> "\n".repeat((element.count - 1).coerceAtLeast(0))
                is MarkdownElement.FrontMatter -> element.rawLines.joinToString("\n")
                is MarkdownElement.FencedCodeBlock -> element.rawLines.joinToString("\n")
                is MarkdownElement.IndentedCodeBlock -> element.rawLines.joinToString("\n")
                is MarkdownElement.DisplayMathBlock -> element.rawLines.joinToString("\n")
                is MarkdownElement.HorizontalRule -> element.rawLine
                is MarkdownElement.ImageBlock -> element.rawLine
                is MarkdownElement.HtmlBlock -> element.rawLines.joinToString("\n")
                is MarkdownElement.RawLine -> element.rawLine
                is MarkdownElement.Heading -> runCatching {
                    val tr = resolveTranslation(element.blockId, element.protectedText, element.chapterKey)
                    if (tr == null) {
                        element.rawLines.joinToString("\n")
                    } else if (options.mode == EpubOutputMode.BILINGUAL) {
                        val trHeading = "${"#".repeat(element.level)} $tr"
                        element.rawLines.joinToString("\n") + "\n\n" + trHeading
                    } else {
                        if (element.isSetext && element.setextUnderline != null) {
                            "$tr\n${element.setextUnderline}"
                        } else {
                            "${element.prefix}$tr${element.closingHashes}"
                        }
                    }
                }.getOrElse { err ->
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                        message = "Markdown heading fallback (${err.message?.take(80) ?: "error"}); original kept",
                        chapterPath = element.chapterKey,
                        blockId = element.blockId,
                    )
                    element.rawLines.joinToString("\n")
                }
                is MarkdownElement.Paragraph -> runCatching {
                    val tr = resolveTranslation(element.blockId, element.protectedText, element.chapterKey)
                    if (tr == null) {
                        element.rawLines.joinToString("\n")
                    } else if (options.mode == EpubOutputMode.BILINGUAL) {
                        element.rawLines.joinToString("\n") + "\n\n" + tr
                    } else {
                        tr
                    }
                }.getOrElse { err ->
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                        message = "Markdown paragraph fallback (${err.message?.take(80) ?: "error"}); original kept",
                        chapterPath = element.chapterKey,
                        blockId = element.blockId,
                    )
                    element.rawLines.joinToString("\n")
                }
                is MarkdownElement.ListItem -> runCatching {
                    val tr = resolveTranslation(element.blockId, element.protectedText, element.chapterKey)
                    if (tr == null) {
                        element.rawLines.joinToString("\n")
                    } else if (options.mode == EpubOutputMode.BILINGUAL) {
                        val contIndent = element.indent + " ".repeat(element.marker.length)
                        element.rawLines.joinToString("\n") + "\n\n" + contIndent + tr
                    } else {
                        "${element.indent}${element.marker}${element.taskPrefix}$tr"
                    }
                }.getOrElse { err ->
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                        message = "Markdown list item fallback (${err.message?.take(80) ?: "error"}); original kept",
                        chapterPath = element.chapterKey,
                        blockId = element.blockId,
                    )
                    element.rawLines.joinToString("\n")
                }
                is MarkdownElement.Blockquote -> runCatching {
                    val tr = resolveTranslation(element.blockId, element.protectedText, element.chapterKey)
                    if (tr == null) {
                        element.rawLines.joinToString("\n")
                    } else if (options.mode == EpubOutputMode.BILINGUAL) {
                        val blankQuoteLine = element.prefix.trimEnd()
                        element.rawLines.joinToString("\n") + "\n" + blankQuoteLine + "\n" + element.prefix + tr
                    } else {
                        "${element.prefix}$tr"
                    }
                }.getOrElse { err ->
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                        message = "Markdown blockquote fallback (${err.message?.take(80) ?: "error"}); original kept",
                        chapterPath = element.chapterKey,
                        blockId = element.blockId,
                    )
                    element.rawLines.joinToString("\n")
                }
                is MarkdownElement.Table -> runCatching {
                    val translatedHeader = element.headerRow.cells.map { cell ->
                        resolveTranslation(cell.blockId, cell.protectedText, element.chapterKey)
                    }
                    val translatedBody = element.bodyRows.map { row ->
                        row.cells.map { cell ->
                            resolveTranslation(cell.blockId, cell.protectedText, element.chapterKey)
                        }
                    }
                    val anyTranslated = translatedHeader.any { it != null } ||
                        translatedBody.any { row -> row.any { it != null } }
                    if (!anyTranslated) {
                        buildRawTable(element)
                    } else {
                        val translatedTable = buildTranslatedTable(element, translatedHeader, translatedBody)
                        if (options.mode == EpubOutputMode.BILINGUAL) {
                            buildRawTable(element) + "\n\n" + translatedTable
                        } else {
                            translatedTable
                        }
                    }
                }.getOrElse { err ->
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT,
                        message = "Markdown table fallback (${err.message?.take(80) ?: "error"}); original kept",
                        chapterPath = element.chapterKey,
                    )
                    buildRawTable(element)
                }
            }
            renderedParts += rendered
        }

        val joined = renderedParts.joinToString("\n")
        val content = if (model.trailingNewline) "$joined\n" else joined
        return RenderOutcome(
            content = content,
            translatedApplied = translatedApplied,
            flaggedIncluded = flaggedIncluded,
            originalKept = originalKept,
            warnings = warnings,
        )
    }

    fun export(
        document: TranslationDocument,
        model: MarkdownDocumentModel,
        records: Collection<TranslationRecord>,
        outputFile: File,
        options: EpubExportOptions = EpubExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): EpubExportResult {
        if (isCancelled()) {
            return EpubExportResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Markdown export cancelled"),
            )
        }
        return try {
            val outcome = renderToString(document, model, records, options)
            if (isCancelled()) {
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Markdown export cancelled"),
                    outcome.warnings,
                )
            }
            val bytes = outcome.content.toByteArray(StandardCharsets.UTF_8)
            val parentDir = outputFile.absoluteFile.parentFile
                ?: return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Invalid Markdown export directory"),
                    outcome.warnings,
                )
            if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
                return EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to create Markdown export directory"),
                    outcome.warnings,
                )
            }
            val tmpFile = File(parentDir, "${outputFile.name}.tmp.${UUID.randomUUID()}")
            var succeeded = false
            try {
                tmpFile.outputStream().use { out ->
                    out.write(bytes)
                    out.fd.sync()
                }
                postWriteTempHook?.invoke(tmpFile)
                ExportArtifactValidator.validateTextExport(
                    file = tmpFile,
                    formatLabel = "Markdown",
                    expectNonEmpty = outcome.translatedApplied > 0 || document.blocks.isNotEmpty(),
                )
                AtomicFileReplacer.replace(tmpFile, outputFile)
                succeeded = true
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
                    warnings = outcome.warnings,
                )
            } catch (e: EpubValidationException) {
                EpubExportResult.Failure(e.issue, outcome.warnings)
            } finally {
                if (!succeeded) {
                    tmpFile.delete()
                }
            }
        } catch (e: IOException) {
            EpubExportResult.Failure(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "I/O failure during Markdown export: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        }
    }

    private fun buildRawTable(table: MarkdownElement.Table): String {
        val lines = ArrayList<String>(2 + table.bodyRows.size)
        lines += table.headerRow.rawLine
        lines += table.separatorLine
        for (row in table.bodyRows) {
            lines += row.rawLine
        }
        return lines.joinToString("\n")
    }

    private fun buildTranslatedTable(
        table: MarkdownElement.Table,
        translatedHeader: List<String?>,
        translatedBody: List<List<String?>>,
    ): String {
        val lines = ArrayList<String>(2 + table.bodyRows.size)
        lines += formatRow(table.headerRow, translatedHeader)
        lines += table.separatorLine
        table.bodyRows.forEachIndexed { idx, row ->
            lines += formatRow(row, translatedBody[idx])
        }
        return lines.joinToString("\n")
    }

    private fun formatRow(row: MarkdownTableRow, translations: List<String?>): String {
        val renderedCells = row.cells.mapIndexed { idx, cell ->
            val value = translations.getOrNull(idx) ?: cell.rawText
            escapeUnescapedPipes(value)
        }
        val body = renderedCells.joinToString(" | ")
        return buildString {
            if (row.hasLeadingPipe) append("| ")
            append(body)
            if (row.hasTrailingPipe) append(" |")
        }
    }

    private fun escapeUnescapedPipes(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length && text[i + 1] == '|') {
                sb.append("\\|")
                i += 2
            } else if (ch == '|') {
                sb.append("\\|")
                i++
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
