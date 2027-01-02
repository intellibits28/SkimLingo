package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import android.content.Context

/**
 * WP-07 Home single-text Cloud provider. Shares coordinator/adapter
 * with the book path; does not overload BookCloudTranslationProvider.
 * Fail-closed isConsented gate (exact tuple), OUTCOME_UNKNOWN
 * explicit-only (zero auto-retry), I8 cache bypass (coordinator
 * never touches translation_cache for Cloud), single-text v1 no
 * glossary, Reliability pacing on explicit retry. FallbackGuard
 * applies only with a configured fallback target (Gap 2: none),
 * so it must not block dispatch here.
 *
 * WP-07 Option 2: composition goes through
 * [PromptComposer.composeSingleText], which binds an explicit
 * source-to-target direction and a target-aware baseline into the
 * prompt hash/identity before dispatch. The Myanmar baseline is
 * required only for a Myanmar target; other targets neither carry
 * it nor pause for its absence. Book composition is unchanged.
 */
class SingleTextCloudProvider(
    private val coordinator: CloudDispatchCoordinator,
    private val composer: PromptComposer,
    private val baseline: BaselineAsset?,
    private val configProvider: () -> CloudConfig?,
    private val markerProvider: () -> Long,
    private val consentStore: ConsentStore,
    private val onPause: (CloudPause) -> Unit,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val jitterProvider: () -> Double = { 0.0 },
) : TranslationProvider {

    @Volatile private var pendingAttemptOf: String? = null
    @Volatile private var retryAttempt: Int = 0
    @Volatile private var retryNotBeforeMs: Long = 0L

    override val providerId: String
        get() = configProvider()?.providerId?.value ?: "cloud"
    override val supportedLanguages: List<String> = listOf("en", "my")

    /** Explicit user retry only; dispatches nothing by itself. */
    fun retry(pause: CloudPause) {
        pendingAttemptOf = pause.requestId
        retryAttempt = (pause.retryAttempt + 1)
            .coerceAtMost(RetryPolicy.MAX_RETRIES)
        retryNotBeforeMs = clockMs() + (pause.retryDelayMs ?: 0L)
    }

    /** Explicit user discard of the paused request. */
    fun discard(pause: CloudPause) {
        pause.requestId?.let { coordinator.discard(it) }
        if (pendingAttemptOf == pause.requestId) pendingAttemptOf = null
    }

    override suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult {
        val startedMs = clockMs()
        val config = configProvider()
        val marker = markerProvider()
        if (config == null || !consentStore.isConsented(config, marker)) {
            onPause(CloudPause(CloudPauseReason.CONSENT_INVALID, null))
            return pauseFailure("cloud-consent-invalid")
        }
        if (request.pair.target == "my" && baseline == null) {
            onPause(CloudPause(CloudPauseReason.BASELINE_MISSING, null))
            return pauseFailure("cloud-baseline-missing")
        }
        if (clockMs() < retryNotBeforeMs) {
            onPause(CloudPause(
                CloudPauseReason.NOT_DISPATCHED, pendingAttemptOf,
                retryDelayMs = retryNotBeforeMs - clockMs(),
                retryAttempt = retryAttempt))
            return pauseFailure("cloud-retry-pacing")
        }
        val composed = composer.composeSingleText(
            config = config, baseline = baseline,
            sourceLanguage = request.pair.source,
            targetLanguage = request.pair.target,
            sourcePayload = request.text)
        val result = coordinator.dispatch(CloudDispatchRequest(
            identity = composed.requestIdentity, config = config,
            consentCredentialMarker = marker,
            systemPrompt = composed.systemText,
            userText = composed.userText,
            attemptOf = pendingAttemptOf))
        return when (result) {
            is DispatchResult.Completed -> {
                // Single-text output persists in UI state; complete
                // immediately so no payload lingers (persist-then-
                // complete, book I5 analogue) and rejected responses
                // never replay on manual retry.
                coordinator.complete(result.requestId)
                pendingAttemptOf = null; retryAttempt = 0
                when (
                    val validation = SingleTextOutputValidator.validate(
                        sourceText = request.text,
                        rawOutput = result.text,
                        delimiterTag = composed.delimiterTag,
                    )
                ) {
                    is SingleTextValidationResult.Valid ->
                        ProviderResult.Completed(validation.text, false,
                            ProviderMetrics(
                                wallMs = (clockMs() - startedMs)
                                    .coerceAtLeast(0L).toDouble(),
                                inputTokens = result.usageInputTokens,
                                outputTokens = result.usageOutputTokens))
                    is SingleTextValidationResult.PlaceholderMismatch ->
                        ProviderResult.Failed(
                            TranslationFailure(
                                TranslationFailureKind.INFERENCE_ERROR,
                                true,
                                DETAIL_PLACEHOLDER_MISMATCH,
                            ),
                        )
                }
            }
            is DispatchResult.ExplicitlyRejected -> ProviderResult.Failed(
                TranslationFailure(TranslationFailureKind.INFERENCE_ERROR,
                    false, "cloud-verified-rejection"))
            is DispatchResult.OutcomeUnknown -> {
                onPause(CloudPause(CloudPauseReason.OUTCOME_UNKNOWN,
                    result.requestId,
                    retryDelayMs = RetryPolicy.delayMsOrNull(
                        retryAttempt, jitterProvider()),
                    retryAttempt = retryAttempt))
                pauseFailure("cloud-outcome-unknown")
            }
            is DispatchResult.Partial -> {
                onPause(CloudPause(CloudPauseReason.PARTIAL, result.requestId))
                pauseFailure("cloud-partial")
            }
            is DispatchResult.NotDispatched -> {
                onPause(CloudPause(CloudPauseReason.NOT_DISPATCHED,
                    result.requestId))
                pauseFailure("cloud-not-dispatched")
            }
            is DispatchResult.AlreadyInFlight -> {
                onPause(CloudPause(CloudPauseReason.NOT_DISPATCHED,
                    result.existingRequestId))
                pauseFailure("cloud-already-in-flight")
            }
        }
    }

    override fun cancel() { /* coordinator resolves ambiguity */ }

    private fun pauseFailure(detail: String) = ProviderResult.Failed(
        TranslationFailure(
            TranslationFailureKind.CANCELLED,
            false,
            SecretScrubber.scrub(detail),
        ),
    )

    companion object {
        const val DETAIL_PLACEHOLDER_MISMATCH: String =
            "cloud-placeholder-mismatch"

        /**
         * Construction seam delegating to CloudBookDispatchFactory
         * so Home single-text shares the book path's process-wide
         * CloudRequestStore/CloudRequestDatabase (WP-07 Gap 3);
         * no duplicate database instance is opened here.
         */
        fun create(context: Context, onPause: (CloudPause) -> Unit):
            SingleTextCloudProvider =
            CloudBookDispatchFactory(context).singleTextProvider(onPause)
    }
}
