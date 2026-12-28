package ai.voxnexus.mt.demo.cloud

import java.net.URI

/**
 * Ronin-aligned Cloud provider, credential metadata, edit action,
 * and error-scrubbing contracts. Pure Kotlin/JVM; no raw API keys
 * are held in UI state or logged anywhere here.
 */
enum class CloudProviderType(
    val defaultDisplayName: String,
    val defaultProviderId: String,
    val defaultEndpoint: String,
) {
    GEMINI(
        defaultDisplayName = "Gemini",
        defaultProviderId = "gemini",
        defaultEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/",
    ),
    OPENAI(
        defaultDisplayName = "OpenAI",
        defaultProviderId = "openai",
        defaultEndpoint = "https://api.openai.com/v1/",
    ),
    OPENROUTER(
        defaultDisplayName = "OpenRouter",
        defaultProviderId = "openrouter",
        defaultEndpoint = "https://openrouter.ai/api/v1/",
    ),
    CUSTOM(
        defaultDisplayName = "Custom",
        defaultProviderId = "custom",
        defaultEndpoint = "",
    );

    fun isEndpointCompatible(normalizedEndpoint: NormalizedEndpoint): Boolean {
        val host = extractHost(normalizedEndpoint.value) ?: return false
        return when (this) {
            CUSTOM -> true
            GEMINI -> host == GEMINI_HOST
            OPENAI -> host == OPENAI_HOST
            OPENROUTER -> host == OPENROUTER_HOST
        }
    }

    companion object {
        private const val GEMINI_HOST = "generativelanguage.googleapis.com"
        private const val OPENAI_HOST = "api.openai.com"
        private const val OPENROUTER_HOST = "openrouter.ai"

        fun fromProviderId(id: String): CloudProviderType {
            val normalized = id.trim().lowercase()
            return when {
                normalized == GEMINI.defaultProviderId ||
                    normalized.startsWith("${GEMINI.defaultProviderId}_") -> GEMINI
                normalized == OPENAI.defaultProviderId ||
                    normalized.startsWith("${OPENAI.defaultProviderId}_") -> OPENAI
                normalized == OPENROUTER.defaultProviderId ||
                    normalized.startsWith("${OPENROUTER.defaultProviderId}_") -> OPENROUTER
                else -> CUSTOM
            }
        }

        fun inferFrom(providerId: String, endpoint: String): CloudProviderType {
            val host = extractHost(endpoint)
            return when (host) {
                GEMINI_HOST -> GEMINI
                OPENAI_HOST -> OPENAI
                OPENROUTER_HOST -> OPENROUTER
                else -> fromProviderId(providerId)
            }
        }

        private fun extractHost(endpoint: String): String? = runCatching {
            URI(endpoint.trim()).host?.lowercase()
        }.getOrNull()
    }
}

/**
 * Non-secret provider profile keyed by an immutable [id]. Renaming
 * [displayName] or updating [modelId]/[endpoint] preserves [id] so
 * secrets stored under `provider_api_key::$id` stay intact.
 */
data class CloudProviderProfile(
    val id: String,
    val displayName: String,
    val type: CloudProviderType,
    val endpoint: String,
    val modelId: String,
) {
    fun toCloudConfig(): Result<CloudConfig> {
        val cleanName = displayName.trim()
        if (cleanName.isBlank()) {
            return Result.failure(IllegalArgumentException("Provider name must not be blank."))
        }
        return runCatching {
            val pid = ProviderId(id.trim())
            val mid = ModelId(modelId.trim())
            val normalizedEndpoint = NormalizedEndpoint.normalize(endpoint.trim()).getOrThrow()
            require(type.isEndpointCompatible(normalizedEndpoint)) {
                "Endpoint does not match selected provider."
            }
            CloudConfig(pid, mid, normalizedEndpoint)
        }
    }
}

/** Non-secret credential metadata safe to render in Compose UI. */
data class StoredSecretMeta(
    val isConfigured: Boolean,
    val maskedPreview: String?,
    val updatedAtEpochMs: Long?,
) {
    companion object {
        fun unconfigured(): StoredSecretMeta = StoredSecretMeta(
            isConfigured = false,
            maskedPreview = null,
            updatedAtEpochMs = null,
        )
    }
}

/**
 * Masking contract: `"\u2022\u2022\u2022\u2022" + trimmed.takeLast(4)` only when length >= 12;
 * otherwise `"\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022"`.
 */
fun maskApiKey(rawKey: String): String {
    val trimmed = rawKey.trim()
    return if (trimmed.length >= 12) {
        "\u2022\u2022\u2022\u2022" + trimmed.takeLast(4)
    } else {
        "\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022"
    }
}

enum class ConnectionStatus {
    IDLE,
    CHECKING,
    CONNECTED,
    FAILED,
}

data class ProviderCardUiState(
    val profile: CloudProviderProfile,
    val secretMeta: StoredSecretMeta,
    val connectionStatus: ConnectionStatus = ConnectionStatus.IDLE,
    val statusMessage: String? = null,
    val isActive: Boolean = true,
    val lastPingLatencyMs: Long? = null,
    val lastPingCheckedAtEpochMs: Long? = null,
) {
    val apiKeyStatusLabel: String
        get() = if (secretMeta.isConfigured && !secretMeta.maskedPreview.isNullOrBlank()) {
            "API Key saved (${secretMeta.maskedPreview})"
        } else {
            "API Key not set"
        }
}

sealed interface ApiKeyEditAction {
    data object KeepExisting : ApiKeyEditAction

    class Replace(val rawKey: String) : ApiKeyEditAction {
        override fun equals(other: Any?): Boolean =
            other is Replace && rawKey == other.rawKey

        override fun hashCode(): Int = rawKey.hashCode()

        override fun toString(): String = "ApiKeyEditAction.Replace(redacted)"
    }

    data object Clear : ApiKeyEditAction
}

fun resolveApiKeyEditAction(
    apiKeyDraft: String,
    clearKeyRequested: Boolean,
): ApiKeyEditAction {
    val trimmed = apiKeyDraft.trim()
    return when {
        trimmed.isNotEmpty() -> ApiKeyEditAction.Replace(trimmed)
        clearKeyRequested -> ApiKeyEditAction.Clear
        else -> ApiKeyEditAction.KeepExisting
    }
}

sealed interface ConnectionCheckResult {
    data class Success(val latencyMs: Long? = null) : ConnectionCheckResult
    data class Rejected(val code: String, val message: String) : ConnectionCheckResult
    data class Failure(
        val message: String,
        val diagnosticSummary: String? = null,
    ) : ConnectionCheckResult

    data object NotConfigured : ConnectionCheckResult
}

sealed interface ModelFetchResult {
    data class Success(val models: List<String>) : ModelFetchResult
    data class Failure(
        val message: String,
        val httpStatus: Int? = null,
    ) : ModelFetchResult

    data object MissingCredentials : ModelFetchResult
}

object SecretScrubber {
    private val BEARER_REGEX =
        Regex("""(?i)\bBearer\s+[A-Za-z0-9._\-~+/=]+""")
    private val URL_QUERY_REGEX =
        Regex("""(https?://[^\s?#]+)\?[^\s#]*""")
    private val SECRET_PARAM_REGEX =
        Regex("""(?i)([?&](?:key|api_key|apikey|token|access_token|auth|authorization|secret)=)[^&\s#]+""")
    private val KNOWN_KEY_REGEX =
        Regex("""\b(?:sk-[A-Za-z0-9_\-]{8,}|AIza[A-Za-z0-9_\-]{12,}|gsk_[A-Za-z0-9_\-]{8,})\b""")

    fun scrubUrl(url: String): String {
        val hashIdx = url.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) url.substring(0, hashIdx) else url
        val qIdx = withoutFragment.indexOf('?')
        return if (qIdx >= 0) {
            withoutFragment.substring(0, qIdx) + "?[REDACTED]"
        } else {
            withoutFragment
        }
    }

    fun scrub(
        text: String,
        knownSecrets: Collection<String> = emptyList(),
    ): String {
        var sanitized = text
        for (secret in knownSecrets) {
            val trimmed = secret.trim()
            if (trimmed.length >= 4) {
                sanitized = sanitized.replace(trimmed, "[REDACTED]")
            }
        }
        sanitized = BEARER_REGEX.replace(sanitized, "Bearer [REDACTED]")
        sanitized = SECRET_PARAM_REGEX.replace(sanitized) { match ->
            match.groupValues[1] + "[REDACTED]"
        }
        sanitized = URL_QUERY_REGEX.replace(sanitized) { match ->
            match.groupValues[1] + "?[REDACTED]"
        }
        sanitized = KNOWN_KEY_REGEX.replace(sanitized, "[REDACTED]")
        return sanitized
    }
}
