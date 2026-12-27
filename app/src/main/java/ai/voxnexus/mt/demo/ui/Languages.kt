package ai.voxnexus.mt.demo.ui

import java.text.Collator
import java.util.Locale

/** Display names for the model's language codes (BCP 47, e.g. "zh-Hans", "fil"). */
object Languages {
    /** VoxNexus-MT 33 languages/scripts; fallback when no local model is loaded (Cloud). */
    val FALLBACK_CODES = listOf(
        "ar", "bn", "cs", "de", "en", "es", "fa", "fr", "gu", "he", "hi",
        "id", "it", "ja", "km", "ko", "mr", "ms", "my", "nl", "pl", "pt",
        "ru", "ta", "te", "th", "tl", "tr", "uk", "ur", "vi",
        "zh-Hans", "zh-Hant",
    )

    /** The language's name in itself (endonym), e.g. "Nihongo" for ja, written in its own script. */
    fun nativeName(code: String): String {
        CHINESE[code]?.let { return it.native }
        val locale = Locale.forLanguageTag(code)
        return capitalize(locale.getDisplayName(locale).ifBlank { code }, locale)
    }

    /** The language's name in the UI language, e.g. "Japanese". */
    fun localName(code: String, ui: Locale = Locale.getDefault()): String {
        CHINESE[code]?.let { names ->
            when (ui.language) {
                "zh" -> return if (isTraditional(ui)) names.traditional else names.simplified
                "en" -> return names.english
            }
        }
        val locale = Locale.forLanguageTag(code)
        return capitalize(locale.getDisplayName(ui).ifBlank { code }, ui)
    }

    fun matches(code: String, query: String, ui: Locale = Locale.getDefault()): Boolean {
        if (query.isBlank()) return true
        val q = query.trim()
        return listOf(code, nativeName(code), localName(code, ui), localName(code, Locale.ENGLISH))
            .any { it.contains(q, ignoreCase = true) }
    }

    /** The codes sorted by their name in the UI language, with that language's collation. */
    fun sorted(codes: List<String>, ui: Locale = Locale.getDefault()): List<String> {
        val collator = Collator.getInstance(ui)
        return codes.sortedWith { a, b -> collator.compare(localName(a, ui), localName(b, ui)) }
    }

    /** True for Chinese written in traditional characters: zh-Hant, or Taiwan, Hong Kong and Macao without a script. */
    fun isTraditional(ui: Locale): Boolean =
        ui.script == "Hant" || (ui.script.isEmpty() && ui.country in TRADITIONAL_REGIONS)

    private class Names(val native: String, val english: String, val simplified: String, val traditional: String)

    private val TRADITIONAL_REGIONS = setOf("TW", "HK", "MO")

    // ICU spells these "Chinese (Simplified Han)" and similar, too long for the language card; the
    // shorter forms are used in English and Chinese UIs, ICU names elsewhere.
    private val CHINESE = mapOf(
        "zh-Hans" to Names(
            native = "\u7b80\u4f53\u4e2d\u6587",
            english = "Chinese (Simplified)",
            simplified = "\u7b80\u4f53\u4e2d\u6587",
            traditional = "\u7c21\u9ad4\u4e2d\u6587",
        ),
        "zh-Hant" to Names(
            native = "\u7e41\u9ad4\u4e2d\u6587",
            english = "Chinese (Traditional)",
            simplified = "\u7e41\u4f53\u4e2d\u6587",
            traditional = "\u7e41\u9ad4\u4e2d\u6587",
        ),
    )

    private fun capitalize(s: String, locale: Locale) =
        s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
}
