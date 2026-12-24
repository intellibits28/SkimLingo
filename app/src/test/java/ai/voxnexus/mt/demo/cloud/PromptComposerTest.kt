package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-05 composer tests: pinned prompt-hash vector (Authorization
 * Request f0e61797...), structural identity binding (E1), layer
 * order (E3), placeholder extraction (E8/G-07).
 */
class PromptComposerTest {

    private val config = CloudConfig(
        providerId = ProviderId("example-provider"),
        modelId = ModelId("example-model"),
        endpoint = NormalizedEndpoint.normalize(
            "https://api.example.com/v1",
        ).getOrThrow(),
    )
    private val baseline = BaselineAsset(
        id = "my-baseline",
        version = 1,
        body = "Write natural Myanmar. Keep names and numbers accurate.",
    )

    private fun compose(
        baseline: BaselineAsset = this.baseline,
        skill: SkillAsset? = null,
        tone: ToneId? = null,
        glossary: List<GlossaryEntry>? = null,
        payload: String = "Hello XEM1X world XEM2X.",
    ): ComposedPrompt = PromptComposer().compose(
        config = config,
        baseline = baseline,
        skill = skill,
        tone = tone,
        genre = null,
        glossary = glossary,
        contextPolicyId = null,
        contextPolicyVersion = null,
        contextText = null,
        sourceLanguage = "en",
        targetLanguage = "my",
        sourcePayload = payload,
    )

    @Test
    fun pinnedPromptHashVector() {
        val composed = compose()
        assertEquals(
            "[accuracy]\n" +
                "Preserve placeholders such as XEM1X exactly. " +
                "Translate faithfully.\n" +
                "[baseline:my-baseline/1]\n" +
                "Write natural Myanmar. Keep names and numbers accurate.\n",
            composed.systemText,
        )
        assertEquals(
            "97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0",
            composed.engineIdentity.promptHash.value,
        )
    }

    @Test
    fun identityChangesWithEveryLayer() {
        val base = compose().requestIdentity.digest
        assertNotEquals(
            base,
            compose(baseline = baseline.copy(version = 2))
                .requestIdentity.digest,
        )
        assertNotEquals(
            base,
            compose(skill = SkillAsset("novel", 1, "Keep dialogue natural."))
                .requestIdentity.digest,
        )
        assertNotEquals(
            base,
            compose(tone = ToneId("formal")).requestIdentity.digest,
        )
        assertNotEquals(
            base,
            compose(glossary = emptyList()).requestIdentity.digest,
        )
        assertNotEquals(
            compose(glossary = emptyList()).requestIdentity.digest,
            compose(
                glossary = listOf(GlossaryEntry("chapter", "Chapter")),
            ).requestIdentity.digest,
        )
        assertNotEquals(
            base,
            compose(payload = "Different.").requestIdentity.digest,
        )
    }

    @Test
    fun layerOrderAndPlaceholders() {
        val composed = compose(
            skill = SkillAsset("novel", 1, "Keep dialogue natural."),
            tone = ToneId("formal"),
            glossary = listOf(GlossaryEntry("chapter", "Chapter")),
        )
        val text = composed.systemText
        assertTrue(text.indexOf("[accuracy]") < text.indexOf("[baseline:"))
        assertTrue(text.indexOf("[baseline:") < text.indexOf("[skill:"))
        assertTrue(text.indexOf("[skill:") < text.indexOf("[style]"))
        assertTrue(text.indexOf("[style]") < text.indexOf("[glossary]"))
        assertEquals(setOf("XEM1X", "XEM2X"), composed.expectedPlaceholders)
        assertEquals("Hello XEM1X world XEM2X.", composed.userText)
    }
}
