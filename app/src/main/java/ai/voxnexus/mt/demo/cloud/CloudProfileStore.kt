package ai.voxnexus.mt.demo.cloud

import android.content.Context
import android.content.SharedPreferences
import java.util.Base64
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal interface ProfileStorageBackend {
    fun getString(key: String): String?
    fun commit(puts: Map<String, String?>): Boolean
}

internal class SharedPreferencesProfileStorageBackend(
    private val prefs: SharedPreferences,
) : ProfileStorageBackend {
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
 * Pure-Kotlin non-secret profile store for multi-provider setups.
 * Profiles are keyed by immutable [CloudProviderProfile.id] so renaming
 * [CloudProviderProfile.displayName] preserves keys stored in [SecretKeyStore].
 */
class CloudProfileStore internal constructor(
    private val backend: ProfileStorageBackend,
) {
    constructor(context: Context) : this(
        SharedPreferencesProfileStorageBackend(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    private val gate = ReentrantLock()

    fun loadProfiles(): List<CloudProviderProfile> = gate.withLock {
        val raw = backend.getString(KEY_PROFILES) ?: return emptyList()
        raw.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull(::decodeProfile)
            .distinctBy { it.id }
            .toList()
    }

    fun activeProfileId(): String? = gate.withLock {
        backend.getString(KEY_ACTIVE_ID)?.takeIf { it.isNotBlank() }
    }

    fun activeProfile(fallbackConfig: CloudConfig? = null): CloudProviderProfile? = gate.withLock {
        val profiles = loadProfilesLocked()
        if (profiles.isEmpty()) {
            return fallbackConfig?.let(::synthesizeFromConfig)
        }
        val activeId = backend.getString(KEY_ACTIVE_ID)
        profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    fun saveProfile(
        profile: CloudProviderProfile,
        makeActive: Boolean = true,
    ): Boolean = gate.withLock {
        val cleanId = profile.id.trim()
        val normalized = profile.copy(
            id = cleanId,
            displayName = profile.displayName.trim(),
            endpoint = profile.endpoint.trim(),
            modelId = profile.modelId.trim(),
        )
        val existing = loadProfilesLocked()
        val updated = if (existing.any { it.id == cleanId }) {
            existing.map { if (it.id == cleanId) normalized else it }
        } else {
            existing + normalized
        }
        val nextActive = if (makeActive || backend.getString(KEY_ACTIVE_ID).isNullOrBlank()) {
            cleanId
        } else {
            backend.getString(KEY_ACTIVE_ID)
        }
        persistLocked(updated, nextActive)
    }

    fun setActiveProfile(profileId: String): Boolean = gate.withLock {
        val existing = loadProfilesLocked()
        if (existing.none { it.id == profileId }) return false
        persistLocked(existing, profileId)
    }

    fun deleteProfile(profileId: String): CloudProviderProfile? = gate.withLock {
        val existing = loadProfilesLocked()
        val remaining = existing.filterNot { it.id == profileId }
        val currentActive = backend.getString(KEY_ACTIVE_ID)
        val nextActive = when {
            remaining.isEmpty() -> null
            currentActive == profileId || remaining.none { it.id == currentActive } -> remaining.first().id
            else -> currentActive
        }
        persistLocked(remaining, nextActive)
        remaining.firstOrNull { it.id == nextActive }
    }

    fun nextProfileId(type: CloudProviderType): String = gate.withLock {
        val existingIds = loadProfilesLocked().mapTo(mutableSetOf()) { it.id }
        val base = type.defaultProviderId
        if (base !in existingIds) return base
        var suffix = 2
        while ("${base}_$suffix" in existingIds) {
            suffix++
        }
        return "${base}_$suffix"
    }

    private fun loadProfilesLocked(): List<CloudProviderProfile> {
        val raw = backend.getString(KEY_PROFILES) ?: return emptyList()
        return raw.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull(::decodeProfile)
            .distinctBy { it.id }
            .toList()
    }

    private fun persistLocked(
        profiles: List<CloudProviderProfile>,
        activeId: String?,
    ): Boolean {
        val serialized = profiles.joinToString("\n", transform = ::encodeProfile)
        return backend.commit(
            mapOf(
                KEY_PROFILES to serialized.ifEmpty { null },
                KEY_ACTIVE_ID to activeId,
            ),
        )
    }

    private fun synthesizeFromConfig(config: CloudConfig): CloudProviderProfile {
        val inferredType = CloudProviderType.inferFrom(
            providerId = config.providerId.value,
            endpoint = config.endpoint.value,
        )
        val display = if (inferredType != CloudProviderType.CUSTOM &&
            config.providerId.value == inferredType.defaultProviderId
        ) {
            inferredType.defaultDisplayName
        } else {
            config.providerId.value
        }
        return CloudProviderProfile(
            id = config.providerId.value,
            displayName = display,
            type = inferredType,
            endpoint = config.endpoint.value,
            modelId = config.modelId.value,
        )
    }

    private fun encodeProfile(profile: CloudProviderProfile): String = listOf(
        "v1",
        encodeB64(profile.id),
        encodeB64(profile.displayName),
        profile.type.name,
        encodeB64(profile.endpoint),
        encodeB64(profile.modelId),
    ).joinToString("|")

    private fun decodeProfile(line: String): CloudProviderProfile? {
        val parts = line.split('|')
        if (parts.size != 6 || parts[0] != "v1") return null
        val id = decodeB64(parts[1]) ?: return null
        val displayName = decodeB64(parts[2]) ?: return null
        val type = CloudProviderType.entries.firstOrNull { it.name == parts[3] } ?: return null
        val endpoint = decodeB64(parts[4]) ?: return null
        val modelId = decodeB64(parts[5]) ?: return null
        return CloudProviderProfile(
            id = id,
            displayName = displayName,
            type = type,
            endpoint = endpoint,
            modelId = modelId,
        )
    }

    private fun encodeB64(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun decodeB64(encoded: String): String? = runCatching {
        String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
    }.getOrNull()

    companion object {
        internal const val PREFS_NAME = "skimlingo_cloud_profiles"
        private const val KEY_PROFILES = "profiles_v1"
        private const val KEY_ACTIVE_ID = "active_profile_id"
    }
}
