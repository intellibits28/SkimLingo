package ai.voxnexus.mt.demo.document.text

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.adapter.AdaptedDocument
import ai.voxnexus.mt.demo.engine.LineTranslationOutcome
import ai.voxnexus.mt.demo.engine.Translator
import ai.voxnexus.mt.demo.engine.Translation

data class TextTranslationResult(
    val translation: Translation,
    val records: List<TranslationRecord>,
    val outputAdapterMatchedLegacy: Boolean,
)

/** Narrow Stage 1A bridge from common text blocks to the existing Translator. */
class TextTranslationCoordinator(
    private val input: TextInputAdapter,
    private val output: TextOutputAdapter,
) {
    suspend fun translate(
        adapted: AdaptedDocument,
        translator: Translator,
        pair: LanguagePair,
        onPartialSnapshot: (String) -> Unit = {},
    ): TextTranslationResult {
        val document = adapted.document
        val blocksByOrder = document.blocks.associateBy { it.order }
        val records = LinkedHashMap<BlockId, TranslationRecord>()
        var processedLineCount = 0
        var lineMappingValid = true
        val translation = translator.translateDetailed(
            input.translationSnapshot(adapted),
            pair.source,
            pair.target,
            onPartialSnapshot,
        ) { lineResult ->
            if (lineResult.lineIndex != processedLineCount) lineMappingValid = false
            processedLineCount = lineResult.lineIndex + 1
            if (!lineResult.translatable) return@translateDetailed
            val block = blocksByOrder[lineResult.lineIndex]
            if (block == null) {
                lineMappingValid = false
                return@translateDetailed
            }
            val status = when (lineResult.outcome) {
                LineTranslationOutcome.COMPLETED -> BlockStatus.COMPLETED
                LineTranslationOutcome.INCOMPLETE, LineTranslationOutcome.FAILED -> BlockStatus.FAILED
                LineTranslationOutcome.CANCELLED -> BlockStatus.CANCELLED
            }
            records[block.id] = TranslationRecord(
                documentId = document.id,
                blockId = block.id,
                sourceRevision = document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = pair,
                status = status,
                translatedText = lineResult.text,
                failure = when (lineResult.outcome) {
                    LineTranslationOutcome.COMPLETED -> null
                    LineTranslationOutcome.INCOMPLETE -> TranslationFailure(
                        kind = TranslationFailureKind.OUTPUT_TRUNCATED,
                        retryable = false,
                        detail = "incomplete_output",
                    )
                    LineTranslationOutcome.CANCELLED -> TranslationFailure(
                        kind = TranslationFailureKind.CANCELLED,
                        retryable = true,
                        detail = "cancelled",
                    )
                    LineTranslationOutcome.FAILED -> TranslationFailure(
                        kind = TranslationFailureKind.INFERENCE_ERROR,
                        retryable = true,
                        detail = "translation_failed",
                    )
                },
            )
        }
        val rendered = if (lineMappingValid) runCatching {
            output.render(adapted, records.values, pair, processedLineCount)
        }.getOrNull() else null
        val matched = rendered != null && rendered == translation.text
        // The legacy value remains authoritative if adapter reconstruction ever diverges or rejects its mapping.
        return TextTranslationResult(
            translation = translation.copy(text = if (matched) rendered!! else translation.text),
            records = records.values.toList(),
            outputAdapterMatchedLegacy = matched,
        )
    }
}
