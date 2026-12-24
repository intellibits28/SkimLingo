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
    ): ComposedPrompt {
        val systemText = buildSystemText(
            baseline, skill, tone, genre, glossary, contextText,
        )
        val promptHash = PromptHash(promptHash(systemText))
        val engineIdentity = CloudEngineIdentity(
            providerId = config.providerId,
            modelId = config.modelId,
            endpointHash = config.endpoint.identityHash,
            baselineVersion = BaselineVersion(
                "${baseline.id}/${baseline.version}",
            ),
            skillId = skill?.let { SkillId(it.id) },
            skillVersion = skill?.let { SkillVersion(it.version.toString()) },
            tone = tone,
            genre = genre,
            promptVersion = PromptVersion(TEMPLATE_VERSION),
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
        baseline: BaselineAsset,
        skill: SkillAsset?,
        tone: ToneId?,
        genre: GenreId?,
        glossary: List<GlossaryEntry>?,
        contextText: String?,
    ): String {
        val sections = mutableListOf<String>()
        sections += "[accuracy]\n" + ACCURACY_LAYER
        sections += "[baseline:${baseline.id}/${baseline.version}]\n" +
            baseline.body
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
