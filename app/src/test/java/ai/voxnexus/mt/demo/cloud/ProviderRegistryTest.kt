package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRegistryTest {

    private fun descriptor(id: String) = ProviderDescriptor(
        providerId = ProviderId(id),
        displayName = "Fake $id",
        endpointPolicy = EndpointPolicy.USER_CONFIGURABLE_HTTPS,
        adapterVersion = "fake-1",
    )

    @Test
    fun emptyRegistryLookupFailsExplicitly() {
        val registry = ProviderRegistry.empty()
        assertTrue(registry.isEmpty)
        val result = registry.lookup(ProviderId("example-provider"))
        assertTrue(result.isFailure)
        val error = (result.exceptionOrNull() as CloudConfigurationException).error
        assertEquals(ConfigurationErrorKind.UNKNOWN_PROVIDER, error.kind)
    }

    @Test
    fun unknownProviderIsExplicitErrorNoFallback() {
        val registry = ProviderRegistry(listOf(descriptor("provider-a")))
        assertTrue(registry.lookup(ProviderId("provider-a")).isSuccess)
        // Unknown ID never falls back to the registered provider or Local.
        assertTrue(registry.lookup(ProviderId("provider-b")).isFailure)
    }

    @Test
    fun duplicateRegistrationIsConstructionError() {
        assertTrue(
            runCatching {
                ProviderRegistry(listOf(descriptor("provider-a"), descriptor("provider-a")))
            }.isFailure,
        )
    }

    @Test
    fun capabilityDefaultsAreUnknownNeverSupported() {
        val capabilities = CapabilityDescriptor()
        assertEquals(CapabilityState.UNKNOWN, capabilities.streaming)
        assertEquals(CapabilityState.UNKNOWN, capabilities.usageReporting)
        assertEquals(CapabilityState.UNKNOWN, capabilities.idempotencyKeySupport)
        assertEquals(CapabilityState.UNKNOWN, capabilities.documentedRejectionSemantics)
        // Descriptor default capabilities are likewise all UNKNOWN.
        assertEquals(CapabilityDescriptor(), descriptor("provider-a").capabilities)
    }

    @Test
    fun capabilityDescriptorHasNoToneGenreSkillField() {
        val fieldNames = CapabilityDescriptor::class.java.declaredFields.map { it.name }
        assertTrue(fieldNames.none { it.contains("tone", true) })
        assertTrue(fieldNames.none { it.contains("genre", true) })
        assertTrue(fieldNames.none { it.contains("skill", true) })
    }

    @Test
    fun registryExposesRegisteredIdsOnly() {
        val registry = ProviderRegistry(listOf(descriptor("provider-a"), descriptor("provider-b")))
        assertEquals(
            setOf(ProviderId("provider-a"), ProviderId("provider-b")),
            registry.providerIds,
        )
    }
}
