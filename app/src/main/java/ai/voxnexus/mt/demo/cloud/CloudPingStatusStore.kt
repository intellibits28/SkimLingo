package ai.voxnexus.mt.demo.cloud

import android.content.Context
import android.content.SharedPreferences
import java.util.Base64
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal interface PingStorageBackend {
    fun getString(key: String): String?
    fun commit(puts: Map<String, String?>): Boolean
}

internal class SharedPreferencesPingStorageBackend(
    private val prefs: SharedPreferences,
) : PingStorageBackend {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun commit(puts: Map<String, String?>): Boolean {
        val editor = prefs.edit()
        for ((key, value) in puts) {
            if (value == null) editor.remove(key) else editor.putString(key, value)
        }
        return editor.commit()
    }
}

/**
 * Non-secret last-ping measurement metadata bound to an immutable provider
 * target fingerprint ([providerId], [endpointHash], [modelId],
 * [credentialMarker]). Contains zero API keys and zero raw endpoint URLs.
 */
data class LastPingRecord(
    val providerId: String,
    val endpointHash: String,
    val modelId: String,
    val credentialMarker: Long,
    val latencyMs: Long,
    val checkedAtEpochMs: Long,
)

/**
 * Pure-Kotlin persistence for the last explicit `Test connection` / `Ping`
 * latency per [CloudProviderProfile.id]. Backed by MODE_PRIVATE preferences
 * under `android:allowBackup="false"`. Never performs network calls.
 */
class CloudPingStatusStore internal constructor(
    private val backend: PingStorageBackend,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    constructor(context: Context) : this(
        SharedPreferencesPingStorageBackend(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val gate = ReentrantLock()

    fun recordSuccess(
        profile: CloudProviderProfile,
        credentialMarker: Long,
        latencyMs: Long,
    ): LastPingRecord? = gate.withLock {
        if (latencyMs < 0L) return null
        val cloudConfig = profile.toCloudConfig().getOrNull() ?: return null
        val record = LastPingRecord(
            providerId = cloudConfig.providerId.value,
            endpointHash = cloudConfig.endpoint.identityHash,
            modelId = cloudConfig.modelId.value,
            credentialMarker = credentialMarker,
            latencyMs = latencyMs,
            checkedAtEpochMs = nowEpochMs().coerceAtLeast(0L),
        )
        val encoded = encode(record)
        return if (backend.commit(mapOf(keyFor(record.providerId) to encoded))) {
            record
        } else {
            null
        }
    }

    fun readIfValid(
        profile: CloudProviderProfile,
        credentialMarker: Long,
        isKeyConfigured: Boolean = true,
    ): LastPingRecord? = gate.withLock {
        if (!isKeyConfigured) return null
        val cloudConfig = profile.toCloudConfig().getOrNull() ?: return null
        val raw = backend.getString(keyFor(cloudConfig.providerId.value)) ?: return null
        val decoded = decode(cloudConfig.providerId.value, raw) ?: return null
        if (decoded.latencyMs < 0L) return null
        if (decoded.endpointHash != cloudConfig.endpoint.identityHash) return null
        if (decoded.modelId != cloudConfig.modelId.value) return null
        if (decoded.credentialMarker != credentialMarker) return null
        decoded
    }

    fun clear(providerId: String): Boolean = gate.withLock {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return false
        backend.commit(mapOf(keyFor(cleanId) to null))
    }

    private fun keyFor(providerId: String): String = "$KEY_PREFIX$providerId"

    private fun encode(record: LastPingRecord): String = listOf(
        VERSION,
        record.endpointHash,
        Base64.getEncoder().encodeToString(record.modelId.toByteArray(Charsets.UTF_8)),
        record.credentialMarker.toString(),
        record.latencyMs.toString(),
        record.checkedAtEpochMs.toString(),
    ).joinToString("|")

    private fun decode(providerId: String, raw: String): LastPingRecord? {
        val parts = raw.split('|')
        if (parts.size != 6 || parts[0] != VERSION) return null
        val endpointHash = parts[1].takeIf { it.isNotBlank() } ?: return null
        val modelId = runCatching {
            String(Base64.getDecoder().decode(parts[2]), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val marker = parts[3].toLongOrNull() ?: return null
        val latencyMs = parts[4].toLongOrNull() ?: return null
        val checkedAt = parts[5].toLongOrNull() ?: return null
        if (latencyMs < 0L || checkedAt < 0L) return null
        return LastPingRecord(
            providerId = providerId,
            endpointHash = endpointHash,
            modelId = modelId,
            credentialMarker = marker,
            latencyMs = latencyMs,
            checkedAtEpochMs = checkedAt,
        )
    }

    companion object {
        internal const val PREFS_NAME = "skimlingo_cloud_ping_meta"
        private const val KEY_PREFIX = "provider_last_ping::"
        private const val VERSION = "v1"
    }
}
