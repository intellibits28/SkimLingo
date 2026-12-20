package ai.voxnexus.mt.demo.translation

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Stage 3 provider-neutral sequential block orchestrator implementing [DocumentTranslator].
 *
 * Guarantees:
 * - Translates one bounded segment at a time (zero concurrent provider calls).
 * - Always submits each block whole first; only [TranslationFailureKind.INPUT_TOO_LONG] triggers
 *   sentence/chunk fallback splitting and target-language joining via [TextSegmenter].
 * - Assembles multi-segment fallback runs keyed by [SegmentKey] into one block-keyed [TranslationRecord].
 * - Reuses matching completed checkpoint records from [DocumentTranslationOptions.existingRecords]
 *   without calling [provider] or re-emitting them to [BlockRecordSink].
 * - Never marks truncated, placeholder-corrupted, failed, or cancelled blocks as [BlockStatus.COMPLETED].
 */
class SequentialDocumentTranslator(
    private val provider: TranslationProvider,
    private val clock: () -> Long = System::nanoTime,
) : DocumentTranslator {

    private val runGate = Mutex()
    private val activeStop = AtomicReference<AtomicBoolean?>(null)

    override suspend fun translate(
        document: TranslationDocument,
        pair: LanguagePair,
        options: DocumentTranslationOptions,
        onProgress: (BlockProgress) -> Unit,
        onPartialText: (BlockId, String) -> Unit,
        onRecord: BlockRecordSink,
    ): DocumentTranslationResult = runGate.withLock {
        val stop = AtomicBoolean(false)
        activeStop.set(stop)
        val runStart = clock()
        try {
            val targetBlocks = if (options.selectedBlockIds == null) {
                document.blocks
            } else {
                document.blocks.filter { it.id in options.selectedBlockIds }
            }
            val totalCount = targetBlocks.size
            val records = ArrayList<TranslationRecord>(totalCount)
            val runMetrics = MetricsAccumulator(runStart, clock)
            var completedCount = 0
            var runCancelled = false
            var runTruncated = false
            var firstFailure: TranslationFailure? = null

            for (block in targetBlocks) {
                if (stop.get()) {
                    runCancelled = true
                    break
                }

                val reused = options.reusableRecordFor(document, block, pair)
                if (reused != null) {
                    records += reused
                    completedCount++
                    onProgress(BlockProgress(completedCount, totalCount, activeBlockId = null))
                    continue
                }

                onProgress(BlockProgress(completedCount, totalCount, activeBlockId = block.id))

                val outcome = translateBlock(
                    document = document,
                    block = block,
                    pair = pair,
                    options = options,
                    stop = stop,
                    runMetrics = runMetrics,
                    onPartialText = onPartialText,
                )

                val record = outcome.record
                records += record
                if (outcome.truncated) runTruncated = true
                if (record.status == BlockStatus.COMPLETED) completedCount++

                onRecord.onRecord(record)
                onProgress(BlockProgress(completedCount, totalCount, activeBlockId = null))

                if (record.status == BlockStatus.CANCELLED) {
                    runCancelled = true
                    break
                }
                if (record.status == BlockStatus.FAILED) {
                    if (firstFailure == null) firstFailure = record.failure
                    if (options.errorPolicy == BlockErrorPolicy.STOP_ON_FIRST_FAILURE) {
                        break
                    }
                }
                if (stop.get()) {
                    runCancelled = true
                    break
                }
            }

            DocumentTranslationResult(
                documentId = document.id,
                sourceRevision = document.sourceRevision,
                pair = pair,
                records = records,
                cancelled = runCancelled,
                truncated = runTruncated,
                aggregateMetrics = runMetrics.build(),
                firstFailure = firstFailure,
            )
        } catch (e: CancellationException) {
            stop.set(true)
            provider.cancel()
            throw e
        } finally {
            activeStop.compareAndSet(stop, null)
        }
    }

    override fun cancel() {
        activeStop.get()?.set(true)
        provider.cancel()
    }

    private suspend fun translateBlock(
        document: TranslationDocument,
        block: ContentBlock,
        pair: LanguagePair,
        options: DocumentTranslationOptions,
        stop: AtomicBoolean,
        runMetrics: MetricsAccumulator,
        onPartialText: (BlockId, String) -> Unit,
    ): BlockOutcome {
        val blockStart = clock()
        val blockMetrics = MetricsAccumulator(blockStart, clock)
        val wholeText = block.sourceText.trim()

        val plainCharBudget = options.maxPlainBlockChunkChars
        val tokenBudget = options.maxChunkTokens
        val useTokenMode = tokenBudget != null

        if (tokenBudget != null &&
            TokenBudgetEstimator.estimateTokens(wholeText) > tokenBudget &&
            TextSegmenter.isTokenChunkableText(wholeText)
        ) {
            val proactiveChunks = TextSegmenter.chunkByTokenBudget(
                text = wholeText,
                sourceLanguage = pair.source,
                maxTokens = tokenBudget,
                expectedPlaceholders = block.expectedPlaceholders,
            )
            if (proactiveChunks.size > 1) {
                return translateSegmentsSequentially(
                    document = document,
                    block = block,
                    segments = proactiveChunks,
                    pair = pair,
                    stop = stop,
                    blockMetrics = blockMetrics,
                    runMetrics = runMetrics,
                    stopEarlyOnTruncated = true,
                    adaptiveDepth = DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH,
                    useTokenMode = true,
                    expectedPlaceholders = block.expectedPlaceholders,
                    allowStylisticRetry = true,
                    options = options,
                    onPartialText = onPartialText,
                )
            }
        } else if (tokenBudget == null &&
            plainCharBudget != null &&
            wholeText.length > plainCharBudget &&
            TextSegmenter.isPlainChunkableText(wholeText, block.expectedPlaceholders)
        ) {
            val proactiveChunks = TextSegmenter.plainBlockChunks(wholeText, pair.source, plainCharBudget)
            if (proactiveChunks.size > 1) {
                return translateSegmentsSequentially(
                    document = document,
                    block = block,
                    segments = proactiveChunks,
                    pair = pair,
                    stop = stop,
                    blockMetrics = blockMetrics,
                    runMetrics = runMetrics,
                    stopEarlyOnTruncated = true,
                    adaptiveDepth = DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH,
                    useTokenMode = false,
                    expectedPlaceholders = block.expectedPlaceholders,
                    allowStylisticRetry = true,
                    options = options,
                    onPartialText = onPartialText,
                )
            }
        }

        val wholeCallStart = clock()
        val wholeResult = provider.translate(TranslationRequest(wholeText, pair)) { partial ->
            onPartialText(block.id, partial.text)
        }

        return when (wholeResult) {
            is ProviderResult.Completed -> {
                blockMetrics.add(wholeResult.metrics, wholeCallStart)
                runMetrics.add(wholeResult.metrics, wholeCallStart)
                if (wholeResult.truncated &&
                    (tokenBudget != null || plainCharBudget != null) &&
                    !stop.get()
                ) {
                    val subChunks = halveSegment(
                        segmentText = wholeText,
                        sourceLanguage = pair.source,
                        expectedPlaceholders = block.expectedPlaceholders,
                        useTokenMode = useTokenMode,
                    )
                    if (subChunks.size > 1) {
                        return translateSegmentsSequentially(
                            document = document,
                            block = block,
                            segments = subChunks,
                            pair = pair,
                            stop = stop,
                            blockMetrics = blockMetrics,
                            runMetrics = runMetrics,
                            stopEarlyOnTruncated = true,
                            adaptiveDepth = (DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH - 1).coerceAtLeast(0),
                            useTokenMode = useTokenMode,
                            expectedPlaceholders = block.expectedPlaceholders,
                            allowStylisticRetry = true,
                            options = options,
                            onPartialText = onPartialText,
                        )
                    }
                }
                if (!wholeResult.truncated && !stop.get()) {
                    val retryTrigger = shouldRetryWithEmphasisStripped(
                        block = block,
                        wholeText = wholeText,
                        outputText = wholeResult.text,
                        pair = pair,
                    )
                    if (retryTrigger != null) {
                        return retryStylisticAsPlainText(
                            document = document,
                            block = block,
                            wholeText = wholeText,
                            originalOutput = wholeResult.text,
                            pair = pair,
                            options = options,
                            trigger = retryTrigger,
                            stop = stop,
                            blockMetrics = blockMetrics,
                            runMetrics = runMetrics,
                            onPartialText = onPartialText,
                        )
                    }
                }
                buildCompletedOrRejectedBlock(
                    document = document,
                    block = block,
                    pair = pair,
                    text = wholeResult.text,
                    truncated = wholeResult.truncated,
                    metrics = blockMetrics.build(),
                )
            }
            is ProviderResult.Cancelled -> {
                blockMetrics.add(wholeResult.metrics, wholeCallStart)
                runMetrics.add(wholeResult.metrics, wholeCallStart)
                BlockOutcome(
                    record = TranslationRecord(
                        documentId = document.id,
                        blockId = block.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = block.sourceHash,
                        pair = pair,
                        status = BlockStatus.CANCELLED,
                        translatedText = wholeResult.partialText,
                        failure = cancelledFailure(),
                        metrics = blockMetrics.build(),
                    ),
                    truncated = false,
                )
            }
            is ProviderResult.Failed -> {
                wholeResult.metrics?.let {
                    blockMetrics.add(it, wholeCallStart)
                    runMetrics.add(it, wholeCallStart)
                }
                if (wholeResult.failure.kind == TranslationFailureKind.INPUT_TOO_LONG && !stop.get()) {
                    translateBlockWithFallbackSegments(
                        document = document,
                        block = block,
                        wholeText = wholeText,
                        pair = pair,
                        options = options,
                        stop = stop,
                        blockMetrics = blockMetrics,
                        runMetrics = runMetrics,
                        originalFailure = wholeResult.failure,
                        originalPartial = wholeResult.partialText,
                        onPartialText = onPartialText,
                    )
                } else {
                    BlockOutcome(
                        record = TranslationRecord(
                            documentId = document.id,
                            blockId = block.id,
                            sourceRevision = document.sourceRevision,
                            sourceHash = block.sourceHash,
                            pair = pair,
                            status = BlockStatus.FAILED,
                            translatedText = wholeResult.partialText,
                            failure = wholeResult.failure,
                            metrics = blockMetrics.build(),
                        ),
                        truncated = false,
                    )
                }
            }
        }
    }

    private suspend fun translateBlockWithFallbackSegments(
        document: TranslationDocument,
        block: ContentBlock,
        wholeText: String,
        pair: LanguagePair,
        options: DocumentTranslationOptions,
        stop: AtomicBoolean,
        blockMetrics: MetricsAccumulator,
        runMetrics: MetricsAccumulator,
        originalFailure: TranslationFailure,
        originalPartial: String?,
        onPartialText: (BlockId, String) -> Unit,
    ): BlockOutcome {
        val hasPlaceholders = TextSegmenter.hasPlaceholders(wholeText, block.expectedPlaceholders)
        val tokenBudget = options.maxChunkTokens
        if (hasPlaceholders || tokenBudget != null) {
            val currentTokens = TokenBudgetEstimator.estimateTokens(wholeText)
            val subBudget = (currentTokens / 2).coerceAtLeast(1).let { half ->
                if (tokenBudget != null) minOf(tokenBudget, half) else half
            }
            val segments = if (currentTokens >= DocumentTranslationOptions.MIN_ADAPTIVE_SUBCHUNK_TOKENS) {
                TextSegmenter.chunkByTokenBudget(
                    text = wholeText,
                    sourceLanguage = pair.source,
                    maxTokens = subBudget,
                    expectedPlaceholders = block.expectedPlaceholders,
                )
            } else if (hasPlaceholders && tokenBudget == null) {
                TextSegmenter.chunkByTokenBudget(
                    text = wholeText,
                    sourceLanguage = pair.source,
                    maxTokens = subBudget,
                    expectedPlaceholders = block.expectedPlaceholders,
                )
            } else {
                emptyList()
            }
            if (segments.size <= 1) {
                return BlockOutcome(
                    record = TranslationRecord(
                        documentId = document.id,
                        blockId = block.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = block.sourceHash,
                        pair = pair,
                        status = BlockStatus.FAILED,
                        translatedText = originalPartial,
                        failure = originalFailure,
                        metrics = blockMetrics.build(),
                    ),
                    truncated = false,
                )
            }
            return translateSegmentsSequentially(
                document = document,
                block = block,
                segments = segments,
                pair = pair,
                stop = stop,
                blockMetrics = blockMetrics,
                runMetrics = runMetrics,
                stopEarlyOnTruncated = true,
                adaptiveDepth = (DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH - 1).coerceAtLeast(0),
                useTokenMode = true,
                expectedPlaceholders = block.expectedPlaceholders,
                allowStylisticRetry = true,
                options = options,
                onPartialText = onPartialText,
            )
        }

        val segments = TextSegmenter.fallbackSegments(wholeText, pair.source, options.maxFallbackChars)
        if (segments.isEmpty() || (segments.size == 1 && segments[0] == wholeText)) {
            return BlockOutcome(
                record = TranslationRecord(
                    documentId = document.id,
                    blockId = block.id,
                    sourceRevision = document.sourceRevision,
                    sourceHash = block.sourceHash,
                    pair = pair,
                    status = BlockStatus.FAILED,
                    translatedText = originalPartial,
                    failure = originalFailure,
                    metrics = blockMetrics.build(),
                ),
                truncated = false,
            )
        }

        return translateSegmentsSequentially(
            document = document,
            block = block,
            segments = segments,
            pair = pair,
            stop = stop,
            blockMetrics = blockMetrics,
            runMetrics = runMetrics,
            stopEarlyOnTruncated = false,
            adaptiveDepth = (DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH - 1).coerceAtLeast(0),
            useTokenMode = false,
            expectedPlaceholders = emptyList(),
            allowStylisticRetry = false,
            options = options,
            onPartialText = onPartialText,
        )
    }

    private enum class RetryTrigger {
        PLACEHOLDER_MISMATCH,
        COPY_THROUGH,
    }

    private fun shouldRetryWithEmphasisStripped(
        block: ContentBlock,
        wholeText: String,
        outputText: String,
        pair: LanguagePair,
    ): RetryTrigger? {
        if (block.expectedPlaceholders.isEmpty()) return null
        val (emphasisTokens, _) = InlineMarkupPolicy.partitionEmphasisPlaceholders(block.expectedPlaceholders)
        val exactOk = InlineMarkupPolicy.verifyExactOncePlaceholders(outputText, block.expectedPlaceholders)
        if (!exactOk) {
            // If only repairable image/note atoms were dropped, repair directly unless output is also copy-through.
            val repairableOnly = InlineMarkupPolicy.findDroppedRepairableAtoms(
                translatedText = outputText,
                expectedPlaceholders = block.expectedPlaceholders,
            ) != null
            if (!repairableOnly) {
                val tagsInBlock = InlineMarkupPolicy.tagsFromPlaceholders(block.expectedPlaceholders)
                if (emphasisTokens.isNotEmpty() ||
                    InlineMarkupPolicy.mismatchActionFor(tagsInBlock) ==
                    InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING
                ) {
                    return RetryTrigger.PLACEHOLDER_MISMATCH
                }
                return null
            }
        }
        if (emphasisTokens.isNotEmpty() &&
            CopyThroughDetector.isCopyThrough(wholeText, outputText, block.expectedPlaceholders, pair)
        ) {
            return RetryTrigger.COPY_THROUGH
        }
        return null
    }

    private suspend fun retryStylisticAsPlainText(
        document: TranslationDocument,
        block: ContentBlock,
        wholeText: String,
        originalOutput: String,
        pair: LanguagePair,
        options: DocumentTranslationOptions,
        trigger: RetryTrigger,
        stop: AtomicBoolean,
        blockMetrics: MetricsAccumulator,
        runMetrics: MetricsAccumulator,
        onPartialText: (BlockId, String) -> Unit,
    ): BlockOutcome {
        val (emphasisTokens, nonEmphasisTokens) =
            InlineMarkupPolicy.partitionEmphasisPlaceholders(block.expectedPlaceholders)
        val hasSelectiveEmphasis = emphasisTokens.isNotEmpty()
        val (retryText, requiredRemainingTokens) = if (hasSelectiveEmphasis) {
            InlineMarkupPolicy.stripEmphasisPlaceholders(wholeText, block.expectedPlaceholders)
        } else {
            InlineMarkupPolicy.stripPlaceholderTokens(wholeText, block.expectedPlaceholders) to emptyList()
        }
        val verifyRemaining = requiredRemainingTokens.isNotEmpty()

        if (retryText.isEmpty()) {
            return buildCompletedOrRejectedBlock(
                document = document,
                block = block,
                pair = pair,
                text = originalOutput,
                truncated = false,
                metrics = blockMetrics.build(),
            )
        }

        val tokenBudget = options.maxChunkTokens
        val plainCharBudget = options.maxPlainBlockChunkChars
        val useTokenMode = tokenBudget != null
        if (tokenBudget != null &&
            TokenBudgetEstimator.estimateTokens(retryText) > tokenBudget &&
            TextSegmenter.isTokenChunkableText(retryText)
        ) {
            val chunks = TextSegmenter.chunkByTokenBudget(retryText, pair.source, tokenBudget, requiredRemainingTokens)
            if (chunks.size > 1) {
                return finalizeStylisticRetryOutcome(
                    document = document,
                    block = block,
                    retryText = retryText,
                    originalOutput = originalOutput,
                    pair = pair,
                    trigger = trigger,
                    requiredRemainingTokens = requiredRemainingTokens,
                    blockMetrics = blockMetrics,
                    outcome = translateSegmentsSequentially(
                        document = document,
                        block = block,
                        segments = chunks,
                        pair = pair,
                        stop = stop,
                        blockMetrics = blockMetrics,
                        runMetrics = runMetrics,
                        stopEarlyOnTruncated = true,
                        adaptiveDepth = DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH,
                        useTokenMode = true,
                        expectedPlaceholders = requiredRemainingTokens,
                        skipPlaceholderVerification = !verifyRemaining,
                        warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
                        allowStylisticRetry = false,
                        options = options,
                        onPartialText = onPartialText,
                    ),
                )
            }
        } else if (tokenBudget == null &&
            plainCharBudget != null &&
            retryText.length > plainCharBudget &&
            TextSegmenter.isPlainChunkableText(retryText, requiredRemainingTokens)
        ) {
            val chunks = TextSegmenter.plainBlockChunks(retryText, pair.source, plainCharBudget)
            if (chunks.size > 1) {
                return finalizeStylisticRetryOutcome(
                    document = document,
                    block = block,
                    retryText = retryText,
                    originalOutput = originalOutput,
                    pair = pair,
                    trigger = trigger,
                    requiredRemainingTokens = requiredRemainingTokens,
                    blockMetrics = blockMetrics,
                    outcome = translateSegmentsSequentially(
                        document = document,
                        block = block,
                        segments = chunks,
                        pair = pair,
                        stop = stop,
                        blockMetrics = blockMetrics,
                        runMetrics = runMetrics,
                        stopEarlyOnTruncated = true,
                        adaptiveDepth = DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH,
                        useTokenMode = false,
                        expectedPlaceholders = requiredRemainingTokens,
                        skipPlaceholderVerification = !verifyRemaining,
                        warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
                        allowStylisticRetry = false,
                        options = options,
                        onPartialText = onPartialText,
                    ),
                )
            }
        }

        val retryStart = clock()
        val retryResult = provider.translate(TranslationRequest(retryText, pair)) { partial ->
            onPartialText(block.id, partial.text)
        }
        return when (retryResult) {
            is ProviderResult.Completed -> {
                blockMetrics.add(retryResult.metrics, retryStart)
                runMetrics.add(retryResult.metrics, retryStart)
                if (retryResult.truncated &&
                    (tokenBudget != null || plainCharBudget != null) &&
                    !stop.get()
                ) {
                    val subChunks = halveSegment(
                        segmentText = retryText,
                        sourceLanguage = pair.source,
                        expectedPlaceholders = requiredRemainingTokens,
                        useTokenMode = useTokenMode,
                    )
                    if (subChunks.size > 1) {
                        return finalizeStylisticRetryOutcome(
                            document = document,
                            block = block,
                            retryText = retryText,
                            originalOutput = originalOutput,
                            pair = pair,
                            trigger = trigger,
                            requiredRemainingTokens = requiredRemainingTokens,
                            blockMetrics = blockMetrics,
                            outcome = translateSegmentsSequentially(
                                document = document,
                                block = block,
                                segments = subChunks,
                                pair = pair,
                                stop = stop,
                                blockMetrics = blockMetrics,
                                runMetrics = runMetrics,
                                stopEarlyOnTruncated = true,
                                adaptiveDepth = (DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH - 1).coerceAtLeast(0),
                                useTokenMode = useTokenMode,
                                expectedPlaceholders = requiredRemainingTokens,
                                skipPlaceholderVerification = !verifyRemaining,
                                warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
                                allowStylisticRetry = false,
                                options = options,
                                onPartialText = onPartialText,
                            ),
                        )
                    }
                }
                if (!retryResult.truncated && retryResult.text.isBlank()) {
                    buildCompletedOrRejectedBlock(
                        document = document,
                        block = block,
                        pair = pair,
                        text = originalOutput,
                        truncated = false,
                        metrics = blockMetrics.build(),
                    )
                } else {
                    finalizeStylisticRetryOutcome(
                        document = document,
                        block = block,
                        retryText = retryText,
                        originalOutput = originalOutput,
                        pair = pair,
                        trigger = trigger,
                        requiredRemainingTokens = requiredRemainingTokens,
                        blockMetrics = blockMetrics,
                        outcome = buildCompletedOrRejectedBlock(
                            document = document,
                            block = block,
                            pair = pair,
                            text = retryResult.text,
                            truncated = retryResult.truncated,
                            metrics = blockMetrics.build(),
                            skipPlaceholderVerification = !verifyRemaining,
                            warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
                            requiredPlaceholders = requiredRemainingTokens,
                        ),
                    )
                }
            }
            is ProviderResult.Cancelled -> {
                blockMetrics.add(retryResult.metrics, retryStart)
                runMetrics.add(retryResult.metrics, retryStart)
                BlockOutcome(
                    record = TranslationRecord(
                        documentId = document.id,
                        blockId = block.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = block.sourceHash,
                        pair = pair,
                        status = BlockStatus.CANCELLED,
                        translatedText = retryResult.partialText,
                        failure = cancelledFailure(),
                        metrics = blockMetrics.build(),
                    ),
                    truncated = false,
                )
            }
            is ProviderResult.Failed -> {
                retryResult.metrics?.let {
                    blockMetrics.add(it, retryStart)
                    runMetrics.add(it, retryStart)
                }
                if (retryResult.failure.kind == TranslationFailureKind.INPUT_TOO_LONG &&
                    (tokenBudget != null || plainCharBudget != null) &&
                    !stop.get()
                ) {
                    val subChunks = halveSegment(
                        segmentText = retryText,
                        sourceLanguage = pair.source,
                        expectedPlaceholders = requiredRemainingTokens,
                        useTokenMode = useTokenMode,
                    )
                    if (subChunks.size > 1) {
                        return finalizeStylisticRetryOutcome(
                            document = document,
                            block = block,
                            retryText = retryText,
                            originalOutput = originalOutput,
                            pair = pair,
                            trigger = trigger,
                            requiredRemainingTokens = requiredRemainingTokens,
                            blockMetrics = blockMetrics,
                            outcome = translateSegmentsSequentially(
                                document = document,
                                block = block,
                                segments = subChunks,
                                pair = pair,
                                stop = stop,
                                blockMetrics = blockMetrics,
                                runMetrics = runMetrics,
                                stopEarlyOnTruncated = true,
                                adaptiveDepth = (DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH - 1).coerceAtLeast(0),
                                useTokenMode = useTokenMode,
                                expectedPlaceholders = requiredRemainingTokens,
                                skipPlaceholderVerification = !verifyRemaining,
                                warnings = listOf(TranslationWarning.INLINE_MARKUP_DROPPED),
                                allowStylisticRetry = false,
                                options = options,
                                onPartialText = onPartialText,
                            ),
                        )
                    }
                }
                BlockOutcome(
                    record = TranslationRecord(
                        documentId = document.id,
                        blockId = block.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = block.sourceHash,
                        pair = pair,
                        status = BlockStatus.FAILED,
                        translatedText = retryResult.partialText ?: originalOutput,
                        failure = retryResult.failure,
                        metrics = blockMetrics.build(),
                    ),
                    truncated = false,
                )
            }
        }
    }

    private fun finalizeStylisticRetryOutcome(
        document: TranslationDocument,
        block: ContentBlock,
        retryText: String,
        originalOutput: String,
        pair: LanguagePair,
        trigger: RetryTrigger,
        requiredRemainingTokens: List<String>,
        blockMetrics: MetricsAccumulator,
        outcome: BlockOutcome,
    ): BlockOutcome {
        val record = outcome.record
        val retryRemainsCopyThrough = record.status == BlockStatus.COMPLETED &&
            !record.translatedText.isNullOrBlank() &&
            CopyThroughDetector.isCopyThrough(retryText, record.translatedText, requiredRemainingTokens, pair)
        if (trigger == RetryTrigger.COPY_THROUGH &&
            InlineMarkupPolicy.findDroppedRepairableAtoms(originalOutput, block.expectedPlaceholders) != null &&
            (record.status != BlockStatus.COMPLETED ||
                record.translatedText.isNullOrBlank() ||
                retryRemainsCopyThrough)
        ) {
            return buildCompletedOrRejectedBlock(
                document = document,
                block = block,
                pair = pair,
                text = originalOutput,
                truncated = false,
                metrics = blockMetrics.build(),
                warnings = listOf(TranslationWarning.COPY_THROUGH_RETAINED),
            )
        }
        if (retryRemainsCopyThrough) {
            return outcome.copy(
                record = record.copy(
                    warnings = (record.warnings + TranslationWarning.COPY_THROUGH_RETAINED).distinct(),
                ),
            )
        }
        return outcome
    }

    private fun halveSegment(
        segmentText: String,
        sourceLanguage: String,
        expectedPlaceholders: List<String>,
        useTokenMode: Boolean,
    ): List<String> {
        val hasPlaceholders = TextSegmenter.hasPlaceholders(segmentText, expectedPlaceholders)
        if (useTokenMode || hasPlaceholders) {
            val currentTokens = TokenBudgetEstimator.estimateTokens(segmentText)
            if (currentTokens < DocumentTranslationOptions.MIN_ADAPTIVE_SUBCHUNK_TOKENS) {
                return emptyList()
            }
            val subBudget = (currentTokens / 2)
                .coerceAtLeast(DocumentTranslationOptions.MIN_ADAPTIVE_SUBCHUNK_TOKENS / 2)
            val chunks = TextSegmenter.chunkByTokenBudget(
                text = segmentText,
                sourceLanguage = sourceLanguage,
                maxTokens = subBudget,
                expectedPlaceholders = expectedPlaceholders,
            )
            return if (chunks.size > 1) chunks else emptyList()
        }
        if (segmentText.length < DocumentTranslationOptions.MIN_ADAPTIVE_SUBCHUNK_CHARS) {
            return emptyList()
        }
        val subBudget = (segmentText.length / 2)
            .coerceAtLeast(DocumentTranslationOptions.MIN_ADAPTIVE_SUBCHUNK_CHARS / 2)
        val chunks = TextSegmenter.plainBlockChunks(segmentText, sourceLanguage, subBudget)
        return if (chunks.size > 1) chunks else emptyList()
    }

    private data class SegmentPieceOutcome(
        val text: String?,
        val truncated: Boolean,
        val cancelled: Boolean,
        val failure: TranslationFailure?,
    )

    private suspend fun translateSegmentsSequentially(
        document: TranslationDocument,
        block: ContentBlock,
        segments: List<String>,
        pair: LanguagePair,
        stop: AtomicBoolean,
        blockMetrics: MetricsAccumulator,
        runMetrics: MetricsAccumulator,
        stopEarlyOnTruncated: Boolean,
        adaptiveDepth: Int,
        useTokenMode: Boolean,
        expectedPlaceholders: List<String>,
        skipPlaceholderVerification: Boolean = false,
        warnings: List<TranslationWarning> = emptyList(),
        allowStylisticRetry: Boolean = false,
        options: DocumentTranslationOptions = DocumentTranslationOptions(),
        onPartialText: (BlockId, String) -> Unit,
    ): BlockOutcome {
        val joiner = TextSegmenter.joiner(pair.target)
        val assembledByKey = LinkedHashMap<SegmentKey, String>(segments.size)
        val prefix = StringBuilder()
        var anyTruncated = false
        var cancelled = false
        var segmentFailure: TranslationFailure? = null

        for ((index, segmentText) in segments.withIndex()) {
            if (stop.get()) {
                cancelled = true
                break
            }
            val key = SegmentKey(block.id, index)
            val sep = if (prefix.isEmpty()) "" else joiner
            val head = prefix.toString() + sep
            val outcome = translateAdaptiveSegment(
                blockId = block.id,
                segmentText = segmentText,
                pair = pair,
                joiner = joiner,
                headPrefix = head,
                stop = stop,
                blockMetrics = blockMetrics,
                runMetrics = runMetrics,
                stopEarlyOnTruncated = stopEarlyOnTruncated,
                remainingAdaptiveDepth = adaptiveDepth,
                useTokenMode = useTokenMode,
                expectedPlaceholders = expectedPlaceholders,
                onPartialText = onPartialText,
            )

            when {
                outcome.cancelled -> {
                    val piece = outcome.text
                    if (!piece.isNullOrEmpty() || prefix.isEmpty()) {
                        val safe = piece.orEmpty()
                        assembledByKey[key] = safe
                        prefix.append(sep).append(safe)
                    }
                    if (outcome.truncated) anyTruncated = true
                    cancelled = true
                    break
                }
                outcome.failure != null -> {
                    val piece = outcome.text
                    if (!piece.isNullOrEmpty()) {
                        assembledByKey[key] = piece
                        prefix.append(sep).append(piece)
                    }
                    if (outcome.truncated) anyTruncated = true
                    segmentFailure = outcome.failure
                    break
                }
                else -> {
                    val piece = outcome.text.orEmpty()
                    assembledByKey[key] = piece
                    prefix.append(sep).append(piece)
                    if (outcome.truncated) {
                        anyTruncated = true
                        if (stopEarlyOnTruncated) break
                    }
                }
            }
        }

        val assembledText = assembledByKey.values.joinToString(joiner)
        return when {
            cancelled -> BlockOutcome(
                record = TranslationRecord(
                    documentId = document.id,
                    blockId = block.id,
                    sourceRevision = document.sourceRevision,
                    sourceHash = block.sourceHash,
                    pair = pair,
                    status = BlockStatus.CANCELLED,
                    translatedText = assembledText,
                    failure = cancelledFailure(),
                    metrics = blockMetrics.build(),
                ),
                truncated = anyTruncated,
            )
            segmentFailure != null -> BlockOutcome(
                record = TranslationRecord(
                    documentId = document.id,
                    blockId = block.id,
                    sourceRevision = document.sourceRevision,
                    sourceHash = block.sourceHash,
                    pair = pair,
                    status = BlockStatus.FAILED,
                    translatedText = assembledText,
                    failure = segmentFailure,
                    metrics = blockMetrics.build(),
                ),
                truncated = anyTruncated,
            )
            else -> {
                if (!anyTruncated &&
                    allowStylisticRetry &&
                    !skipPlaceholderVerification &&
                    expectedPlaceholders.isNotEmpty() &&
                    !stop.get()
                ) {
                    val retryTrigger = shouldRetryWithEmphasisStripped(
                        block = block,
                        wholeText = block.sourceText.trim(),
                        outputText = assembledText,
                        pair = pair,
                    )
                    if (retryTrigger != null) {
                        return retryStylisticAsPlainText(
                            document = document,
                            block = block,
                            wholeText = block.sourceText.trim(),
                            originalOutput = assembledText,
                            pair = pair,
                            options = options,
                            trigger = retryTrigger,
                            stop = stop,
                            blockMetrics = blockMetrics,
                            runMetrics = runMetrics,
                            onPartialText = onPartialText,
                        )
                    }
                }
                buildCompletedOrRejectedBlock(
                    document = document,
                    block = block,
                    pair = pair,
                    text = assembledText,
                    truncated = anyTruncated,
                    metrics = blockMetrics.build(),
                    skipPlaceholderVerification = skipPlaceholderVerification,
                    warnings = warnings,
                    requiredPlaceholders = expectedPlaceholders,
                )
            }
        }
    }

    private suspend fun translateAdaptiveSegment(
        blockId: BlockId,
        segmentText: String,
        pair: LanguagePair,
        joiner: String,
        headPrefix: String,
        stop: AtomicBoolean,
        blockMetrics: MetricsAccumulator,
        runMetrics: MetricsAccumulator,
        stopEarlyOnTruncated: Boolean,
        remainingAdaptiveDepth: Int,
        useTokenMode: Boolean,
        expectedPlaceholders: List<String>,
        onPartialText: (BlockId, String) -> Unit,
    ): SegmentPieceOutcome {
        if (stop.get()) {
            return SegmentPieceOutcome(text = null, truncated = false, cancelled = true, failure = null)
        }
        val segStart = clock()
        val segResult = provider.translate(TranslationRequest(segmentText, pair)) { partial ->
            onPartialText(blockId, headPrefix + partial.text)
        }
        return when (segResult) {
            is ProviderResult.Completed -> {
                blockMetrics.add(segResult.metrics, segStart)
                runMetrics.add(segResult.metrics, segStart)
                if (segResult.truncated && remainingAdaptiveDepth > 0 && !stop.get()) {
                    val subChunks = halveSegment(segmentText, pair.source, expectedPlaceholders, useTokenMode)
                    if (subChunks.size > 1) {
                        return runHalvedSubChunks(
                            blockId = blockId,
                            subChunks = subChunks,
                            pair = pair,
                            joiner = joiner,
                            headPrefix = headPrefix,
                            stop = stop,
                            blockMetrics = blockMetrics,
                            runMetrics = runMetrics,
                            stopEarlyOnTruncated = stopEarlyOnTruncated,
                            remainingAdaptiveDepth = remainingAdaptiveDepth,
                            useTokenMode = useTokenMode,
                            expectedPlaceholders = expectedPlaceholders,
                            onPartialText = onPartialText,
                        )
                    }
                }
                SegmentPieceOutcome(
                    text = segResult.text,
                    truncated = segResult.truncated,
                    cancelled = false,
                    failure = null,
                )
            }
            is ProviderResult.Cancelled -> {
                blockMetrics.add(segResult.metrics, segStart)
                runMetrics.add(segResult.metrics, segStart)
                SegmentPieceOutcome(
                    text = segResult.partialText,
                    truncated = false,
                    cancelled = true,
                    failure = null,
                )
            }
            is ProviderResult.Failed -> {
                segResult.metrics?.let {
                    blockMetrics.add(it, segStart)
                    runMetrics.add(it, segStart)
                }
                if (segResult.failure.kind == TranslationFailureKind.INPUT_TOO_LONG &&
                    remainingAdaptiveDepth > 0 &&
                    !stop.get()
                ) {
                    val subChunks = halveSegment(segmentText, pair.source, expectedPlaceholders, useTokenMode)
                    if (subChunks.size > 1) {
                        return runHalvedSubChunks(
                            blockId = blockId,
                            subChunks = subChunks,
                            pair = pair,
                            joiner = joiner,
                            headPrefix = headPrefix,
                            stop = stop,
                            blockMetrics = blockMetrics,
                            runMetrics = runMetrics,
                            stopEarlyOnTruncated = stopEarlyOnTruncated,
                            remainingAdaptiveDepth = remainingAdaptiveDepth,
                            useTokenMode = useTokenMode,
                            expectedPlaceholders = expectedPlaceholders,
                            onPartialText = onPartialText,
                        )
                    }
                }
                SegmentPieceOutcome(
                    text = segResult.partialText?.takeIf { it.isNotEmpty() },
                    truncated = false,
                    cancelled = false,
                    failure = segResult.failure,
                )
            }
        }
    }

    private suspend fun runHalvedSubChunks(
        blockId: BlockId,
        subChunks: List<String>,
        pair: LanguagePair,
        joiner: String,
        headPrefix: String,
        stop: AtomicBoolean,
        blockMetrics: MetricsAccumulator,
        runMetrics: MetricsAccumulator,
        stopEarlyOnTruncated: Boolean,
        remainingAdaptiveDepth: Int,
        useTokenMode: Boolean,
        expectedPlaceholders: List<String>,
        onPartialText: (BlockId, String) -> Unit,
    ): SegmentPieceOutcome {
        val subPieces = mutableListOf<String>()
        var anySubTruncated = false
        var subCancelled = false
        var subFailure: TranslationFailure? = null
        for (subChunk in subChunks) {
            if (stop.get()) {
                subCancelled = true
                break
            }
            val subHead = if (subPieces.isEmpty()) {
                headPrefix
            } else {
                headPrefix + subPieces.joinToString(joiner) + joiner
            }
            val subOutcome = translateAdaptiveSegment(
                blockId = blockId,
                segmentText = subChunk,
                pair = pair,
                joiner = joiner,
                headPrefix = subHead,
                stop = stop,
                blockMetrics = blockMetrics,
                runMetrics = runMetrics,
                stopEarlyOnTruncated = stopEarlyOnTruncated,
                remainingAdaptiveDepth = remainingAdaptiveDepth - 1,
                useTokenMode = useTokenMode,
                expectedPlaceholders = expectedPlaceholders,
                onPartialText = onPartialText,
            )
            if (subOutcome.cancelled) {
                val piece = subOutcome.text
                if (!piece.isNullOrEmpty() || subPieces.isNotEmpty()) {
                    subPieces += piece.orEmpty()
                }
                if (subOutcome.truncated) anySubTruncated = true
                subCancelled = true
                break
            }
            if (subOutcome.failure != null) {
                val piece = subOutcome.text
                if (!piece.isNullOrEmpty()) subPieces += piece
                if (subOutcome.truncated) anySubTruncated = true
                subFailure = subOutcome.failure
                break
            }
            subPieces += subOutcome.text.orEmpty()
            if (subOutcome.truncated) {
                anySubTruncated = true
                if (stopEarlyOnTruncated) break
            }
        }
        val joined = subPieces.takeIf { it.isNotEmpty() }?.joinToString(joiner)
        return SegmentPieceOutcome(
            text = joined,
            truncated = anySubTruncated,
            cancelled = subCancelled,
            failure = subFailure,
        )
    }

    private fun buildCompletedOrRejectedBlock(
        document: TranslationDocument,
        block: ContentBlock,
        pair: LanguagePair,
        text: String,
        truncated: Boolean,
        metrics: ProviderMetrics,
        skipPlaceholderVerification: Boolean = false,
        warnings: List<TranslationWarning> = emptyList(),
        requiredPlaceholders: List<String> = block.expectedPlaceholders,
    ): BlockOutcome {
        if (truncated) {
            return BlockOutcome(
                record = TranslationRecord(
                    documentId = document.id,
                    blockId = block.id,
                    sourceRevision = document.sourceRevision,
                    sourceHash = block.sourceHash,
                    pair = pair,
                    status = BlockStatus.FAILED,
                    translatedText = text,
                    failure = TranslationFailure(
                        kind = TranslationFailureKind.OUTPUT_TRUNCATED,
                        retryable = false,
                        detail = "Provider output truncated before completion",
                    ),
                    metrics = metrics,
                    warnings = warnings,
                ),
                truncated = true,
            )
        }

        var resolvedWarnings = warnings
        if (!skipPlaceholderVerification && requiredPlaceholders.isNotEmpty()) {
            val exactOk = InlineMarkupPolicy.verifyExactOncePlaceholders(text, requiredPlaceholders)
            if (!exactOk) {
                val droppedRepairable = InlineMarkupPolicy.findDroppedRepairableAtoms(
                    translatedText = text,
                    expectedPlaceholders = requiredPlaceholders,
                )
                val cleanedNonBlank = InlineMarkupPolicy
                    .cleanPlaceholderDebris(text, requiredPlaceholders.toSet())
                    .isNotBlank()
                if (droppedRepairable != null && droppedRepairable.isNotEmpty() && cleanedNonBlank) {
                    resolvedWarnings = (resolvedWarnings + TranslationWarning.MARKER_REPAIRED).distinct()
                } else {
                    return BlockOutcome(
                        record = TranslationRecord(
                            documentId = document.id,
                            blockId = block.id,
                            sourceRevision = document.sourceRevision,
                            sourceHash = block.sourceHash,
                            pair = pair,
                            status = BlockStatus.FAILED,
                            translatedText = text,
                            failure = TranslationFailure(
                                kind = TranslationFailureKind.PLACEHOLDER_MISMATCH,
                                retryable = false,
                                detail = "Expected inline placeholders were not preserved exact-once",
                            ),
                            metrics = metrics,
                            warnings = resolvedWarnings,
                        ),
                        truncated = false,
                    )
                }
            }
        }

        return BlockOutcome(
            record = TranslationRecord(
                documentId = document.id,
                blockId = block.id,
                sourceRevision = document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = text,
                failure = null,
                metrics = metrics,
                warnings = resolvedWarnings,
            ),
            truncated = false,
        )
    }

    private fun cancelledFailure(): TranslationFailure = TranslationFailure(
        kind = TranslationFailureKind.CANCELLED,
        retryable = true,
        detail = "Translation cancelled",
    )

    private data class BlockOutcome(
        val record: TranslationRecord,
        val truncated: Boolean,
    )

    private class MetricsAccumulator(
        private val startNanos: Long,
        private val clock: () -> Long,
    ) {
        private var inputTokens = 0
        private var hasInputTokens = false
        private var outputTokens = 0
        private var hasOutputTokens = false
        private var encodeMs = 0.0
        private var hasEncodeMs = false
        private var decodeMs = 0.0
        private var hasDecodeMs = false
        private var firstTokenMs: Double? = null

        fun add(metrics: ProviderMetrics, callStartNanos: Long) {
            metrics.inputTokens?.let {
                inputTokens += it
                hasInputTokens = true
            }
            metrics.outputTokens?.let {
                outputTokens += it
                hasOutputTokens = true
            }
            metrics.encodeMs?.let {
                encodeMs += it
                hasEncodeMs = true
            }
            metrics.decodeMs?.let {
                decodeMs += it
                hasDecodeMs = true
            }
            if (firstTokenMs == null && metrics.firstTokenMs != null && (metrics.outputTokens ?: 0) > 0) {
                firstTokenMs = (((callStartNanos - startNanos) / 1e6).coerceAtLeast(0.0) + metrics.firstTokenMs)
            }
        }

        fun build(): ProviderMetrics = ProviderMetrics(
            wallMs = ((clock() - startNanos) / 1e6).coerceAtLeast(0.0),
            inputTokens = if (hasInputTokens) inputTokens else null,
            outputTokens = if (hasOutputTokens) outputTokens else null,
            encodeMs = if (hasEncodeMs) encodeMs else null,
            firstTokenMs = firstTokenMs,
            decodeMs = if (hasDecodeMs) decodeMs else null,
        )
    }
}
