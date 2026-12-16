package ai.voxnexus.mt.demo.translation

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationRecord
import java.util.ArrayList
import java.util.Collections

/** Policy controlling how shared orchestration reacts when one block fails. */
enum class BlockErrorPolicy {
    /** Stops at the first failing block, preserving M1/M1.1 text behavior. */
    STOP_ON_FIRST_FAILURE,
    /** Records the failure, keeps the block untranslated, and continues remaining blocks (EPUB). */
    CONTINUE_NEXT_BLOCK,
}

/**
 * Execution model frozen in M2 Stage 0 (Decision 3 / Option 3A).
 * M2 runs strictly user-visible/foreground without Room, WorkManager, or Foreground Service.
 */
enum class ExecutionMode {
    USER_VISIBLE_FOREGROUND,
}

/** Internal execution correlation key for multi-segment fallback assembly within one semantic block. */
data class SegmentKey(
    val blockId: BlockId,
    val segmentIndex: Int,
) {
    init {
        require(segmentIndex >= 0) { "segmentIndex must be non-negative" }
    }
}

/**
 * Shared orchestration options for translating a [TranslationDocument].
 * Supports chapter/subset selection ([selectedBlockIds]) and checkpoint reuse ([existingRecords])
 * without coupling the core contract to any database or background service (Decision 3 / Option 3A).
 */
data class DocumentTranslationOptions(
    val selectedBlockIds: Set<BlockId>? = null,
    val existingRecords: Map<BlockId, TranslationRecord> = emptyMap(),
    val errorPolicy: BlockErrorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK,
    val executionMode: ExecutionMode = ExecutionMode.USER_VISIBLE_FOREGROUND,
    val maxFallbackChars: Int = DEFAULT_MAX_FALLBACK_CHARS,
    val maxPlainBlockChunkChars: Int? = null,
    val maxChunkTokens: Int? = null,
) {
    init {
        require(maxFallbackChars > 0) { "maxFallbackChars must be positive" }
        require(maxPlainBlockChunkChars == null || maxPlainBlockChunkChars > 0) {
            "maxPlainBlockChunkChars must be positive"
        }
        require(maxChunkTokens == null || maxChunkTokens > 0) {
            "maxChunkTokens must be positive"
        }
    }

    /**
     * Returns an existing completed checkpoint record if and only if document ID, block ID,
     * source revision, block source hash, language pair, and completed invariants all match.
     */
    fun reusableRecordFor(
        document: TranslationDocument,
        block: ContentBlock,
        pair: LanguagePair,
    ): TranslationRecord? {
        val candidate = existingRecords[block.id] ?: return null
        val matches = candidate.documentId == document.id &&
            candidate.blockId == block.id &&
            candidate.sourceRevision == document.sourceRevision &&
            candidate.sourceHash == block.sourceHash &&
            candidate.pair == pair &&
            candidate.status == BlockStatus.COMPLETED &&
            candidate.translatedText != null &&
            candidate.failure == null
        return candidate.takeIf { matches }
    }

    companion object {
        const val DEFAULT_MAX_FALLBACK_CHARS: Int = 200

        /**
         * Script-aware estimated source-token budget (180 tokens) for proactive paragraph-first
         * chunking in the book pipeline. Multi-level halving retry splits further on
         * [TranslationFailureKind.INPUT_TOO_LONG] or [TranslationFailureKind.OUTPUT_TRUNCATED].
         * Any change to chunking behavior or budget must bump [TranslationCacheKeys.CHUNKING_VERSION].
         */
        const val DEFAULT_CHUNK_TOKEN_BUDGET: Int = TokenBudgetEstimator.DEFAULT_CHUNK_TOKEN_BUDGET

        /**
         * Minimum estimated source token count eligible for recursive halving retry.
         */
        const val MIN_ADAPTIVE_SUBCHUNK_TOKENS: Int = TokenBudgetEstimator.MIN_ADAPTIVE_SUBCHUNK_TOKENS

        /**
         * Legacy character budget kept for backward-compatible callers/tests; the book pipeline
         * now uses [DEFAULT_CHUNK_TOKEN_BUDGET].
         */
        const val DEFAULT_PLAIN_BLOCK_CHAR_BUDGET: Int = 640

        /**
         * Minimum segment length eligible for legacy char-budget sub-chunk recovery.
         */
        const val MIN_ADAPTIVE_SUBCHUNK_CHARS: Int = 80

        /** Maximum recursive halving retry depth (`180 -> ~90 -> ~45 -> ~22` estimated tokens). */
        const val MAX_ADAPTIVE_SUBCHUNK_DEPTH: Int = 3
    }
}

/** Pluggable per-block record callback for optional atomic file checkpointing (no DB dependency). */
fun interface BlockRecordSink {
    suspend fun onRecord(record: TranslationRecord)
}

/** Sequential block translation progress snapshot. */
data class BlockProgress(
    val completedCount: Int,
    val totalCount: Int,
    val activeBlockId: BlockId? = null,
) {
    init {
        require(totalCount >= 0) { "totalCount must be non-negative" }
        require(completedCount in 0..totalCount) { "completedCount must be in 0..totalCount" }
    }
}

/** Format-neutral summary of translating a [TranslationDocument] (or selected block subset). */
class DocumentTranslationResult(
    val documentId: DocumentId,
    val sourceRevision: SourceRevision,
    val pair: LanguagePair,
    records: List<TranslationRecord>,
    val cancelled: Boolean,
    val truncated: Boolean,
    val aggregateMetrics: ProviderMetrics,
    val firstFailure: TranslationFailure? = null,
) {
    val records: List<TranslationRecord> = Collections.unmodifiableList(ArrayList(records))

    override fun equals(other: Any?): Boolean = other is DocumentTranslationResult &&
        documentId == other.documentId && sourceRevision == other.sourceRevision &&
        pair == other.pair && records == other.records && cancelled == other.cancelled &&
        truncated == other.truncated && aggregateMetrics == other.aggregateMetrics &&
        firstFailure == other.firstFailure

    override fun hashCode(): Int = listOf(
        documentId, sourceRevision, pair, records, cancelled, truncated, aggregateMetrics, firstFailure,
    ).hashCode()

    override fun toString(): String =
        "DocumentTranslationResult(documentId=$documentId, sourceRevision=$sourceRevision, pair=$pair, " +
            "records=$records, cancelled=$cancelled, truncated=$truncated, " +
            "aggregateMetrics=$aggregateMetrics, firstFailure=$firstFailure)"
}

/** Shared sequential block orchestrator contract implemented in Stage 3. */
interface DocumentTranslator {
    suspend fun translate(
        document: TranslationDocument,
        pair: LanguagePair,
        options: DocumentTranslationOptions = DocumentTranslationOptions(),
        onProgress: (BlockProgress) -> Unit = {},
        onPartialText: (BlockId, String) -> Unit = { _, _ -> },
        onRecord: BlockRecordSink = BlockRecordSink {},
    ): DocumentTranslationResult

    fun cancel()
}
