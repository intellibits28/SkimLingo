package ai.voxnexus.mt.demo.cloud

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * WP-02 non-secret Cloud configuration storage. Persists exactly the
 * WP-01 [CloudConfig] snapshot fields plus a storage schema version, in
 * a private store separate from the credential secret (D-12). Loading
 * re-validates through WP-01 types; corrupt, partial, or
 * unknown-schema state is an explicit error -- never silently repaired,
 * defaulted, or replaced by Local settings. No default provider,
 * model, or endpoint exists (WP-01 Owner Decision B).
 */

sealed interface CloudConfigLoad {
    data object NotConfigured : CloudConfigLoad
    data class Loaded(val config: CloudConfig) : CloudConfigLoad
    data object Corrupt : CloudConfigLoad
}

internal data class PersistedCloudConfig(
    val schema: Int?,
    val providerId: String?,
    val modelId: String?,
    val endpoint: String?,
)

internal interface CloudConfigPersistence {
    fun read(): PersistedCloudConfig
    fun commit(next: PersistedCloudConfig?): Boolean
}

class CloudConfigStore internal constructor(
    private val persistence: CloudConfigPersistence,
) {
    constructor(context: Context) : this(
        SharedPreferencesCloudConfigPersistence(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val gate = ReentrantLock()

    fun load(): CloudConfigLoad = gate.withLock {
        val stored = persistence.read()
        val anyPresent = stored.schema != null || stored.providerId != null ||
            stored.modelId != null || stored.endpoint != null
        if (!anyPresent) return CloudConfigLoad.NotConfigured
        if (stored.schema != SCHEMA_VERSION) return CloudConfigLoad.Corrupt
        val provider = stored.providerId ?: return CloudConfigLoad.Corrupt
        val model = stored.modelId ?: return CloudConfigLoad.Corrupt
        val endpoint = stored.endpoint ?: return CloudConfigLoad.Corrupt
        try {
            val normalized = NormalizedEndpoint.normalize(endpoint).getOrNull()
                ?: return CloudConfigLoad.Corrupt
            // Stored endpoint must already be in normalized form.
            if (normalized.value != endpoint) return CloudConfigLoad.Corrupt
            CloudConfigLoad.Loaded(
                CloudConfig(ProviderId(provider), ModelId(model), normalized),
            )
        } catch (e: IllegalArgumentException) {
            CloudConfigLoad.Corrupt
        }
    }

    /** Persists the snapshot atomically. Config-only change: marker +0. */
    fun save(config: CloudConfig): Boolean = gate.withLock {
        persistence.commit(
            PersistedCloudConfig(
                schema = SCHEMA_VERSION,
                providerId = config.providerId.value,
                modelId = config.modelId.value,
                endpoint = config.endpoint.value,
            ),
        )
    }

    fun clear(): Boolean = gate.withLock { persistence.commit(null) }

    companion object {
        internal const val PREFS_NAME = "skimlingo_cloud_config"
        internal const val SCHEMA_VERSION = 1
    }
}

internal class SharedPreferencesCloudConfigPersistence(
    private val prefs: SharedPreferences,
) : CloudConfigPersistence {
    override fun read(): PersistedCloudConfig = PersistedCloudConfig(
        schema = if (prefs.contains(KEY_SCHEMA)) prefs.getInt(KEY_SCHEMA, -1) else null,
        providerId = prefs.getString(KEY_PROVIDER, null),
        modelId = prefs.getString(KEY_MODEL, null),
        endpoint = prefs.getString(KEY_ENDPOINT, null),
    )

    override fun commit(next: PersistedCloudConfig?): Boolean {
        val editor = prefs.edit()
        if (next == null) {
            editor.remove(KEY_SCHEMA)
                .remove(KEY_PROVIDER)
                .remove(KEY_MODEL)
                .remove(KEY_ENDPOINT)
        } else {
            editor.putInt(KEY_SCHEMA, next.schema ?: CloudConfigStore.SCHEMA_VERSION)
                .putString(KEY_PROVIDER, next.providerId)
                .putString(KEY_MODEL, next.modelId)
                .putString(KEY_ENDPOINT, next.endpoint)
        }
        return editor.commit()
    }

    private companion object {
        const val KEY_SCHEMA = "schema"
        const val KEY_PROVIDER = "provider_id"
        const val KEY_MODEL = "model_id"
        const val KEY_ENDPOINT = "endpoint"
    }
}
