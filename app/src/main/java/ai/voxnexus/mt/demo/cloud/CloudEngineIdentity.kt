package ai.voxnexus.mt.demo.cloud

import java.io.ByteArrayOutputStream

/**
 * WP-01 Cloud engine identity (Scope Freeze Section 5, Owner decisions
 * A and F).
 *
 * [CloudEngineIdentity] is an engine/configuration identity component ONLY.
 * It is NOT a full cache identity or job identity and MUST NOT be used
 * alone as a complete cache key or job key. Before cache/job-key use it
 * must be composed with the applicable independent request/document
 * identity components: source content identity/hash, source language,
 * target language, applicable book glossary identity/fingerprint (WP-06
 * extension point), and per-request context identity/policy. Single-text
 * Cloud v1 has no glossary (D-13); the composite identity represents
 * glossary absence where applicable. This type is glossary-independent and
 * has no glossary field.
 *
 * It is fully separate from Local cache/job identity, which is unchanged
 * (D-04/D-15). API-key material, credential markers, and user content are
 * never identity inputs.
 */

@JvmInline
value class BaselineVersion(val value: String) {
    init {
        require(value.isNotEmpty()) { "baselineVersion must not be empty" }
    }

    override fun toString(): String = value
}

@JvmInline
value class SkillId(val value: String) {
    init {
        require(value.isNotEmpty()) { "skillId must not be empty when present" }
        require(value.none { it.isISOControl() }) { "skillId must not contain control characters" }
    }

    override fun toString(): String = value
}

@JvmInline
value class SkillVersion(val value: String) {
    init {
        require(value.isNotEmpty()) { "skillVersion must not be empty when present" }
    }

    override fun toString(): String = value
}

/**
 * Tone metadata identifier. Present-empty is invalid and rejected here; it
 * is never silently converted to absent. (The canonical encoding still
 * distinguishes absent from present-empty -- see CI-V2 -- but present-empty
 * is not a valid user-facing state.) WP-05 supplies actual values.
 */
@JvmInline
value class ToneId(val value: String) {
    init {
        require(value.isNotEmpty()) { "tone must not be empty when present" }
        require(value.none { it.isISOControl() }) { "tone must not contain control characters" }
    }

    override fun toString(): String = value
}

/** Genre metadata identifier; same rules as [ToneId]. WP-05 supplies values. */
@JvmInline
value class GenreId(val value: String) {
    init {
        require(value.isNotEmpty()) { "genre must not be empty when present" }
        require(value.none { it.isISOControl() }) { "genre must not contain control characters" }
    }

    override fun toString(): String = value
}

@JvmInline
value class PromptVersion(val value: String) {
    init {
        require(value.isNotEmpty()) { "promptVersion must not be empty" }
    }

    override fun toString(): String = value
}

@JvmInline
value class PromptHash(val value: String) {
    init {
        require(value.isNotEmpty()) { "promptHash must not be empty" }
    }

    override fun toString(): String = value
}

@JvmInline
value class ProcessingVersion(val value: String) {
    init {
        require(value.isNotEmpty()) { "processingVersion must not be empty" }
    }

    override fun toString(): String = value
}

/**
 * Frozen identity field structure (schema version 1). Frozen canonical
 * positions: skillId = 6th, skillVersion = 7th, tone = 8th, genre = 9th
 * encoded field. Reordering, adding, or removing fields requires a
 * separate Owner decision and a new identity schema version.
 *
 * Field invariants: providerId/modelId/endpointHash/baselineVersion/
 * processingVersion required non-empty; skillId + skillVersion optional
 * pair (both present non-empty or both absent, no partial pair); tone and
 * genre independently optional with present-empty rejected;
 * promptVersion + promptHash required pair, both non-empty.
 */
data class CloudEngineIdentity(
    val providerId: ProviderId,
    val modelId: ModelId,
    val endpointHash: String,
    val baselineVersion: BaselineVersion,
    val skillId: SkillId?,
    val skillVersion: SkillVersion?,
    val tone: ToneId?,
    val genre: GenreId?,
    val promptVersion: PromptVersion,
    val promptHash: PromptHash,
    val processingVersion: ProcessingVersion,
) {
    init {
        require(endpointHash.isNotEmpty()) { "endpointHash must not be empty" }
        require((skillId == null) == (skillVersion == null)) {
            "skillId and skillVersion must be both present or both absent"
        }
    }

    val schemaVersion: Int get() = SCHEMA_VERSION

    /** SHA-256 hex digest of the canonical encoding (see [canonicalBytes]). */
    val identityHash: String
        get() = sha256Hex(canonicalBytes())

    /**
     * Canonical byte sequence: domain-separation header line, then one
     * LF-terminated line per field in the fixed authoritative order. A
     * present field encodes as `name=present:<UTF-8 byte length>:<raw
     * UTF-8 bytes>`; an absent optional field encodes as `name=absent`,
     * distinct from present-empty (`name=present:0:`).
     */
    fun canonicalBytes(): ByteArray = encodeCanonicalFields(
        listOf(
            "schemaVersion" to SCHEMA_VERSION.toString(),
            "providerId" to providerId.value,
            "modelId" to modelId.value,
            "endpointHash" to endpointHash,
            "baselineVersion" to baselineVersion.value,
            "skillId" to skillId?.value,
            "skillVersion" to skillVersion?.value,
            "tone" to tone?.value,
            "genre" to genre?.value,
            "promptVersion" to promptVersion.value,
            "promptHash" to promptHash.value,
            "processingVersion" to processingVersion.value,
        ),
    )

    companion object {
        const val SCHEMA_VERSION: Int = 1
        const val DOMAIN_HEADER: String = "skimlingo-cloud-identity/v1"

        /**
         * Validating factory over raw nullable inputs, so required-field
         * absence/emptiness, partial Skill pairs, and present-empty
         * tone/genre are rejected as values rather than only at compile
         * time. Empty values are never converted to absent.
         */
        fun create(
            providerId: String?,
            modelId: String?,
            endpointHash: String?,
            baselineVersion: String?,
            skillId: String?,
            skillVersion: String?,
            tone: String?,
            genre: String?,
            promptVersion: String?,
            promptHash: String?,
            processingVersion: String?,
        ): Result<CloudEngineIdentity> = runCatching {
            require(!providerId.isNullOrEmpty()) { "providerId is required" }
            require(!modelId.isNullOrEmpty()) { "modelId is required" }
            require(!endpointHash.isNullOrEmpty()) { "endpointHash is required" }
            require(!baselineVersion.isNullOrEmpty()) { "baselineVersion is required" }
            require((skillId == null) == (skillVersion == null)) {
                "skillId and skillVersion must be both present or both absent"
            }
            require(skillId == null || skillId.isNotEmpty()) { "skillId must not be empty" }
            require(skillVersion == null || skillVersion.isNotEmpty()) {
                "skillVersion must not be empty"
            }
            require(tone == null || tone.isNotEmpty()) {
                "tone must not be empty when present"
            }
            require(genre == null || genre.isNotEmpty()) {
                "genre must not be empty when present"
            }
            require(!promptVersion.isNullOrEmpty()) { "promptVersion is required" }
            require(!promptHash.isNullOrEmpty()) { "promptHash is required" }
            require(!processingVersion.isNullOrEmpty()) { "processingVersion is required" }
            CloudEngineIdentity(
                providerId = ProviderId(providerId!!),
                modelId = ModelId(modelId!!),
                endpointHash = endpointHash!!,
                baselineVersion = BaselineVersion(baselineVersion!!),
                skillId = skillId?.let { SkillId(it) },
                skillVersion = skillVersion?.let { SkillVersion(it) },
                tone = tone?.let { ToneId(it) },
                genre = genre?.let { GenreId(it) },
                promptVersion = PromptVersion(promptVersion!!),
                promptHash = PromptHash(promptHash!!),
                processingVersion = ProcessingVersion(processingVersion!!),
            )
        }
    }
}

/**
 * Canonical field encoder shared by [CloudEngineIdentity.canonicalBytes].
 * Internal so tests can pin encoding-level vectors (e.g. CI-V2
 * present-empty) that are not valid user-facing states.
 */
internal fun encodeCanonicalFields(fields: List<Pair<String, String?>>): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(CloudEngineIdentity.DOMAIN_HEADER.toByteArray(Charsets.UTF_8))
    out.write('\n'.code)
    for ((name, value) in fields) {
        if (value == null) {
            out.write("$name=absent\n".toByteArray(Charsets.UTF_8))
        } else {
            val raw = value.toByteArray(Charsets.UTF_8)
            out.write("$name=present:${raw.size}:".toByteArray(Charsets.UTF_8))
            out.write(raw)
            out.write('\n'.code)
        }
    }
    return out.toByteArray()
}
