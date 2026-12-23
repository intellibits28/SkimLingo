package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-03A request identity vectors RI-V1..RI-V6 are literal-pinned from
 * the ratified Scope Freeze (23028378...). If a digest mismatches actual
 * execution: STOP and investigate. Never update a literal to make a test
 * pass, and never modify production identity code to match a test,
 * without Owner review.
 *
 * Test fixtures: engine digest = SHA-256 of "test-engine-identity";
 * source digest = SHA-256 of "Hello world."; glossary digest = SHA-256
 * of "test-glossary-fingerprint"; test context HMAC = SHA-256 of
 * "test-context-hmac".
 */
class CloudRequestIdentityTest {

    private val engineDigest =
        "5b5a3a0e27882cd7912be1ef1e9329a4337943ac7d6e6cf04c6dab5f05145372"
    private val sourceDigest =
        "aa3ec16e6acc809d8b2818662276256abfd2f1b441cb51574933f3d4bd115d11"
    private val glossaryDigest =
        "ef062de34b007baca63134c408333eb5a9fdf437397788e60d061cd043f0dfbe"
    private val contextValue =
        "ctx-policy/1:21e660efcf706655fc4959accfcdfd1cde314c2abe334424e9bc2673e90d116d"

    private fun fixture(
        sourcePayloadDigest: String = sourceDigest,
        sourceLanguage: String = "en",
        targetLanguage: String = "my",
        glossaryFingerprint: String? = null,
        contextRepresentation: String? = null,
    ): CloudRequestIdentity = CloudRequestIdentity(
        engineIdentityDigest = engineDigest,
        sourcePayloadDigest = sourcePayloadDigest,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
        glossaryFingerprint = glossaryFingerprint,
        contextRepresentation = contextRepresentation,
    )

    @Test
    fun riV1AbsentGlossaryAndContext() {
        assertEquals(
            "f5847dd71ba13cc7de9360719e1b51ab605485d0050543154c7c3bc8c30112ec",
            fixture().digest,
        )
    }

    @Test
    fun riV2GlossaryPresent() {
        assertEquals(
            "8bb2750ec56f15fed15b2342c45e0e4b4021fdea2f5a540bfc884e78a293dde8",
            fixture(glossaryFingerprint = glossaryDigest).digest,
        )
    }

    @Test
    fun riV3TrailingNewlinePayloadDiffers() {
        val identity = CloudRequestIdentity.fromPayload(
            engineIdentityDigest = engineDigest,
            sourcePayload = "Hello world.\n",
            sourceLanguage = "en",
            targetLanguage = "my",
            glossaryFingerprint = null,
            contextRepresentation = null,
        )
        assertEquals(
            "6472bf692aaf270d5f9dc40c5ecab8f826ecc92425c8bac4d1ea69bcbbddaea4",
            identity.sourcePayloadDigest,
        )
        assertEquals(
            "be10e9f8d0a359ef57ee5dd195d34ee0c2a4f8ccf06b6aedbfd3304bd8eee494",
            identity.digest,
        )
        assertNotEquals(fixture().digest, identity.digest)
    }

    @Test
    fun riV4TargetEnglish() {
        assertEquals(
            "69cb25da9ab7dd89fd0ba78869698047c5c6915dc17000103d486a9df266cce3",
            fixture(sourceLanguage = "my", targetLanguage = "en").digest,
        )
    }

    @Test
    fun riV5ContextPresentAndCanonicalExampleExact() {
        val identity = fixture(contextRepresentation = contextValue)
        assertEquals(
            "09f359cba9f00e7704ef9e7af15d66789acc32a98931a7a4371f397bd67ba681",
            identity.digest,
        )
        val expectedCanonical = "skimlingo-cloud-request-identity-v1\n" +
            "engine=64:$engineDigest\n" +
            "source=64:$sourceDigest\n" +
            "sourceLanguage=2:en\n" +
            "targetLanguage=2:my\n" +
            "glossary=-\n" +
            "context=77:$contextValue\n"
        assertEquals(
            expectedCanonical,
            String(identity.canonicalBytes(), Charsets.UTF_8),
        )
    }

    @Test
    fun riV6MultiBytePayload() {
        // Burmese greeting via Unicode escapes; ASCII-only source.
        val payload = "\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b"
        assertEquals(27, payload.toByteArray(Charsets.UTF_8).size)
        val identity = CloudRequestIdentity.fromPayload(
            engineIdentityDigest = engineDigest,
            sourcePayload = payload,
            sourceLanguage = "my",
            targetLanguage = "en",
            glossaryFingerprint = null,
            contextRepresentation = null,
        )
        assertEquals(
            "6901f606d6d28548c7bf2c0bbc2b0b0bd67f8be42653d3cff32da2ac8cba3c0b",
            identity.sourcePayloadDigest,
        )
        assertEquals(
            "56ae0f1724b0ca9b0581ff16d8c13651aa6afc8da9161e56146076d689634aeb",
            identity.digest,
        )
    }

    @Test
    fun absentAndPresentEmptyEncodeDistinctly() {
        val absent = encodeRequestIdentityFields(listOf("glossary" to null))
        val presentEmpty = encodeRequestIdentityFields(listOf("glossary" to ""))
        assertNotEquals(
            String(absent, Charsets.UTF_8),
            String(presentEmpty, Charsets.UTF_8),
        )
        assertTrue(String(absent, Charsets.UTF_8).endsWith("glossary=-\n"))
        assertTrue(String(presentEmpty, Charsets.UTF_8).endsWith("glossary=0:\n"))
    }

    @Test
    fun lengthPrefixPreventsFieldBoundaryCollision() {
        val a = encodeRequestIdentityFields(
            listOf("sourceLanguage" to "en", "targetLanguage" to "my"),
        )
        val b = encodeRequestIdentityFields(
            listOf("sourceLanguage" to "en\ntargetLanguage=2:my"),
        )
        assertNotEquals(sha256Hex(a), sha256Hex(b))
    }

    @Test
    fun contextWithoutContentIsValidAndDistinct() {
        val policyOnly = fixture(contextRepresentation = "ctx-policy/1")
        assertNotEquals(fixture().digest, policyOnly.digest)
        assertNotEquals(
            fixture(contextRepresentation = contextValue).digest,
            policyOnly.digest,
        )
    }

    @Test
    fun validationRejectsInvalidInputs() {
        fun rejected(block: () -> CloudRequestIdentity) {
            assertTrue(runCatching(block).isFailure)
        }
        // Target restricted to my/en (A4).
        rejected { fixture(targetLanguage = "fr") }
        rejected { fixture(targetLanguage = "MY") }
        // Source language format (provider capability stays WP-04).
        rejected { fixture(sourceLanguage = "EN") }
        rejected { fixture(sourceLanguage = "") }
        rejected { fixture(sourceLanguage = "en_US") }
        // Digests must be 64 lowercase hex.
        rejected { fixture(sourcePayloadDigest = "abc") }
        rejected { fixture(glossaryFingerprint = "A".repeat(64)) }
        // Context format: policyId/policyVersion[:hmacHex] (A5).
        rejected { fixture(contextRepresentation = "") }
        rejected { fixture(contextRepresentation = "ctx-policy") }
        rejected { fixture(contextRepresentation = "ctx-policy/0") }
        rejected { fixture(contextRepresentation = "ctx-policy/01") }
        rejected { fixture(contextRepresentation = "Ctx-Policy/1") }
        rejected { fixture(contextRepresentation = "ctx-policy/1:xyz") }
        rejected {
            fixture(contextRepresentation = "ctx-policy/1:" + "A".repeat(64))
        }
    }

    @Test
    fun createFactoryRejectsMissingRequiredAndEmptyOptional() {
        assertTrue(
            CloudRequestIdentity.create(
                engineIdentityDigest = null,
                sourcePayloadDigest = sourceDigest,
                sourceLanguage = "en",
                targetLanguage = "my",
                glossaryFingerprint = null,
                contextRepresentation = null,
            ).isFailure,
        )
        assertTrue(
            CloudRequestIdentity.create(
                engineIdentityDigest = engineDigest,
                sourcePayloadDigest = sourceDigest,
                sourceLanguage = "en",
                targetLanguage = "my",
                glossaryFingerprint = "",
                contextRepresentation = null,
            ).isFailure,
        )
        assertTrue(
            CloudRequestIdentity.create(
                engineIdentityDigest = engineDigest,
                sourcePayloadDigest = sourceDigest,
                sourceLanguage = "en",
                targetLanguage = "my",
                glossaryFingerprint = null,
                contextRepresentation = null,
            ).isSuccess,
        )
    }
}
