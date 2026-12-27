package ai.voxnexus.mt.demo.cloud

import android.content.Context

/**
 * Cloud Settings controller managing non-secret provider profiles,
 * [SecretKeyStore] metadata/operations, and consent consistency.
 *
 * UI and ViewModels interact with credentials strictly through
 * [StoredSecretMeta] and [ApiKeyEditAction]; raw keys are never
 * returned or exposed in state here.
 */
class CloudSettingsController private constructor(
    private val loadConfig: () -> CloudConfigLoad,
    private val saveConfig: (CloudConfig) -> Boolean,
    private val clearConfig: () -> Boolean,
    private val credentialStatus: () -> CredentialStatus,
    private val storeCredential: (CharArray) -> CredentialOperationResult,
    private val deleteCredential: () -> CredentialOperationResult,
    private val profileStore: CloudProfileStore?,
    private val secretKeyStore: SecretKeyStore?,
    private val consentStore: ConsentStore?,
    private val legacyCredentialStore: CredentialStore?,
) {
    internal constructor(
        loadConfig: () -> CloudConfigLoad,
        saveConfig: (CloudConfig) -> Boolean,
        credentialStatus: () -> CredentialStatus,
        storeCredential: (CharArray) -> CredentialOperationResult,
        deleteCredential: () -> CredentialOperationResult,
    ) : this(
        loadConfig = loadConfig,
        saveConfig = saveConfig,
        clearConfig = { true },
        credentialStatus = credentialStatus,
        storeCredential = storeCredential,
        deleteCredential = deleteCredential,
        profileStore = null,
        secretKeyStore = null,
        consentStore = null,
        legacyCredentialStore = null,
    )

    internal constructor(
        configStore: CloudConfigStore,
        profileStore: CloudProfileStore,
        secretKeyStore: SecretKeyStore,
        consentStore: ConsentStore,
        legacyCredentialStore: CredentialStore? = null,
    ) : this(
        loadConfig = configStore::load,
        saveConfig = configStore::save,
        clearConfig = configStore::clear,
        credentialStatus = {
            val activeId = profileStore.activeProfile(
                (configStore.load() as? CloudConfigLoad.Loaded)?.config,
            )?.id
            val activeMeta = activeId?.let { secretKeyStore.getMeta(it) }
            val activeMarker = activeId?.let { secretKeyStore.marker(it) } ?: 0L
            CredentialStatus(
                state = if (activeMeta?.isConfigured == true) {
                    CredentialState.ACTIVE
                } else {
                    CredentialState.ABSENT
                },
                marker = activeMarker,
                recoveryRequired = false,
            )
        },
        storeCredential = { secret ->
            val activeId = profileStore.activeProfile(
                (configStore.load() as? CloudConfigLoad.Loaded)?.config,
            )?.id
            if (activeId.isNullOrBlank()) {
                CredentialOperationResult.NO_CREDENTIAL
            } else {
                val raw = String(secret).trim()
                if (raw.isEmpty()) {
                    CredentialOperationResult.INVALID_INPUT
                } else {
                    runCatching { secretKeyStore.put(activeId, raw) }
                        .fold(
                            onSuccess = { CredentialOperationResult.SUCCESS },
                            onFailure = { CredentialOperationResult.UNAVAILABLE },
                        )
                }
            }
        },
        deleteCredential = {
            val activeId = profileStore.activeProfile(
                (configStore.load() as? CloudConfigLoad.Loaded)?.config,
            )?.id
            if (activeId.isNullOrBlank()) {
                CredentialOperationResult.NO_CREDENTIAL
            } else {
                secretKeyStore.delete(activeId)
                CredentialOperationResult.SUCCESS
            }
        },
        profileStore = profileStore,
        secretKeyStore = secretKeyStore,
        consentStore = consentStore,
        legacyCredentialStore = legacyCredentialStore,
    )

    constructor(context: Context) : this(
        configStore = CloudConfigStore(context.applicationContext),
        profileStore = CloudProfileStore(context.applicationContext),
        secretKeyStore = AndroidSecretKeyStore(context.applicationContext),
        consentStore = SharedPreferencesConsentStore(context.applicationContext),
        legacyCredentialStore = CredentialStore(context.applicationContext),
    )

    fun currentConfig(): CloudConfig? =
        (loadConfig() as? CloudConfigLoad.Loaded)?.config

    fun setupState(): CloudSetupState =
        CloudSetup.state(loadConfig(), credentialStatus().state)

    fun hasKey(): Boolean =
        credentialStatus().state == CredentialState.ACTIVE

    /** Validates through WP-01 types; invalid input saves nothing. */
    fun saveSettings(
        providerId: String,
        modelId: String,
        endpoint: String,
    ): Result<Unit> {
        val config = try {
            CloudConfig(
                providerId = ProviderId(providerId.trim()),
                modelId = ModelId(modelId.trim()),
                endpoint = NormalizedEndpoint.normalize(endpoint.trim())
                    .getOrThrow(),
            )
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return if (saveConfig(config)) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("config save failed"))
        }
    }

    /** Replace-only key entry; the secret is wiped after storing. */
    fun replaceKey(secret: CharArray): CredentialOperationResult {
        try {
            return storeCredential(secret)
        } finally {
            secret.fill('\u0000')
        }
    }

    fun deleteKey(): CredentialOperationResult = deleteCredential()

    fun profiles(): List<ProviderCardUiState> {
        val pStore = profileStore ?: return emptyList()
        val kStore = secretKeyStore ?: return emptyList()
        val savedProfiles = pStore.loadProfiles()
        val activeId = pStore.activeProfileId()
        val effectiveProfiles = if (savedProfiles.isEmpty()) {
            listOfNotNull(pStore.activeProfile(currentConfig()))
        } else {
            savedProfiles
        }
        return effectiveProfiles.mapIndexed { index, profile ->
            val isActive = if (activeId != null) profile.id == activeId else index == 0
            ProviderCardUiState(
                profile = profile,
                secretMeta = kStore.getMeta(profile.id),
                isActive = isActive,
            )
        }
    }

    fun activeCardState(): ProviderCardUiState? =
        profiles().firstOrNull { it.isActive } ?: profiles().firstOrNull()

    fun secretMeta(providerId: String): StoredSecretMeta =
        secretKeyStore?.getMeta(providerId) ?: StoredSecretMeta.unconfigured()

    fun credentialMarker(providerId: String? = null): Long {
        val kStore = secretKeyStore
        if (kStore != null) {
            val id = providerId ?: activeCardState()?.profile?.id ?: currentConfig()?.providerId?.value
            if (!id.isNullOrBlank()) return kStore.marker(id)
        }
        return credentialStatus().marker
    }

    fun newProfileTemplate(type: CloudProviderType): CloudProviderProfile {
        val nextId = profileStore?.nextProfileId(type) ?: type.defaultProviderId
        return CloudProviderProfile(
            id = nextId,
            displayName = type.defaultDisplayName,
            type = type,
            endpoint = type.defaultEndpoint,
            modelId = "",
        )
    }

    /**
     * Validates [profile], then persists profile, active [CloudConfig],
     * and [apiKeyAction] on Save only. Validation failures leave storage
     * untouched.
     */
    fun saveProfile(
        profile: CloudProviderProfile,
        apiKeyAction: ApiKeyEditAction,
        makeActive: Boolean = true,
    ): Result<ProviderCardUiState> {
        val pStore = profileStore
            ?: return Result.failure(IllegalStateException("Profile store unavailable."))
        val kStore = secretKeyStore
            ?: return Result.failure(IllegalStateException("Secret store unavailable."))
        val cloudConfig = profile.toCloudConfig().getOrElse { err ->
            return Result.failure(
                IllegalArgumentException(
                    SecretScrubber.scrub(err.message ?: "Invalid provider configuration."),
                ),
            )
        }
        val normalizedProfile = profile.copy(
            id = cloudConfig.providerId.value,
            displayName = profile.displayName.trim(),
            endpoint = cloudConfig.endpoint.value,
            modelId = cloudConfig.modelId.value,
        )
        if (!pStore.saveProfile(normalizedProfile, makeActive = makeActive)) {
            return Result.failure(IllegalStateException("Failed to save provider profile."))
        }
        val shouldSyncActiveConfig = makeActive ||
            pStore.activeProfileId() == normalizedProfile.id ||
            currentConfig() == null
        if (shouldSyncActiveConfig && !saveConfig(cloudConfig)) {
            return Result.failure(IllegalStateException("Failed to save Cloud configuration."))
        }
        when (apiKeyAction) {
            ApiKeyEditAction.KeepExisting -> Unit
            ApiKeyEditAction.Clear -> kStore.delete(normalizedProfile.id)
            is ApiKeyEditAction.Replace -> {
                val clean = apiKeyAction.rawKey.trim()
                if (clean.isEmpty()) {
                    return Result.failure(IllegalArgumentException("API key must not be blank."))
                }
                kStore.put(normalizedProfile.id, clean)
            }
        }
        val activeAfter = pStore.activeProfileId() == normalizedProfile.id
        return Result.success(
            ProviderCardUiState(
                profile = normalizedProfile,
                secretMeta = kStore.getMeta(normalizedProfile.id),
                isActive = activeAfter,
            ),
        )
    }

    fun selectActiveProfile(profileId: String): Result<ProviderCardUiState> {
        val pStore = profileStore
            ?: return Result.failure(IllegalStateException("Profile store unavailable."))
        val kStore = secretKeyStore
            ?: return Result.failure(IllegalStateException("Secret store unavailable."))
        val target = pStore.loadProfiles().firstOrNull { it.id == profileId }
            ?: return Result.failure(IllegalArgumentException("Unknown provider profile."))
        val cloudConfig = target.toCloudConfig().getOrElse { err ->
            return Result.failure(
                IllegalArgumentException(
                    SecretScrubber.scrub(err.message ?: "Invalid provider configuration."),
                ),
            )
        }
        if (!pStore.setActiveProfile(target.id) || !saveConfig(cloudConfig)) {
            return Result.failure(IllegalStateException("Failed to activate provider profile."))
        }
        return Result.success(
            ProviderCardUiState(
                profile = target,
                secretMeta = kStore.getMeta(target.id),
                isActive = true,
            ),
        )
    }

    fun deleteProfile(profileId: String): Result<Unit> {
        val pStore = profileStore
            ?: return Result.failure(IllegalStateException("Profile store unavailable."))
        val kStore = secretKeyStore
            ?: return Result.failure(IllegalStateException("Secret store unavailable."))
        kStore.delete(profileId)
        val remainingActive = pStore.deleteProfile(profileId)
        if (consentStore?.record()?.providerId == profileId) {
            consentStore.revoke()
        }
        if (remainingActive != null) {
            remainingActive.toCloudConfig().getOrNull()?.let { saveConfig(it) }
                ?: clearConfig()
        } else {
            clearConfig()
        }
        return Result.success(Unit)
    }

    /**
     * Migrates any legacy WP-02 [CredentialStore] secret for the active
     * profile without deleting legacy storage or blocking callers. Call from
     * an IO dispatcher (never UI composition / main thread).
     */
    fun migrateLegacyIfNeeded(): Boolean = runCatching {
        val kStore = secretKeyStore as? AndroidSecretKeyStore ?: return@runCatching false
        val legacy = legacyCredentialStore ?: return@runCatching false
        val loadedConfig = currentConfig()
        val pStore = profileStore
        val targetProfile = pStore?.activeProfile(loadedConfig) ?: return@runCatching false
        val migrated = kStore.migrateLegacyIfNeeded(targetProfile.id, legacy)
        var profileSeeded = false
        if (pStore.loadProfiles().isEmpty()) {
            profileSeeded = pStore.saveProfile(targetProfile, makeActive = true)
        }
        migrated || profileSeeded
    }.getOrDefault(false)
}
