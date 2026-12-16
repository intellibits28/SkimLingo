package ai.voxnexus.mt.demo.document

/**
 * Frozen M2 Stage 0 inline XHTML placeholder policy (Decision 2 / Option 2A-Hybrid).
 * Contains policy constants and pure-JVM verification helpers only; no EPUB parser or I/O logic.
 */
object InlineMarkupPolicy {
    /** Supported inline XHTML elements eligible for adapter-owned placeholder preservation. */
    val ALLOWED_INLINE_TAGS: Set<String> = setOf("em", "strong", "i", "b", "a", "sup", "sub", "mark", "img")

    /**
     * Inline tags whose placeholder mismatch MUST preserve the original block and fail with
     * [TranslationFailureKind.PLACEHOLDER_MISMATCH] (never silently dropped).
     */
    val NON_DROPPABLE_TAGS: Set<String> = setOf("a", "img")

    /**
     * Stylistic-only inline tags that may allow at most [MAX_STYLISTIC_PLAIN_TEXT_RETRIES]
     * plain-text retry with [TranslationWarning.INLINE_MARKUP_DROPPED] when no non-droppable tag is present.
     */
    val STYLISTIC_RETRY_TAGS: Set<String> = setOf("em", "strong", "i", "b", "sup", "sub", "mark")

    /**
     * Emphasis and highlight placeholder tag names eligible for emphasis-stripped fallback retry
     * (across both EPUB XHTML and Markdown) while keeping code, links, math, images, and notes intact.
     */
    val EMPHASIS_FALLBACK_TAGS: Set<String> = setOf(
        "em", "strong", "i", "b", "mark", "bold", "italic", "strike",
    )

    /**
     * Atomic reference/media markers that are repaired by re-appending at block end when dropped
     * rather than failing the block or losing the asset reference.
     */
    val REPAIRABLE_ATOM_TAGS: Set<String> = setOf("img", "note")

    const val MAX_STYLISTIC_PLAIN_TEXT_RETRIES: Int = 1

    /** ASCII placeholder token shape (`X<TYPE><N>X`, e.g. `XEM1X`, `XA1X`, `XSTRONG2X`). */
    val PLACEHOLDER_TOKEN_PATTERN: Regex = Regex("^X[A-Z]+[1-9][0-9]*X$")
    private val ANY_PLACEHOLDER_REGEX: Regex = Regex("X[A-Z]+[1-9][0-9]*X")
    private val PLACEHOLDER_TAG_EXTRACT: Regex = Regex("^X([A-Z]+?)(?:END)?[1-9][0-9]*X$")
    private val WHITESPACE_RUN: Regex = Regex("\\s+")

    enum class MismatchAction {
        FAIL_PRESERVE_ORIGINAL,
        RETRY_PLAIN_TEXT_ONCE_WITH_WARNING,
    }

    /** Determines fallback action when placeholder verification fails for a block containing [tagsInBlock]. */
    fun mismatchActionFor(tagsInBlock: Set<String>): MismatchAction {
        if (tagsInBlock.isEmpty()) return MismatchAction.FAIL_PRESERVE_ORIGINAL
        val normalized = tagsInBlock.map { it.lowercase() }.toSet()
        if (normalized.any { it in NON_DROPPABLE_TAGS }) return MismatchAction.FAIL_PRESERVE_ORIGINAL
        return if (normalized.all { it in STYLISTIC_RETRY_TAGS }) {
            MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING
        } else {
            MismatchAction.FAIL_PRESERVE_ORIGINAL
        }
    }

    /**
     * Verifies that every expected ASCII placeholder token occurs exact-once in [translatedText].
     * Returns false if any token is missing, duplicated, or malformed.
     */
    fun verifyExactOncePlaceholders(translatedText: String, expectedPlaceholders: List<String>): Boolean {
        if (expectedPlaceholders.isEmpty()) return true
        if (expectedPlaceholders.distinct().size != expectedPlaceholders.size) return false
        return expectedPlaceholders.all { token ->
            PLACEHOLDER_TOKEN_PATTERN.matches(token) && countOccurrences(translatedText, token) == 1
        }
    }

    fun tagOfPlaceholder(token: String): String? {
        val match = PLACEHOLDER_TAG_EXTRACT.matchEntire(token.trim()) ?: return null
        return match.groupValues[1].lowercase().takeIf { it.isNotEmpty() }
    }

    fun isEmphasisPlaceholder(token: String): Boolean =
        tagOfPlaceholder(token) in EMPHASIS_FALLBACK_TAGS

    fun isRepairableAtomPlaceholder(token: String): Boolean =
        tagOfPlaceholder(token) in REPAIRABLE_ATOM_TAGS

    fun partitionEmphasisPlaceholders(expectedPlaceholders: List<String>): Pair<List<String>, List<String>> {
        val emphasis = ArrayList<String>(expectedPlaceholders.size)
        val nonEmphasis = ArrayList<String>(expectedPlaceholders.size)
        for (token in expectedPlaceholders) {
            if (isEmphasisPlaceholder(token)) {
                emphasis += token
            } else {
                nonEmphasis += token
            }
        }
        return emphasis to nonEmphasis
    }

    fun stripEmphasisPlaceholders(
        text: String,
        expectedPlaceholders: List<String>,
    ): Pair<String, List<String>> {
        val (emphasisTokens, remainingTokens) = partitionEmphasisPlaceholders(expectedPlaceholders)
        val stripped = stripPlaceholderTokens(text, emphasisTokens)
        return stripped to remainingTokens
    }

    /**
     * Checks whether [translatedText] preserves all non-repairable [expectedPlaceholders] exact-once
     * and contains no unexpected or duplicated placeholders, returning the list of dropped
     * repairable atom tokens (`XIMG<N>X` / `XNOTE<N>X`), or `null` if non-repairable integrity failed.
     */
    fun findDroppedRepairableAtoms(
        translatedText: String,
        expectedPlaceholders: List<String>,
    ): List<String>? {
        if (expectedPlaceholders.isEmpty()) {
            return if (ANY_PLACEHOLDER_REGEX.containsMatchIn(translatedText)) null else emptyList()
        }
        if (expectedPlaceholders.distinct().size != expectedPlaceholders.size) return null
        val expectedSet = expectedPlaceholders.toSet()
        for (match in ANY_PLACEHOLDER_REGEX.findAll(translatedText)) {
            if (match.value !in expectedSet) return null
        }
        val dropped = mutableListOf<String>()
        for (token in expectedPlaceholders) {
            if (!PLACEHOLDER_TOKEN_PATTERN.matches(token)) return null
            val count = countOccurrences(translatedText, token)
            if (isRepairableAtomPlaceholder(token)) {
                if (count > 1) return null
                if (count == 0) dropped += token
            } else {
                if (count != 1) return null
            }
        }
        return dropped
    }

    /** Removes placeholder tokens not in [keepTokens] and collapses extra spaces cleanly. */
    fun cleanPlaceholderDebris(
        text: String,
        keepTokens: Set<String> = emptySet(),
    ): String {
        var cleaned = text
        for (match in ANY_PLACEHOLDER_REGEX.findAll(text).map { it.value }.distinct().sortedByDescending { it.length }) {
            if (match !in keepTokens) {
                cleaned = cleaned.replace(match, " ")
            }
        }
        return cleaned.replace(WHITESPACE_RUN, " ").trim()
    }

    /** Derives lowercased HTML/XHTML tag names from [placeholders] (`XEM1X` -> `"em"`, `XAEND2X` -> `"a"`). */
    fun tagsFromPlaceholders(placeholders: Collection<String>): Set<String> {
        if (placeholders.isEmpty()) return emptySet()
        val tags = LinkedHashSet<String>()
        for (token in placeholders) {
            tagOfPlaceholder(token)?.let { tags += it }
        }
        return tags
    }

    /** Strips adapter-owned [placeholders] from [text] for single stylistic plain-text retry. */
    fun stripPlaceholderTokens(text: String, placeholders: Collection<String>): String {
        if (placeholders.isEmpty()) return text.trim()
        var stripped = text
        for (token in placeholders.distinct().sortedByDescending { it.length }) {
            stripped = stripped.replace(token, " ")
        }
        return stripped.replace(WHITESPACE_RUN, " ").trim()
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var index = haystack.indexOf(needle)
        while (index >= 0) {
            count++
            index = haystack.indexOf(needle, index + needle.length)
        }
        return count
    }
}

/**
 * Frozen M2 Stage 0 EPUB archive safety profile (Decision 4 / Option 4A).
 * Numeric thresholds and rejection rules for Stage 1+ EPUB intake/extraction; no EPUB implementation here.
 */
object EpubArchiveSafetyLimits {
    const val MAX_COMPRESSED_ARCHIVE_BYTES: Long = 50L * 1024L * 1024L
    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Long = 150L * 1024L * 1024L
    const val MAX_SINGLE_BINARY_ENTRY_BYTES: Long = 10L * 1024L * 1024L
    const val MAX_SINGLE_TEXT_ENTRY_BYTES: Long = 2L * 1024L * 1024L
    const val MAX_ENTRY_COUNT: Int = 2_000
    const val RATIO_GUARD_MIN_UNCOMPRESSED_BYTES: Long = 1L * 1024L * 1024L
    const val MAX_COMPRESSION_RATIO: Int = 100
    const val FREE_SPACE_MARGIN_BYTES: Long = 64L * 1024L * 1024L

    /** Strict rejection paths for encrypted/DRM-protected packages in M2 MVP. */
    val REJECTED_DRM_PATHS: Set<String> = setOf(
        "META-INF/encryption.xml",
        "META-INF/rights.xml",
    )

    /** Fixed-layout OPF `rendition:layout` value strictly rejected in M2 MVP. */
    const val REJECTED_RENDITION_LAYOUT: String = "pre-paginated"

    /** Elements ignored during reflowable XHTML block extraction (left untouched in archive). */
    val IGNORED_EXTRACTION_ELEMENTS: Set<String> = setOf("script", "style", "svg")

    const val ALLOW_EXTERNAL_XML_ENTITIES: Boolean = false
    const val ALLOW_EXTERNAL_DTD_LOADING: Boolean = false
    const val REJECT_PATH_TRAVERSAL: Boolean = true
    const val REJECT_DUPLICATE_NORMALIZED_PATHS: Boolean = true
}

/** Approved output reconstruction modes for EPUB export (BILINGUAL default). */
enum class EpubOutputMode {
    BILINGUAL,
    TRANSLATION_ONLY,
}
