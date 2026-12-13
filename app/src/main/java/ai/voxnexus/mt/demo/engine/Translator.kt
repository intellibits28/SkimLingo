package ai.voxnexus.mt.demo.engine

import ai.voxnexus.mt.demo.translation.TranslationProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Outcome of translating one input, which may span several lines. */
data class Translation(
    val text: String,
    val cancelled: Boolean,
    val truncated: Boolean,
    val inputTokens: Int,
    val outputTokens: Int,
    val encodeMs: Double,
    val firstTokenMs: Double,
    val decodeMs: Double,
    val wallMs: Double,
    /** Set when a piece failed; [text] then holds what was translated before it. */
    val failure: VoxNexusMtException? = null,
) {
    /** Decoder speed over all pieces, tokens per second. */
    val tokensPerSecond: Double get() = if (decodeMs > 0) outputTokens * 1000.0 / decodeMs else 0.0
}

/** Per-source-line outcome exposed only to the Stage 1A text compatibility bridge. */
internal enum class LineTranslationOutcome { COMPLETED, INCOMPLETE, FAILED, CANCELLED }

internal data class LineTranslationResult(
    val lineIndex: Int,
    val text: String,
    val outcome: LineTranslationOutcome,
    val translatable: Boolean = true,
)

/**
 * Translates with one loaded model. Every engine call runs on [dispatcher], a single thread, so calls never
 * overlap; [cancel] may be called from any thread.
 */
class Translator(
    private val backend: TranslationBackend,
    private val dispatcher: CoroutineDispatcher = ENGINE,
    private val clock: () -> Long = System::nanoTime,
    private val maxChars: Int = Segmenter.DEFAULT_MAX_CHARS,
) {
    val languages: List<String> get() = backend.languages

    fun asProvider(): TranslationProvider = VoxNexusTranslationProvider(backend, dispatcher, clock)

    /** The running call's cancel flag; created on the caller's thread so an early cancel is never lost. */
    private val current = AtomicReference<AtomicBoolean?>(null)

    /**
     * Translates [text] from [source] to [target]. The model was trained on single lines, so every line is
     * translated on its own and the line breaks are kept; a line the engine rejects as too long is split
     * into sentences. [onPartial] receives the whole translation so far, on the engine thread.
     */
    suspend fun translate(
        text: String,
        source: String,
        target: String,
        onPartial: (String) -> Unit = {},
    ): Translation = translateDetailed(text, source, target, onPartial) {}

    /** Existing call shape and behavior remain unchanged; this adds source-line outcomes for the text adapter only. */
    internal suspend fun translateDetailed(
        text: String,
        source: String,
        target: String,
        onPartial: (String) -> Unit = {},
        onLineResult: (LineTranslationResult) -> Unit,
    ): Translation {
        val stop = AtomicBoolean(false)
        current.set(stop)
        try {
            return withContext(dispatcher) { run(text, source, target, stop, onPartial, onLineResult) }
        } finally {
            current.compareAndSet(stop, null)
        }
    }

    /** Stops the running translation, if any; its partial text comes back as cancelled. */
    fun cancel() {
        current.get()?.set(true)
        backend.cancel()
    }

    fun close() = backend.close()

    private class Totals {
        var inputTokens = 0
        var outputTokens = 0
        var encodeMs = 0.0
        var decodeMs = 0.0
        var firstTokenMs = -1.0
        var truncated = false
        var truncatedCalls = 0
    }

    private fun run(
        text: String,
        source: String,
        target: String,
        stop: AtomicBoolean,
        onPartial: (String) -> Unit,
        onLineResult: (LineTranslationResult) -> Unit,
    ): Translation {
        val t0 = clock()
        val totals = Totals()
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val done = ArrayList<String>(lines.size)
        var cancelled = false
        var failure: VoxNexusMtException? = null

        for ((lineIndex, line) in lines.withIndex()) {
            if (stop.get()) {
                cancelled = true
                break
            }
            if (line.isBlank()) {
                done += ""
                onLineResult(
                    LineTranslationResult(lineIndex, "", LineTranslationOutcome.COMPLETED, translatable = false)
                )
                continue
            }
            val prefix = if (done.isEmpty()) "" else done.joinToString("\n") + "\n"
            val out = StringBuilder()
            val truncatedBeforeLine = totals.truncatedCalls
            try {
                cancelled = translateLine(line.trim(), source, target, stop, totals, t0, prefix, out, onPartial)
            } catch (e: VoxNexusMtException) {
                failure = e
            }
            done += out.toString()
            val outcome = when {
                cancelled -> LineTranslationOutcome.CANCELLED
                failure != null -> LineTranslationOutcome.FAILED
                totals.truncatedCalls != truncatedBeforeLine -> LineTranslationOutcome.INCOMPLETE
                else -> LineTranslationOutcome.COMPLETED
            }
            onLineResult(LineTranslationResult(lineIndex, out.toString(), outcome))
            if (cancelled || failure != null) break
        }

        val result = done.joinToString("\n")
        onPartial(result)
        return Translation(
            text = result,
            cancelled = cancelled,
            truncated = totals.truncated,
            inputTokens = totals.inputTokens,
            outputTokens = totals.outputTokens,
            encodeMs = totals.encodeMs,
            firstTokenMs = totals.firstTokenMs.coerceAtLeast(0.0),
            decodeMs = totals.decodeMs,
            wallMs = (clock() - t0) / 1e6,
            failure = failure,
        )
    }

    /** Translates one line into [out]; returns true when it was cancelled. */
    private fun translateLine(
        line: String, source: String, target: String, stop: AtomicBoolean, totals: Totals, t0: Long,
        prefix: String, out: StringBuilder, onPartial: (String) -> Unit,
    ): Boolean {
        val whole = try {
            call(line, source, target, stop, totals, t0) { onPartial(prefix + it) }
        } catch (e: VoxNexusMtException) {
            if (e.status != Status.INPUT_TOO_LONG) throw e
            null
        }
        if (whole != null) {
            out.append(whole.text)
            return whole.cancelled
        }
        // too long for one call: sentence by sentence, cutting sentences that are still too long
        val joiner = Segmenter.joiner(target)
        val pieces = Segmenter.sentences(line, source).flatMap { s ->
            if (s.length > maxChars) Segmenter.chunks(s, maxChars) else listOf(s)
        }
        for (piece in pieces) {
            if (stop.get()) return true
            val sep = if (out.isEmpty()) "" else joiner
            val head = prefix + out + sep
            val r = call(piece, source, target, stop, totals, t0) { onPartial(head + it) }
            out.append(sep).append(r.text)
            if (r.cancelled) return true
        }
        return false
    }

    private fun call(
        text: String, source: String, target: String, stop: AtomicBoolean, totals: Totals, t0: Long,
        onPartial: (String) -> Unit,
    ): NativeResult {
        val start = clock()
        val r = backend.translate(text, source, target) { partial ->
            onPartial(partial)
            !stop.get()
        }
        if (totals.firstTokenMs < 0 && r.nOutputTokens > 0) {
            totals.firstTokenMs = (start - t0) / 1e6 + r.firstTokenMs
        }
        totals.inputTokens += r.nInputTokens
        totals.outputTokens += r.nOutputTokens
        totals.encodeMs += r.encodeMs
        totals.decodeMs += r.decodeMs
        totals.truncated = totals.truncated || r.truncated
        if (r.truncated) totals.truncatedCalls++
        return r
    }

    companion object {
        /** The engine thread. It lives as long as the process, like the loaded model. */
        val ENGINE: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "voxnexus-mt").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
}
