package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConfigTest {

    private fun ok(raw: String): NormalizedEndpoint =
        NormalizedEndpoint.normalize(raw).getOrThrow()

    private fun rejected(raw: String) {
        val result = NormalizedEndpoint.normalize(raw)
        assertTrue("expected rejection for: $raw", result.isFailure)
        val error = (result.exceptionOrNull() as CloudConfigurationException).error
        assertEquals(ConfigurationErrorKind.INVALID_ENDPOINT, error.kind)
    }

    @Test
    fun normalizationEquivalence_schemeHostCaseAndDefaultPort() {
        val a = ok("HTTPS://Example.COM:443/v1")
        val b = ok("https://example.com/v1")
        assertEquals(b, a)
        assertEquals(b.identityHash, a.identityHash)
        assertEquals("https://example.com/v1", a.value)
    }

    @Test
    fun normalizationDistinctness_hostPortPathAndTrailingSlash() {
        val base = ok("https://example.com/v1")
        assertNotEquals(base.identityHash, ok("https://other.example.com/v1").identityHash)
        assertNotEquals(base.identityHash, ok("https://example.com:8443/v1").identityHash)
        assertNotEquals(base.identityHash, ok("https://example.com/v2").identityHash)
        // "/v1" and "/v1/" are distinct and must never collapse.
        assertNotEquals(base.identityHash, ok("https://example.com/v1/").identityHash)
        // Path case is preserved.
        assertNotEquals(base.identityHash, ok("https://example.com/V1").identityHash)
    }

    @Test
    fun rejectionCases() {
        rejected("http://example.com/v1")
        rejected("ftp://example.com/v1")
        rejected("https://user:secret@example.com/v1")
        rejected("https://example.com/v1?api_key=secret")
        rejected("https://example.com/v1#fragment")
        rejected("https://example.com/v1/../v2")
        rejected("https://example.com/./v1")
        rejected("https://example.com/%2e%2e/v1")
        rejected("https://example.com/%2E/v1")
        rejected("")
        rejected("   ")
        rejected("https:///v1")
        rejected("example.com/v1")
        rejected("https://example.com/v1 ")
        rejected("https://exa mple.com/v1")
    }

    @Test
    fun rejectionMessageIsSanitized() {
        val result = NormalizedEndpoint.normalize("https://user:topsecret@example.com/v1")
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(!message.contains("topsecret"))
        assertTrue(!message.contains("user"))
    }

    @Test
    fun endpointEdgeCases_emptyPathVersusSlashDistinct() {
        assertNotEquals(
            ok("https://example.com").identityHash,
            ok("https://example.com/").identityHash,
        )
    }

    @Test
    fun endpointEdgeCases_hostTrailingDotDistinct() {
        assertNotEquals(
            ok("https://example.com/v1").identityHash,
            ok("https://example.com./v1").identityHash,
        )
    }

    @Test
    fun endpointEdgeCases_leadingZeroPortAndBackslashRejected() {
        rejected("https://example.com:0443/v1")
        rejected("https://example.com:08080/v1")
        rejected("https://example.com\\v1")
        rejected("https://example.com/v1\\chat")
    }

    @Test
    fun endpointEdgeCases_percentEncodedPreservedExactly() {
        val slash = ok("https://example.com/v1%2Fchat")
        assertEquals("https://example.com/v1%2Fchat", slash.value)
        assertNotEquals(slash.identityHash, ok("https://example.com/v1/chat").identityHash)
        val credentialLike = ok("https://example.com/%40%3A%2F")
        assertEquals("https://example.com/%40%3A%2F", credentialLike.value)
    }

    @Test
    fun endpointEdgeCases_ipv6LowercaseOnlyDistinctSpellingsPreserved() {
        val a = ok("https://[2001:DB8::1]/v1")
        assertEquals("https://[2001:db8::1]/v1", a.value)
        // Equivalent but differently spelled IPv6 stays distinct.
        assertNotEquals(
            a.identityHash,
            ok("https://[2001:0db8:0000:0000:0000:0000:0000:0001]/v1").identityHash,
        )
        rejected("https://[fe80::1%25eth0]/v1")
    }

    @Test
    fun nonAsciiHostRejected() {
        // Built from Unicode escapes to keep this source ASCII-only.
        rejected("https://\u1000\u1001.example.com/v1")
    }

    @Test
    fun providerAndModelIdValidation() {
        assertEquals("example-provider", ProviderId("example-provider").value)
        assertTrue(runCatching { ProviderId("") }.isFailure)
        assertTrue(runCatching { ProviderId("Example") }.isFailure)
        assertTrue(runCatching { ProviderId("has space") }.isFailure)
        // Model ID case is preserved.
        assertEquals("Example-Model", ModelId("Example-Model").value)
        assertTrue(runCatching { ModelId("  ") }.isFailure)
    }

    @Test
    fun cloudConfigSnapshotHasNoSecretOrToneGenreSkill() {
        val config = CloudConfig(
            providerId = ProviderId("example-provider"),
            modelId = ModelId("example-model"),
            endpoint = ok("https://example.com/v1"),
        )
        // Exclude synthetic/compiler-generated fields (e.g. Compose $stable).
        val fieldNames = CloudConfig::class.java.declaredFields
            .filter { !it.isSynthetic && !it.name.startsWith("$") }
            .map { it.name }
        assertEquals(setOf("providerId", "modelId", "endpoint"), fieldNames.toSet())
        assertEquals("example-provider", config.providerId.value)
    }
}
