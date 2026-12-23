package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConfigStoreTest {

    private class FakePersistence : CloudConfigPersistence {
        var durable: PersistedCloudConfig? = null
        override fun read(): PersistedCloudConfig =
            durable ?: PersistedCloudConfig(null, null, null, null)
        override fun commit(next: PersistedCloudConfig?): Boolean {
            durable = next
            return true
        }
    }

    private fun config(): CloudConfig = CloudConfig(
        ProviderId("example-provider"),
        ModelId("example-model"),
        NormalizedEndpoint.normalize("https://api.example.com/v1").getOrThrow(),
    )

    @Test
    fun absentConfigIsExplicitNotConfiguredNoDefault() {
        val store = CloudConfigStore(FakePersistence())
        assertEquals(CloudConfigLoad.NotConfigured, store.load())
    }

    @Test
    fun roundTripPreservesExactEndpoint() {
        val persistence = FakePersistence()
        val store = CloudConfigStore(persistence)
        assertTrue(store.save(config()))
        val loaded = store.load() as CloudConfigLoad.Loaded
        assertEquals(config(), loaded.config)
        assertEquals("https://api.example.com/v1", loaded.config.endpoint.value)
    }

    @Test
    fun clearReturnsToNotConfigured() {
        val store = CloudConfigStore(FakePersistence())
        store.save(config())
        assertTrue(store.clear())
        assertEquals(CloudConfigLoad.NotConfigured, store.load())
    }

    @Test
    fun partialStateIsCorrupt() {
        val persistence = FakePersistence()
        persistence.durable = PersistedCloudConfig(1, "example-provider", null, null)
        assertEquals(CloudConfigLoad.Corrupt, CloudConfigStore(persistence).load())
    }

    @Test
    fun unknownSchemaIsCorrupt() {
        val persistence = FakePersistence()
        persistence.durable = PersistedCloudConfig(
            99, "example-provider", "example-model", "https://api.example.com/v1",
        )
        assertEquals(CloudConfigLoad.Corrupt, CloudConfigStore(persistence).load())
    }

    @Test
    fun storedInvalidEndpointIsCorruptNotRepaired() {
        val persistence = FakePersistence()
        persistence.durable = PersistedCloudConfig(
            1, "example-provider", "example-model", "http://api.example.com/v1",
        )
        assertEquals(CloudConfigLoad.Corrupt, CloudConfigStore(persistence).load())
    }

    @Test
    fun storedNonNormalizedEndpointIsCorrupt() {
        val persistence = FakePersistence()
        persistence.durable = PersistedCloudConfig(
            1, "example-provider", "example-model", "https://API.example.com:443/v1",
        )
        assertEquals(CloudConfigLoad.Corrupt, CloudConfigStore(persistence).load())
    }
}
