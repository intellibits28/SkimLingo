package ai.voxnexus.mt.demo.cloud

import java.io.ByteArrayOutputStream

/**
 * WP-05 prompt composition (Scope Freeze 6bd5e28c..., E1-E3/E7/E8).
 * Returns prompt text together with structurally bound engine and
 * request identity, closing the WP-04 caller-enforced identity note:
 * identity is computed from the same inputs that produced the
 * prompt, in one place.
 *
 * Layer presentation order is fixed (accuracy, Baseline, Skill,
 * tone/genre, glossary, context); this does not settle OR-06
 * conflict priority -- no hierarchy is invented. Not wired into the
 * app in WP-05 (WP-06 book / WP-07 Home consume it).
 *
 * WP-07 Option 2 amendment: [compose] (book path) is byte-identical
 * to WP-05/WP-06. [composeSingleText] adds an explicit direction
 * layer and a target-aware baseline BEFORE prompt hashing, so the
 * prompt hash and request identity bind the exact system text sent
 * for Home single-text. Book prompt bytes/identity do not change.
 */
data class ComposedPrompt(
    val systemText: String,
    val userText: String,
    val engineIdentity: CloudEngineIdentity,
    val requestIdentity: CloudRequestIdentity,
    val expectedPlaceholders: Set<String>,
)

class PromptComposer(
    private val contextHmac: ContextHmac? = null,
) {
    fun compose(
        config: CloudConfig,
        baseline: BaselineAsset,
        skill: SkillAsset?,
        tone: ToneId?,
        genre: GenreId?,
        glossary: List<GlossaryEntry>?,
        contextPolicyId: String?,
        contextPolicyVersion: Int?,
        contextText: String?,
        sourceLanguage: String,
        targetLanguage: String,
        sourcePayload: String,
        processingVersion: ProcessingVersion =
            ProcessingVersion(DEFAULT_PROCESSING_VERSION),
    ): ComposedPrompt = composeInternal(
        config = config,
        baseline = baseline,
        skill = skill,
        tone = tone,
        genre = genre,
        glossary = glossary,
        contextPolicyId = contextPolicyId,
        contextPolicyVersion = contextPolicyVersion,
        contextText = contextText,
        sourceLanguage = sourceLanguage,
        targetLanguage = targetLanguage,
        sourcePayload = sourcePayload,
        processingVersion = processingVersion,
        direction = null,
        promptTemplateVersion = TEMPLATE_VERSION,
    )

    /**
     * WP-07 Home single-text composition. Adds an explicit
     * source-to-target direction plus return-only-translation
     * instruction before hashing (short conversational input must be
     * translated, not answered). The Myanmar baseline applies only
     * when the target is Myanmar ("my"); for any other target it is
     * omitted entirely and the identity baseline version is
     * [NO_BASELINE_VERSION], so a missing Myanmar baseline never
     * blocks a non-Myanmar target. A Myanmar target still requires
     * the baseline (fail closed, as before).
     */
    fun composeSingleText(
        config: CloudConfig,
        baseline: BaselineAsset?,
        sourceLanguage: String,
        targetLanguage: String,
        sourcePayload: String,
        processingVersion: ProcessingVersion =
            ProcessingVersion(DEFAULT_PROCESSING_VERSION),
    ): ComposedPrompt {
        val effectiveBaseline = if (targetLanguage == "my") {
            requireNotNull(baseline) {
                "Myanmar baseline required for Myanmar target"
            }
        } else {
            null
        }
        return composeInternal(
            config = config,
            baseline = effectiveBaseline,
            skill = null,
            tone = null,
            genre = null,
            glossary = null,
            contextPolicyId = null,
            contextPolicyVersion = null,
            contextText = null,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            sourcePayload = sourcePayload,
            processingVersion = processingVersion,
            direction = directionLayer(sourceLanguage, targetLanguage),
            promptTemplateVersion = SINGLE_TEXT_TEMPLATE_VERSION,
        )
    }

    private fun composeInternal(
        config: CloudConfig,
        baseline: BaselineAsset?,
        skill: SkillAsset?,
        tone: ToneId?,
        genre: GenreId?,
        glossary: List<GlossaryEntry>?,
        contextPolicyId: String?,
        contextPolicyVersion: Int?,
        contextText: String?,
        sourceLanguage: String,
        targetLanguage: String,
        sourcePayload: String,
        processingVersion: ProcessingVersion,
        direction: String?,
        promptTemplateVersion: String,
    ): ComposedPrompt {
        val systemText = buildSystemText(
            baseline, skill, tone, genre, glossary, contextText,
            direction,
        )
        val promptHash = PromptHash(promptHash(systemText))
        val engineIdentity = CloudEngineIdentity(
            providerId = config.providerId,
            modelId = config.modelId,
            endpointHash = config.endpoint.identityHash,
            baselineVersion = BaselineVersion(
                baseline?.let { "${it.id}/${it.version}" }
                    ?: NO_BASELINE_VERSION,
            ),
            skillId = skill?.let { SkillId(it.id) },
            skillVersion = skill?.let { SkillVersion(it.version.toString()) },
            tone = tone,
            genre = genre,
            promptVersion = PromptVersion(promptTemplateVersion),
            promptHash = promptHash,
            processingVersion = processingVersion,
        )
        val contextRepresentation = when {
            contextPolicyId == null -> null
            contextHmac == null -> throw IllegalStateException(
                "context policy supplied without ContextHmac",
            )
            else -> contextHmac.representation(
                policyId = contextPolicyId,
                policyVersion = requireNotNull(contextPolicyVersion) {
                    "contextPolicyVersion required with contextPolicyId"
                },
                context = contextText,
            )
        }
        val requestIdentity = CloudRequestIdentity(
            engineIdentityDigest = engineIdentity.identityHash,
            sourcePayloadDigest = sha256Hex(
                sourcePayload.toByteArray(Charsets.UTF_8),
            ),
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            glossaryFingerprint = glossary?.let {
                GlossaryFingerprint.fingerprint(it)
            },
            contextRepresentation = contextRepresentation,
        )
        return ComposedPrompt(
            systemText = systemText,
            userText = sourcePayload,
            engineIdentity = engineIdentity,
            requestIdentity = requestIdentity,
            expectedPlaceholders = extractPlaceholders(sourcePayload),
        )
    }

    private fun buildSystemText(
        baseline: BaselineAsset?,
        skill: SkillAsset?,
        tone: ToneId?,
        genre: GenreId?,
        glossary: List<GlossaryEntry>?,
        contextText: String?,
        direction: String?,
    ): String {
        val sections = mutableListOf<String>()
        sections += "[accuracy]\n" + ACCURACY_LAYER
        if (direction != null) {
            sections += "[direction]\n" + direction
        }
        if (baseline != null) {
            sections += "[baseline:${baseline.id}/${baseline.version}]\n" +
                baseline.body
        }
        if (skill != null) {
            sections += "[skill:${skill.id}/${skill.version}]\n" + skill.body
        }
        if (tone != null || genre != null) {
            val parts = listOfNotNull(
                tone?.let { "tone=${it.value}" },
                genre?.let { "genre=${it.value}" },
            )
            sections += "[style]\n" + parts.joinToString(" ")
        }
        if (!glossary.isNullOrEmpty()) {
            val lines = glossary
                .sortedWith(
                    compareBy<GlossaryEntry> { it.source }
                        .thenBy { it.target },
                )
                .joinToString("\n") { "${it.source} -> ${it.target}" }
            sections += "[glossary]\n$lines"
        }
        if (contextText != null) {
            sections += "[context]\n$contextText"
        }
        return sections.joinToString("\n") + "\n"
    }

    companion object {
        const val TEMPLATE_VERSION: String = "prompt-template-v1"
        const val SINGLE_TEXT_TEMPLATE_VERSION: String =
            "prompt-template-single-text-v1"
        const val NO_BASELINE_VERSION: String = "none/0"

        /** WP-07 single-text direction layer (ASCII only). */
        fun directionLayer(
            sourceLanguage: String,
            targetLanguage: String,
        ): String =
            "Translate from ${languageName(sourceLanguage)} " +
                "($sourceLanguage) to ${languageName(targetLanguage)} " +
                "($targetLanguage). Return only the translation. " +
                "Do not greet, answer, or explain."

        private fun languageName(code: String): String = when (code) {
            "en" -> "English"
            "my" -> "Myanmar"
            else -> code
        }
        const val DEFAULT_PROCESSING_VERSION: String = "cloud-processing-v1"
        const val ACCURACY_LAYER: String =
            "Preserve placeholders such as XEM1X exactly. " +
                "Translate faithfully."

        private val PLACEHOLDER_REGEX = Regex("XEM[0-9]+X")

        fun extractPlaceholders(payload: String): Set<String> =
            PLACEHOLDER_REGEX.findAll(payload).map { it.value }.toSet()

        /** E2: SHA-256 of canonical prompt bytes. */
        fun promptHash(systemText: String): String {
            val raw = systemText.toByteArray(Charsets.UTF_8)
            val out = ByteArrayOutputStream()
            out.write(
                "skimlingo-cloud-prompt-v1\n".toByteArray(Charsets.UTF_8),
            )
            out.write("system=${raw.size}:".toByteArray(Charsets.UTF_8))
            out.write(raw)
            out.write('\n'.code)
            return sha256Hex(out.toByteArray())
        }
    }
}
