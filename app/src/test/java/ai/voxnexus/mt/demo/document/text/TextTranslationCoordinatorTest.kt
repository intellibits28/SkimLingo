package ai.voxnexus.mt.demo.document.text

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.engine.NativeResult
import ai.voxnexus.mt.demo.engine.PartialListener
import ai.voxnexus.mt.demo.engine.Status
import ai.voxnexus.mt.demo.engine.TranslationBackend
import ai.voxnexus.mt.demo.engine.Translator
import ai.voxnexus.mt.demo.ui.Stats
import ai.voxnexus.mt.demo.ui.StatsStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class TextAdapterFakeBackend(
    private val maxChars: Int = Int.MAX_VALUE,
    private val failOn: String? = null,
    private val truncateOn: String? = null,
) : TranslationBackend {
    override val languages = listOf("en", "zh-Hans", "ja", "my")
    var onCall: (String) -> Unit = {}
    var afterFullOutput: (String) -> Unit = {}

    override fun translate(text: String, source: String, target: String, listener: PartialListener?): NativeResult {
        onCall(text)
        if (text == failOn) throw ai.voxnexus.mt.demo.engine.VoxNexusMtException(Status.INFERENCE, "failed")
        if (text.length > maxChars) throw ai.voxnexus.mt.demo.engine.VoxNexusMtException(Status.INPUT_TOO_LONG, "long")
        val full = text.uppercase()
        val result = if (text == truncateOn) full.take(1) else full
        for (index in result.indices) {
            if (listener?.onPartial(result.substring(0, index + 1)) == false) {
                return NativeResult(result.substring(0, index + 1), text.length, index + 1, false, true,
                    1.0, 2.0, 3.0, 4.0)
            }
        }
        afterFullOutput(text)
        return NativeResult(result, text.length, result.length, text == truncateOn, false,
            1.0, 2.0, 3.0, 4.0)
    }

    override fun cancel() {}
    override fun close() {}
}

class TextTranslationCoordinatorTest {
    private val pair = LanguagePair("en", "zh-Hans")

    private fun translator(backend: TextAdapterFakeBackend, maxChars: Int = 200) =
        Translator(backend, Dispatchers.Unconfined, clock = { 0L }, maxChars = maxChars)

    private fun coordinator(input: TextInputAdapter, output: TextOutputAdapter) =
        TextTranslationCoordinator(input, output)

    @Test
    fun newTextPathMatchesLegacyMultilineAndPartialSnapshots() = runTest {
        val text = "  first\r\n\r\n second\rthird  \n"
        val legacyPartials = mutableListOf<String>()
        val legacy = translator(TextAdapterFakeBackend()).translate(text.trim(), pair.source, pair.target) {
            legacyPartials += it
        }

        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt(text)
        val output = TextOutputAdapter(sessions)
        val newPartials = mutableListOf<String>()
        val result = coordinator(input, output).translate(adapted, translator(TextAdapterFakeBackend()), pair) {
            newPartials += it
        }

        assertEquals(legacy.text, result.translation.text)
        assertEquals(legacyPartials, newPartials)
        assertEquals(legacy.inputTokens, result.translation.inputTokens)
        assertEquals(legacy.outputTokens, result.translation.outputTokens)
        assertEquals(legacy.truncated, result.translation.truncated)
        assertEquals(legacy.cancelled, result.translation.cancelled)
        assertTrue(result.outputAdapterMatchedLegacy)
        assertEquals(listOf(0, 2, 3), adapted.document.blocks.map { it.order })
        assertEquals(3, result.records.count { it.status == BlockStatus.COMPLETED })
        input.release(adapted)
    }

    @Test
    fun trailingNewlineMatchesTheTrimmedUiPathAndTranslatorSplitSemantics() = runTest {
        val rawLegacy = translator(TextAdapterFakeBackend()).translate("tail\n", "en", "zh-Hans")
        assertEquals("TAIL\n", rawLegacy.text)

        val uiLegacy = translator(TextAdapterFakeBackend()).translate("tail\n".trim(), "en", "zh-Hans")
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt("tail\n")
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(
            adapted, translator(TextAdapterFakeBackend()), LanguagePair("en", "zh-Hans")
        )
        assertEquals(uiLegacy.text, result.translation.text)
        assertEquals("TAIL", result.translation.text)
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun cancellationDuringFirstLinePartialKeepsAcceptedTextWithoutASeparator() = runTest {
        val backend = TextAdapterFakeBackend()
        val translator = translator(backend)
        backend.onCall = { text -> if (text == "first") translator.cancel() }
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt("first\n\nlast")
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(adapted, translator, pair)
        assertTrue(result.translation.cancelled)
        assertEquals("F", result.translation.text)
        assertEquals(BlockStatus.CANCELLED, result.records.single().status)
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun cancellationAfterFirstLineBeforeInteriorBlankDoesNotInventASeparator() = runTest {
        val backend = TextAdapterFakeBackend()
        val translator = translator(backend)
        backend.afterFullOutput = { text -> if (text == "first") translator.cancel() }
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt("first\n\nlast")
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(adapted, translator, pair)

        assertTrue(result.translation.cancelled)
        assertEquals("FIRST", result.translation.text)
        assertEquals(listOf(BlockStatus.COMPLETED), result.records.map { it.status })
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun longLineFallbackAndTargetJoinerMatchLegacy() = runTest {
        val text = "One two. Three four."
        val legacy = translator(TextAdapterFakeBackend(maxChars = 12), maxChars = 12)
            .translate(text, "en", "zh-Hans")
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt(text)
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(
            adapted, translator(TextAdapterFakeBackend(maxChars = 12), maxChars = 12), LanguagePair("en", "zh-Hans")
        )
        assertEquals(legacy.text, result.translation.text)
        assertEquals("ONE TWO.THREE FOUR.", result.translation.text)
        assertEquals(1, result.records.size) // fallback pieces remain inside one semantic block
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun multiChunkFallbackMatchesLegacyWithoutCreatingBlocks() = runTest {
        val text = "aaaa bbbb cccc dddd"
        val legacy = translator(TextAdapterFakeBackend(maxChars = 10), maxChars = 10)
            .translate(text, "en", "en")
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt(text)
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(
            adapted, translator(TextAdapterFakeBackend(maxChars = 10), maxChars = 10), LanguagePair("en", "en")
        )
        assertEquals(legacy.text, result.translation.text)
        assertEquals("AAAA BBBB CCCC DDDD", result.translation.text)
        assertEquals(1, adapted.document.blocks.size)
        assertEquals(1, result.records.size)
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun failureInLaterFallbackPieceKeepsEarlierPieceAndMarksOneBlockFailed() = runTest {
        val text = "One two. Three four."
        val legacy = translator(TextAdapterFakeBackend(maxChars = 12, failOn = "Three four."), maxChars = 12)
            .translate(text, "en", "en")
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt(text)
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(
            adapted,
            translator(TextAdapterFakeBackend(maxChars = 12, failOn = "Three four."), maxChars = 12),
            LanguagePair("en", "en"),
        )
        assertEquals(legacy.text, result.translation.text)
        assertEquals("ONE TWO.", result.translation.text)
        assertEquals(1, result.records.size)
        assertEquals(BlockStatus.FAILED, result.records.single().status)
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun laterFailureKeepsLegacyPartialTextAndMarksBlockIncomplete() = runTest {
        val text = "good\nbad\nlater"
        val legacy = translator(TextAdapterFakeBackend(failOn = "bad")).translate(text, "en", "zh-Hans")
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt(text)
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(
            adapted, translator(TextAdapterFakeBackend(failOn = "bad")), pair
        )
        assertEquals(legacy.text, result.translation.text)
        assertEquals("GOOD\n", result.translation.text)
        assertTrue(result.translation.failure != null)
        assertEquals(listOf(BlockStatus.COMPLETED, BlockStatus.FAILED), result.records.map { it.status })
        assertTrue(result.outputAdapterMatchedLegacy)
        input.release(adapted)
    }

    @Test
    fun cancellationKeepsCumulativePartialAndDoesNotCompleteCurrentBlock() = runTest {
        val backend = TextAdapterFakeBackend()
        val translator = translator(backend)
        backend.onCall = { translator.cancel() }
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt("abc\ndef")
        val snapshots = mutableListOf<String>()
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(adapted, translator, pair) {
            snapshots += it
        }
        assertTrue(result.translation.cancelled)
        assertEquals("A", result.translation.text)
        assertTrue(result.outputAdapterMatchedLegacy)
        assertEquals("A", snapshots.last())
        assertEquals(BlockStatus.CANCELLED, result.records.single().status)
        input.release(adapted)
    }

    @Test
    fun truncatedLineIsNotMarkedCompletedButLegacyOutputAndStatsRemain() = runTest {
        val stats = StatsStrings("Stopped", "Limit", "encode %d ms", "first %d ms", "%s tok/s", "%s s", " | ")
        val legacy = translator(TextAdapterFakeBackend(truncateOn = "first"))
            .translate("first\nsecond", "en", "zh-Hans")
        val sessions = TextAdapterSessions()
        val input = TextInputAdapter(sessions)
        val adapted = input.adapt("first\nsecond")
        val result = coordinator(input, TextOutputAdapter(sessions)).translate(
            adapted, translator(TextAdapterFakeBackend(truncateOn = "first")), pair
        )
        assertEquals(legacy.text, result.translation.text)
        assertTrue(result.translation.truncated)
        assertEquals(BlockStatus.FAILED, result.records.first().status)
        assertEquals(BlockStatus.COMPLETED, result.records.last().status)
        assertTrue(result.outputAdapterMatchedLegacy)
        assertEquals(Stats.format(legacy, stats), Stats.format(result.translation, stats))
        input.release(adapted)
    }

    @Test
    fun emptyAndWhitespaceInputMatchLegacyEmptyOutput() = runTest {
        listOf("", " \t\r\n ").forEach { text ->
            val legacy = translator(TextAdapterFakeBackend()).translate(text.trim(), "en", "zh-Hans")
            val sessions = TextAdapterSessions()
            val input = TextInputAdapter(sessions)
            val adapted = input.adapt(text)
            val result = coordinator(input, TextOutputAdapter(sessions)).translate(
                adapted, translator(TextAdapterFakeBackend()), pair
            )
            assertEquals(legacy.text, result.translation.text)
            assertTrue(result.outputAdapterMatchedLegacy)
            assertFalse(result.translation.cancelled)
            input.release(adapted)
        }
    }
}
