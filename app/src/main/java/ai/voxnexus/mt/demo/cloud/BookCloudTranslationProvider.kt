package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.glossary.GlossaryEntry as BookGlossaryEntry
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import java.util.ArrayDeque

/** Why a Cloud book job paused fail-closed (I2/I5). */
enum class CloudPauseReason {
    CONSENT_INVALID,
    BASELINE_MISSING,
    OUTCOME_UNKNOWN,
    PARTIAL,
    NOT_DISPATCHED,
}

sealed interface CloudJobStart {
    data class Ready(val digest: String) : CloudJobStart
    data class Paused(val reason: CloudPauseReason) : CloudJobStart
}

data class CloudPause(
    val reason: CloudPauseReason,
    val requestId: String?,
    /** Cloud Reliability D4: paced delay before an explicit user
     * retry may dispatch; null when retries are exhausted or a
     * long Retry-After pause needs explicit resume. */
    val retryDelayMs: Long? = null,
    val retryAttempt: Int = 0,
)

/**
 * Session seam between EpubSessionController and Cloud dispatch.
 * Implemented by [CloudBookDispatchFactory]; faked in tests.
 */
interface CloudBookSession {
    fun isCloudMode(): Boolean

    /**
     * Job-start gate (I2): engine identity digest for cloudJobId
     * composition, or the exact pause reason. A missing baseline
     * asset is BASELINE_MISSING, never CONSENT_INVALID.
     */
    fun jobStart(pair: LanguagePair, glossary: List<BookGlossaryEntry>): CloudJobStart

    fun jobStart(
        pair: LanguagePair,
        glossary: List<BookGlossaryEntry>,
        skillId: String?,
        highTokenSkillConfirmed: Boolean = false,
    ): CloudJobStart = jobStart(pair, glossary)

    fun provider(
        bookSha256: String,
        jobId: String,
        glossary: List<BookGlossaryEntry>,
        onPause: (CloudPause) -> Unit,
    ): TranslationProvider

    fun provider(
        bookSha256: String,
        jobId: String,
        glossary: List<BookGlossaryEntry>,
        onPause: (CloudPause) -> Unit,
        skillId: String?,
        highTokenSkillConfirmed: Boolean = false,
    ): TranslationProvider = provider(bookSha256, jobId, glossary, onPause)

    /** Caller persisted the segment output; clear stored payload. */
    fun confirmPersisted()

    /** Drain any stale RESPONSE_RECEIVED records for [jobId] before explicit retry. */
    fun completeStaleReceivedForJob(jobId: String) {}

    /** Explicit user retry: next dispatch is a new attempt (I5). */
    fun retry(pause: CloudPause)

    /** Explicit user discard of the paused request (I5). */
    fun discard(pause: CloudPause)
}

/**
 * WP-06B book Cloud provider: PromptComposer + coordinator behind
 * the existing TranslationProvider seam. Per-dispatch isConsented
 * gate (I2); no silent Local fallback; no auto-retry. Pause
 * outcomes signal via [onPause] and return a CANCELLED failure so
 * the document translator stops without marking the block failed
 * for a provider error. The API key is never seen here: the
 * coordinator retrieves it at dispatch time only.
 */
class BookCloudTranslationProvider(
    private val coordinator: CloudDispatchCoordinator,
    private val composer: PromptComposer,
    private val baseline: BaselineAsset,
    private val configProvider: () -> CloudConfig?,
    private val markerProvider: () -> Long,
    private val consentStore: ConsentStore,
    private val bookSha256: String,
    private val jobId: String,
    private val glossary: List<BookGlossaryEntry>,
    private val onPause: (CloudPause) -> Unit,
    private val attemptOfProvider: () -> String? = { null },
    private val clockMs: () -> Long = System::currentTimeMillis,
    /** Explicit-retry pacing state owned by the factory (D1/D4). */
    private val retryAttemptProvider: () -> Int = { 0 },
    private val retryNotBeforeMsProvider: () -> Long = { 0L },
    private val jitterProvider: () -> Double = { 0.0 },
    /** Retry-After header seam; transport exposes no headers yet. */
    private val retryAfterHeaderProvider: () -> String? = { null },
    private val skill: SkillAsset? = null,
    private val skillResolver: ((String) -> CloudSkillResolution)? = null,
) : TranslationProvider {

    private val pendingComplete = ArrayDeque<String>()

    override val providerId: String
        get() = configProvider()?.providerId?.value ?: "cloud"

    override val supportedLanguages: List<String> = listOf("en", "my")

    /** Persist-then-complete (I5): called after segment persist. */
    fun confirmPersisted() {
        val requestIds = synchronized(pendingComplete) {
            buildList(pendingComplete.size) {
                while (pendingComplete.isNotEmpty()) {
                    add(pendingComplete.removeFirst())
                }
            }
        }
        for (requestId in requestIds) {
            coordinator.complete(requestId)
        }
    }

    override suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult {
        val startedMs = clockMs()
        val config = configProvider()
        val marker = markerProvider()
        // Existing consent gate authoritative. FallbackGuard applies
        // only when a fallback target is configured (Gap 2: none yet),
        // so it must not block dispatch here.
        if (config == null || !consentStore.isConsented(config, marker)) {
            onPause(CloudPause(CloudPauseReason.CONSENT_INVALID, null))
            return pauseFailure("cloud-consent-invalid")
        }
        // D1/D4 pacing: an explicit retry dispatched before its
        // paced time pauses again; nothing auto-retries here.
        val notBeforeMs = retryNotBeforeMsProvider()
        if (clockMs() < notBeforeMs) {
            onPause(
                CloudPause(
                    CloudPauseReason.NOT_DISPATCHED,
                    attemptOfProvider(),
                    retryDelayMs = notBeforeMs - clockMs(),
                    retryAttempt = retryAttemptProvider(),
                ),
            )
            return pauseFailure("cloud-retry-pacing")
        }
        val resolvedSkill = if (skillResolver != null) {
            when (val resolution = skillResolver.invoke(request.pair.target)) {
                CloudSkillResolution.None -> null
                is CloudSkillResolution.Resolved -> resolution.asset
                is CloudSkillResolution.Rejected -> {
                    onPause(CloudPause(CloudPauseReason.NOT_DISPATCHED, attemptOfProvider()))
                    return pauseFailure("cloud-skill-rejected")
                }
            }
        } else {
            skill
        }
        val composed = composer.compose(
            config = config,
            baseline = baseline,
            skill = resolvedSkill,
            tone = null,
            genre = null,
            glossary = glossary
                .filter { it.sourceTerm.isNotBlank() && it.targetTerm.isNotBlank() }
                .map { GlossaryEntry(it.sourceTerm, it.targetTerm) }
                .ifEmpty { null },
            contextPolicyId = null,
            contextPolicyVersion = null,
            contextText = null,
            sourceLanguage = request.pair.source,
            targetLanguage = request.pair.target,
            sourcePayload = request.text,
        )
        val result = coordinator.dispatch(
            CloudDispatchRequest(
                identity = composed.requestIdentity,
                config = config,
                consentCredentialMarker = marker,
                systemPrompt = composed.systemText,
                userText = composed.userText,
                attemptOf = attemptOfProvider(),
                jobId = jobId,
                bookId = bookSha256,
            ),
        )
        return when (result) {
            is DispatchResult.Completed -> {
                synchronized(pendingComplete) {
                    pendingComplete.addLast(result.requestId)
                }
                ProviderResult.Completed(
                    text = result.text,
                    truncated = false,
                    metrics = ProviderMetrics(
                        wallMs = (clockMs() - startedMs).coerceAtLeast(0L)
                            .toDouble(),
                        inputTokens = result.usageInputTokens,
                        outputTokens = result.usageOutputTokens,
                    ),
                )
            }
            is DispatchResult.ExplicitlyRejected -> ProviderResult.Failed(
                failure = TranslationFailure(
                    kind = TranslationFailureKind.INFERENCE_ERROR,
                    retryable = false,
                    detail = "cloud-verified-rejection",
                ),
            )
            is DispatchResult.OutcomeUnknown -> {
                // Includes 429/503 capacity ambiguity (G-09):
                // explicit user retry only, paced by RetryPolicy;
                // a long Retry-After pauses for explicit resume.
                val attempt = retryAttemptProvider()
                val retryAfter = retryAfterHeaderProvider()
                val delayMs = if (retryAfter != null) {
                    when (val parsed = RetryAfterParser.parse(retryAfter)) {
                        is RetryAfterParser.Result.Wait ->
                            parsed.seconds * 1_000L
                        RetryAfterParser.Result.Pause -> null
                    }
                } else {
                    RetryPolicy.delayMsOrNull(attempt, jitterProvider())
                }
                onPause(
                    CloudPause(
                        CloudPauseReason.OUTCOME_UNKNOWN,
                        result.requestId,
                        retryDelayMs = delayMs,
                        retryAttempt = attempt,
                    ),
                )
                pauseFailure("cloud-outcome-unknown")
            }
            is DispatchResult.Partial -> {
                onPause(
                    CloudPause(CloudPauseReason.PARTIAL, result.requestId),
                )
                pauseFailure("cloud-partial")
            }
            is DispatchResult.NotDispatched -> {
                onPause(
                    CloudPause(
                        CloudPauseReason.NOT_DISPATCHED,
                        result.requestId,
                    ),
                )
                pauseFailure("cloud-not-dispatched")
            }
            is DispatchResult.AlreadyInFlight -> {
                onPause(
                    CloudPause(
                        CloudPauseReason.NOT_DISPATCHED,
                        result.existingRequestId,
                    ),
                )
                pauseFailure("cloud-already-in-flight")
            }
        }
    }

    override fun cancel() {
        // In-flight dispatch cancellation is coordinator-level; the
        // controller stop signal prevents further segments. A
        // cancelled in-flight request resolves OUTCOME_UNKNOWN in
        // the coordinator, never as zero-charge proof.
    }

    private fun pauseFailure(detail: String): ProviderResult.Failed =
        ProviderResult.Failed(
            failure = TranslationFailure(
                kind = TranslationFailureKind.CANCELLED,
                retryable = false,
                detail = detail,
            ),
        )
}
