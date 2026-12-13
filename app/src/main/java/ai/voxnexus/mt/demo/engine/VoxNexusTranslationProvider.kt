package ai.voxnexus.mt.demo.engine

import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Stage 3 provider-neutral adapter over the existing VoxNexus [TranslationBackend].
 *
 * Runs every native call serialized on [dispatcher] (default [Translator.ENGINE]) and guarded by a
 * [Mutex], mapping [NativeResult] and [VoxNexusMtException] into neutral [ProviderResult] values so
 * VoxNexus types never leak outside `engine/`.
 */
class VoxNexusTranslationProvider(
    private val backend: TranslationBackend,
    private val dispatcher: CoroutineDispatcher = Translator.ENGINE,
    private val clock: () -> Long = System::nanoTime,
    override val providerId: String = PROVIDER_ID,
) : TranslationProvider {

    override val supportedLanguages: List<String> get() = backend.languages

    private val gate = Mutex()
    private val currentStop = AtomicReference<AtomicBoolean?>(null)

    override suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult = gate.withLock {
        val stop = AtomicBoolean(false)
        currentStop.set(stop)
        try {
            withContext(dispatcher) {
                execute(request, stop, onPartial)
            }
        } catch (e: CancellationException) {
            stop.set(true)
            backend.cancel()
            throw e
        } finally {
            currentStop.compareAndSet(stop, null)
        }
    }

    override fun cancel() {
        currentStop.get()?.set(true)
        backend.cancel()
    }

    private fun execute(
        request: TranslationRequest,
        stop: AtomicBoolean,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult {
        val t0 = clock()
        if (stop.get()) {
            return ProviderResult.Cancelled(
                partialText = "",
                metrics = ProviderMetrics(wallMs = elapsedMs(t0)),
            )
        }

        var lastPartial = ""
        val listener = PartialListener { partial ->
            lastPartial = partial
            if (request.streamPartials) {
                onPartial(PartialTranslation(partial))
            }
            !stop.get()
        }

        return try {
            val native = backend.translate(
                request.text,
                request.pair.source,
                request.pair.target,
                listener,
            )
            val metrics = ProviderMetrics(
                wallMs = elapsedMs(t0),
                inputTokens = native.nInputTokens.coerceAtLeast(0),
                outputTokens = native.nOutputTokens.coerceAtLeast(0),
                encodeMs = native.encodeMs.coerceAtLeast(0.0),
                firstTokenMs = native.firstTokenMs.coerceAtLeast(0.0),
                decodeMs = native.decodeMs.coerceAtLeast(0.0),
            )
            if (native.cancelled || stop.get()) {
                ProviderResult.Cancelled(partialText = native.text, metrics = metrics)
            } else {
                ProviderResult.Completed(
                    text = native.text,
                    truncated = native.truncated,
                    metrics = metrics,
                )
            }
        } catch (e: VoxNexusMtException) {
            val metrics = ProviderMetrics(wallMs = elapsedMs(t0))
            if (e.status == Status.CANCELLED || stop.get()) {
                ProviderResult.Cancelled(partialText = lastPartial, metrics = metrics)
            } else {
                ProviderResult.Failed(
                    failure = mapFailure(e),
                    partialText = lastPartial.ifEmpty { null },
                    metrics = metrics,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            ProviderResult.Failed(
                failure = TranslationFailure(
                    kind = TranslationFailureKind.INTERNAL_ERROR,
                    retryable = false,
                    detail = detailOf(e),
                ),
                partialText = lastPartial.ifEmpty { null },
                metrics = ProviderMetrics(wallMs = elapsedMs(t0)),
            )
        }
    }

    private fun elapsedMs(startNanos: Long): Double = ((clock() - startNanos) / 1e6).coerceAtLeast(0.0)

    companion object {
        const val PROVIDER_ID = "voxnexus-mt"
        private const val MAX_DETAIL_CHARS = 160

        internal fun mapFailure(e: VoxNexusMtException): TranslationFailure {
            val detail = detailOf(e)
            return when (e.status) {
                Status.LANGUAGE -> TranslationFailure(
                    kind = TranslationFailureKind.UNSUPPORTED_LANGUAGE,
                    retryable = false,
                    detail = detail,
                    providerCode = "LANGUAGE",
                )
                Status.INPUT_TOO_LONG -> TranslationFailure(
                    kind = TranslationFailureKind.INPUT_TOO_LONG,
                    retryable = true,
                    detail = detail,
                    providerCode = "INPUT_TOO_LONG",
                )
                Status.INVALID_ARGUMENT -> TranslationFailure(
                    kind = TranslationFailureKind.INVALID_INPUT,
                    retryable = false,
                    detail = detail,
                    providerCode = "INVALID_ARGUMENT",
                )
                Status.CANCELLED -> TranslationFailure(
                    kind = TranslationFailureKind.CANCELLED,
                    retryable = true,
                    detail = detail,
                    providerCode = "CANCELLED",
                )
                Status.MODEL_LOAD -> TranslationFailure(
                    kind = TranslationFailureKind.MODEL_UNAVAILABLE,
                    retryable = false,
                    detail = detail,
                    providerCode = "MODEL_LOAD",
                )
                Status.MODEL_UNSUPPORTED -> TranslationFailure(
                    kind = TranslationFailureKind.MODEL_UNAVAILABLE,
                    retryable = false,
                    detail = detail,
                    providerCode = "MODEL_UNSUPPORTED",
                )
                Status.INFERENCE -> TranslationFailure(
                    kind = TranslationFailureKind.INFERENCE_ERROR,
                    retryable = true,
                    detail = detail,
                    providerCode = "INFERENCE",
                )
                else -> TranslationFailure(
                    kind = TranslationFailureKind.INTERNAL_ERROR,
                    retryable = false,
                    detail = detail,
                    providerCode = "STATUS_${e.status}",
                )
            }
        }

        private fun detailOf(e: Throwable): String =
            e.message?.take(MAX_DETAIL_CHARS) ?: e.javaClass.simpleName
    }
}
