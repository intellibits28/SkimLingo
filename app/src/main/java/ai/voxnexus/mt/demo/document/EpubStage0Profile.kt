package ai.voxnexus.mt.demo.document

/**
 * Frozen M2 Stage 0 inline XHTML placeholder policy (Decision 2 / Option 2A-Hybrid).
 * Contains policy constants and pure-JVM verification helpers only; no EPUB parser or I/O logic.
 */
object InlineMarkupPolicy {
    /** Supported inline XHTML elements eligible for adapter-owned placeholder preservation. */
    val ALLOWED_INLINE_TAGS: Set<String> = setOf("em", "strong", "i", "b", "a", "sup", "sub")

    /**
     * Inline tags whose placeholder mismatch MUST preserve the original block and fail with
     * [TranslationFailureKind.PLACEHOLDER_MISMATCH] (never silently dropped).
     */
    val NON_DROPPABLE_TAGS: Set<String> = setOf("a")

    /**
     * Stylistic-only inline tags that may allow at most [MAX_STYLISTIC_PLAIN_TEXT_RETRIES]
     * plain-text retry with [TranslationWarning.INLINE_MARKUP_DROPPED] when no non-droppable tag is present.
     */
    val STYLISTIC_RETRY_TAGS: Set<String> = setOf("em", "strong", "i", "b", "sup", "sub")

    const val MAX_STYLISTIC_PLAIN_TEXT_RETRIES: Int = 1

    /** ASCII placeholder token shape (`X<TYPE><N>X`, e.g. `XEM1X`, `XA1X`, `XSTRONG2X`). */
    val PLACEHOLDER_TOKEN_PATTERN: Regex = Regex("^X[A-Z]+[1-9][0-9]*X$")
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

    /** Derives lowercased HTML/XHTML tag names from [placeholders] (`XEM1X` -> `"em"`, `XAEND2X` -> `"a"`). */
    fun tagsFromPlaceholders(placeholders: Collection<String>): Set<String> {
        if (placeholders.isEmpty()) return emptySet()
        val tags = LinkedHashSet<String>()
        for (token in placeholders) {
            val match = PLACEHOLDER_TAG_EXTRACT.matchEntire(token.trim()) ?: continue
            val rawTag = match.groupValues[1].lowercase()
            if (rawTag.isNotEmpty()) {
                tags += rawTag
            }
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
