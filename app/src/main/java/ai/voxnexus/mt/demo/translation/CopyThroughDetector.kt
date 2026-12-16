package ai.voxnexus.mt.demo.translation

import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.LanguagePair
import java.util.Locale

/**
 * Pure-JVM detector for untranslated source copy-through on translatable prose segments.
 *
 * Excludes code-only tokens, paths/identifiers, numbers/versions, and short proper-noun phrases so
 * emphasis-stripped fallback retries never fire on legitimately untranslatable text.
 */
object CopyThroughDetector {
    private val RAW_WHITESPACE = Regex("\\s+")
    private val CODE_OR_IDENTIFIER_CHARS = charArrayOf(
        '_', '/', '\\', '@', '=', '<', '>', '{', '}', '`', ':', '+', '*', '&', '|', '~', '^',
    )
    private val ALL_CAPS_ACRONYM = Regex("^[A-Z]{2,}$")
    private val CAMEL_OR_PASCAL_IDENT = Regex("^(?:[a-z]+[A-Z][A-Za-z0-9]*|[A-Z][a-z]+[A-Z][A-Za-z0-9]*)$")
    private val ALPHA_WORD_REGEX = Regex("\\p{L}{2,}")
    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

    private val LATIN_SOURCE_LANGUAGES = setOf(
        "en", "fr", "de", "es", "it", "pt", "nl", "sv", "no", "da", "fi", "pl", "cs",
    )
    private val NON_LATIN_TARGET_LANGUAGES = setOf(
        "my", "mya", "zh", "ja", "ko", "th", "lo", "km", "hi", "ar", "ru", "el", "he", "bn", "ta",
    )

    /**
     * Returns true when [sourceText] (after stripping placeholders) contains enough natural prose
     * words to expect genuine translation rather than verbatim passthrough.
     *
     * Requires either:
     * - at least 3 non-code, non-acronym, non-camelCase alphabetic prose words totaling >= 12 letters, OR
     * - at least 2 prose words totaling >= 10 letters with at least one all-lowercase word (to avoid
     *   matching 2-word Title Case proper names such as `John Smith`).
     */
    fun isTranslatableProse(
        sourceText: String,
        expectedPlaceholders: List<String> = emptyList(),
    ): Boolean {
        val plain = InlineMarkupPolicy.cleanPlaceholderDebris(sourceText).trim()
        if (plain.isEmpty()) return false

        val proseWords = extractProseWords(plain)
        if (proseWords.isEmpty()) return false
        val totalLetters = proseWords.sumOf { it.length }
        if (proseWords.size >= 3 && totalLetters >= 12) return true
        return proseWords.size >= 2 &&
            totalLetters >= 10 &&
            proseWords.any { word -> word.all(Char::isLowerCase) }
    }

    /**
     * Returns true when [translatedText] appears to be an untranslated copy-through of
     * translatable [sourceText] across distinct [pair] languages.
     */
    fun isCopyThrough(
        sourceText: String,
        translatedText: String,
        expectedPlaceholders: List<String> = emptyList(),
        pair: LanguagePair,
    ): Boolean {
        val srcLang = Locale.forLanguageTag(pair.source.trim()).language.lowercase(Locale.ROOT)
        val tgtLang = Locale.forLanguageTag(pair.target.trim()).language.lowercase(Locale.ROOT)
        if (srcLang.isEmpty() || tgtLang.isEmpty() || srcLang == tgtLang) return false
        if (!isTranslatableProse(sourceText, expectedPlaceholders)) return false

        val srcPlain = InlineMarkupPolicy.cleanPlaceholderDebris(sourceText).trim()
        val outPlain = InlineMarkupPolicy.cleanPlaceholderDebris(translatedText).trim()
        if (srcPlain.isEmpty() || outPlain.isEmpty()) return false

        val srcWords = ALPHA_WORD_REGEX.findAll(srcPlain).map { it.value.lowercase(Locale.ROOT) }.toList()
        val outWords = ALPHA_WORD_REGEX.findAll(outPlain).map { it.value.lowercase(Locale.ROOT) }.toList()
        if (srcWords.isEmpty() || outWords.isEmpty()) return false

        val overlap = multisetOverlapRatio(srcWords, outWords)
        if (srcLang in LATIN_SOURCE_LANGUAGES && tgtLang in NON_LATIN_TARGET_LANGUAGES) {
            val targetLetters = outPlain.count { ch -> ch.isLetter() && ch.code > 0x7F }
            val latinLetters = outPlain.count { ch -> ch in 'A'..'Z' || ch in 'a'..'z' }
            val targetShare = targetLetters.toDouble() / (targetLetters + latinLetters).coerceAtLeast(1)
            return overlap >= 0.70 && (targetLetters == 0 || targetShare < 0.20)
        }

        val normalizedSrc = NON_ALNUM_REGEX.replace(srcPlain.lowercase(Locale.ROOT), " ").trim()
        val normalizedOut = NON_ALNUM_REGEX.replace(outPlain.lowercase(Locale.ROOT), " ").trim()
        if (normalizedSrc == normalizedOut) return true
        return overlap >= 0.85 && outWords.size * 4 in (srcWords.size * 3)..(srcWords.size * 5)
    }

    private fun extractProseWords(plain: String): List<String> {
        val prose = mutableListOf<String>()
        for (rawToken in plain.split(RAW_WHITESPACE)) {
            if (rawToken.isEmpty()) continue
            val trimmed = rawToken.trim('.', ',', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']')
            if (trimmed.isEmpty()) continue
            if (trimmed.any { it in CODE_OR_IDENTIFIER_CHARS || it.isDigit() }) continue

            // Split hyphenated compound prose words (e.g. "Zero-Credential" -> "Zero", "Credential")
            for (part in trimmed.split('-')) {
                val word = part.trim { !it.isLetter() }
                if (word.length < 2) continue
                if (!word.all(Char::isLetter)) continue
                if (ALL_CAPS_ACRONYM.matches(word)) continue
                if (CAMEL_OR_PASCAL_IDENT.matches(word)) continue
                prose += word
            }
        }
        return prose
    }

    private fun multisetOverlapRatio(sourceWords: List<String>, outputWords: List<String>): Double {
        if (sourceWords.isEmpty()) return 0.0
        val counts = HashMap<String, Int>(outputWords.size)
        for (word in outputWords) {
            counts[word] = (counts[word] ?: 0) + 1
        }
        var matched = 0
        for (word in sourceWords) {
            val avail = counts[word] ?: 0
            if (avail > 0) {
                matched++
                counts[word] = avail - 1
            }
        }
        return matched.toDouble() / sourceWords.size.toDouble()
    }
}
