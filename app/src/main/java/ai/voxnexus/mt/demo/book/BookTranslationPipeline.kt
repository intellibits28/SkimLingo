package ai.voxnexus.mt.demo.book

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExtractionResult
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.markdown.MarkdownInputAdapter
import ai.voxnexus.mt.demo.markdown.MarkdownOutputAdapter
import ai.voxnexus.mt.demo.translation.BlockErrorPolicy
import ai.voxnexus.mt.demo.translation.BlockProgress
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslationOptions
import ai.voxnexus.mt.demo.translation.DocumentTranslationResult
import ai.voxnexus.mt.demo.translation.DocumentTranslator
import ai.voxnexus.mt.demo.translation.ExecutionMode
import ai.voxnexus.mt.demo.txt.TxtInputAdapter
import ai.voxnexus.mt.demo.txt.TxtOutputAdapter
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Pure-JVM unified pipeline coordinating EPUB, Markdown, and Plain Text through the shared
 * [DocumentTranslator] chunking/translation core.
 */
class BookTranslationPipeline(
    private val epubPipeline: EpubTranslationPipeline = EpubTranslationPipeline(),
    private val markdownInputAdapter: MarkdownInputAdapter = MarkdownInputAdapter(),
    private val markdownOutputAdapter: MarkdownOutputAdapter = MarkdownOutputAdapter(),
    private val txtInputAdapter: TxtInputAdapter = TxtInputAdapter(),
    private val txtOutputAdapter: TxtOutputAdapter = TxtOutputAdapter(),
) {
    fun extractLoadedBook(
        workspace: BookWorkspace,
        decodedText: String? = null,
        isCancelled: () -> Boolean = { false },
    ): BookExtractionResult = when (workspace.format) {
        BookFormat.EPUB -> {
            val epubWs = workspace.epubWorkspace ?: return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Missing EPUB workspace"),
            )
            when (val res = epubPipeline.extractLoadedBook(epubWs, isCancelled)) {
                is EpubExtractionResult.Failure -> BookExtractionResult.Failure(res.issue)
                is EpubExtractionResult.Success -> BookExtractionResult.Success(
                    LoadedBook(
                        workspace = workspace,
                        document = res.document,
                        chapters = res.reconstruction.spineChapters.map { ch ->
                            BookChapterInfo(
                                index = ch.index,
                                key = ch.resolvedPath,
                                label = ch.label,
                            )
                        },
                        payload = BookReconstructionPayload.Epub(
                            workspace = epubWs,
                            metadata = res.reconstruction,
                        ),
                    ),
                )
            }
        }
        BookFormat.MARKDOWN, BookFormat.TEXT -> {
            val text = if (decodedText != null) {
                TextResolveResult.Success(decodedText)
            } else {
                readTextFromWorkspace(workspace)
            }
            when (text) {
                is TextResolveResult.Failure -> BookExtractionResult.Failure(text.issue)
                is TextResolveResult.Success -> when (workspace.format) {
                    BookFormat.MARKDOWN -> markdownInputAdapter.extract(workspace, text.value, isCancelled)
                    BookFormat.TEXT -> txtInputAdapter.extract(workspace, text.value, isCancelled)
                    BookFormat.EPUB -> error("Unreachable")
                }
            }
        }
    }

    suspend fun translateBook(
        book: LoadedBook,
        translator: DocumentTranslator,
        pair: LanguagePair,
        selectedChapterPaths: Set<String>? = null,
        existingRecords: Map<BlockId, TranslationRecord> = emptyMap(),
        plainBlockCharBudget: Int = EpubTranslationPipeline.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
        onProgress: (BlockProgress) -> Unit = {},
        onPartialText: (BlockId, String) -> Unit = { _, _ -> },
        onRecord: BlockRecordSink = BlockRecordSink {},
    ): DocumentTranslationResult {
        val selectedBlockIds = selectedChapterPaths?.let { chosen ->
            book.document.blocks.mapNotNull { block ->
                val chapterPath = book.chapterPathFor(block)
                block.id.takeIf { chapterPath.isNotEmpty() && chapterPath in chosen }
            }.toSet()
        }
        return translator.translate(
            document = book.document,
            pair = pair,
            options = DocumentTranslationOptions(
                selectedBlockIds = selectedBlockIds,
                existingRecords = existingRecords,
                errorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK,
                executionMode = ExecutionMode.USER_VISIBLE_FOREGROUND,
                maxPlainBlockChunkChars = plainBlockCharBudget,
            ),
            onProgress = onProgress,
            onPartialText = onPartialText,
            onRecord = onRecord,
        )
    }

    suspend fun translateSingleBlock(
        book: LoadedBook,
        blockId: BlockId,
        translator: DocumentTranslator,
        pair: LanguagePair,
        plainBlockCharBudget: Int = EpubTranslationPipeline.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
        onPartialText: (BlockId, String) -> Unit = { _, _ -> },
    ): DocumentTranslationResult = translator.translate(
        document = book.document,
        pair = pair,
        options = DocumentTranslationOptions(
            selectedBlockIds = setOf(blockId),
            existingRecords = emptyMap(),
            errorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK,
            executionMode = ExecutionMode.USER_VISIBLE_FOREGROUND,
            maxPlainBlockChunkChars = plainBlockCharBudget,
        ),
        onPartialText = onPartialText,
    )

    fun exportBook(
        book: LoadedBook,
        records: Collection<TranslationRecord>,
        outputFile: File,
        options: EpubExportOptions = EpubExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): EpubExportResult = when (val payload = book.payload) {
        is BookReconstructionPayload.Epub -> epubPipeline.exportBook(
            book = ai.voxnexus.mt.demo.epub.LoadedEpubBook(
                workspace = payload.workspace,
                document = book.document,
                reconstruction = payload.metadata,
            ),
            records = records,
            outputFile = outputFile,
            options = options,
            isCancelled = isCancelled,
        )
        is BookReconstructionPayload.Markdown -> markdownOutputAdapter.export(
            document = book.document,
            model = payload.model,
            records = records,
            outputFile = outputFile,
            options = options,
            isCancelled = isCancelled,
        )
        is BookReconstructionPayload.Text -> txtOutputAdapter.export(
            document = book.document,
            model = payload.model,
            records = records,
            outputFile = outputFile,
            options = options,
            isCancelled = isCancelled,
        )
    }

    fun suggestedExportFileName(
        displayName: String,
        mode: EpubOutputMode,
        targetLanguageTag: String?,
        format: BookFormat,
    ): String {
        if (format == BookFormat.EPUB) {
            return epubPipeline.suggestedExportFileName(displayName, mode, targetLanguageTag)
        }
        val trimmed = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val lower = trimmed.lowercase(Locale.ROOT)
        val matchedExt = KNOWN_EXTENSIONS.firstOrNull { lower.endsWith(".$it") }
        val rawStem = when {
            trimmed.isEmpty() -> DEFAULT_FILE_STEM
            matchedExt != null -> trimmed.dropLast(matchedExt.length + 1)
            else -> trimmed
        }
        val stem = rawStem.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_').ifBlank { DEFAULT_FILE_STEM }
        val langSuffix = targetLanguageTag?.trim()?.takeIf { it.isNotEmpty() }?.let { tag ->
            tag.replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { null }
        }
        val ext = format.extension
        return when (mode) {
            EpubOutputMode.BILINGUAL -> if (langSuffix != null) {
                "${stem}_${langSuffix}_bilingual.$ext"
            } else {
                "${stem}_bilingual.$ext"
            }
            EpubOutputMode.TRANSLATION_ONLY -> if (langSuffix != null) {
                "${stem}_${langSuffix}.$ext"
            } else {
                "${stem}_translated.$ext"
            }
        }
    }

    private sealed interface TextResolveResult {
        data class Success(val value: String) : TextResolveResult
        data class Failure(val issue: EpubValidationIssue) : TextResolveResult
    }

    private fun readTextFromWorkspace(workspace: BookWorkspace): TextResolveResult {
        val bytes = try {
            workspace.sourceCopyFile.readBytes()
        } catch (e: IOException) {
            return TextResolveResult.Failure(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Unable to read staged file: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        }
        return when (val decoded = TextEncodingDetector.detectAndDecode(bytes)) {
            is EncodingDetectionResult.Empty -> TextResolveResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Selected file is empty"),
            )
            is EncodingDetectionResult.Uncertain -> TextResolveResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.UNREADABLE_ENCODING, decoded.reason),
            )
            is EncodingDetectionResult.Decoded -> TextResolveResult.Success(decoded.text)
        }
    }

    companion object {
        private const val DEFAULT_FILE_STEM = "document"
        private val KNOWN_EXTENSIONS = listOf("epub", "markdown", "mdown", "mkd", "md", "text", "txt")
    }
}
