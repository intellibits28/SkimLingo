package ai.voxnexus.mt.demo.cloud

import android.content.Context

/**
 * WP-09 remembered consent (P-09, H1/H2 ratified 2026-12-24):
 * per provider + model + endpoint + WP-02 key marker; any mismatch
 * invalidates; no time expiry; revocation immediate. Gate API for
 * WP-06/WP-07 dispatch call sites: no consent, no dispatch.
 */
data class ConsentRecord(
    val providerId: String,
    val modelId: String,
    val endpointHash: String,
    val credentialMarker: Long,
)

interface ConsentStore {
    fun record(): ConsentRecord?
    fun grant(record: ConsentRecord)
    fun revoke()

    fun isConsented(
        config: CloudConfig,
        credentialMarker: Long,
    ): Boolean {
        val current = record() ?: return false
        return current.providerId == config.providerId.value &&
            current.modelId == config.modelId.value &&
            current.endpointHash == config.endpoint.identityHash &&
            current.credentialMarker == credentialMarker
    }
}

class SharedPreferencesConsentStore(context: Context) : ConsentStore {
    private val prefs = context.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun record(): ConsentRecord? {
        val provider = prefs.getString(KEY_PROVIDER, null) ?: return null
        val model = prefs.getString(KEY_MODEL, null) ?: return null
        val endpointHash = prefs.getString(KEY_ENDPOINT, null)
            ?: return null
        if (!prefs.contains(KEY_MARKER)) return null
        return ConsentRecord(
            provider,
            model,
            endpointHash,
            prefs.getLong(KEY_MARKER, 0L),
        )
    }

    override fun grant(record: ConsentRecord) {
        prefs.edit()
            .putString(KEY_PROVIDER, record.providerId)
            .putString(KEY_MODEL, record.modelId)
            .putString(KEY_ENDPOINT, record.endpointHash)
            .putLong(KEY_MARKER, record.credentialMarker)
            .apply()
    }

    override fun revoke() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS_NAME = "skimlingo_cloud_consent"
        const val KEY_PROVIDER = "provider"
        const val KEY_MODEL = "model"
        const val KEY_ENDPOINT = "endpoint_hash"
        const val KEY_MARKER = "credential_marker"
    }
}
