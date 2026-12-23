package ai.voxnexus.mt.demo.cloud

/**
 * WP-01 provider registry contracts (Owner decisions B and D).
 *
 * The registry ships EMPTY of real providers in WP-01; the first adapter
 * registers in WP-04. There is no default provider anywhere, and an unknown
 * provider ID is an explicit configuration error -- never a fallback to
 * another provider or to Local Mode.
 */

/** Tri-state capability declaration. UNKNOWN is always the default. */
enum class CapabilityState {
    SUPPORTED,
    UNSUPPORTED,
    UNKNOWN,
}

/**
 * Minimal, verified-only capability descriptor. A capability may be declared
 * SUPPORTED or UNSUPPORTED only from verified provider documentation
 * evidence (G-09), never inferred from provider family resemblance.
 * Tone/genre/skill support is deliberately NOT a capability field and must
 * not be assumed (Owner decision D).
 */
data class CapabilityDescriptor(
    val streaming: CapabilityState = CapabilityState.UNKNOWN,
    val usageReporting: CapabilityState = CapabilityState.UNKNOWN,
    val idempotencyKeySupport: CapabilityState = CapabilityState.UNKNOWN,
    val documentedRejectionSemantics: CapabilityState = CapabilityState.UNKNOWN,
)

/** Whether the provider endpoint is fixed or user-configurable. HTTPS either way. */
enum class EndpointPolicy {
    FIXED_HTTPS,
    USER_CONFIGURABLE_HTTPS,
}

data class ProviderDescriptor(
    val providerId: ProviderId,
    val displayName: String,
    val capabilities: CapabilityDescriptor = CapabilityDescriptor(),
    val endpointPolicy: EndpointPolicy,
    val adapterVersion: String,
) {
    init {
        require(displayName.isNotBlank()) { "displayName must not be blank" }
        require(adapterVersion.isNotBlank()) { "adapterVersion must not be blank" }
    }
}

/**
 * Immutable registry of provider descriptors. Duplicate registration is a
 * construction error.
 */
class ProviderRegistry(descriptors: List<ProviderDescriptor>) {

    private val byId: Map<ProviderId, ProviderDescriptor>

    init {
        val map = LinkedHashMap<ProviderId, ProviderDescriptor>()
        for (descriptor in descriptors) {
            require(!map.containsKey(descriptor.providerId)) {
                "Duplicate provider registration: ${descriptor.providerId}"
            }
            map[descriptor.providerId] = descriptor
        }
        byId = map
    }

    val providerIds: Set<ProviderId> get() = byId.keys.toSet()

    val isEmpty: Boolean get() = byId.isEmpty()

    /**
     * Looks up [providerId]. An unknown ID is an explicit
     * [ConfigurationError]; it never falls back to another provider or to
     * Local Mode.
     */
    fun lookup(providerId: ProviderId): Result<ProviderDescriptor> {
        val descriptor = byId[providerId]
            ?: return Result.failure(
                CloudConfigurationException(
                    ConfigurationError(
                        ConfigurationErrorKind.UNKNOWN_PROVIDER,
                        "Unknown Cloud provider: $providerId",
                    ),
                ),
            )
        return Result.success(descriptor)
    }

    companion object {
        /** The WP-01 registry state: no real providers registered yet. */
        fun empty(): ProviderRegistry = ProviderRegistry(emptyList())
    }
}
