package ai.voxnexus.mt.demo.cloud

import java.util.Collections

/**
 * WP-04 dispatch coordinator (Scope Freeze fb1bf897..., C1/C2 ratified
 * 2026-12-24). The only component that talks to both the adapter and
 * [CloudRequestStore]. Enforces the billing-safety sequence:
 * durable intent -> credential/config re-verification -> durable
 * SUBMITTING -> transport -> outcome marking. Fail-closed on every
 * ambiguity; no auto-retry anywhere (explicit user retry is WP-09).
 * Not wired into the app in WP-04 (C7).
 *
 * Identity binding note: that [CloudDispatchRequest.identity] truly
 * binds the submitted payload and config is enforced by the caller
 * (WP-05 prompt composition / WP-06 book integration); the
 * coordinator trusts the supplied identity and snapshot pair.
 *
 * Durability: dispatch() never calls complete(). Success leaves the
 * record in RESPONSE_RECEIVED with responsePayload intact; the
 * caller persists output first, then calls [complete].
 */
data class CloudDispatchRequest(
    val identity: CloudRequestIdentity,
    val config: CloudConfig,
    val consentCredentialMarker: Long,
    val systemPrompt: String?,
    val userText: String,
    val attemptOf: String? = null,
    val jobId: String? = null,
    val bookId: String? = null,
    val chunkIndex: Int? = null,
    val segmentOrdinal: Int? = null,
)

sealed class DispatchResult {
    data class Completed(
        val requestId: String,
        val text: String,
        val usageInputTokens: Int?,
        val usageOutputTokens: Int?,
    ) : DispatchResult()

    /** Same identity already in flight; nothing was dispatched. */
    data class AlreadyInFlight(val existingRequestId: String) :
        DispatchResult()

    /** Failed closed before SUBMITTING; nothing was dispatched. */
    data class NotDispatched(val requestId: String, val reason: String) :
        DispatchResult()

    data class ExplicitlyRejected(
        val requestId: String,
        val rejection: VerifiedRejection,
    ) : DispatchResult()

    data class OutcomeUnknown(
        val requestId: String,
        val kind: AmbiguousOutcomeKind,
    ) : DispatchResult()

    data class Partial(val requestId: String) : DispatchResult()
}

class CloudDispatchCoordinator(
    private val store: CloudRequestStore,
    private val adapter: OpenAiCompatibleAdapter,
    private val transport: CloudTransport,
    private val credentialProvider: () -> CredentialRetrieval,
    private val configProvider: () -> CloudConfigLoad,
    private val markerProvider: () -> Long,
) {
    /** Test seam: replaces store.beginDispatch when set. */
    internal var beginDispatchOverride:
        ((String, () -> Unit) -> Boolean)? = null

    private val cancelled: MutableSet<String> =
        Collections.synchronizedSet(mutableSetOf())

    /**
     * Cancellation request. Before dispatch it abandons cleanly;
     * after SUBMITTING it disconnects transport and the outcome is
     * OUTCOME_UNKNOWN -- never zero-charge proof.
     */
    fun cancel(requestId: String) {
        cancelled.add(requestId)
        transport.disconnect(requestId)
    }

    /**
     * Caller confirms output is persisted; only now is the stored
     * responsePayload cleared (RESPONSE_RECEIVED -> COMPLETED).
     * Returns false if the transition did not apply.
     */
    fun complete(requestId: String): Boolean {
        val done = store.complete(requestId) != null
        if (done) cancelled.remove(requestId)
        return done
    }

    /** WP-06B explicit user discard of a paused request (I5). */
    fun discard(requestId: String): Boolean =
        store.abandon(requestId) != null

    fun dispatch(request: CloudDispatchRequest): DispatchResult {
        // WP-06B resume/recovery gate (I5): an existing non-terminal
        // record for this identity is never silently re-dispatched.
        val existing = store.nonTerminalByIdentity(request.identity.digest)
            .firstOrNull()
        if (existing != null) {
            val explicitRetry = request.attemptOf != null &&
                request.attemptOf == existing.requestId
            when (existing.state) {
                CloudRequestState.RESPONSE_RECEIVED -> {
                    val payload = existing.responsePayload
                    if (payload != null) {
                        return DispatchResult.Completed(
                            existing.requestId,
                            payload,
                            existing.usageInputTokens,
                            existing.usageOutputTokens,
                        )
                    }
                    return DispatchResult.Partial(existing.requestId)
                }
                CloudRequestState.OUTCOME_UNKNOWN -> {
                    if (!explicitRetry) {
                        return DispatchResult.OutcomeUnknown(
                            existing.requestId,
                            AmbiguousOutcomeKind.RESPONSE_LOST,
                        )
                    }
                    // Explicit user retry: abandon the unknown record
                    // (only allowed transition) and dispatch a new
                    // attempt linked by attemptOf. Duplicate charge
                    // is possible; UI warns before this point.
                    store.abandon(existing.requestId)
                }
                CloudRequestState.PARTIAL -> {
                    if (!explicitRetry) {
                        return DispatchResult.Partial(existing.requestId)
                    }
                    store.abandon(existing.requestId)
                }
                else -> return DispatchResult.AlreadyInFlight(
                    existing.requestId,
                )
            }
        }
        val intent = CloudRequestIntent(
            identity = request.identity,
            providerId = request.config.providerId.value,
            modelId = request.config.modelId.value,
            endpointHash = request.config.endpoint.identityHash,
            consentCredentialMarker = request.consentCredentialMarker,
            attemptOf = request.attemptOf,
            jobId = request.jobId,
            bookId = request.bookId,
            chunkIndex = request.chunkIndex,
            segmentOrdinal = request.segmentOrdinal,
        )
        val record = when (val created = store.createIntent(intent)) {
            is CreateIntentResult.AlreadyInFlight ->
                return DispatchResult.AlreadyInFlight(created.existing.requestId)
            is CreateIntentResult.Created -> created.record
        }
        val requestId = record.requestId

        if (requestId in cancelled) {
            checkAbandon(requestId)
            return DispatchResult.NotDispatched(requestId, "cancelled")
        }

        // Re-verify config and consent snapshot before dispatch
        // (C2/P-09). Provider exceptions fail closed: abandon the
        // INTENT_PERSISTED record, dispatch nothing.
        val verified = try {
            val currentConfig =
                (configProvider() as? CloudConfigLoad.Loaded)?.config
            // Cloud Reliability D2: exact provider/model/endpoint/
            // keyMarker tuple must still match the consented
            // snapshot; any drift blocks dispatch, never switches.
            currentConfig != null &&
                FallbackGuard.canDispatch(
                    ConsentRecord(
                        providerId = currentConfig.providerId.value,
                        modelId = currentConfig.modelId.value,
                        endpointHash = currentConfig.endpoint.identityHash,
                        credentialMarker = markerProvider(),
                    ),
                    FallbackGuard.target(
                        request.config,
                        request.consentCredentialMarker,
                    ),
                )
        } catch (e: Exception) {
            false
        }
        if (!verified) {
            checkAbandon(requestId)
            return DispatchResult.NotDispatched(
                requestId,
                "config-or-consent-changed",
            )
        }

        // Credential retrieved at dispatch time only (C2/D-12).
        val secret = try {
            when (val retrieval = credentialProvider()) {
                is CredentialRetrieval.Available -> retrieval.secret
                CredentialRetrieval.NoCredential,
                CredentialRetrieval.Unavailable,
                -> null
            }
        } catch (e: Exception) {
            null
        }
        if (secret == null) {
            checkAbandon(requestId)
            return DispatchResult.NotDispatched(
                requestId,
                "credential-unavailable",
            )
        }

        var outcome: AdapterOutcome? = null
        var callbackFailed = false
        try {
            val dispatched = (beginDispatchOverride ?: store::beginDispatch)
                .invoke(requestId) {
                try {
                    outcome = adapter.translate(
                        endpoint = request.config.endpoint,
                        apiKey = secret,
                        modelId = request.config.modelId,
                        systemPrompt = request.systemPrompt,
                        userText = request.userText,
                        requestId = requestId,
                    )
                } catch (e: Exception) {
                    // Unexpected post-SUBMITTING failure: the request
                    // may have been sent; fail closed below.
                    callbackFailed = true
                }
            }
            if (!dispatched) {
                return DispatchResult.NotDispatched(
                    requestId,
                    "submitting-commit-failed",
                )
            }
        } finally {
            secret.fill('\u0000')
        }

        if (callbackFailed || outcome == null) {
            return markUnknown(
                requestId,
                AmbiguousOutcomeKind.RESPONSE_LOST,
            )
        }
        if (requestId in cancelled) {
            return markUnknown(
                requestId,
                AmbiguousOutcomeKind.INTERRUPTED_RESPONSE,
            )
        }

        return when (val result = outcome) {
            is AdapterOutcome.Success -> {
                if (store.markSubmitted(requestId) == null ||
                    store.markResponseReceived(
                        requestId,
                        result.text,
                        result.usageInputTokens,
                        result.usageOutputTokens,
                    ) == null
                ) {
                    // Response in hand but durable record failed:
                    // report unknown, never pretend completion.
                    markUnknown(
                        requestId,
                        AmbiguousOutcomeKind.RESPONSE_LOST,
                    )
                } else {
                    // Payload stays stored until caller persists
                    // output and calls complete(requestId).
                    DispatchResult.Completed(
                        requestId,
                        result.text,
                        result.usageInputTokens,
                        result.usageOutputTokens,
                    )
                }
            }
            is AdapterOutcome.Rejected -> {
                if (store.markExplicitError(requestId, result.rejection) != null) {
                    cancelled.remove(requestId)
                    DispatchResult.ExplicitlyRejected(
                        requestId,
                        result.rejection,
                    )
                } else {
                    markUnknown(
                        requestId,
                        AmbiguousOutcomeKind.RESPONSE_LOST,
                    )
                }
            }
            is AdapterOutcome.Partial -> {
                if (store.markSubmitted(requestId) != null &&
                    store.markPartial(requestId) != null
                ) {
                    cancelled.remove(requestId)
                    DispatchResult.Partial(requestId)
                } else {
                    markUnknown(
                        requestId,
                        AmbiguousOutcomeKind.RESPONSE_LOST,
                    )
                }
            }
            is AdapterOutcome.Ambiguous -> markUnknown(requestId, result.kind)
            null -> markUnknown(
                requestId,
                AmbiguousOutcomeKind.RESPONSE_LOST,
            )
        }
    }

    private fun markUnknown(
        requestId: String,
        kind: AmbiguousOutcomeKind,
    ): DispatchResult.OutcomeUnknown {
        // Best effort durable marking; result is unknown either way.
        runCatching { store.markOutcomeUnknown(requestId, kind) }
        cancelled.remove(requestId)
        return DispatchResult.OutcomeUnknown(requestId, kind)
    }

    private fun checkAbandon(requestId: String) {
        runCatching { store.abandon(requestId) }
        cancelled.remove(requestId)
    }
}
