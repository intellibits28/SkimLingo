package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the Ronin-aligned API key security contract:
 * - [maskApiKey] rule and [ProviderCardUiState.apiKeyStatusLabel]
 * - [AndroidSecretKeyStore] namespacing, encryption, AAD binding, metadata, delete
 * - [resolveApiKeyEditAction] and [CloudSettingsController.saveProfile] / rename / delete
 * - [CloudProviderProfile] validation (preventing provider/model/endpoint mismatches)
 * - [SecretScrubber] URL query / Bearer / secret scrubbing
 * - [CloudBookDispatchFactory.ping] and [CloudBookDispatchFactory.fetchModels] key resolution
 */
class SecretKeyStoreAndContractTest {

    private class FakeSecretBackend : SecretStorageBackend {
        val strings = LinkedHashMap<String, String>()
        val longs = LinkedHashMap<String, Long>()
        var failCommit = false

        override fun getString(key: String): String? = strings[key]

        override fun getLong(key: String, defaultValue: Long): Long =
            longs[key] ?: defaultValue

        override fun editCommit(
            puts: Map<String, String>,
            longPuts: Map<String, Long>,
            removes: Set<String>,
        ): Boolean {
            if (failCommit) return false
            removes.forEach { strings.remove(it) }
            puts.forEach { (k, v) -> strings[k] = v }
            longPuts.forEach { (k, v) -> longs[k] = v }
            return true
        }
    }

    private class FakeSecretCipher : SecretKeystoreCipher {
        val aliases = mutableSetOf<String>()
        private val keys = LinkedHashMap<String, SecretKeySpec>()
        var decryptCalls = 0
        var encryptFailure = false
        var permanentDecryptFailure = false
        var deleteAliasSucceeds = true

        private fun keyFor(alias: String): SecretKeySpec =
            keys.getOrPut(alias) {
                val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
                SecretKeySpec(raw, "AES")
            }

        override fun encrypt(
            alias: String,
            aad: ByteArray,
            plaintext: ByteArray,
        ): EncryptedCredential {
            if (encryptFailure) {
                throw CredentialCipherException(permanent = false)
            }
            aliases += alias
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keyFor(alias), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return EncryptedCredential(cipher.doFinal(plaintext), iv)
        }

        override fun decrypt(
            alias: String,
            aad: ByteArray,
            ciphertext: ByteArray,
            iv: ByteArray,
        ): ByteArray {
            decryptCalls++
            if (permanentDecryptFailure || alias !in aliases) {
                throw CredentialCipherException(permanent = true)
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keyFor(alias), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(ciphertext)
        }

        override fun deleteAlias(alias: String): Boolean {
            if (!deleteAliasSucceeds) return false
            aliases -= alias
            keys.remove(alias)
            return true
        }
    }

    private class FakeProfileBackend : ProfileStorageBackend {
        val data = LinkedHashMap<String, String?>()
        override fun getString(key: String): String? = data[key]
        override fun commit(puts: Map<String, String?>): Boolean {
            puts.forEach { (k, v) ->
                if (v == null) data.remove(k) else data[k] = v
            }
            return true
        }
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

    private class FakeAppModeStore : AppModeStore {
        var mode = AppMode.CLOUD
        override fun load(): AppMode = mode
        override fun save(mode: AppMode) {
            this.mode = mode
        }
    }

    private class FakeTransport(
        var postHandler: (CloudHttpRequest) -> CloudHttpResponse = {
            CloudHttpResponse(200, """{"choices":[{"message":{"content":"ok"}}]}""".toByteArray())
        },
        var getHandler: (String, Map<String, String>) -> CloudHttpResponse = { _, _ ->
            CloudHttpResponse(200, """{"data":[{"id":"gpt-4o-mini"}]}""".toByteArray())
        },
    ) : CloudTransport {
        val getUrls = mutableListOf<String>()
        val getHeaders = mutableListOf<Map<String, String>>()
        val postRequests = mutableListOf<CloudHttpRequest>()

        override fun post(
            request: CloudHttpRequest,
            requestId: String?,
        ): CloudHttpResponse {
            postRequests += request
            return postHandler(request)
        }

        override fun get(
            url: String,
            headers: Map<String, String>,
        ): CloudHttpResponse {
            getUrls += url
            getHeaders += headers
            return getHandler(url, headers)
        }
    }

    @Test
    fun maskApiKeyEnforcesLength12ThresholdAndTrimming() {
        assertEquals("\u2022\u2022\u2022\u20225678", maskApiKey("  sk-12345678905678  "))
        assertEquals("\u2022\u2022\u2022\u2022cdef", maskApiKey("12345678cdef"))
        assertEquals("\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022", maskApiKey("12345678901"))
        assertEquals("\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022", maskApiKey("short"))
        assertEquals("\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022", maskApiKey("a"))
    }

    @Test
    fun providerCardUiStateLabelsMatchContractAndHideRawKeys() {
        val profile = CloudProviderProfile(
            id = "gemini",
            displayName = "Gemini",
            type = CloudProviderType.GEMINI,
            endpoint = CloudProviderType.GEMINI.defaultEndpoint,
            modelId = "gemini-2.5-flash",
        )
        val unconfiguredCard = ProviderCardUiState(
            profile = profile,
            secretMeta = StoredSecretMeta.unconfigured(),
        )
        assertEquals("API Key not set", unconfiguredCard.apiKeyStatusLabel)

        val configuredCard = ProviderCardUiState(
            profile = profile,
            secretMeta = StoredSecretMeta(
                isConfigured = true,
                maskedPreview = maskApiKey("AIzaSyDummySecret1234"),
                updatedAtEpochMs = 1_700_000_000_000L,
            ),
        )
        assertEquals(
            "API Key saved (\u2022\u2022\u2022\u20221234)",
            configuredCard.apiKeyStatusLabel,
        )
        assertFalse(configuredCard.toString().contains("AIzaSyDummySecret"))
    }

    @Test
    fun secretKeyStoreNamespacesEncryptsReadsAndCleansUpSafely() {
        val backend = FakeSecretBackend()
        val cipher = FakeSecretCipher()
        var now = 10_000L
        val store = AndroidSecretKeyStore(backend, cipher) { now }

        val rawGemini = "AIzaSyGeminiSecretKey9876"
        val rawOpenAi = "sk-openAiSecretKey4321"
        val metaGemini = store.put("gemini", "  $rawGemini  ")
        now = 20_000L
        val metaOpenAi = store.put("openai", rawOpenAi)

        assertTrue(metaGemini.isConfigured)
        assertEquals("\u2022\u2022\u2022\u20229876", metaGemini.maskedPreview)
        assertEquals(10_000L, metaGemini.updatedAtEpochMs)
        assertEquals("\u2022\u2022\u2022\u20224321", metaOpenAi.maskedPreview)

        // Exact namespace keys per contract.
        val gemSecretKey = "provider_api_key::gemini"
        val gemMetaKey = "provider_api_key_meta::gemini"
        assertTrue(backend.strings.containsKey(gemSecretKey))
        assertTrue(backend.strings.containsKey(gemMetaKey))
        assertTrue(backend.strings.containsKey("provider_api_key::openai"))
        assertTrue(backend.strings.containsKey("provider_api_key_meta::openai"))

        // Stored values never expose plaintext key.
        assertFalse(backend.strings[gemSecretKey]!!.contains(rawGemini))
        assertFalse(backend.strings[gemMetaKey]!!.contains(rawGemini))

        // getMeta never invokes cipher decrypt.
        assertEquals(0, cipher.decryptCalls)
        assertEquals(metaGemini, store.getMeta("gemini"))
        assertEquals(0, cipher.decryptCalls)

        // Runtime execution reads isolated keys properly.
        val execGemini = store.readForExecution("gemini")!!
        val execOpenAi = store.readForExecution("openai")!!
        assertEquals(rawGemini, String(execGemini))
        assertEquals(rawOpenAi, String(execOpenAi))

        // Delete removes alias, secret, meta and increments marker.
        val markerBeforeDelete = store.marker("gemini")
        store.delete("gemini")
        assertFalse(backend.strings.containsKey(gemSecretKey))
        assertFalse(backend.strings.containsKey(gemMetaKey))
        assertEquals(StoredSecretMeta.unconfigured(), store.getMeta("gemini"))
        assertNull(store.readForExecution("gemini"))
        assertEquals(markerBeforeDelete + 1L, store.marker("gemini"))
        // OpenAI remains intact.
        assertEquals(rawOpenAi, String(store.readForExecution("openai")!!))

        // Permanent cipher invalidation cleans up safely.
        cipher.permanentDecryptFailure = true
        assertNull(store.readForExecution("openai"))
        assertFalse(store.getMeta("openai").isConfigured)
    }

    @Test
    fun editActionsKeepExistingReplaceClearRenameDeleteAndValidationWork() {
        val secretBackend = FakeSecretBackend()
        val cipher = FakeSecretCipher()
        val secretStore = AndroidSecretKeyStore(secretBackend, cipher) { 55_000L }
        val profileStore = CloudProfileStore(FakeProfileBackend())
        val configStore = CloudConfigStore(FakeConfigPersistence())
        val consentStore = FakeConsentStore()
        val controller = CloudSettingsController(
            configStore = configStore,
            profileStore = profileStore,
            secretKeyStore = secretStore,
            consentStore = consentStore,
        )

        val initial = CloudProviderProfile(
            id = "gemini",
            displayName = "Gemini Work",
            type = CloudProviderType.GEMINI,
            endpoint = CloudProviderType.GEMINI.defaultEndpoint,
            modelId = "gemini-2.5-flash",
        )
        val firstSave = controller.saveProfile(
            profile = initial,
            apiKeyAction = resolveApiKeyEditAction("AIzaSyOriginalKey1234", clearKeyRequested = false),
        )
        assertTrue(firstSave.isSuccess)
        assertEquals(
            "API Key saved (\u2022\u2022\u2022\u20221234)",
            firstSave.getOrThrow().apiKeyStatusLabel,
        )
        val marker1 = controller.credentialMarker("gemini")

        // Grant consent for initial config.
        val cfg1 = controller.currentConfig()!!
        consentStore.grant(
            ConsentRecord(
                cfg1.providerId.value,
                cfg1.modelId.value,
                cfg1.endpoint.identityHash,
                marker1,
            ),
        )

        // Blank draft + !clearKeyRequested + rename displayName -> KeepExisting and preserve key!
        val renameAction = resolveApiKeyEditAction("", clearKeyRequested = false)
        assertEquals(ApiKeyEditAction.KeepExisting, renameAction)
        val renamed = initial.copy(displayName = "Gemini Personal")
        val renameResult = controller.saveProfile(renamed, renameAction)
        assertTrue(renameResult.isSuccess)
        assertEquals("Gemini Personal", controller.activeCardState()?.profile?.displayName)
        assertEquals("gemini", controller.activeCardState()?.profile?.id)
        assertEquals(marker1, controller.credentialMarker("gemini"))
        assertEquals("AIzaSyOriginalKey1234", String(secretStore.readForExecution("gemini")!!))
        assertTrue(consentStore.isConsented(cfg1, marker1))

        // Provider/endpoint mismatch is rejected cleanly without mutating storage.
        val mismatch = initial.copy(
            type = CloudProviderType.GEMINI,
            endpoint = CloudProviderType.OPENAI.defaultEndpoint,
        )
        val mismatchResult = controller.saveProfile(
            profile = mismatch,
            apiKeyAction = resolveApiKeyEditAction("sk-should-not-write", false),
        )
        assertTrue(mismatchResult.isFailure)
        assertEquals("AIzaSyOriginalKey1234", String(secretStore.readForExecution("gemini")!!))
        assertEquals("Gemini Personal", controller.activeCardState()?.profile?.displayName)

        // Non-blank draft replaces key and invalidates previous marker consent.
        val replaceAction = resolveApiKeyEditAction("  AIzaSyRotatedKey9999  ", clearKeyRequested = false)
        assertTrue(replaceAction.toString().contains("redacted"))
        assertFalse(replaceAction.toString().contains("AIzaSyRotatedKey9999"))
        assertTrue(controller.saveProfile(renamed, replaceAction).isSuccess)
        val marker2 = controller.credentialMarker("gemini")
        assertNotEquals(marker1, marker2)
        assertEquals("AIzaSyRotatedKey9999", String(secretStore.readForExecution("gemini")!!))
        assertEquals(
            "API Key saved (\u2022\u2022\u2022\u20229999)",
            controller.activeCardState()?.apiKeyStatusLabel,
        )
        assertFalse(consentStore.isConsented(cfg1, marker2))

        // Blank draft + clearKeyRequested clears key only on Save.
        val clearAction = resolveApiKeyEditAction("   ", clearKeyRequested = true)
        assertEquals(ApiKeyEditAction.Clear, clearAction)
        assertTrue(controller.saveProfile(renamed, clearAction).isSuccess)
        assertEquals("API Key not set", controller.activeCardState()?.apiKeyStatusLabel)
        assertNull(secretStore.readForExecution("gemini"))

        // Save new key then delete whole profile -> key deleted and consent revoked.
        controller.saveProfile(renamed, resolveApiKeyEditAction("AIzaSyDeleteMe0000", false))
        consentStore.grant(
            ConsentRecord("gemini", "gemini-2.5-flash", cfg1.endpoint.identityHash, controller.credentialMarker("gemini")),
        )
        controller.deleteProfile("gemini")
        assertNull(controller.activeCardState())
        assertNull(controller.currentConfig())
        assertNull(secretStore.readForExecution("gemini"))
        assertNull(consentStore.record())
    }

    @Test
    fun runtimePingAndModelFetchResolveSavedOrTransientKeysAndScrubErrors() {
        val secretBackend = FakeSecretBackend()
        val cipher = FakeSecretCipher()
        val secretStore = AndroidSecretKeyStore(secretBackend, cipher)
        val savedKey = "sk-saved-runtime-key-1234"
        secretStore.put("openai", savedKey)

        val persistence = FakeConfigPersistence()
        val configStore = CloudConfigStore(persistence)
        val profile = CloudProviderProfile(
            id = "openai",
            displayName = "OpenAI",
            type = CloudProviderType.OPENAI,
            endpoint = CloudProviderType.OPENAI.defaultEndpoint,
            modelId = "gpt-4o-mini",
        )
        configStore.save(profile.toCloudConfig().getOrThrow())

        val transport = FakeTransport(
            getHandler = { _, _ ->
                CloudHttpResponse(
                    200,
                    """{"data":[{"id":"gpt-4o-mini"},{"id":"text-embedding-3-small"},{"id":"gpt-4.1"},{"id":"tts-1"}]}"""
                        .toByteArray(),
                )
            },
        )
        val factory = CloudBookDispatchFactory(
            configProvider = configStore::load,
            secretKeyStore = secretStore,
            legacyCredentialStore = null,
            consentStore = FakeConsentStore(),
            modeStore = FakeAppModeStore(),
            transport = transport,
            requestStoreProvider = { error("not needed in ping/models test") },
            baselineProvider = { null },
        )

        // Blank draft resolves saved key from SecretKeyStore on runtime path.
        val modelsSaved = factory.fetchModels(
            providerId = "openai",
            endpoint = CloudProviderType.OPENAI.defaultEndpoint,
            transientDraftKey = "".toCharArray(),
            clearKeyRequested = false,
        )
        assertEquals(
            ModelFetchResult.Success(listOf("gpt-4.1", "gpt-4o-mini")),
            modelsSaved,
        )
        assertEquals("Bearer $savedKey", transport.getHeaders.last()["Authorization"])

        // Non-blank transient draft uses draft key WITHOUT persisting it.
        val transientDraft = "sk-transient-draft-9999".toCharArray()
        val modelsDraft = factory.fetchModels(
            providerId = "openai",
            endpoint = CloudProviderType.OPENAI.defaultEndpoint,
            transientDraftKey = transientDraft,
            clearKeyRequested = false,
        )
        assertTrue(modelsDraft is ModelFetchResult.Success)
        assertTrue(transientDraft.all { it == '\u0000' })
        assertEquals("Bearer sk-transient-draft-9999", transport.getHeaders.last()["Authorization"])
        // Saved key unchanged!
        assertEquals(savedKey, String(secretStore.readForExecution("openai")!!))

        // clearKeyRequested with blank draft does NOT leak saved key into network call.
        val modelsCleared = factory.fetchModels(
            providerId = "openai",
            endpoint = CloudProviderType.OPENAI.defaultEndpoint,
            transientDraftKey = null,
            clearKeyRequested = true,
        )
        assertEquals(ModelFetchResult.MissingCredentials, modelsCleared)

        // Ping resolves saved key & scrubs secrets/query params from errors.
        val pingOk = factory.ping(profile)
        assertTrue(pingOk is ConnectionCheckResult.Success)
        assertEquals("Bearer $savedKey", transport.postRequests.last().headers["Authorization"])

        val scrubbedToString = transport.postRequests.last().toString()
        assertFalse(scrubbedToString.contains(savedKey))

        val secretUrl = "https://generativelanguage.googleapis.com/v1beta/models?key=AIzaSyLeakTest123456&alt=json"
        val scrubbed = SecretScrubber.scrub(
            "GET $secretUrl failed with Bearer sk-leak-abcdef123456",
        )
        assertFalse(scrubbed.contains("AIzaSyLeakTest123456"))
        assertFalse(scrubbed.contains("sk-leak-abcdef123456"))
        assertTrue(scrubbed.contains("?[REDACTED]"))
        assertTrue(scrubbed.contains("Bearer [REDACTED]"))
    }

    private class FakeLegacyPersistence : CredentialPersistence {
        var durable = PersistedCredential(1, null, null, null, 0L)
        override fun read(): PersistedCredential = durable
        override fun commit(next: PersistedCredential): Boolean {
            durable = next
            return true
        }
    }

    private class FakeLegacyCipher : CredentialCipher {
        var aliasPresent = false
        private val key = SecretKeySpec(ByteArray(32) { (it + 3).toByte() }, "AES")
        override fun aliasExists(): Boolean = aliasPresent
        override fun deleteAlias(): Boolean {
            aliasPresent = false
            return true
        }

        override fun encrypt(plaintext: ByteArray): EncryptedCredential {
            aliasPresent = true
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return EncryptedCredential(cipher.doFinal(plaintext), iv)
        }

        override fun decrypt(ciphertext: ByteArray, iv: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(ciphertext)
        }
    }

    @Test
    fun legacyMigrationIsNonDestructiveExactMarkerAndNoResurrection() {
        val legacyPersistence = FakeLegacyPersistence().apply {
            durable = PersistedCredential(1, CredentialStore.STATE_ABSENT, null, null, 6L)
        }
        val legacyStore = CredentialStore(legacyPersistence, FakeLegacyCipher())
        assertEquals(CredentialOperationResult.SUCCESS, legacyStore.store("sk-legacy-secret-7777".toCharArray()))
        assertEquals(7L, legacyStore.marker())

        val secretBackend = FakeSecretBackend()
        val secretStore = AndroidSecretKeyStore(secretBackend, FakeSecretCipher()) { 99_000L }

        // Even if marker already existed at 7L, migrated entry must keep exact 7L without +1 drift.
        secretBackend.longs[SecretKeyStore.markerStorageKey("openai")] = 7L

        assertTrue(secretStore.migrateLegacyIfNeeded("openai", legacyStore))
        assertEquals(7L, secretStore.marker("openai"))
        assertEquals("sk-legacy-secret-7777", String(secretStore.readForExecution("openai")!!))
        assertEquals("\u2022\u2022\u2022\u20227777", secretStore.getMeta("openai").maskedPreview)

        // Legacy CredentialStore remains intact so rollbacks never lose the secret.
        assertEquals(CredentialState.ACTIVE, legacyStore.status().state)
        val stillReadable = legacyStore.retrieve() as CredentialRetrieval.Available
        assertEquals("sk-legacy-secret-7777", String(stillReadable.secret))

        // After explicit delete, subsequent migration must NOT resurrect the deleted key.
        secretStore.delete("openai")
        assertNull(secretStore.readForExecution("openai"))
        assertFalse(secretStore.migrateLegacyIfNeeded("openai", legacyStore))
        assertNull(secretStore.readForExecution("openai"))
        assertEquals(CredentialState.ACTIVE, legacyStore.status().state)
    }

    @Test
    fun legacyMigrationAndFactoryCallsNeverThrowOnCipherFailure() {
        val legacyStore = CredentialStore(FakeLegacyPersistence(), FakeLegacyCipher())
        assertEquals(CredentialOperationResult.SUCCESS, legacyStore.store("AIzaSyLegacyFailTest8888".toCharArray()))

        val failingCipher = FakeSecretCipher().apply { encryptFailure = true }
        val secretStore = AndroidSecretKeyStore(FakeSecretBackend(), failingCipher)
        assertFalse(secretStore.migrateLegacyIfNeeded("gemini", legacyStore))
        assertFalse(secretStore.getMeta("gemini").isConfigured)
        assertEquals(CredentialState.ACTIVE, legacyStore.status().state)

        val configPersistence = FakeConfigPersistence()
        val configStore = CloudConfigStore(configPersistence)
        val profile = CloudProviderProfile(
            id = "gemini",
            displayName = "Gemini",
            type = CloudProviderType.GEMINI,
            endpoint = CloudProviderType.GEMINI.defaultEndpoint,
            modelId = "gemini-2.5-flash",
        )
        configStore.save(profile.toCloudConfig().getOrThrow())

        val factory = CloudBookDispatchFactory(
            configProvider = configStore::load,
            secretKeyStore = secretStore,
            legacyCredentialStore = legacyStore,
            consentStore = FakeConsentStore(),
            modeStore = FakeAppModeStore(),
            transport = FakeTransport(),
            requestStoreProvider = { error("not used") },
            baselineProvider = { null },
        )
        assertEquals(ConnectionCheckResult.NotConfigured, factory.ping(profile))
        assertEquals(
            ModelFetchResult.MissingCredentials,
            factory.fetchModels("gemini", CloudProviderType.GEMINI.defaultEndpoint),
        )
    }

    @Test
    fun settingsControllerDefersMigrationOffConstructorAndProfilesCall() {
        val legacyStore = CredentialStore(FakeLegacyPersistence(), FakeLegacyCipher())
        assertEquals(CredentialOperationResult.SUCCESS, legacyStore.store("AIzaSyDeferMigrate4321".toCharArray()))
        val legacyMarker = legacyStore.marker()

        val configStore = CloudConfigStore(FakeConfigPersistence())
        configStore.save(
            CloudConfig(
                ProviderId("gemini"),
                ModelId("gemini-2.5-flash"),
                NormalizedEndpoint.normalize(CloudProviderType.GEMINI.defaultEndpoint).getOrThrow(),
            ),
        )
        val profileStore = CloudProfileStore(FakeProfileBackend())
        val secretStore = AndroidSecretKeyStore(FakeSecretBackend(), FakeSecretCipher())
        val consentStore = FakeConsentStore()

        val controller = CloudSettingsController(
            configStore = configStore,
            profileStore = profileStore,
            secretKeyStore = secretStore,
            consentStore = consentStore,
            legacyCredentialStore = legacyStore,
        )
        // Construction & profiles() must NOT migrate synchronously on main thread.
        assertFalse(secretStore.getMeta("gemini").isConfigured)
        val beforeCards = controller.profiles()
        assertEquals(1, beforeCards.size)
        assertFalse(beforeCards.single().secretMeta.isConfigured)
        assertEquals(0L, controller.credentialMarker("gemini"))

        // Explicit IO migration populates key + exact marker + profile.
        assertTrue(controller.migrateLegacyIfNeeded())
        val afterCards = controller.profiles()
        assertEquals("API Key saved (\u2022\u2022\u2022\u20224321)", afterCards.single().apiKeyStatusLabel)
        assertEquals(legacyMarker, controller.credentialMarker("gemini"))
        assertEquals(CredentialState.ACTIVE, legacyStore.status().state)
    }
}
