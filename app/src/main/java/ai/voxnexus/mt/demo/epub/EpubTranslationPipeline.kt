package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.translation.BlockErrorPolicy
import ai.voxnexus.mt.demo.translation.BlockProgress
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslationOptions
import ai.voxnexus.mt.demo.translation.DocumentTranslationResult
import ai.voxnexus.mt.demo.translation.DocumentTranslator
import ai.voxnexus.mt.demo.translation.ExecutionMode
import java.io.File
import java.util.Locale

data class LoadedEpubBook(
    val workspace: ValidatedEpubWorkspace,
    val document: TranslationDocument,
    val reconstruction: EpubExtractionMetadata,
)

/**
 * Pure-JVM Stage 5 coordinator connecting Stage 1 workspace intake, Stage 2 block extraction,
 * Stage 3 sequential document translation, and Stage 4 EPUB reconstruction & export.
 */
class EpubTranslationPipeline(
    private val inputAdapter: EpubInputAdapter = EpubInputAdapter(),
    private val outputAdapter: EpubOutputAdapter = EpubOutputAdapter(),
) {
    fun extractLoadedBook(
        workspace: ValidatedEpubWorkspace,
        isCancelled: () -> Boolean = { false },
    ): EpubExtractionResult = inputAdapter.extract(workspace, isCancelled)

    suspend fun translateBook(
        book: LoadedEpubBook,
        translator: DocumentTranslator,
        pair: LanguagePair,
        selectedChapterPaths: Set<String>? = null,
        existingRecords: Map<BlockId, TranslationRecord> = emptyMap(),
        plainBlockCharBudget: Int = DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
        onProgress: (BlockProgress) -> Unit = {},
        onPartialText: (BlockId, String) -> Unit = { _, _ -> },
        onRecord: BlockRecordSink = BlockRecordSink {},
    ): DocumentTranslationResult {
        val selectedBlockIds = selectedChapterPaths?.let { chosen ->
            book.document.blocks.mapNotNull { block ->
                val chapterPath = book.reconstruction.blocksById[block.id]?.chapterPath
                    ?: block.structure.parentKey
                block.id.takeIf { chapterPath != null && chapterPath in chosen }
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

    fun exportBook(
        book: LoadedEpubBook,
        records: Collection<TranslationRecord>,
        outputFile: File,
        options: EpubExportOptions = EpubExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): EpubExportResult = outputAdapter.export(
        workspace = book.workspace,
        document = book.document,
        reconstruction = book.reconstruction,
        records = records,
        outputFile = outputFile,
        options = options,
        isCancelled = isCancelled,
    )

    fun suggestedExportFileName(
        displayName: String,
        mode: EpubOutputMode,
        targetLanguageTag: String?,
    ): String {
        val trimmed = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val stem = when {
            trimmed.isEmpty() -> DEFAULT_FILE_STEM
            trimmed.lowercase(Locale.ROOT).endsWith(".epub") -> trimmed.dropLast(5).ifBlank { DEFAULT_FILE_STEM }
            else -> trimmed.ifBlank { DEFAULT_FILE_STEM }
        }
        val modeSuffix = when (mode) {
            EpubOutputMode.BILINGUAL -> "bilingual"
            EpubOutputMode.TRANSLATION_ONLY -> "translated"
        }
        val langSuffix = targetLanguageTag?.trim()?.takeIf { it.isNotEmpty() }?.let { tag ->
            tag.replace(Regex("[^A-Za-z0-9_-]"), "_")
        }
        return if (langSuffix != null) {
            "$stem.$langSuffix.$modeSuffix.epub"
        } else {
            "$stem.$modeSuffix.epub"
        }
    }

    companion object {
        private const val DEFAULT_FILE_STEM = "book"

        /**
         * Conservative plain-block character budget for EPUB prose (240 chars) so token-heavy
         * target languages such as Burmese fit safely within the ~512-token output budget.
         */
        const val DEFAULT_PLAIN_BLOCK_CHAR_BUDGET: Int =
            DocumentTranslationOptions.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET
    }
}
