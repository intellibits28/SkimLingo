package ai.voxnexus.mt.demo.cloud

import android.content.Context

/**
 * WP-08 Cloud Settings binding (F3/F8). Stores configuration via
 * WP-01 validation + WP-02 stores; API key is masked, replace/delete
 * only, never displayed back or logged. No consent, no Test
 * Connection, no usage, no recovery UX (WP-09); no network call.
 */
class CloudSettingsController internal constructor(
    private val loadConfig: () -> CloudConfigLoad,
    private val saveConfig: (CloudConfig) -> Boolean,
    private val credentialStatus: () -> CredentialStatus,
    private val storeCredential: (CharArray) -> CredentialOperationResult,
    private val deleteCredential: () -> CredentialOperationResult,
) {
    constructor(context: Context) : this(
        loadConfig = CloudConfigStore(context)::load,
        saveConfig = CloudConfigStore(context)::save,
        credentialStatus = CredentialStore(context)::status,
        storeCredential = CredentialStore(context)::store,
        deleteCredential = CredentialStore(context)::delete,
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
}
