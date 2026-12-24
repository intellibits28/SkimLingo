package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentStoreTest {

    private class FakeStore : ConsentStore {
        private var current: ConsentRecord? = null
        override fun record(): ConsentRecord? = current
        override fun grant(record: ConsentRecord) {
            current = record
        }
        override fun revoke() {
            current = null
        }
    }

    private fun config(
        provider: String = "example-provider",
        model: String = "example-model",
        endpoint: String = "https://api.example.com/v1",
    ) = CloudConfig(
        ProviderId(provider),
        ModelId(model),
        NormalizedEndpoint.normalize(endpoint).getOrThrow(),
    )

    @Test
    fun invalidationMatrix() {
        val store = FakeStore()
        val base = config()
        assertFalse(store.isConsented(base, 7L))
        store.grant(
            ConsentRecord(
                base.providerId.value,
                base.modelId.value,
                base.endpoint.identityHash,
                7L,
            ),
        )
        assertTrue(store.isConsented(base, 7L))
        assertFalse(store.isConsented(config(provider = "other"), 7L))
        assertFalse(store.isConsented(config(model = "other"), 7L))
        assertFalse(
            store.isConsented(
                config(endpoint = "https://other.example.com/v1"),
                7L,
            ),
        )
        // Key/profile marker change invalidates (P-09).
        assertFalse(store.isConsented(base, 8L))
        store.revoke()
        assertFalse(store.isConsented(base, 7L))
    }
}
