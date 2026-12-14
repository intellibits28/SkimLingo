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
    fun longBlockWithInlinePlaceholdersBypassesProactiveChunking() = runTest {
        val longInline =
            "First sentence stays intact. " +
                "Here is XEM1X an emphasized link XEMEND1X followed by XA1X reference text XAEND1X that spans well past the plain budget."
        val block = ContentBlock(
            id = BlockId("b-inline"),
            order = 0,
            kind = ContentKind.PARAGRAPH,
            sourceText = longInline,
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

        val provider = FakeOrchestratorProvider()
        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(maxPlainBlockChunkChars = 50),
        )

        assertEquals(listOf(longInline), provider.calls)
        assertEquals(BlockStatus.COMPLETED, result.records.single().status)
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
                // Simulate small model dropping inline placeholder tokens when tokens are present.
                input.replace(Regex("X[A-Z]+[1-9][0-9]*X"), "").replace(Regex("\\s+"), " ").trim().uppercase()
            },
        )
        val result = SequentialDocumentTranslator(provider, clock = { 0L }).translate(
            document = doc,
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(errorPolicy = BlockErrorPolicy.CONTINUE_NEXT_BLOCK),
        )

        // Stylistic block gets 1 plain-text retry; link block keeps strict FAIL_PRESERVE_ORIGINAL (no retry).
        assertEquals(
            listOf(
                "This XEM1X important phrase XEMEND1X appears here.",
                "This important phrase appears here.",
                "Read XEM1X note XEMEND1X in XA1X appendix XAEND1X.",
            ),
            provider.calls,
        )
        assertEquals(BlockStatus.COMPLETED, result.records[0].status)
        assertEquals("THIS IMPORTANT PHRASE APPEARS HERE.", result.records[0].translatedText)
        assertEquals(listOf(TranslationWarning.INLINE_MARKUP_DROPPED), result.records[0].warnings)

        assertEquals(BlockStatus.FAILED, result.records[1].status)
        assertEquals(TranslationFailureKind.PLACEHOLDER_MISMATCH, result.records[1].failure?.kind)
    }

    @Test
    fun longDenseNarrativeParagraphUses640BudgetAndMultiLevelAdaptiveSubChunkRecovery() = runTest {
        val mediumParagraph =
            "When I recovered I found myself surrounded by the people of the inn; their countenances expressed a breathless terror, " +
                "and everyone looked toward the door with trembling anxiety. " +
                "Two fishermen tried to calm the weeping magistrates by recounting every detail along the rocky shore before dawn broke."
        val longDenseParagraph = mediumParagraph + " " +
            "A heavy silence fell across the room whenever the wind rattled the shutters and echoed down the narrow street. " +
            "Slowly I rose from the bed, gathered my scattered strength, and asked what new misfortune awaited me before morning. " +
            "Nobody answered my question at first, yet every eye turned once more toward the dark staircase leading down to the courtyard."
        assertTrue(mediumParagraph.length in 250..640)
        assertTrue(longDenseParagraph.length > 640)

        // Simulate ~512-token overflow above 125 chars so 640-char chunks recover through recursive half splitting.
        val provider = object : TranslationProvider {
            override val providerId: String = "fake-adaptive"
            override val supportedLanguages: List<String> = listOf("en", "my")
            val calls = mutableListOf<String>()

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                calls += request.text
                val truncated = request.text.length > 125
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
                maxPlainBlockChunkChars = DocumentTranslationOptions.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
            ),
        )

        assertEquals(640, DocumentTranslationOptions.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET)
        assertEquals(3, DocumentTranslationOptions.MAX_ADAPTIVE_SUBCHUNK_DEPTH)
        assertFalse("Long paragraph > 640 must split before calling provider", longDenseParagraph in provider.calls)
        assertEquals(BlockStatus.COMPLETED, result.records.single().status)
        assertFalse(result.truncated)
        assertTrue(provider.calls.any { it.length <= 125 })

        // Medium paragraph <= 640 stays 1 single coherent call when no truncation occurs.
        val singleCallProvider = FakeOrchestratorProvider(transform = { "OK:$it" })
        val mediumResult = SequentialDocumentTranslator(singleCallProvider, clock = { 0L }).translate(
            document = docOf(mediumParagraph),
            pair = LanguagePair("en", "my"),
            options = DocumentTranslationOptions(
                maxPlainBlockChunkChars = DocumentTranslationOptions.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
            ),
        )
        assertEquals(listOf(mediumParagraph), singleCallProvider.calls)
        assertEquals(BlockStatus.COMPLETED, mediumResult.records.single().status)

        // Irreducible short chunk (< MIN_ADAPTIVE_SUBCHUNK_CHARS) still fails cleanly with OUTPUT_TRUNCATED.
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
                maxPlainBlockChunkChars = DocumentTranslationOptions.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
            ),
        )
        assertTrue(shortTruncated.truncated)
        assertEquals(BlockStatus.FAILED, shortTruncated.records.single().status)
        assertEquals(TranslationFailureKind.OUTPUT_TRUNCATED, shortTruncated.records.single().failure?.kind)
    }

    @Test
    fun stage3TranslationClassesHaveZeroForbiddenDependencies() {
        val classes = listOf(
            SequentialDocumentTranslator::class.java,
            TextSegmenter::class.java,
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
