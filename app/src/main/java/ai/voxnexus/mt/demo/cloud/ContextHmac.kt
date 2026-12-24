package ai.voxnexus.mt.demo.cloud

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * WP-04 context HMAC ownership (Scope Freeze fb1bf897..., C5 ratified
 * 2026-12-24; carried over from WP-03A Finding 1 Option a). WP-03A
 * accepts the context representation as an opaque string; WP-04
 * computes it here under a device-local Keystore HMAC-SHA256 key.
 *
 * Alias is separate from the WP-02 credential alias. Invalidation or
 * alias loss regenerates a fresh key: context identity changes and
 * affected cache entries miss (cost, not correctness). Never fall
 * back to raw context, a plain hash, or stored plaintext (W3-D).
 * Device gate G-12 verifies real-Keystore behavior; CI cannot
 * substitute (G-06 precedent).
 */
object ContextCanonicalBytes {
    const val DOMAIN_HEADER: String = "skimlingo-cloud-context-v1"

    /**
     * Canonical context bytes: domain header, then LF-terminated
     * length-prefixed policyId, policyVersion, context (exact text as
     * UTF-8, no normalization). Pinned vector in ContextHmacTest.
     */
    fun encode(policyId: String, policyVersion: Int, context: String): ByteArray {
        require(policyVersion > 0) { "policyVersion must be positive" }
        val out = ByteArrayOutputStream()
        out.write(DOMAIN_HEADER.toByteArray(Charsets.UTF_8))
        out.write('\n'.code)
        for ((name, value) in listOf(
            "policyId" to policyId,
            "policyVersion" to policyVersion.toString(),
            "context" to context,
        )) {
            val raw = value.toByteArray(Charsets.UTF_8)
            out.write("$name=${raw.size}:".toByteArray(Charsets.UTF_8))
            out.write(raw)
            out.write('\n'.code)
        }
        return out.toByteArray()
    }
}

/** Seam so unit tests can pin HMAC behavior without the Keystore. */
interface ContextHmacEngine {
    fun hmacSha256(data: ByteArray): ByteArray
}

class ContextHmac(private val engine: ContextHmacEngine) {

    /**
     * Returns the WP-03A context representation
     * `<policyId>/<policyVersion>:<hmacHex>`, or the policy-only form
     * when [context] is null (policy applies, no content).
     */
    fun representation(
        policyId: String,
        policyVersion: Int,
        context: String?,
    ): String {
        require(POLICY_ID_REGEX.matches(policyId)) { "invalid policyId" }
        require(policyVersion > 0) { "policyVersion must be positive" }
        if (context == null) return "$policyId/$policyVersion"
        val mac = engine.hmacSha256(
            ContextCanonicalBytes.encode(policyId, policyVersion, context),
        )
        val hex = mac.joinToString("") { "%02x".format(it) }
        return "$policyId/$policyVersion:$hex"
    }

    companion object {
        const val ALIAS: String = "skimlingo.cloud.context-hmac.v1"
        private val POLICY_ID_REGEX = Regex("[a-z0-9][a-z0-9-]*")

        fun create(): ContextHmac = ContextHmac(KeystoreContextHmacEngine())
    }
}

/**
 * Real Android Keystore engine. Key is not user-authentication-bound
 * (background book jobs, W2-D precedent) and never leaves the
 * Keystore. A missing/invalidated alias regenerates on next use.
 */
class KeystoreContextHmacEngine : ContextHmacEngine {
    @Synchronized
    override fun hmacSha256(data: ByteArray): ByteArray {
        return try {
            sign(loadOrCreateKey(), data)
        } catch (e: Exception) {
            // Key permanently invalidated (e.g. lock-screen change):
            // delete the alias and regenerate exactly once. Identity
            // changes -> cache misses, never plaintext fallback.
            if (!isInvalidation(e)) throw e
            deleteAlias()
            sign(loadOrCreateKey(), data)
        }
    }

    private fun sign(key: SecretKey, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        return mac.doFinal(data)
    }

    private fun isInvalidation(e: Exception): Boolean {
        var cause: Throwable? = e
        while (cause != null) {
            if (cause.javaClass.name ==
                "android.security.keystore.KeyPermanentlyInvalidatedException"
            ) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

    private fun deleteAlias() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
        if (keyStore.containsAlias(ContextHmac.ALIAS)) {
            keyStore.deleteEntry(ContextHmac.ALIAS)
        }
    }

    @Synchronized
    private fun loadOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(ContextHmac.ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
            "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ContextHmac.ALIAS,
                KeyProperties.PURPOSE_SIGN,
            ).setDigests(KeyProperties.DIGEST_SHA256).build(),
        )
        return generator.generateKey()
    }
}
