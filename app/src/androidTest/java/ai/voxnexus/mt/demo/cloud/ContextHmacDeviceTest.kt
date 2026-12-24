package ai.voxnexus.mt.demo.cloud

import java.security.KeyStore
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * WP-04 gate G-12 real-device verification (Owner device: Xiaomi
 * Mi 11 Lite 5G NE, Android 14). Exercises the real Android Keystore
 * HMAC: alias creation, stable output for pinned canonical bytes,
 * separation from the WP-02 credential alias, and deletion +
 * regeneration producing a different HMAC (invalidation behavior).
 * CI does not run this; device evidence blocks WP-04 sign-off/merge
 * (C5, G-06 precedent). No secret or context is logged.
 */
@RunWith(AndroidJUnit4::class)
class ContextHmacDeviceTest {

    @Test
    fun g12RealDeviceVerification() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore")
            .apply { load(null) }
        val credentialAliasExistedBefore =
            keyStore.containsAlias(CREDENTIAL_ALIAS)

        // Start clean for the HMAC alias only.
        if (keyStore.containsAlias(ContextHmac.ALIAS)) {
            keyStore.deleteEntry(ContextHmac.ALIAS)
        }

        val hmac = ContextHmac.create()
        val first = hmac.representation(
            policyId = "ctx-policy",
            policyVersion = 1,
            context = "The speaker is formal.",
        )
        check(keyStore.containsAlias(ContextHmac.ALIAS)) {
            "HMAC alias missing after first use"
        }
        check(first.startsWith("ctx-policy/1:")) { "representation format" }
        check(first.removePrefix("ctx-policy/1:").length == 64) {
            "HMAC hex length"
        }

        // Stable output for identical canonical bytes.
        val second = hmac.representation(
            policyId = "ctx-policy",
            policyVersion = 1,
            context = "The speaker is formal.",
        )
        check(first == second) { "HMAC not stable across calls" }

        // Credential alias untouched by HMAC operations.
        check(
            keyStore.containsAlias(CREDENTIAL_ALIAS) ==
                credentialAliasExistedBefore,
        ) { "credential alias state changed" }

        // Invalidation behavior: delete + regenerate -> different HMAC,
        // never plaintext/plain-hash fallback.
        keyStore.deleteEntry(ContextHmac.ALIAS)
        check(!keyStore.containsAlias(ContextHmac.ALIAS)) {
            "HMAC alias still present after delete"
        }
        val regenerated = hmac.representation(
            policyId = "ctx-policy",
            policyVersion = 1,
            context = "The speaker is formal.",
        )
        check(regenerated != first) {
            "regenerated key produced identical HMAC"
        }
        check(keyStore.containsAlias(ContextHmac.ALIAS)) {
            "HMAC alias missing after regeneration"
        }

        // Leave device clean.
        keyStore.deleteEntry(ContextHmac.ALIAS)
        check(!keyStore.containsAlias(ContextHmac.ALIAS)) {
            "HMAC alias not cleaned up"
        }
        check(
            keyStore.containsAlias(CREDENTIAL_ALIAS) ==
                credentialAliasExistedBefore,
        ) { "credential alias state changed at cleanup" }
    }

    private companion object {
        const val CREDENTIAL_ALIAS: String =
            "skimlingo.cloud.credential.v1"
    }
}
