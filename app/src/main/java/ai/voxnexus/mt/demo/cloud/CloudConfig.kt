package ai.voxnexus.mt.demo.cloud

import java.security.MessageDigest

/**
 * WP-01 provider-neutral Cloud configuration contracts.
 *
 * No default provider, model, or endpoint exists anywhere in this file:
 * every value must be explicitly selected/configured by the user or by a
 * future adapter registration (WP-04). No API-key material appears in any
 * type here, and nothing performs I/O or logging.
 */

/** Validated provider identifier: lowercase ASCII letters, digits, '-'/'_'. */
@JvmInline
value class ProviderId(val value: String) {
    init {
        require(value.isNotEmpty()) { "providerId must not be empty" }
        require(value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) {
            "providerId must be lowercase ASCII letters, digits, '-' or '_'"
        }
    }

    override fun toString(): String = value
}

/** Validated model identifier. Case is preserved (providers are case-sensitive). */
@JvmInline
value class ModelId(val value: String) {
    init {
        require(value.isNotBlank()) { "modelId must not be blank" }
        require(value.none { it.isISOControl() }) { "modelId must not contain control characters" }
    }

    override fun toString(): String = value
}

/**
 * A normalized HTTPS endpoint. Instances are created only via [normalize],
 * which applies the frozen WP-01 endpoint policy (Scope Freeze Section 6):
 * HTTPS-only; only scheme case, hostname case, and default-port (443)
 * elision are normalized; the path is preserved exactly (including any
 * trailing slash, so "/v1" and "/v1/" remain distinct); embedded
 * credentials, query strings, fragments, dot segments (including
 * percent-encoded forms), backslash, leading-zero ports, whitespace/control
 * characters, missing host, non-ASCII/IDN hosts, and IPv6 zone IDs are
 * rejected. Distinct endpoints are never collapsed.
 */
class NormalizedEndpoint private constructor(val value: String) {

    /** SHA-256 hex digest of the canonical [value]. Contains no secret. */
    val identityHash: String = sha256Hex(value.toByteArray(Charsets.UTF_8))

    override fun equals(other: Any?): Boolean =
        other is NormalizedEndpoint && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value

    companion object {
        /**
         * Normalizes [raw] or returns a sanitized [ConfigurationError]
         * failure. Error messages never echo the raw input, so a
         * credential-bearing input cannot leak through an error.
         */
        fun normalize(raw: String): Result<NormalizedEndpoint> {
            fun invalid(): Result<NormalizedEndpoint> = Result.failure(
                CloudConfigurationException(
                    ConfigurationError(
                        ConfigurationErrorKind.INVALID_ENDPOINT,
                        "Invalid Cloud endpoint configuration.",
                    ),
                ),
            )

            if (raw.isBlank()) return invalid()
            if (raw.any { it <= ' ' || it.isISOControl() }) return invalid()
            if (raw.contains('\\')) return invalid()
            if (raw.contains('?') || raw.contains('#')) return invalid()

            val schemeEnd = raw.indexOf("://")
            if (schemeEnd <= 0) return invalid()
            val scheme = raw.substring(0, schemeEnd)
            if (!scheme.equals("https", ignoreCase = true)) return invalid()

            val rest = raw.substring(schemeEnd + 3)
            if (rest.isEmpty()) return invalid()
            val pathStart = rest.indexOf('/')
            val authority = if (pathStart < 0) rest else rest.substring(0, pathStart)
            // Empty path and "/" are preserved as distinct.
            val path = if (pathStart < 0) "" else rest.substring(pathStart)
            if (authority.isEmpty()) return invalid()
            if (authority.contains('@')) return invalid()

            // Reject dot segments, including percent-encoded forms, rather
            // than resolving them. Percent-encoded slash (%2F) and other
            // percent-encoded characters are preserved exactly.
            for (segment in path.split('/')) {
                val dotDecoded = segment.replace("%2e", ".", ignoreCase = true)
                if (dotDecoded == "." || dotDecoded == "..") return invalid()
            }

            val hostCanonical: String
            val portText: String?
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) return invalid()
                val inside = authority.substring(1, close)
                val after = authority.substring(close + 1)
                portText = when {
                    after.isEmpty() -> null
                    after.startsWith(":") -> after.substring(1)
                    else -> return invalid()
                }
                // IPv6 literal: zone IDs rejected; lowercase only, so
                // equivalent spellings remain distinct.
                if (inside.isEmpty() || inside.contains('%')) return invalid()
                if (!inside.contains(':')) return invalid()
                if (inside.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it != ':' && it != '.' }) {
                    return invalid()
                }
                if (inside.contains(":::")) return invalid()
                hostCanonical = "[" + inside.lowercase() + "]"
            } else {
                val colon = authority.indexOf(':')
                val host: String
                if (colon < 0) {
                    host = authority
                    portText = null
                } else {
                    if (authority.indexOf(':', colon + 1) >= 0) return invalid()
                    host = authority.substring(0, colon)
                    portText = authority.substring(colon + 1)
                }
                if (host.isEmpty()) return invalid()
                // Non-ASCII/IDN hosts are rejected (settled WP-01 policy).
                if (host.any { it.code > 127 }) return invalid()
                if (host.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it != '-' && it != '.' }) {
                    return invalid()
                }
                // A single trailing dot is preserved as distinct; empty
                // labels elsewhere are rejected.
                val labels = host.split('.')
                labels.forEachIndexed { index, label ->
                    if (label.isEmpty() && index != labels.lastIndex) return invalid()
                    if (label.startsWith("-") || label.endsWith("-")) return invalid()
                }
                hostCanonical = host.lowercase()
            }

            var portSuffix = ""
            if (portText != null) {
                if (portText.isEmpty() || portText.any { it !in '0'..'9' }) return invalid()
                // Leading-zero ports (e.g. ":0443") are rejected.
                if (portText.length > 1 && portText.startsWith("0")) return invalid()
                val port = portText.toIntOrNull() ?: return invalid()
                if (port !in 1..65535) return invalid()
                if (port != 443) portSuffix = ":$port"
            }

            return Result.success(NormalizedEndpoint("https://$hostCanonical$portSuffix$path"))
        }
    }
}

/**
 * Immutable Cloud configuration snapshot: the unit consent (P-09) and
 * identity bind to. Contains no secret and no tone/genre/skill fields;
 * those are translation-configuration metadata kept out of the provider
 * API contract (Owner decision A).
 */
data class CloudConfig(
    val providerId: ProviderId,
    val modelId: ModelId,
    val endpoint: NormalizedEndpoint,
)

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
