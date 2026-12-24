package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppModeTest {

    private class FakeStore(var stored: AppMode? = null) : AppModeStore {
        override fun load(): AppMode = stored ?: AppMode.LOCAL
        override fun save(mode: AppMode) {
            stored = mode
        }
    }

    @Test
    fun defaultIsLocalAndSwitchPersists() {
        val store = FakeStore()
        assertEquals(AppMode.LOCAL, store.load())
        store.save(AppMode.CLOUD)
        assertEquals(AppMode.CLOUD, store.load())
        store.save(AppMode.LOCAL)
        assertEquals(AppMode.LOCAL, store.load())
    }

    @Test
    fun cloudSettingsReachableOnlyInCloud() {
        assertFalse(CloudSetup.cloudSettingsReachable(AppMode.LOCAL))
        assertTrue(CloudSetup.cloudSettingsReachable(AppMode.CLOUD))
    }

    @Test
    fun setupCompletenessMatrix() {
        val config = CloudConfig(
            ProviderId("example-provider"),
            ModelId("example-model"),
            NormalizedEndpoint.normalize("https://api.example.com/v1")
                .getOrThrow(),
        )
        assertEquals(
            CloudSetupState.NOT_CONFIGURED,
            CloudSetup.state(
                CloudConfigLoad.NotConfigured,
                CredentialState.ACTIVE,
            ),
        )
        assertEquals(
            CloudSetupState.NOT_CONFIGURED,
            CloudSetup.state(
                CloudConfigLoad.Corrupt,
                CredentialState.ACTIVE,
            ),
        )
        assertEquals(
            CloudSetupState.MISSING_KEY,
            CloudSetup.state(
                CloudConfigLoad.Loaded(config),
                CredentialState.ABSENT,
            ),
        )
        assertEquals(
            CloudSetupState.READY,
            CloudSetup.state(
                CloudConfigLoad.Loaded(config),
                CredentialState.ACTIVE,
            ),
        )
    }
}
