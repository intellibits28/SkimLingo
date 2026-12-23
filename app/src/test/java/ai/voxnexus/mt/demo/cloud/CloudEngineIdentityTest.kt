package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Identity vectors CI-V1..CI-V5 are literal-pinned from the Scope Freeze
 * specification. If a digest mismatches actual execution: STOP and
 * investigate. Never update a literal to make a test pass, and never modify
 * production identity code to match a test, without Owner review.
 */
class CloudEngineIdentityTest {

    private fun fixture(
        providerId: String = "example-provider",
        modelId: String = "example-model",
        endpointHash: String = "0".repeat(64),
        baselineVersion: String = "baseline-v1",
        skillId: String? = null,
        skillVersion: String? = null,
        tone: String? = null,
        genre: String? = null,
        promptVersion: String = "prompt-v1",
        promptHash: String = "1".repeat(64),
        processingVersion: String = "1",
    ): CloudEngineIdentity = CloudEngineIdentity.create(
        providerId = providerId,
        modelId = modelId,
        endpointHash = endpointHash,
        baselineVersion = baselineVersion,
        skillId = skillId,
        skillVersion = skillVersion,
        tone = tone,
        genre = genre,
        promptVersion = promptVersion,
        promptHash = promptHash,
        processingVersion = processingVersion,
    ).getOrThrow()

    @Test
    fun ciV1_baseFixtureDigestPinned() {
        assertEquals(
            "9b14229b79614aec969d2a6e04f4904cf2a17b74d7e1676ed30546a8215b0f61",
            fixture().identityHash,
        )
    }

    @Test
    fun ciV2_presentEmptyToneEncodingDigestPinned() {
        // Encoding-level vector only: present-empty tone is invalid as a
        // user-facing state (see invariants test), so this pins the raw
        // canonical encoding distinction absent != present-empty.
        val fields = listOf(
            "schemaVersion" to "1",
            "providerId" to "example-provider",
            "modelId" to "example-model",
            "endpointHash" to "0".repeat(64),
            "baselineVersion" to "baseline-v1",
            "skillId" to null,
            "skillVersion" to null,
            "tone" to "",
            "genre" to null,
            "promptVersion" to "prompt-v1",
            "promptHash" to "1".repeat(64),
            "processingVersion" to "1",
        )
        assertEquals(
            "c16db92abe97c6ecb00d3aeb157b7cef684258e9bc7eac0588ca9433a2e93770",
            sha256Hex(encodeCanonicalFields(fields)),
        )
        assertNotEquals(fixture().identityHash, sha256Hex(encodeCanonicalFields(fields)))
    }

    @Test
    fun ciV3_ciV4_boundaryShiftPairDistinctAndPinned() {
        assertEquals(
            "a286891ec733df9b6518b042dec65272f2675cee09806cf39768a6720a90ab58",
            fixture(tone = "ab", genre = "c").identityHash,
        )
        assertEquals(
            "9a7b7734bdf47cc35ced5c98a91a0f25240d02f88583304c039c898363164ae3",
            fixture(tone = "a", genre = "bc").identityHash,
        )
    }

    @Test
    fun ciV5_multiByteToneDigestPinned() {
        // ASCII-only source; runtime value is 2 chars / 6 UTF-8 bytes.
        val tone = "\u1000\u1001"
        assertEquals(2, tone.length)
        assertEquals(6, tone.toByteArray(Charsets.UTF_8).size)
        assertEquals(
            "44ada99477831eff4e030ae7812997289118b20a41e9aee96a8d556b6f608a4b",
            fixture(tone = tone).identityHash,
        )
    }

    @Test
    fun determinism_identicalInputsIdenticalIdentity() {
        assertEquals(fixture().identityHash, fixture().identityHash)
        assertEquals(fixture(), fixture())
        assertEquals(1, fixture().schemaVersion)
    }

    @Test
    fun distinctness_eachComponentVariedSingly() {
        val base = fixture().identityHash
        assertNotEquals(base, fixture(providerId = "other-provider").identityHash)
        assertNotEquals(base, fixture(modelId = "other-model").identityHash)
        assertNotEquals(base, fixture(endpointHash = "2".repeat(64)).identityHash)
        assertNotEquals(base, fixture(baselineVersion = "baseline-v2").identityHash)
        assertNotEquals(
            base,
            fixture(skillId = "skill-a", skillVersion = "1").identityHash,
        )
        assertNotEquals(base, fixture(tone = "formal").identityHash)
        assertNotEquals(base, fixture(genre = "novel").identityHash)
        assertNotEquals(base, fixture(promptVersion = "prompt-v2").identityHash)
        assertNotEquals(base, fixture(promptHash = "3".repeat(64)).identityHash)
        assertNotEquals(base, fixture(processingVersion = "2").identityHash)
        // Skill version alone changing also changes identity.
        assertNotEquals(
            fixture(skillId = "skill-a", skillVersion = "1").identityHash,
            fixture(skillId = "skill-a", skillVersion = "2").identityHash,
        )
    }

    @Test
    fun invariants_requiredAbsenceAndEmptyRejected() {
        fun create(
            providerId: String? = "example-provider",
            modelId: String? = "example-model",
            endpointHash: String? = "0".repeat(64),
            baselineVersion: String? = "baseline-v1",
            promptVersion: String? = "prompt-v1",
            promptHash: String? = "1".repeat(64),
            processingVersion: String? = "1",
        ) = CloudEngineIdentity.create(
            providerId, modelId, endpointHash, baselineVersion,
            null, null, null, null, promptVersion, promptHash, processingVersion,
        )
        assertTrue(create(providerId = null).isFailure)
        assertTrue(create(providerId = "").isFailure)
        assertTrue(create(modelId = null).isFailure)
        assertTrue(create(modelId = "").isFailure)
        assertTrue(create(endpointHash = null).isFailure)
        assertTrue(create(endpointHash = "").isFailure)
        assertTrue(create(baselineVersion = null).isFailure)
        assertTrue(create(baselineVersion = "").isFailure)
        assertTrue(create(promptVersion = null).isFailure)
        assertTrue(create(promptVersion = "").isFailure)
        assertTrue(create(promptHash = null).isFailure)
        assertTrue(create(promptHash = "").isFailure)
        assertTrue(create(processingVersion = null).isFailure)
        assertTrue(create(processingVersion = "").isFailure)
    }

    @Test
    fun invariants_partialSkillPairAndPresentEmptyRejected() {
        fun create(skillId: String?, skillVersion: String?, tone: String?, genre: String?) =
            CloudEngineIdentity.create(
                "example-provider", "example-model", "0".repeat(64), "baseline-v1",
                skillId, skillVersion, tone, genre,
                "prompt-v1", "1".repeat(64), "1",
            )
        assertTrue(create("skill-a", null, null, null).isFailure)
        assertTrue(create(null, "1", null, null).isFailure)
        assertTrue(create("", "1", null, null).isFailure)
        assertTrue(create("skill-a", "", null, null).isFailure)
        // Present-empty tone/genre rejected, never converted to absent.
        assertTrue(create(null, null, "", null).isFailure)
        assertTrue(create(null, null, null, "").isFailure)
        assertTrue(runCatching { ToneId("") }.isFailure)
        assertTrue(runCatching { GenreId("") }.isFailure)
        // Valid optional absence and valid present values accepted.
        assertTrue(create(null, null, null, null).isSuccess)
        assertTrue(create("skill-a", "1", "formal", "novel").isSuccess)
        // Direct construction also rejects a partial Skill pair.
        assertTrue(
            runCatching {
                CloudEngineIdentity(
                    ProviderId("example-provider"), ModelId("example-model"),
                    "0".repeat(64), BaselineVersion("baseline-v1"),
                    SkillId("skill-a"), null, null, null,
                    PromptVersion("prompt-v1"), PromptHash("1".repeat(64)),
                    ProcessingVersion("1"),
                )
            }.isFailure,
        )
    }

    @Test
    fun identityHasNoGlossaryOrSecretField() {
        val fieldNames = CloudEngineIdentity::class.java.declaredFields.map { it.name }
        assertTrue(fieldNames.none { it.contains("glossary", true) })
        assertTrue(fieldNames.none { it.contains("key", true) })
        assertTrue(fieldNames.none { it.contains("secret", true) })
        assertTrue(fieldNames.none { it.contains("credential", true) })
    }
}
