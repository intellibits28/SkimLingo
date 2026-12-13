package ai.voxnexus.mt.demo.engine

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private class FakeProviderBackend(
    private val failStatus: Int? = null,
    private val truncateResult: Boolean = false,
    private val emitPartialBeforeThrow: String? = null,
    private val delayMs: Long = 0L,
) : TranslationBackend {
    override val languages = listOf("en", "my", "zh-Hans", "ja")
    val calls = mutableListOf<String>()
    var onCall: (String) -> Unit = {}
    @Volatile var cancelRequested = false
    private val active = AtomicInteger(0)
    val maxConcurrent = AtomicInteger(0)

    override fun translate(text: String, source: String, target: String, listener: PartialListener?): NativeResult {
        val cur = active.incrementAndGet()
        maxConcurrent.updateAndGet { maxOf(it, cur) }
        try {
            calls += text
            onCall(text)
            if (delayMs > 0L) Thread.sleep(delayMs)
            if (emitPartialBeforeThrow != null) {
                listener?.onPartial(emitPartialBeforeThrow)
            }
            failStatus?.let { status ->
                throw VoxNexusMtException(status, "status=$status")
            }
            val out = text.uppercase()
            for (i in 1..out.length) {
                if (listener?.onPartial(out.substring(0, i)) == false || cancelRequested) {
                    return NativeResult(out.substring(0, i), text.length, i, false, true, 2.0, 4.0, 8.0, 14.0)
                }
            }
            return NativeResult(out, text.length, out.length, truncateResult, false, 3.0, 5.0, 20.0, 28.0)
        } finally {
            active.decrementAndGet()
        }
    }

    override fun cancel() {
        cancelRequested = true
    }

    override fun close() {}
}

class VoxNexusTranslationProviderTest {
    private val pair = LanguagePair("en", "my")

    @Test
    fun translatesBoundedSegmentWithMetricsAndPartials() = runTest {
        var nanos = 1_000_000L
        val backend = FakeProviderBackend()
        val provider = VoxNexusTranslationProvider(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            clock = { nanos += 10_000_000L; nanos },
        )

        val partials = mutableListOf<PartialTranslation>()
        val result = provider.translate(TranslationRequest("hello", pair, streamPartials = true)) {
            partials += it
        }

        assertTrue(result is ProviderResult.Completed)
        val completed = result as ProviderResult.Completed
        assertEquals("HELLO", completed.text)
        assertFalse(completed.truncated)
        assertEquals(listOf("H", "HE", "HEL", "HELL", "HELLO"), partials.map { it.text })
        assertEquals(5, completed.metrics.inputTokens)
        assertEquals(5, completed.metrics.outputTokens)
        assertEquals(3.0, completed.metrics.encodeMs!!, 0.0)
        assertEquals(5.0, completed.metrics.firstTokenMs!!, 0.0)
        assertEquals(20.0, completed.metrics.decodeMs!!, 0.0)
        assertEquals(10.0, completed.metrics.wallMs, 0.0)
        assertEquals(250.0, completed.metrics.tokensPerSecond!!, 1e-9)

        val noStreamPartials = mutableListOf<PartialTranslation>()
        val second = provider.translate(TranslationRequest("hi", pair, streamPartials = false)) {
            noStreamPartials += it
        }
        assertTrue(second is ProviderResult.Completed)
        assertTrue(noStreamPartials.isEmpty())
    }

    @Test
    fun preservesTruncatedFlagOnCompletedResult() = runTest {
        val provider = VoxNexusTranslationProvider(
            backend = FakeProviderBackend(truncateResult = true),
            dispatcher = Dispatchers.Unconfined,
            clock = { 0L },
        )
        val result = provider.translate(TranslationRequest("hello", pair))
        assertTrue(result is ProviderResult.Completed)
        assertTrue((result as ProviderResult.Completed).truncated)
    }

    @Test
    fun mapsAllVoxNexusStatusesToNeutralFailuresWithoutThrowing() = runTest {
        val cases = listOf(
            Status.LANGUAGE to (TranslationFailureKind.UNSUPPORTED_LANGUAGE to false),
            Status.INPUT_TOO_LONG to (TranslationFailureKind.INPUT_TOO_LONG to true),
            Status.INVALID_ARGUMENT to (TranslationFailureKind.INVALID_INPUT to false),
            Status.MODEL_LOAD to (TranslationFailureKind.MODEL_UNAVAILABLE to false),
            Status.MODEL_UNSUPPORTED to (TranslationFailureKind.MODEL_UNAVAILABLE to false),
            Status.INFERENCE to (TranslationFailureKind.INFERENCE_ERROR to true),
            999 to (TranslationFailureKind.INTERNAL_ERROR to false),
        )

        for ((status, expected) in cases) {
            val provider = VoxNexusTranslationProvider(
                backend = FakeProviderBackend(failStatus = status, emitPartialBeforeThrow = "PAR"),
                dispatcher = Dispatchers.Unconfined,
                clock = { 0L },
            )
            val result = provider.translate(TranslationRequest("hello", pair))
            assertTrue("Expected Failed for status=$status", result is ProviderResult.Failed)
            val failed = result as ProviderResult.Failed
            assertEquals(expected.first, failed.failure.kind)
            assertEquals(expected.second, failed.failure.retryable)
            assertEquals("PAR", failed.partialText)
            assertNotNull(failed.metrics)
        }
    }

    @Test
    fun mapsNativeCancelledResultAndCancelledExceptionToProviderCancelled() = runTest {
        val backend = FakeProviderBackend()
        val provider = VoxNexusTranslationProvider(
            backend = backend,
            dispatcher = Dispatchers.Unconfined,
            clock = { 0L },
        )
        backend.onCall = { provider.cancel() }

        val partialCancel = provider.translate(TranslationRequest("abcd", pair))
        assertTrue(partialCancel is ProviderResult.Cancelled)
        assertEquals("A", (partialCancel as ProviderResult.Cancelled).partialText)

        val exceptionCancelProvider = VoxNexusTranslationProvider(
            backend = FakeProviderBackend(failStatus = Status.CANCELLED, emitPartialBeforeThrow = "AB"),
            dispatcher = Dispatchers.Unconfined,
            clock = { 0L },
        )
        val exceptionCancel = exceptionCancelProvider.translate(TranslationRequest("abcd", pair))
        assertTrue(exceptionCancel is ProviderResult.Cancelled)
        assertEquals("AB", (exceptionCancel as ProviderResult.Cancelled).partialText)
    }

    @Test
    fun serializesConcurrentCallsWithoutOverlap() = runTest {
        val backend = FakeProviderBackend(delayMs = 15L)
        val provider = VoxNexusTranslationProvider(
            backend = backend,
            dispatcher = Dispatchers.Default,
            clock = { 0L },
        )

        val results = (1..4).map { idx ->
            async(Dispatchers.Default) {
                provider.translate(TranslationRequest("item$idx", pair))
            }
        }.awaitAll()

        assertEquals(1, backend.maxConcurrent.get())
        assertEquals(4, backend.calls.size)
        assertTrue(results.all { it is ProviderResult.Completed })
        assertNull((results.first() as ProviderResult.Completed).metrics.let { null })
    }
}
