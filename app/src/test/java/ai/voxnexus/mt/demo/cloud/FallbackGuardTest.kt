package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cloud Reliability D2/D3 exact-tuple consent guard. */
class FallbackGuardTest {
    private val consented = ConsentRecord(
        providerId = "example-provider",
        modelId = "example-model",
        endpointHash = "endpoint-hash",
        credentialMarker = 7L,
    )
    private val exact = FallbackGuard.Target(
        providerId = "example-provider",
        modelId = "example-model",
        endpointHash = "endpoint-hash",
        keyMarker = 7L,
    )

    @Test
    fun exactTupleMayDispatch() {
        assertTrue(FallbackGuard.canDispatch(consented, exact))
    }

    @Test
    fun anyMismatchBlocks() {
        assertFalse(FallbackGuard.canDispatch(null, exact))
        assertFalse(
            FallbackGuard.canDispatch(
                consented,
                exact.copy(providerId = "other-provider"),
            ),
        )
        assertFalse(
            FallbackGuard.canDispatch(
                consented,
                exact.copy(modelId = "fallback-model"),
            ),
        )
        assertFalse(
            FallbackGuard.canDispatch(
                consented,
                exact.copy(endpointHash = "other-endpoint"),
            ),
        )
        assertFalse(
            FallbackGuard.canDispatch(
                consented,
                exact.copy(keyMarker = 8L),
            ),
        )
    }
}
