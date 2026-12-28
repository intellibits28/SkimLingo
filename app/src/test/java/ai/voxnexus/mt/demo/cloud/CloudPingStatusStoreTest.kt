package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CloudPingStatusStoreTest {

    private class FakePingBackend : PingStorageBackend {
        val data = linkedMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun commit(puts: Map<String, String?>): Boolean {
            for ((k, v) in puts) {
                if (v == null) data.remove(k) else data[k] = v
            }
            return true
        }
    }

    private class FakeProfileBackend : ProfileStorageBackend {
        val data = linkedMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun commit(puts: Map<String, String?>): Boolean {
            for ((k, v) in puts) {
                if (v == null) data.remove(k) else data[k] = v
            }
            return true
        }
    }

    private class FakeSecretKeyStore : SecretKeyStore {
        private val keys = linkedMapOf<String, String>()
        private val markers = linkedMapOf<String, Long>()
        private var nextMarker = 10L

        override fun put(providerId: String, rawKey: String): StoredSecretMeta {
            val trimmed = rawKey.trim()
            keys[providerId] = trimmed
            markers[providerId] = nextMarker++
            return StoredSecretMeta(
                isConfigured = true,
                maskedPreview = maskApiKey(trimmed),
                updatedAtEpochMs = 10_000L,
            )
        }

        override fun delete(providerId: String) {
            keys.remove(providerId)
            markers[providerId] = nextMarker++
        }

        override fun getMeta(providerId: String): StoredSecretMeta {
            val raw = keys[providerId] ?: return StoredSecretMeta.unconfigured()
            return StoredSecretMeta(
                isConfigured = true,
                maskedPreview = maskApiKey(raw),
                updatedAtEpochMs = 10_000L,
            )
        }

        override fun readForExecution(providerId: String): CharArray? =
            keys[providerId]?.toCharArray()

        override fun marker(providerId: String): Long = markers[providerId] ?: 0L
    }

    private class FakeConfigPersistence : CloudConfigPersistence {
        var durable: PersistedCloudConfig? = null
        override fun read(): PersistedCloudConfig =
            durable ?: PersistedCloudConfig(null, null, null, null)

        override fun commit(next: PersistedCloudConfig?): Boolean {
            durable = next
            return true
        }
    }

    private class FakeConsentStore : ConsentStore {
        var current: ConsentRecord? = null
        override fun record(): ConsentRecord? = current
        override fun grant(record: ConsentRecord) {
            current = record
        }

        override fun revoke() {
            current = null
        }
    }

    private fun geminiProfile(
        id: String = "gemini",
        displayName: String = "Gemini",
        endpoint: String = CloudProviderType.GEMINI.defaultEndpoint,
        modelId: String = "gemini-2.5-flash",
    ) = CloudProviderProfile(
        id = id,
        displayName = displayName,
        type = CloudProviderType.fromProviderId(id),
        endpoint = endpoint,
        modelId = modelId,
    )

    private fun controllerWith(
        pingBackend: FakePingBackend = FakePingBackend(),
        profileBackend: FakeProfileBackend = FakeProfileBackend(),
        nowMs: () -> Long = { 1_700_000_000_000L },
    ): Triple<CloudSettingsController, CloudPingStatusStore, SecretKeyStore> {
        val configStore = CloudConfigStore(FakeConfigPersistence())
        val profileStore = CloudProfileStore(profileBackend)
        val keyStore = FakeSecretKeyStore()
        val consentStore = FakeConsentStore()
        val pingStore = CloudPingStatusStore(pingBackend, nowMs)
        val controller = CloudSettingsController(
            configStore = configStore,
            profileStore = profileStore,
            secretKeyStore = keyStore,
            consentStore = consentStore,
            legacyCredentialStore = null,
            pingStatusStore = pingStore,
        )
        return Triple(controller, pingStore, keyStore)
    }

    @Test
    fun roundtripValidatesTargetAndStoresNoRawUrlOrSecrets() {
        val backend = FakePingBackend()
        val store = CloudPingStatusStore(backend) { 1_700_000_123_456L }
        val profile = geminiProfile()

        val recorded = store.recordSuccess(profile, credentialMarker = 42L, latencyMs = 1107L)
        assertNotNull(recorded)
        assertEquals(1107L, recorded!!.latencyMs)
        assertEquals(1_700_000_123_456L, recorded.checkedAtEpochMs)

        val valid = store.readIfValid(profile, credentialMarker = 42L, isKeyConfigured = true)
        assertEquals(recorded, valid)

        // Zero latency is valid; negative latency is rejected.
        val zero = store.recordSuccess(profile, credentialMarker = 42L, latencyMs = 0L)
        assertEquals(0L, zero?.latencyMs)
        assertNull(store.recordSuccess(profile, credentialMarker = 42L, latencyMs = -5L))

        val rawStored = backend.data.values.joinToString("\n")
        assertFalse(rawStored.contains("generativelanguage.googleapis.com"))
        assertFalse(rawStored.contains("AIza"))

        // Mismatches invalidate without throwing.
        assertNull(store.readIfValid(profile, credentialMarker = 43L, isKeyConfigured = true))
        assertNull(store.readIfValid(profile, credentialMarker = 42L, isKeyConfigured = false))
        assertNull(
            store.readIfValid(
                profile.copy(modelId = "gemini-2.5-pro"),
                credentialMarker = 42L,
                isKeyConfigured = true,
            ),
        )
        assertNull(
            store.readIfValid(
                profile.copy(endpoint = "https://example.com/v1/"),
                credentialMarker = 42L,
                isKeyConfigured = true,
            ),
        )
    }

    @Test
    fun controllerPersistsPingPreservesOnRenameAndClearsOnTargetChangeOrFailure() {
        val pingBackend = FakePingBackend()
        val (controller, _, keyStore) = controllerWith(pingBackend = pingBackend)
        val initial = geminiProfile()
        controller.saveProfile(initial, ApiKeyEditAction.Replace("AIzaSyTestSecretKey12345")).getOrThrow()

        controller.recordPingResult(initial, ConnectionCheckResult.Success(latencyMs = 1107L))
        val active = controller.activeCardState()!!
        assertEquals(1107L, active.lastPingLatencyMs)
        assertEquals(ConnectionStatus.CONNECTED, active.connectionStatus)

        // Rename displayName only: preserves target fingerprint -> keeps 1107 ms.
        val renamed = initial.copy(displayName = "inimeG")
        val afterRename = controller.saveProfile(renamed, ApiKeyEditAction.KeepExisting).getOrThrow()
        assertEquals(1107L, afterRename.lastPingLatencyMs)
        assertEquals(1107L, controller.activeCardState()!!.lastPingLatencyMs)

        // Changing model clears stale ping unless dialog verified the new target.
        val modelChanged = renamed.copy(modelId = "gemma-4-26b-a4b-it")
        val afterModelChange = controller.saveProfile(modelChanged, ApiKeyEditAction.KeepExisting).getOrThrow()
        assertNull(afterModelChange.lastPingLatencyMs)
        assertEquals(ConnectionStatus.IDLE, controller.activeCardState()!!.connectionStatus)

        // Supplying a verified latency on Save records it against the new target.
        val afterVerifiedSave = controller.saveProfile(
            modelChanged,
            ApiKeyEditAction.KeepExisting,
            verifiedPingLatencyMs = 842L,
        ).getOrThrow()
        assertEquals(842L, afterVerifiedSave.lastPingLatencyMs)

        // Replacing API key changes credentialMarker -> invalidates old latency.
        val afterKeyReplace = controller.saveProfile(
            modelChanged,
            ApiKeyEditAction.Replace("AIzaSyBrandNewSecret67890"),
        ).getOrThrow()
        assertNull(afterKeyReplace.lastPingLatencyMs)
        assertEquals("\u2022\u2022\u2022\u20227890", keyStore.getMeta("gemini").maskedPreview)

        // Recording success, then failure/rejected/notConfigured clears prior latency.
        controller.recordPingResult(modelChanged, ConnectionCheckResult.Success(latencyMs = 640L))
        assertEquals(640L, controller.activeCardState()!!.lastPingLatencyMs)
        controller.recordPingResult(modelChanged, ConnectionCheckResult.Failure("Connection timed out."))
        assertNull(controller.activeCardState()!!.lastPingLatencyMs)

        controller.recordPingResult(modelChanged, ConnectionCheckResult.Success(latencyMs = 500L))
        controller.recordPingResult(modelChanged, ConnectionCheckResult.Rejected("invalid_api_key", "Rejected"))
        assertNull(controller.activeCardState()!!.lastPingLatencyMs)
    }

    @Test
    fun multiProviderIsolationAndDeleteCleanup() {
        val pingBackend = FakePingBackend()
        val (controller, pingStore, keyStore) = controllerWith(pingBackend = pingBackend)
        val gem = geminiProfile()
        val openai = CloudProviderProfile(
            id = "openai",
            displayName = "OpenAI",
            type = CloudProviderType.OPENAI,
            endpoint = CloudProviderType.OPENAI.defaultEndpoint,
            modelId = "gpt-4o-mini",
        )
        controller.saveProfile(gem, ApiKeyEditAction.Replace("AIzaSyGeminiKey123456"), makeActive = true).getOrThrow()
        controller.saveProfile(openai, ApiKeyEditAction.Replace("sk-openAiSecret12345678"), makeActive = false).getOrThrow()

        controller.recordPingResult(gem, ConnectionCheckResult.Success(latencyMs = 1107L))
        controller.recordPingResult(openai, ConnectionCheckResult.Success(latencyMs = 312L))

        val cards = controller.profiles()
        assertEquals(1107L, cards.first { it.profile.id == "gemini" }.lastPingLatencyMs)
        assertEquals(312L, cards.first { it.profile.id == "openai" }.lastPingLatencyMs)

        // Selecting OpenAI preserves Gemini's stored record and surfaces OpenAI's own ping.
        val selectedOpenAi = controller.selectActiveProfile("openai").getOrThrow()
        assertEquals(312L, selectedOpenAi.lastPingLatencyMs)

        // Deleting Gemini clears its ping record without touching OpenAI's.
        controller.deleteProfile("gemini").getOrThrow()
        assertNull(pingStore.readIfValid(gem, keyStore.marker("gemini"), isKeyConfigured = true))
        assertEquals(312L, controller.activeCardState()!!.lastPingLatencyMs)
    }
}
