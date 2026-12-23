package ai.voxnexus.mt.demo.cloud

import java.io.ByteArrayOutputStream

/**
 * WP-03A composite Cloud request identity (Scope Freeze
 * 23028378..., Owner decisions A1-A7 ratified 2026-12-23).
 *
 * Composes the WP-01 [CloudEngineIdentity] digest with source payload
 * identity, source/target language, glossary component, and per-request
 * context representation. The SHA-256 [digest] hex is the cache/job key
 * form (A1). This identity is fully separate from Local cache/job
 * identity, which is unchanged (D-04).
 *
 * Pure JVM: no Android API, no Keystore, no persistence, no transport.
 * The context representation is an opaque precomputed string (Finding 1,
 * Option a); Keystore HMAC generation, alias lifecycle, and invalidation
 * handling belong to WP-04/WP-05 with their own device gate. The WP-02
 * credential version marker is never an identity input (W3-E); no secret,
 * raw context, or raw source text is stored here.
 *
 * Canonical encoding (schema version 1): domain header line, then one
 * LF-terminated line per field in fixed order engine, source,
 * sourceLanguage, targetLanguage, glossary, context. A present field
 * encodes as `name=<UTF-8 byte length>:<value>`; an absent field encodes
 * as `name=-`, distinct from present-empty (`name=0:`), which is not a
 * valid user-facing state and is rejected by validation.
 */
data class CloudRequestIdentity(
    val engineIdentityDigest: String,
    val sourcePayloadDigest: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val glossaryFingerprint: String?,
    val contextRepresentation: String?,
) {
    init {
        require(isSha256Hex(engineIdentityDigest)) {
            "engineIdentityDigest must be 64 lowercase hex characters"
        }
        require(isSha256Hex(sourcePayloadDigest)) {
            "sourcePayloadDigest must be 64 lowercase hex characters"
        }
        require(SOURCE_LANGUAGE_REGEX.matches(sourceLanguage)) {
            "sourceLanguage must be a lowercase BCP-47-style code"
        }
        require(targetLanguage == "my" || targetLanguage == "en") {
            "targetLanguage must be my or en"
        }
        require(glossaryFingerprint == null || isSha256Hex(glossaryFingerprint)) {
            "glossaryFingerprint must be absent or 64 lowercase hex characters"
        }
        require(
            contextRepresentation == null ||
                CONTEXT_REGEX.matches(contextRepresentation),
        ) {
            "contextRepresentation must be absent or " +
                "<policyId>/<policyVersion>[:<hmacHex>]"
        }
    }

    val schemaVersion: Int get() = SCHEMA_VERSION

    /** SHA-256 hex digest of the canonical encoding; the cache/job key form. */
    val digest: String
        get() = sha256Hex(canonicalBytes())

    fun canonicalBytes(): ByteArray = encodeRequestIdentityFields(
        listOf(
            "engine" to engineIdentityDigest,
            "source" to sourcePayloadDigest,
            "sourceLanguage" to sourceLanguage,
            "targetLanguage" to targetLanguage,
            "glossary" to glossaryFingerprint,
            "context" to contextRepresentation,
        ),
    )

    companion object {
        const val SCHEMA_VERSION: Int = 1
        const val DOMAIN_HEADER: String = "skimlingo-cloud-request-identity-v1"

        private val SOURCE_LANGUAGE_REGEX =
            Regex("[a-z]{2,3}(-[a-z0-9]+)*")
        private val CONTEXT_REGEX =
            Regex("[a-z0-9][a-z0-9-]*/[1-9][0-9]*(:[0-9a-f]{64})?")

        /**
         * Validating factory over raw nullable inputs. Required-field
         * absence/emptiness is rejected as a value; empty values are never
         * silently converted to absent.
         */
        fun create(
            engineIdentityDigest: String?,
            sourcePayloadDigest: String?,
            sourceLanguage: String?,
            targetLanguage: String?,
            glossaryFingerprint: String?,
            contextRepresentation: String?,
        ): Result<CloudRequestIdentity> = runCatching {
            require(!engineIdentityDigest.isNullOrEmpty()) {
                "engineIdentityDigest is required"
            }
            require(!sourcePayloadDigest.isNullOrEmpty()) {
                "sourcePayloadDigest is required"
            }
            require(!sourceLanguage.isNullOrEmpty()) {
                "sourceLanguage is required"
            }
            require(!targetLanguage.isNullOrEmpty()) {
                "targetLanguage is required"
            }
            require(glossaryFingerprint == null || glossaryFingerprint.isNotEmpty()) {
                "glossaryFingerprint must not be empty when present"
            }
            require(contextRepresentation == null || contextRepresentation.isNotEmpty()) {
                "contextRepresentation must not be empty when present"
            }
            CloudRequestIdentity(
                engineIdentityDigest = engineIdentityDigest!!,
                sourcePayloadDigest = sourcePayloadDigest!!,
                sourceLanguage = sourceLanguage!!,
                targetLanguage = targetLanguage!!,
                glossaryFingerprint = glossaryFingerprint,
                contextRepresentation = contextRepresentation,
            )
        }

        /**
         * Builds an identity from the exact payload text submitted to the
         * provider (A2, W3-B): SHA-256 of the payload encoded as UTF-8
         * with NO normalization -- no Unicode normalization, trimming,
         * whitespace collapsing, or line-ending conversion. Payloads that
         * differ only by a trailing newline have different identities.
         */
        fun fromPayload(
            engineIdentityDigest: String,
            sourcePayload: String,
            sourceLanguage: String,
            targetLanguage: String,
            glossaryFingerprint: String?,
            contextRepresentation: String?,
        ): CloudRequestIdentity = CloudRequestIdentity(
            engineIdentityDigest = engineIdentityDigest,
            sourcePayloadDigest = sha256Hex(sourcePayload.toByteArray(Charsets.UTF_8)),
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            glossaryFingerprint = glossaryFingerprint,
            contextRepresentation = contextRepresentation,
        )
    }
}

private fun isSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

/**
 * Canonical field encoder for [CloudRequestIdentity.canonicalBytes].
 * Internal so tests can pin encoding-level vectors (absent vs
 * present-empty) that are not valid user-facing states.
 */
internal fun encodeRequestIdentityFields(
    fields: List<Pair<String, String?>>,
): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(CloudRequestIdentity.DOMAIN_HEADER.toByteArray(Charsets.UTF_8))
    out.write('\n'.code)
    for ((name, value) in fields) {
        if (value == null) {
            out.write("$name=-\n".toByteArray(Charsets.UTF_8))
        } else {
            val raw = value.toByteArray(Charsets.UTF_8)
            out.write("$name=${raw.size}:".toByteArray(Charsets.UTF_8))
            out.write(raw)
            out.write('\n'.code)
        }
    }
    return out.toByteArray()
}
