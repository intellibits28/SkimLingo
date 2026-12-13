package ai.voxnexus.mt.demo.translation

import java.text.BreakIterator
import java.util.Locale

/**
 * Pure-JVM fallback segmenter and target-language joiner inside `translation/`.
 * Maintains exact behavioral parity with `engine.Segmenter` without importing `engine/`.
 */
object TextSegmenter {
    private val NO_SPACE_LANGUAGES = setOf("zh", "ja", "th", "lo", "km", "my")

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
