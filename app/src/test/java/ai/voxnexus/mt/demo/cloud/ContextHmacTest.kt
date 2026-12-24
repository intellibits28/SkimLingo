package ai.voxnexus.mt.demo.cloud

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-04 context HMAC unit tests. Canonical-bytes and fake-seam HMAC
 * vectors are literal-pinned from the Authorization Request
 * (95d4143c...). On mismatch: STOP and investigate; never auto-replace
 * literals. Real Keystore behavior is gate G-12 (device test).
 */
class ContextHmacTest {

    private val fakeEngine = object : ContextHmacEngine {
        override fun hmacSha256(data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(
                SecretKeySpec(
                    "test-context-hmac-key".toByteArray(Charsets.UTF_8),
                    "HmacSHA256",
                ),
            )
            return mac.doFinal(data)
        }
    }

    @Test
    fun pinnedCanonicalBytesVector() {
        val bytes = ContextCanonicalBytes.encode(
            policyId = "ctx-policy",
            policyVersion = 1,
            context = "The speaker is formal.",
        )
        assertEquals(102, bytes.size)
        assertEquals(
            "skimlingo-cloud-context-v1\n" +
                "policyId=10:ctx-policy\n" +
                "policyVersion=1:1\n" +
                "context=22:The speaker is formal.\n",
            String(bytes, Charsets.UTF_8),
        )
        assertEquals(
            "7999d567ed4d6828d092758dd4285d2e2877000c03451bdb2b67b94570fe2237",
            sha256Hex(bytes),
        )
    }

    @Test
    fun pinnedFakeSeamHmacRepresentation() {
        val representation = ContextHmac(fakeEngine).representation(
            policyId = "ctx-policy",
            policyVersion = 1,
            context = "The speaker is formal.",
        )
        assertEquals(
            "ctx-policy/1:" +
                "d2dc104757f9e565c1b2947a9b4e32a61129666ad21dba8f89a073602cccf58f",
            representation,
        )
    }

    @Test
    fun noNormalizationTrailingNewlineDiffers() {
        val withNewline = ContextCanonicalBytes.encode(
            "ctx-policy",
            1,
            "The speaker is formal.\n",
        )
        assertEquals(
            "c8b95f53e6e64c2ee2537ed64b453cd37f35160ecf9b5e470e7cd1fced84efd9",
            sha256Hex(withNewline),
        )
        assertNotEquals(
            ContextHmac(fakeEngine).representation(
                "ctx-policy", 1, "The speaker is formal.",
            ),
            ContextHmac(fakeEngine).representation(
                "ctx-policy", 1, "The speaker is formal.\n",
            ),
        )
    }

    @Test
    fun invalidationSeamRegeneratedKeyChangesRepresentation() {
        // Simulates Keystore invalidation + regeneration at the seam:
        // a fresh key yields a different representation (cache miss),
        // never raw context or a plain hash.
        val regeneratedEngine = object : ContextHmacEngine {
            override fun hmacSha256(data: ByteArray): ByteArray {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(
                    SecretKeySpec(
                        "regenerated-test-key".toByteArray(Charsets.UTF_8),
                        "HmacSHA256",
                    ),
                )
                return mac.doFinal(data)
            }
        }
        val before = ContextHmac(fakeEngine).representation(
            "ctx-policy", 1, "The speaker is formal.",
        )
        val after = ContextHmac(regeneratedEngine).representation(
            "ctx-policy", 1, "The speaker is formal.",
        )
        assertNotEquals(before, after)
        assertTrue(after.startsWith("ctx-policy/1:"))
        assertTrue(!after.contains("formal"))
    }

    @Test
    fun policyOnlyFormAndValidation() {
        assertEquals(
            "ctx-policy/1",
            ContextHmac(fakeEngine).representation("ctx-policy", 1, null),
        )
        assertTrue(
            runCatching {
                ContextHmac(fakeEngine).representation("Ctx-Policy", 1, "x")
            }.isFailure,
        )
        assertTrue(
            runCatching {
                ContextHmac(fakeEngine).representation("ctx-policy", 0, "x")
            }.isFailure,
        )
    }
}
