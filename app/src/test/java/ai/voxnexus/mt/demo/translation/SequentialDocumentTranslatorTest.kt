package ai.voxnexus.mt.demo.translation

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.util.concurrent.atomic.AtomicInteger

private class FakeOrchestratorProvider(
    private val maxChars: Int = Int.MAX_VALUE,
    private val failOn: String? = null,
    private val truncateOn: String? = null,
    private val delayPerCallMs: Long = 0L,
    private val transform: (String) -> String = { it.uppercase() },
) : TranslationProvider {
    override val providerId: String = "fake-orchestrator"
    override val supportedLanguages: List<String> = listOf("en", "my", "zh-Hans", "ja")

    val calls = mutableListOf<String>()
    var onCall: (String) -> Unit = {}
    var afterFullCall: (String) -> Unit = {}
    @Volatile private var cancelled = false
    private val activeCalls = AtomicInteger(0)
    val maxActiveCalls = AtomicInteger(0)

    override suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult {
        val cur = activeCalls.incrementAndGet()
        maxActiveCalls.updateAndGet { maxOf(it, cur) }
        try {
            calls += request.text
            onCall(request.text)
            if (delayPerCallMs > 0L) delay(delayPerCallMs)

            if (request.text == failOn) {
                return ProviderResult.Failed(
                    failure = TranslationFailure(TranslationFailureKind.INFERENCE_ERROR, retryable = true, detail = "boom"),
                    partialText = "F",
                    metrics = ProviderMetrics(wallMs = 2.0, inputTokens = request.text.length, outputTokens = 1, decodeMs = 2.0),
                )
            }
            if (request.text.length > maxChars) {
                return ProviderResult.Failed(
                    failure = TranslationFailure(TranslationFailureKind.INPUT_TOO_LONG, retryable = true, detail = "too long"),
                    metrics = ProviderMetrics(wallMs = 1.0),
                )
            }

            val full = transform(request.text)
            val truncated = request.text == truncateOn
            val emitted = if (truncated) full.take(1) else full
            for (i in 1..emitted.length) {
                if (cancelled) {
                    return ProviderResult.Cancelled(
                        partialText = emitted.substring(0, i),
                        metrics = ProviderMetrics(wallMs = 4.0, inputTokens = request.text.length, outputTokens = i, decodeMs = 4.0),
                    )
                }
                if (request.streamPartials) {
                    onPartial(PartialTranslation(emitted.substring(0, i)))
                }
            }
            afterFullCall(request.text)
            return ProviderResult.Completed(
                text = emitted,
                truncated = truncated,
                metrics = ProviderMetrics(
                    wallMs = 5.0,
                    inputTokens = request.text.length,
                    outputTokens = emitted.length,
                    encodeMs = 1.0,
                    firstTokenMs = 2.0,
                    decodeMs = 10.0,
                ),
            )
        } finally {
            activeCalls.decrementAndGet()
        }
    }

    override fun cancel() {
        cancelled = true
    }
}

class SequentialDocumentTranslatorTest {
    private fun docOf(vararg texts: String): TranslationDocument {
        val blocks = texts.mapIndexed { idx, text ->
            ContentBlock(
                id = BlockId("b$idx"),
                order = idx * 2,
                kind = ContentKind.PARAGRAPH,
                sourceText = text,
                sourceLocation = SourceLocation("ch1.xhtml#p[$idx]"),
                structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = idx),
            )
        }
        return TranslationDocument(
            id = DocumentId("epub:doc1"),
            sourceRevision = SourceRevision("epub-v1:128:rev1"),
            sourceFormat = "epub",
            blocks = blocks,
        )
    }

    @Test
    fun translatesWholeBlocksFirstInCanonicalOrderAndAggregatesMetrics() = runTest {
        val doc = docOf("first", "second")
        val provider = FakeOrchestratorProvider()
        val translator = SequentialDocumentTranslator(provider, clock = { 0L })
        val progressEvents = mutableListOf<BlockProgress>()
        val emittedRecords = mutableListOf<TranslationRecord>()

        val result = translator.translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            onProgress = { progressEvents += it },
            onRecord = { emittedRecords += it },
        )

        assertEquals(listOf("first", "second"), provider.calls)
        assertEquals(listOf(BlockId("b0"), BlockId("b1")), result.records.map { it.blockId })
        assertEquals(listOf("FIRST", "SECOND"), result.records.map { it.translatedText })
        assertTrue(result.records.all { it.status == BlockStatus.COMPLETED })
        assertEquals(result.records, emittedRecords)
        assertFalse(result.cancelled)
        assertFalse(result.truncated)
        assertNull(result.firstFailure)
        assertEquals(11, result.aggregateMetrics.inputTokens)
        assertEquals(11, result.aggregateMetrics.outputTokens)
        assertEquals(2.0, result.aggregateMetrics.encodeMs!!, 0.0)
        assertEquals(20.0, result.aggregateMetrics.decodeMs!!, 0.0)
        assertEquals(2.0, result.aggregateMetrics.firstTokenMs!!, 0.0)
        assertEquals(
            listOf(
                BlockProgress(0, 2, BlockId("b0")),
                BlockProgress(1, 2, null),
                BlockProgress(1, 2, BlockId("b1")),
                BlockProgress(2, 2, null),
            ),
            progressEvents,
        )
    }

    @Test
    fun executesSegmentsSequentiallyWithZeroConcurrentProviderCalls() = runTest {
        val doc = docOf("One two. Three four.", "Five six.")
        val provider = FakeOrchestratorProvider(maxChars = 12, delayPerCallMs = 5L)
        val translator = SequentialDocumentTranslator(provider, clock = { 0L })

        val result = translator.translate(doc, LanguagePair("en", "en"))

        assertEquals(1, provider.maxActiveCalls.get())
        assertEquals(2, result.records.size)
        assertEquals(listOf("ONE TWO. THREE FOUR.", "FIVE SIX."), result.records.map { it.translatedText })
    }

    @Test
    fun splitsIntoSentencesAndChunksOnlyOnInputTooLongAndJoinsByTargetLanguage() = runTest {
        val doc = docOf("One two. Three four.", "aaaa bbbb cccc dddd")

        val myProvider = FakeOrchestratorProvider(maxChars = 12)
        val myTranslator = SequentialDocumentTranslator(myProvider, clock = { 0L })
        val myPartials = mutableListOf<Pair<BlockId, String>>()
        val myResult = myTranslator.translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxFallbackChars = 12),
            onPartialText = { id, text -> myPartials += id to text },
        )

        assertEquals(
            listOf(
                "One two. Three four.",
                "One two.",
                "Three four.",
                "aaaa bbbb cccc dddd",
                "aaaa bbbb",
                "cccc dddd",
            ),
            myProvider.calls,
        )
        assertEquals(2, myResult.records.size)
        assertEquals(
            listOf("ONE TWO.THREE FOUR.", "AAAA BBBBCCCC DDDD"),
            myResult.records.map { it.translatedText },
        )
        assertTrue(myPartials.any { it.first == BlockId("b0") && it.second == "ONE TWO.T" })

        val enResult = SequentialDocumentTranslator(FakeOrchestratorProvider(maxChars = 12), clock = { 0L })
            .translate(doc, LanguagePair("en", "en"), DocumentTranslationOptions(maxFallbackChars = 12))
        assertEquals(
            listOf("ONE TWO. THREE FOUR.", "AAAA BBBB CCCC DDDD"),
            enResult.records.map { it.translatedText },
        )

        val unsplittable = docOf("singleword")
        val unsplittableProvider = FakeOrchestratorProvider(maxChars = 5)
        val unsplittableResult = SequentialDocumentTranslator(unsplittableProvider, clock = { 0L })
            .translate(unsplittable, LanguagePair("en", "en"), DocumentTranslationOptions(maxFallbackChars = 10))
        assertEquals(listOf("singleword"), unsplittableProvider.calls)
        assertEquals(BlockStatus.FAILED, unsplittableResult.records.single().status)
        assertEquals(TranslationFailureKind.INPUT_TOO_LONG, unsplittableResult.records.single().failure?.kind)
    }

    @Test
    fun reusesMatchingCompletedExistingRecordsAndFiltersSelectedBlockIds() = runTest {
        val doc = docOf("alpha", "beta", "gamma")
        val pair = LanguagePair("en", "my")
        val cachedB0 = TranslationRecord(
            documentId = doc.id,
            blockId = BlockId("b0"),
            sourceRevision = doc.sourceRevision,
            sourceHash = doc.blocks[0].sourceHash,
            pair = pair,
            status = BlockStatus.COMPLETED,
            translatedText = "CACHED_ALPHA",
        )
        val staleB1 = TranslationRecord(
            documentId = doc.id,
            blockId = BlockId("b1"),
            sourceRevision = doc.sourceRevision,
            sourceHash = "wrong-hash",
            pair = pair,
            status = BlockStatus.COMPLETED,
            translatedText = "STALE_BETA",
        )

        val provider = FakeOrchestratorProvider()
        val translator = SequentialDocumentTranslator(provider, clock = { 0L })
        val sinkRecords = mutableListOf<TranslationRecord>()
        val result = translator.translate(
            document = doc,
            pair = pair,
            options = DocumentTranslationOptions(
                selectedBlockIds = setOf(BlockId("b0"), BlockId("b1")),
                existingRecords = mapOf(BlockId("b0") to cachedB0, BlockId("b1") to staleB1),
            ),
            onRecord = { sinkRecords += it },
        )

        assertEquals(listOf("beta"), provider.calls)
        assertEquals(listOf(BlockId("b0"), BlockId("b1")), result.records.map { it.blockId })
        assertEquals(listOf("CACHED_ALPHA", "BETA"), result.records.map { it.translatedText })
        assertEquals(listOf(BlockId("b1")), sinkRecords.map { it.blockId })
    }

    @Test
    fun truncationNeverMarksBlockCompletedOnWholeOrFallbackSegment() = runTest {
        val wholeDoc = docOf("short", "next")
        val wholeResult = SequentialDocumentTranslator(FakeOrchestratorProvider(truncateOn = "short"), clock = { 0L })
            .translate(wholeDoc, LanguagePair("en", "my"))

        assertTrue(wholeResult.truncated)
        assertEquals(BlockStatus.FAILED, wholeResult.records[0].status)
        assertEquals(TranslationFailureKind.OUTPUT_TRUNCATED, wholeResult.records[0].failure?.kind)
        assertEquals("S", wholeResult.records[0].translatedText)
        assertEquals(BlockStatus.COMPLETED, wholeResult.records[1].status)

        val fallbackDoc = docOf("One two. Three four.")
        val fallbackResult = SequentialDocumentTranslator(
            FakeOrchestratorProvider(maxChars = 12, truncateOn = "Three four."),
            clock = { 0L },
        ).translate(fallbackDoc, LanguagePair("en", "en"))

        assertTrue(fallbackResult.truncated)
        assertEquals(BlockStatus.FAILED, fallbackResult.records.single().status)
        assertEquals(TranslationFailureKind.OUTPUT_TRUNCATED, fallbackResult.records.single().failure?.kind)
        assertEquals("ONE TWO. T", fallbackResult.records.single().translatedText)
    }

    @Test
    fun cancellationStopsActiveAndRemainingBlocksAndPreservesEarlierCompletedRecords() = runTest {
        val doc = docOf("first", "second", "third")
        val provider = FakeOrchestratorProvider()
        val translator = SequentialDocumentTranslator(provider, clock = { 0L })
        provider.onCall = { text -> if (text == "second") translator.cancel() }

        val midResult = translator.translate(doc, LanguagePair("en", "my"))
        assertTrue(midResult.cancelled)
        assertEquals(listOf("first", "second"), provider.calls)
        assertEquals(listOf(BlockStatus.COMPLETED, BlockStatus.CANCELLED), midResult.records.map { it.status })
        assertEquals("S", midResult.records[1].translatedText)

        val postProvider = FakeOrchestratorProvider()
        val postTranslator = SequentialDocumentTranslator(postProvider, clock = { 0L })
        postProvider.afterFullCall = { text -> if (text == "first") postTranslator.cancel() }

        val postResult = postTranslator.translate(doc, LanguagePair("en", "my"))
        assertTrue(postResult.cancelled)
        assertEquals(listOf("first"), postProvider.calls)
        assertEquals(listOf(BlockStatus.COMPLETED), postResult.records.map { it.status })
    }

    @Test
    fun errorPolicyControlsStopOnFirstFailureVsContinueNextBlock() = runTest {
        val doc = docOf("good", "bad", "later")

        val stopProvider = FakeOrchestratorProvider(failOn = "bad")
        val stopResult = SequentialDocumentTranslator(stopProvider, clock = { 0L }).translate(
            doc,
            LanguagePair("en", "my"),
            DocumentTranslationOptions(errorPolicy = BlockErrorPolicy.STOP_ON_FIRST_FAILURE),
        )
        assertEquals(listOf("good", "bad"), stopProvider.calls)
        assertEquals(listOf(BlockStatus.COMPLETED, BlockStatus.FAILED), stopResult.records.map { it.status })
        assertEquals(TranslationFailureKind.INFERENCE_ERROR, stopResult.firstFailure?.kind)

        val continueProvider = FakeOrchestratorProvider(failOn = "bad")
        val continueResult = SequentialDocumentTranslator(continueProvider, clock = { 0L }).translate(
            doc,
            LanguagePair("en", "my"),
            DocumentTranslationOptions(errorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK),
        )
        assertEquals(listOf("good", "bad", "later"), continueProvider.calls)
        assertEquals(
            listOf(BlockStatus.COMPLETED, BlockStatus.FAILED, BlockStatus.COMPLETED),
            continueResult.records.map { it.status },
        )
        assertEquals(TranslationFailureKind.INFERENCE_ERROR, continueResult.firstFailure?.kind)
    }

    @Test
    fun placeholderMismatchPreventsCompletedStatus() = runTest {
        val blockWithPlaceholders = ContentBlock(
            id = BlockId("b0"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = "See XEM1X and XA1X.",
            sourceLocation = SourceLocation("ch1.xhtml#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 0),
            expectedPlaceholders = listOf("XEM1X", "XA1X"),
        )
        val doc = TranslationDocument(
            DocumentId("epub:1"),
            SourceRevision("epub-v1:10:abc"),
            "epub",
            listOf(blockWithPlaceholders),
        )

        val okResult = SequentialDocumentTranslator(
            FakeOrchestratorProvider(transform = { "LOOK XEM1X AND XA1X." }),
            clock = { 0L },
        ).translate(doc, LanguagePair("en", "my"))
        assertEquals(BlockStatus.COMPLETED, okResult.records.single().status)

        val droppedResult = SequentialDocumentTranslator(
            FakeOrchestratorProvider(transform = { "LOOK XEM1X ONLY." }),
            clock = { 0L },
        ).translate(doc, LanguagePair("en", "my"))
        assertEquals(BlockStatus.FAILED, droppedResult.records.single().status)
        assertEquals(TranslationFailureKind.PLACEHOLDER_MISMATCH, droppedResult.records.single().failure?.kind)
        assertNotNull(droppedResult.records.single().translatedText)
    }

    @Test
    fun textSegmenterMatchesJoinerAndSplittingRules() {
        assertEquals(listOf("Hello there.", "How are you?"), TextSegmenter.sentences("Hello there. How are you?", "en"))
        assertEquals(listOf("aaaa bbbb", "cccc dddd"), TextSegmenter.chunks("aaaa bbbb cccc dddd", 10))
        assertEquals("", TextSegmenter.joiner("zh-Hans"))
        assertEquals("", TextSegmenter.joiner("zh-Hant"))
        assertEquals("", TextSegmenter.joiner("ja"))
        assertEquals("", TextSegmenter.joiner("my"))
        assertEquals("", TextSegmenter.joiner("th"))
        assertEquals("", TextSegmenter.joiner("lo"))
        assertEquals("", TextSegmenter.joiner("km"))
        assertEquals(" ", TextSegmenter.joiner("ko"))
        assertEquals(" ", TextSegmenter.joiner("en"))
    }

    @Test
    fun shortPlainBlockRemainsUnsplitWhenPlainBudgetConfigured() = runTest {
        val doc = docOf("Short plain sentence. Still within budget.")
        val provider = FakeOrchestratorProvider()
        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxPlainBlockChunkChars = 240),
        )

        assertEquals(listOf("Short plain sentence. Still within budget."), provider.calls)
        assertEquals(BlockStatus.COMPLETED, result.records.single().status)
        assertEquals("SHORT PLAIN SENTENCE. STILL WITHIN BUDGET.", result.records.single().translatedText)
    }

    @Test
    fun longPlainBlockSplitsAtSentenceBoundariesAndClauseLimitsAndReassemblesInOrder() = runTest {
        val s1 = "First sentence ends cleanly."
        val s2 = "Second sentence also fits!"
        val s3 = "Did the third sentence stay within budget?"
        val longBlock = "$s1 $s2 $s3"
        val doc = docOf(longBlock)

        val myProvider = FakeOrchestratorProvider()
        val myResult = SequentialDocumentTranslator(myProvider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxPlainBlockChunkChars = 60),
        )

        assertEquals(listOf("$s1 $s2", s3), myProvider.calls)
        assertTrue(myProvider.calls.all { it.length <= 60 })
        assertEquals(1, myProvider.maxActiveCalls.get())
        assertEquals(BlockStatus.COMPLETED, myResult.records.single().status)
        assertEquals("${s1.uppercase()} ${s2.uppercase()}${s3.uppercase()}", myResult.records.single().translatedText)

        val enProvider = FakeOrchestratorProvider()
        val enResult = SequentialDocumentTranslator(enProvider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "en"),
            options = DocumentTranslationOptions(maxPlainBlockChunkChars = 60),
        )
        assertEquals("${s1.uppercase()} ${s2.uppercase()} ${s3.uppercase()}", enResult.records.single().translatedText)

        val overlongSentence =
            "Although the harbor wind kept blowing across the northern pier, every sailor checked the ropes carefully; nobody went ashore before dawn."
        val clauseChunks = TextSegmenter.plainBlockChunks(overlongSentence, "en", maxChars = 65)
        assertTrue(clauseChunks.size >= 2)
        assertTrue(clauseChunks.all { it.isNotEmpty() && it.length <= 65 })
    }

    @Test
    fun longBlockWithInlinePlaceholdersSplitsOnlyAtDepthZeroSentenceBoundaries() = runTest {
        // Two depth-0 sentences with a paired span completely inside sentence 2 -> safe split!
        val s1 = "First sentence stays intact as its own coherent opening thought for readers."
        val s2 = "Here is XEM1X an emphasized phrase XEMEND1X followed by XA1X reference text XAEND1X closing here."
        val twoSentenceInline = "$s1 $s2"
        val block = ContentBlock(
            id = BlockId("b-inline"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = twoSentenceInline,
            sourceLocation = SourceLocation("ch1.xhtml#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 0),
            expectedPlaceholders = listOf("XEM1X", "XEMEND1X", "XA1X", "XAEND1X"),
        )
        val doc = TranslationDocument(
            DocumentId("epub:inline"),
            SourceRevision("epub-v1:1:inline"),
            "epub",
            listOf(block),
        )

        val myanmarWordRegex = Regex("\\b(?!X[A-Z]+[1-9][0-9]*X\\b)[A-Za-z]+\\b")
        val provider = FakeOrchestratorProvider(transform = { text -> myanmarWordRegex.replace(text, "\u1019\u103c\u1014\u103a") })
        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 28),
        )

        assertEquals(listOf(s1, s2), provider.calls)
        assertEquals(BlockStatus.COMPLETED, result.records.single().status)

        // Single sentence / paired span spanning across multiple sentences -> depth > 0 -> stays whole!
        val spanningS1 = "XBOLD1X First sentence starts bold."
        val spanningS2 = "Second sentence closes it XBOLDEND1X."
        val spanning = "$spanningS1 $spanningS2"
        val spanningBlock = ContentBlock(
            id = BlockId("b-span"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = spanning,
            sourceLocation = SourceLocation("ch1.xhtml#p[1]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 1),
            expectedPlaceholders = listOf("XBOLD1X", "XBOLDEND1X"),
        )
        val spanningDoc = TranslationDocument(
            DocumentId("epub:span"),
            SourceRevision("epub-v1:1:span"),
            "epub",
            listOf(spanningBlock),
        )
        val spanProvider = FakeOrchestratorProvider(transform = { text -> myanmarWordRegex.replace(text, "\u1019\u103c\u1014\u103a") })
        val spanResult = SequentialDocumentTranslator(spanProvider, clock = { 0L }).translate(
            document = spanningDoc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 12),
        )
        assertEquals(listOf(spanning), spanProvider.calls)
        assertEquals(BlockStatus.COMPLETED, spanResult.records.single().status)
    }

    @Test
    fun outputTruncatedChunkStopsCurrentBlockAndContinuesNextBlocksUnderContinuePolicy() = runTest {
        val chunk1 = "Sentence one fits."
        val chunk2 = "Sentence two truncates."
        val chunk3 = "Sentence three skipped."
        val doc = docOf("$chunk1 $chunk2 $chunk3", "Next chapter block.")

        val provider = FakeOrchestratorProvider(truncateOn = chunk2)
        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(
                errorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK,
                maxPlainBlockChunkChars = 25,
            ),
        )

        // Chunk 3 is not wasted after chunk 2 truncated; block 1 still completes!
        assertEquals(listOf(chunk1, chunk2, "Next chapter block."), provider.calls)
        assertTrue(result.truncated)
        assertEquals(listOf(BlockStatus.FAILED, BlockStatus.COMPLETED), result.records.map { it.status })
        assertEquals(TranslationFailureKind.OUTPUT_TRUNCATED, result.records[0].failure?.kind)
        assertEquals("NEXT CHAPTER BLOCK.", result.records[1].translatedText)
    }

    @Test
    fun cancellationMidPlainChunkStopsCleanlyAndMarksCancelled() = runTest {
        val chunk1 = "First chunk."
        val chunk2 = "Second chunk."
        val doc = docOf("$chunk1 $chunk2", "Untouched block.")
        val provider = FakeOrchestratorProvider()
        val translator = SequentialDocumentTranslator(provider, clock = { 0L })
        provider.afterFullCall = { text -> if (text == chunk1) translator.cancel() }

        val result = translator.translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxPlainBlockChunkChars = 15),
        )

        assertTrue(result.cancelled)
        assertEquals(listOf(chunk1), provider.calls)
        assertEquals(1, result.records.size)
        assertEquals(BlockStatus.CANCELLED, result.records.single().status)
    }

    @Test
    fun stylisticInlineMismatchRetriesOnceAsPlainTextWithWarningWhileAnchorStaysStrict() = runTest {
        val stylisticBlock = ContentBlock(
            id = BlockId("b-style"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = "This XEM1X important phrase XEMEND1X appears here.",
            sourceLocation = SourceLocation("ch1.xhtml#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 0),
            expectedPlaceholders = listOf("XEM1X", "XEMEND1X"),
        )
        val linkBlock = ContentBlock(
            id = BlockId("b-link"),
            order = 1,
            kind = ContentKind.PARAGRAPH,
            sourceText = "Read XEM1X note XEMEND1X in XA1X appendix XAEND1X.",
            sourceLocation = SourceLocation("ch1.xhtml#p[1]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 1),
            expectedPlaceholders = listOf("XEM1X", "XEMEND1X", "XA1X", "XAEND1X"),
        )
        val doc = TranslationDocument(
            DocumentId("epub:m5-inline"),
            SourceRevision("epub-v1:1:m5"),
            "epub",
            listOf(stylisticBlock, linkBlock),
        )

        val provider = FakeOrchestratorProvider(
            transform = { input ->
                // Simulate small model dropping inline placeholder tokens when tokens are present,
                // while producing Myanmar output once emphasis placeholders are stripped.
                if (Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(input)) {
                    input.replace(Regex("X[A-Z]+[1-9][0-9]*X"), "").replace(Regex("\\s+"), " ").trim().uppercase()
                } else {
                    Regex("\\b[A-Za-z]+\\b").replace(input, "\u1019\u103c\u1014\u103a")
                }
            },
        )
        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(errorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK),
        )

        // Stylistic block gets 1 plain-text retry; link+emphasis block strips ONLY emphasis and keeps XA1X/XAEND1X strict (still fails if anchor drops).
        assertEquals(
            listOf(
                "This XEM1X important phrase XEMEND1X appears here.",
                "This important phrase appears here.",
                "Read XEM1X note XEMEND1X in XA1X appendix XAEND1X.",
                "Read note in XA1X appendix XAEND1X.",
            ),
            provider.calls,
        )
        assertEquals(BlockStatus.COMPLETED, result.records[0].status)
        assertEquals(
            "\u1019\u103c\u1014\u103a \u1019\u103c\u1014\u103a \u1019\u103c\u1014\u103a \u1019\u103c\u1014\u103a \u1019\u103c\u1014\u103a.",
            result.records[0].translatedText,
        )
        assertEquals(listOf(TranslationWarning.INLINE_MARKUP_DROPPED), result.records[0].warnings)

        assertEquals(BlockStatus.FAILED, result.records[1].status)
        assertEquals(TranslationFailureKind.PLACEHOLDER_MISMATCH, result.records[1].failure?.kind)
    }

    @Test
    fun longDenseNarrativeParagraphUsesTokenBudgetAndUnifiedHalvingRecovery() = runTest {
        val mediumParagraph =
            "When I recovered I found myself surrounded by the people of the inn; their countenances expressed a breathless terror, " +
                "and everyone looked toward the door with trembling anxiety. " +
                "Two fishermen tried to calm the weeping magistrates by recounting every detail along the rocky shore before dawn broke."
        val longDenseParagraph = mediumParagraph + " " +
            "A heavy silence fell across the room whenever the wind rattled the shutters and echoed down the narrow street. " +
            "Slowly I rose from the bed, gathered my scattered strength, and asked what new misfortune awaited me before morning. " +
            "Nobody answered my question at first, yet every eye turned once more toward the dark staircase leading down to the courtyard. " +
            "Outside the lantern light flickered across wet cobblestones while watchmen called the hour through gathering mist."
        assertTrue(TokenBudgetEstimator.estimateTokens(mediumParagraph) <= DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET)
        assertTrue(TokenBudgetEstimator.estimateTokens(longDenseParagraph) > DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET)

        // Simulate decoder truncation above 35 estimated tokens so 180-token chunks recover through recursive halving.
        val provider = object : TranslationProvider {
            override val providerId: String = "fake-adaptive"
            override val supportedLanguages: List<String> = listOf("en", "my")
            val calls = mutableListOf<String>()

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                calls += request.text
                val truncated = TokenBudgetEstimator.estimateTokens(request.text) > 35
                return ProviderResult.Completed(
                    text = if (truncated) "[PART]" else "[${request.text}]",
                    truncated = truncated,
                    metrics = ProviderMetrics(wallMs = 5.0),
                )
            }

            override fun cancel() {}
        }

        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = docOf(longDenseParagraph),
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(
                maxChunkTokens = DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET,
            ),
        )

        assertEquals(180, DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET)
        assertEquals(3, DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH)
        assertFalse("Long paragraph > 180 tokens must split before calling provider", longDenseParagraph in provider.calls)
        assertEquals(BlockStatus.COMPLETED, result.records.single().status)
        assertFalse(result.truncated)
        assertTrue(provider.calls.any { TokenBudgetEstimator.estimateTokens(it) <= 35 })

        // Medium paragraph <= 180 tokens stays 1 single coherent call when no truncation occurs.
        val singleCallProvider = FakeOrchestratorProvider(transform = { "OK:$it" })
        val mediumResult = SequentialDocumentTranslator(singleCallProvider, clock = { 0L }).translate(
            document = docOf(mediumParagraph),
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(
                maxChunkTokens = DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET,
            ),
        )
        assertEquals(listOf(mediumParagraph), singleCallProvider.calls)
        assertEquals(BlockStatus.COMPLETED, mediumResult.records.single().status)

        // Irreducible short chunk (< MIN_ADAPTIVE_SUBCHUNK_TOKENS) still fails cleanly with OUTPUT_TRUNCATED.
        val alwaysTruncatedProvider = object : TranslationProvider {
            override val providerId: String = "always-trunc"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult = ProviderResult.Completed("[PART]", truncated = true, metrics = ProviderMetrics(wallMs = 1.0))
            override fun cancel() {}
        }
        val shortTruncated = SequentialDocumentTranslator(alwaysTruncatedProvider, clock = { 0L }).translate(
            document = docOf("Brief line."),
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(
                maxChunkTokens = DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET,
            ),
        )
        assertTrue(shortTruncated.truncated)
        assertEquals(BlockStatus.FAILED, shortTruncated.records.single().status)
        assertEquals(TranslationFailureKind.OUTPUT_TRUNCATED, shortTruncated.records.single().failure?.kind)
    }

    @Test
    fun cjkThaiAndMyanmarLongParagraphsChunkUnderTokenBudgetEvenUnder640Chars() = runTest {
        // Each script sample is < 300 chars (would never split under flat 640 chars) but > 180 tokens!
        val zhUnit = "\u8fd9\u662f\u4e00\u4e2a\u957f\u5ea6\u8d85\u8fc7\u9884\u7b97\u7684\u4e2d\u6587\u53e5\u5b50\u793a\u4f8b\uff0c\u7528\u4e8e\u9a8c\u8bc1\u5206\u5757\u529f\u80fd\u3002"
        val zhParagraph = zhUnit.repeat(8) // 240 chars (~288 tokens)
        assertTrue(zhParagraph.length < 640)
        assertTrue(TokenBudgetEstimator.estimateTokens(zhParagraph) > 180)

        val zhProvider = FakeOrchestratorProvider()
        val zhResult = SequentialDocumentTranslator(zhProvider, clock = { 0L }).translate(
            document = docOf(zhParagraph),
            pair = LanguagePair("zh", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET),
        )
        assertTrue("CJK < 640 chars must split under 180-token budget", zhProvider.calls.size >= 2)
        assertTrue(zhProvider.calls.all { TokenBudgetEstimator.estimateTokens(it) <= 180 })
        assertEquals(BlockStatus.COMPLETED, zhResult.records.single().status)

        // CJK overlong single sentence splits at CJK clause punctuation (\uFF0C, \uFF1B, \uFF1A, \u3001)
        val zhOverlongClause = ("\u7b2c\u4e00\u5206\u53e5\u5185\u5bb9\u8f83\u957f\u9700\u8981\u6309\u6807\u70b9\u5207\u5206\uff0c" +
            "\u7b2c\u4e8c\u5206\u53e5\u4fdd\u6301\u8bed\u4e49\u5b8c\u6574\uff1b" +
            "\u7b2c\u4e09\u5206\u53e5\u5305\u542b\u5217\u4e3e\u9879\u76ee\u4e00\u3001\u9879\u76ee\u4e8c\uff1a" +
            "\u7b2c\u56db\u5206\u53e5\u7ee7\u7eed\u5ef6\u4f38\u8bf4\u660e\u5404\u9879\u7ec6\u8282\uff0c").repeat(3) + "\u7ed3\u5c3e\u3002"
        val zhClauseChunks = TextSegmenter.chunkByTokenBudget(zhOverlongClause, "zh", maxTokens = 80)
        assertTrue(zhClauseChunks.size >= 3)
        assertTrue(zhClauseChunks.all { TokenBudgetEstimator.estimateTokens(it) <= 80 })
        assertTrue(zhClauseChunks.dropLast(1).any {
            it.endsWith("\uff0c") || it.endsWith("\uff1b") || it.endsWith("\uff1a") || it.endsWith("\u3001")
        })

        // Thai paragraph < 640 chars splits under 180 tokens and joins cleanly without inserting spaces
        val thParagraph = "\u0e19\u0e35\u0e48\u0e04\u0e37\u0e2d\u0e1b\u0e23\u0e30\u0e42\u0e22\u0e04\u0e20\u0e32\u0e29\u0e32\u0e44\u0e17\u0e22\u0e17\u0e35\u0e48\u0e22\u0e32\u0e27\u0e40\u0e01\u0e34\u0e19\u0e07\u0e1a\u0e1b\u0e23\u0e30\u0e21\u0e32\u0e13 ".repeat(8).trim()
        assertTrue(thParagraph.length < 640)
        val thChunks = TextSegmenter.chunkByTokenBudget(thParagraph, "th", maxTokens = 180)
        assertTrue(thChunks.size >= 2)
        assertTrue(thChunks.all { TokenBudgetEstimator.estimateTokens(it) <= 180 })

        // Myanmar paragraph < 640 chars splits under 180 tokens
        val mySentence = "\u1024\u1005\u102c\u1015\u102d\u102f\u1012\u103a\u101e\u100a\u103a \u1005\u1000\u102c\u1038\u101c\u102f\u1036\u1038\u1021\u101b\u1031\u1021\u1010\u103d\u1000\u103a\u1000\u102d\u102f \u1005\u1019\u103a\u1038\u101e\u1015\u103a\u101e\u100a\u103a\u104b "
        val myParagraph = mySentence.repeat(6).trim()
        assertTrue(myParagraph.length < 640)
        val myChunks = TextSegmenter.chunkByTokenBudget(myParagraph, "my", maxTokens = 180)
        assertTrue(myChunks.size >= 2)
        assertTrue(myChunks.all { TokenBudgetEstimator.estimateTokens(it) <= 180 })
        assertEquals("", TextSegmenter.joiner("my"))
        assertEquals("", TextSegmenter.joiner("th"))
        assertEquals("", TextSegmenter.joiner("zh"))

        // Hard-cut never splits inside a placeholder token (X<TYPE><N>X)
        val hardCutSource = "A".repeat(17) + "XURL999X" + "B".repeat(20)
        val hardChunks = TextSegmenter.chunks(hardCutSource, maxChars = 20)
        assertTrue(hardChunks.size >= 2)
        assertTrue(hardChunks.any { "XURL999X" in it })
        assertFalse(hardChunks.any { it.endsWith("XURL") || it.startsWith("999X") })
    }

    @Test
    fun inputTooLongHalvingRetriesWholeAndProactiveChunksAndHandlesPlaceholdersSafely() = runTest {
        // 1. Whole-block + proactive chunk hitting INPUT_TOO_LONG recovers via recursive halving (up to depth 3)
        val pSentences = (1..8).joinToString(" ") { idx ->
            "Sentence number $idx carries enough words to exercise multi-level halving cleanly."
        }
        val provider = object : TranslationProvider {
            override val providerId: String = "too-long-sim"
            override val supportedLanguages: List<String> = listOf("en", "my")
            val calls = mutableListOf<String>()

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                calls += request.text
                if (TokenBudgetEstimator.estimateTokens(request.text) > 25) {
                    return ProviderResult.Failed(
                        TranslationFailure(
                            kind = TranslationFailureKind.INPUT_TOO_LONG,
                            retryable = true,
                            detail = "the text exceeds limit",
                            providerCode = "INPUT_TOO_LONG",
                        ),
                    )
                }
                return ProviderResult.Completed(
                    text = "[${request.text}]",
                    truncated = false,
                    metrics = ProviderMetrics(wallMs = 3.0),
                )
            }

            override fun cancel() {}
        }

        val recovered = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = docOf(pSentences),
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 180),
        )
        assertEquals(BlockStatus.COMPLETED, recovered.records.single().status)
        assertTrue("Expected halving calls below 25 tokens", provider.calls.any { TokenBudgetEstimator.estimateTokens(it) <= 25 })

        // 2. Placeholder-bearing block hitting INPUT_TOO_LONG splits ONLY at depth-0 sentence boundaries
        val phS1 = "Opening sentence introduces XBOLD1X key concept XBOLDEND1X clearly with plenty of framing context for encoders."
        val phS2 = "Second sentence closes the explanation with XURL1X and concise final remarks for the reader."
        val phBlock = ContentBlock(
            id = BlockId("b-ph-long"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = "$phS1 $phS2",
            sourceLocation = SourceLocation("doc.md#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch0", ordinalWithinParent = 0),
            expectedPlaceholders = listOf("XBOLD1X", "XBOLDEND1X", "XURL1X"),
        )
        val phDoc = TranslationDocument(
            DocumentId("md:ph"),
            SourceRevision("md-v1:1:ph"),
            "markdown",
            listOf(phBlock),
        )
        val phProvider = object : TranslationProvider {
            override val providerId: String = "ph-too-long"
            override val supportedLanguages: List<String> = listOf("en", "my")
            val calls = mutableListOf<String>()

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                calls += request.text
                if (request.text == "$phS1 $phS2") {
                    return ProviderResult.Failed(
                        TranslationFailure(
                            kind = TranslationFailureKind.INPUT_TOO_LONG,
                            retryable = true,
                            detail = "input too long",
                        ),
                    )
                }
                return ProviderResult.Completed(
                    text = Regex("\\b(?!X[A-Z]+[1-9][0-9]*X\\b)[A-Za-z]+\\b").replace(request.text, "\u1019\u103c\u1014\u103a"),
                    truncated = false,
                    metrics = ProviderMetrics(wallMs = 2.0),
                )
            }

            override fun cancel() {}
        }
        val phRes = SequentialDocumentTranslator(phProvider, clock = { 0L }).translate(
            document = phDoc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 180),
        )
        assertEquals(listOf("$phS1 $phS2", phS1, phS2), phProvider.calls)
        assertEquals(BlockStatus.COMPLETED, phRes.records.single().status)

        // 3. Unsplittable placeholder block (paired span across sentences) hitting INPUT_TOO_LONG never reaches unsafe 200-char split!
        val unsafeSpan = "XBOLD1X ${"Word ".repeat(45)}first part. ${"Word ".repeat(45)}second part XBOLDEND1X."
        val unsafeBlock = ContentBlock(
            id = BlockId("b-unsafe"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = unsafeSpan,
            sourceLocation = SourceLocation("doc.md#p[1]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch0", ordinalWithinParent = 1),
            expectedPlaceholders = listOf("XBOLD1X", "XBOLDEND1X"),
        )
        val unsafeDoc = TranslationDocument(DocumentId("md:unsafe"), SourceRevision("md-v1:2:u"), "markdown", listOf(unsafeBlock))
        val unsafeProvider = FakeOrchestratorProvider(failOn = unsafeSpan) // simulates non-split or check call count on INPUT_TOO_LONG
        val tooLongSingleProvider = object : TranslationProvider {
            override val providerId: String = "too-long-unsafe"
            override val supportedLanguages: List<String> = listOf("en", "my")
            val calls = mutableListOf<String>()
            override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult {
                calls += request.text
                return ProviderResult.Failed(TranslationFailure(TranslationFailureKind.INPUT_TOO_LONG, true, "too long"))
            }
            override fun cancel() {}
        }
        val unsafeRes = SequentialDocumentTranslator(tooLongSingleProvider, clock = { 0L }).translate(
            document = unsafeDoc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 180),
        )
        assertEquals(listOf(unsafeSpan), tooLongSingleProvider.calls)
        assertEquals(BlockStatus.FAILED, unsafeRes.records.single().status)
        assertEquals(TranslationFailureKind.INPUT_TOO_LONG, unsafeRes.records.single().failure?.kind)
        unsafeProvider.calls
    }

    @Test
    fun stylisticPlainTextRetryHalvesOnTruncationAndEmptyOutputStaysCompletedNoRetry() = runTest {
        // Stylistic retry that truncates whole should halve and complete with INLINE_MARKUP_DROPPED
        val longStyled = "This XEM1X first long styled sentence has enough words to fill more than thirty tokens easily XEMEND1X. " +
            "This second plain sentence also adds more than twenty tokens so halving produces two chunks cleanly."
        val styledBlock = ContentBlock(
            id = BlockId("b-style-trunc"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = longStyled,
            sourceLocation = SourceLocation("ch1.xhtml#p[0]"),
            structure = BlockStructure(Separation.PARAGRAPH, parentKey = "ch1", ordinalWithinParent = 0),
            expectedPlaceholders = listOf("XEM1X", "XEMEND1X"),
        )
        val styledDoc = TranslationDocument(DocumentId("epub:st"), SourceRevision("epub-v1:1:st"), "epub", listOf(styledBlock))
        val styleProvider = object : TranslationProvider {
            override val providerId: String = "style-trunc"
            override val supportedLanguages: List<String> = listOf("en", "my")
            val calls = mutableListOf<String>()
            override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult {
                calls += request.text
                if ("XEM1X" in request.text) {
                    return ProviderResult.Completed("DROPPED EM MARKERS", truncated = false, metrics = ProviderMetrics(wallMs = 1.0))
                }
                val trunc = TokenBudgetEstimator.estimateTokens(request.text) > 35
                return ProviderResult.Completed(
                    text = if (trunc) {
                        "[PART]"
                    } else {
                        Regex("\\b[A-Za-z]+\\b").replace(request.text, "\u1019\u103c\u1014\u103a")
                    },
                    truncated = trunc,
                    metrics = ProviderMetrics(wallMs = 2.0),
                )
            }
            override fun cancel() {}
        }
        val styleRes = SequentialDocumentTranslator(styleProvider, clock = { 0L }).translate(
            document = styledDoc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 180),
        )
        assertEquals(BlockStatus.COMPLETED, styleRes.records.single().status)
        assertEquals(listOf(TranslationWarning.INLINE_MARKUP_DROPPED), styleRes.records.single().warnings)
        assertTrue(styleProvider.calls.any { "XEM1X" !in it && TokenBudgetEstimator.estimateTokens(it) <= 35 })

        // Empty non-truncated output stays COMPLETED with no retry (left to QA EMPTY_OR_TOO_SHORT)
        val emptyProvider = FakeOrchestratorProvider(transform = { "" })
        val emptyRes = SequentialDocumentTranslator(emptyProvider, clock = { 0L }).translate(
            document = docOf("One short sentence that yields empty model output cleanly."),
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxChunkTokens = 180),
        )
        assertEquals(1, emptyProvider.calls.size)
        assertEquals(BlockStatus.COMPLETED, emptyRes.records.single().status)
        assertEquals("", emptyRes.records.single().translatedText)
    }

    @Test
    fun stage3TranslationClassesHaveZeroForbiddenDependencies() {
        val classes = listOf(
            SequentialDocumentTranslator::class.java,
            TextSegmenter::class.java,
            TokenBudgetEstimator::class.java,
            CopyThroughDetector::class.java,
        )
        val forbiddenPrefixes = listOf(
            "android.",
            "androidx.",
            "ai.voxnexus.mt.demo.engine.",
            "ai.voxnexus.mt.demo.epub.",
            "ai.voxnexus.mt.demo.ui.",
            "ai.voxnexus.mt.demo.document.text.",
        )

        classes.forEach { clazz ->
            clazz.declaredFields.forEach { field ->
                assertNoForbiddenType(field.genericType, forbiddenPrefixes, "${clazz.simpleName}.${field.name}")
            }
            clazz.declaredMethods.forEach { method ->
                assertNoForbiddenType(method.genericReturnType, forbiddenPrefixes, "${clazz.simpleName}.${method.name}()")
                method.genericParameterTypes.forEach { param ->
                    assertNoForbiddenType(param, forbiddenPrefixes, "${clazz.simpleName}.${method.name}(param)")
                }
            }
        }
    }

    private fun assertNoForbiddenType(type: Type, forbiddenPrefixes: List<String>, location: String) {
        when (type) {
            is Class<*> -> {
                val name = type.name
                assertTrue(
                    "$location must not reference forbidden type $name",
                    forbiddenPrefixes.none { name.startsWith(it) },
                )
            }
            is ParameterizedType -> {
                assertNoForbiddenType(type.rawType, forbiddenPrefixes, location)
                type.actualTypeArguments.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
            is WildcardType -> {
                type.upperBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
                type.lowerBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
        }
    }
}
