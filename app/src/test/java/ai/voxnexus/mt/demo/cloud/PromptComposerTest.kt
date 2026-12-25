package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-05 composer tests: pinned prompt-hash vector (Authorization
 * Request f0e61797...), structural identity binding (E1), layer
 * order (E3), placeholder extraction (E8/G-07).
 *
 * WP-07 Option 2: book pinned vector above is unchanged; the
 * single-text tests pin the direction layer, target-aware baseline
 * and identity binding for Home single-text only.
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


    private fun composeSingle(
        source: String,
        target: String,
        baseline: BaselineAsset? = this.baseline,
        payload: String = "Hello.",
    ): ComposedPrompt = PromptComposer().composeSingleText(
        config = config,
        baseline = baseline,
        sourceLanguage = source,
        targetLanguage = target,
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

    @Test
    fun singleTextMyanmarToEnglishOmitsMyanmarBaseline() {
        val composed = composeSingle(source = "my", target = "en")
        assertTrue(
            composed.systemText.contains(
                "[direction]\n" +
                    "Translate from Myanmar (my) to English (en). " +
                    "Return only the translation. " +
                    "Do not greet, answer, or explain.",
            ),
        )
        assertFalse(composed.systemText.contains("[baseline:"))
        assertFalse(
            composed.systemText.contains("Write natural Myanmar"),
        )
        assertEquals(
            PromptComposer.NO_BASELINE_VERSION,
            composed.engineIdentity.baselineVersion.value,
        )
        assertEquals(
            PromptComposer.SINGLE_TEXT_TEMPLATE_VERSION,
            composed.engineIdentity.promptVersion.value,
        )
        // Identity binds the exact system text sent (WP-05 E1).
        assertEquals(
            PromptComposer.promptHash(composed.systemText),
            composed.engineIdentity.promptHash.value,
        )
    }

    @Test
    fun singleTextEnglishToMyanmarKeepsBaseline() {
        val composed = composeSingle(source = "en", target = "my")
        assertTrue(
            composed.systemText.contains(
                "Translate from English (en) to Myanmar (my). " +
                    "Return only the translation.",
            ),
        )
        assertTrue(
            composed.systemText.contains(
                "[baseline:my-baseline/1]\n" +
                    "Write natural Myanmar. " +
                    "Keep names and numbers accurate.",
            ),
        )
        assertEquals(
            "my-baseline/1",
            composed.engineIdentity.baselineVersion.value,
        )
        assertEquals(
            PromptComposer.promptHash(composed.systemText),
            composed.engineIdentity.promptHash.value,
        )
    }

    @Test
    fun singleTextNonMyanmarTargetNeedsNoBaseline() {
        val composed = composeSingle(
            source = "my", target = "en", baseline = null,
        )
        assertEquals(
            PromptComposer.NO_BASELINE_VERSION,
            composed.engineIdentity.baselineVersion.value,
        )
    }

    @Test
    fun singleTextIdentityDiffersFromBookAndByDirection() {
        val book = compose(payload = "Hello.")
        val singleEnMy = composeSingle(
            source = "en", target = "my", payload = "Hello.",
        )
        val singleMyEn = composeSingle(
            source = "my", target = "en", payload = "Hello.",
        )
        // Direction layer changes prompt hash and identity vs book.
        assertNotEquals(
            book.engineIdentity.promptHash.value,
            singleEnMy.engineIdentity.promptHash.value,
        )
        assertNotEquals(
            book.requestIdentity.digest,
            singleEnMy.requestIdentity.digest,
        )
        assertNotEquals(
            singleEnMy.requestIdentity.digest,
            singleMyEn.requestIdentity.digest,
        )
        // Book template version is untouched by the amendment.
        assertEquals(
            PromptComposer.TEMPLATE_VERSION,
            book.engineIdentity.promptVersion.value,
        )
    }
}
