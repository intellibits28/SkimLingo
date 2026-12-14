package ai.voxnexus.mt.demo.translation

import java.text.BreakIterator
import java.util.Locale

/**
 * Pure-JVM fallback segmenter and target-language joiner inside `translation/`.
 * Maintains exact behavioral parity with `engine.Segmenter` without importing `engine/`.
 */
object TextSegmenter {
    private val NO_SPACE_LANGUAGES = setOf("zh", "ja", "th", "lo", "km", "my")
    private val PLACEHOLDER_TOKEN_IN_TEXT = Regex("X[A-Z]+[1-9][0-9]*X")
    private val HTML_MARKUP_LIKE = Regex("</?[A-Za-z][A-Za-z0-9]*(?:\\s[^>]*)?>")
    private val CLAUSE_PUNCTUATION = charArrayOf(';', ':', ',', '\u2014', '\u2013')

    fun isPlainChunkableText(text: String, expectedPlaceholders: List<String>): Boolean =
        expectedPlaceholders.isEmpty() &&
            '\n' !in text &&
            '\r' !in text &&
            !PLACEHOLDER_TOKEN_IN_TEXT.containsMatchIn(text) &&
            !HTML_MARKUP_LIKE.containsMatchIn(text)

    /**
     * Groups sentences of a plain block into chunks no longer than [maxChars], preserving sentence
     * boundaries where possible and falling back to clause/word/hard splits for overlong sentences.
     */
    fun plainBlockChunks(
        text: String,
        sourceLanguage: String,
        maxChars: Int = DocumentTranslationOptions.DEFAULT_PLAIN_BLOCK_CHAR_BUDGET,
    ): List<String> {
        require(maxChars > 0) { "maxChars must be positive" }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxChars) return listOf(trimmed)

        val sourceJoiner = joiner(sourceLanguage)
        val sentenceList = sentences(trimmed, sourceLanguage)
        val out = mutableListOf<String>()
        val current = StringBuilder()

        for (sentence in sentenceList) {
            if (sentence.length > maxChars) {
                if (current.isNotEmpty()) {
                    out += current.toString()
                    current.clear()
                }
                out += splitOverlongSentence(sentence, maxChars)
            } else if (current.isEmpty()) {
                current.append(sentence)
            } else if (current.length + sourceJoiner.length + sentence.length <= maxChars) {
                current.append(sourceJoiner).append(sentence)
            } else {
                out += current.toString()
                current.clear()
                current.append(sentence)
            }
        }
        if (current.isNotEmpty()) {
            out += current.toString()
        }
        return out
    }

    private fun splitOverlongSentence(sentence: String, maxChars: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = sentence.trim()
        while (rest.length > maxChars) {
            val minSplit = maxChars / 2
            var cut = -1
            for (i in (maxChars - 1) downTo minSplit) {
                val ch = rest[i]
                val isDash = ch == '\u2014' || ch == '\u2013'
                val isPunctWithSpace = ch in CLAUSE_PUNCTUATION && i + 1 < rest.length && rest[i + 1].isWhitespace()
                if (isDash || isPunctWithSpace) {
                    cut = i + 1
                    break
                }
            }
            if (cut <= 0) {
                cut = rest.lastIndexOf(' ', maxChars).takeIf { it > minSplit } ?: maxChars
            }
            val piece = rest.substring(0, cut).trim()
            if (piece.isNotEmpty()) out += piece
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    fun sentences(text: String, language: String): List<String> {
        val it = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language))
        it.setText(text)
        val out = mutableListOf<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let { out += it }
            start = end
            end = it.next()
        }
        return out.ifEmpty { listOf(text.trim()) }
    }

    fun chunks(
        text: String,
        maxChars: Int = DocumentTranslationOptions.DEFAULT_MAX_FALLBACK_CHARS,
    ): List<String> {
        require(maxChars > 0) { "maxChars must be positive" }
        val out = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > maxChars) {
            val cut = rest.lastIndexOf(' ', maxChars).takeIf { it > maxChars / 2 } ?: maxChars
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /** Splits an overlong block into sentences, then chunks any sentence exceeding [maxChars]. */
    fun fallbackSegments(
        text: String,
        sourceLanguage: String,
        maxChars: Int = DocumentTranslationOptions.DEFAULT_MAX_FALLBACK_CHARS,
    ): List<String> = sentences(text, sourceLanguage).flatMap { sentence ->
        if (sentence.length > maxChars) chunks(sentence, maxChars) else listOf(sentence)
    }

    /** Scripts written without inter-sentence spaces join directly; all others join with a space. */
    fun joiner(targetLanguage: String): String =
        if (Locale.forLanguageTag(targetLanguage).language in NO_SPACE_LANGUAGES) "" else " "
}
