package ai.voxnexus.mt.demo.cloud

/**
 * Cloud Reliability D2/D3: job-start fallback guard. A fallback
 * target is owner-configured only and may dispatch only with valid
 * consent for its exact provider/model/endpoint/keyMarker tuple.
 * Any mismatch blocks/pauses; there is never a silent switch to
 * another provider, model, endpoint, key, or to Local Mode.
 */
object FallbackGuard {

    data class Target(
        val providerId: String,
        val modelId: String,
        val endpointHash: String,
        val keyMarker: Long,
    )

    fun target(config: CloudConfig, keyMarker: Long): Target = Target(
        providerId = config.providerId.value,
        modelId = config.modelId.value,
        endpointHash = config.endpoint.identityHash,
        keyMarker = keyMarker,
    )

    fun canDispatch(consented: ConsentRecord?, requested: Target): Boolean =
        consented != null &&
            consented.providerId == requested.providerId &&
            consented.modelId == requested.modelId &&
            consented.endpointHash == requested.endpointHash &&
            consented.credentialMarker == requested.keyMarker

    fun canDispatch(consentedTarget: String, requestedTarget: String): Boolean =
        consentedTarget == requestedTarget
}
