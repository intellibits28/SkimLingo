package ai.voxnexus.mt.demo.qa

import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import java.util.Locale

enum class QaFlagReason {
    EMPTY_OR_TOO_SHORT,
    SOURCE_SCRIPT_BLEED,
    NUMBER_MISMATCH,
    BURMESE_REGISTER_MIX,
    PLACEHOLDER_INTEGRITY,
    REPETITION_LOOP,
    NON_UNICODE_ZAWGYI,
    INLINE_MARKUP_DROPPED,
    MARKER_REPAIRED,
    COPY_THROUGH_AFTER_RETRY,
    GLOSSARY_TOKEN_DROPPED,
}

data class QaFinding(
    val reason: QaFlagReason,
    val detail: String,
)

data class QaReport(
    val findings: List<QaFinding>,
) {
    val passed: Boolean
        get() = findings.isEmpty()

    val reasons: List<QaFlagReason>
        get() = findings.map { it.reason }.distinct()

    fun toWireFlags(): String? = QaFlagsCodec.encode(reasons)
}

object QaFlagsCodec {
    fun encode(reasons: Collection<QaFlagReason>): String? =
        reasons.distinct().takeIf { it.isNotEmpty() }?.joinToString(",") { it.name }

    fun decode(wire: String?): List<QaFlagReason> {
        if (wire.isNullOrBlank()) return emptyList()
        return wire.split(',')
            .mapNotNull { token ->
                val clean = token.trim()
                if (clean.isEmpty()) null else QaFlagReason.entries.firstOrNull { it.name == clean }
            }
            .distinct()
    }
}

/**
 * Pure-JVM deterministic post-translation QA evaluator (M5.2).
 *
 * Performs 7 zero-network checks plus inline-fallback warning tracking:
 * [QaFlagReason.EMPTY_OR_TOO_SHORT], [QaFlagReason.SOURCE_SCRIPT_BLEED],
 * [QaFlagReason.NUMBER_MISMATCH], [QaFlagReason.BURMESE_REGISTER_MIX],
 * [QaFlagReason.PLACEHOLDER_INTEGRITY], [QaFlagReason.REPETITION_LOOP],
 * [QaFlagReason.NON_UNICODE_ZAWGYI], and [QaFlagReason.INLINE_MARKUP_DROPPED].
 */
object TranslationQaEvaluator {
    private const val MIN_LENGTH_CHECK_SOURCE_CHARS = 20
    private const val MIN_LENGTH_RATIO = 0.30
    private const val MIN_BLEED_CHECK_CHARS = 25
    private const val MIN_REGISTER_CHECK_CHARS = 25
    private const val MIN_EXPANSION_SOURCE_CHARS = 40
    private const val MIN_SINGLE_TOKEN_REPEAT = 4
    private const val MIN_NGRAM_REPEAT = 3

    private val ANY_PLACEHOLDER_REGEX = Regex("X[A-Z]+[1-9][0-9]*X")
    private val WHITESPACE_RUN = Regex("\\s+")
    private val TOKEN_SPLIT_REGEX = Regex("[\\s\\u104A\\u104B,;.!?\"'()\\[\\]{}\\u201C\\u201D\\u2018\\u2019]+")
    private val COMPACT_REPEAT_REGEX = Regex("(.{4,32}?)\\1{3,}")
    private val LATIN_WORD_REGEX = Regex("[A-Za-z]{2,}")
    private val CJK_IDEOGRAPH_REGEX = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")
    private val NUMBER_REGEX = Regex("\\d+(?:[.,]\\d+)*")
    private val GROUPING_COMMA_REGEX = Regex("(?<=\\d),(?=\\d{3}(?:\\D|$))")
    private val QUOTED_DIALOGUE_REGEX = Regex("\"[^\"]*\"|\\u201C[^\\u201D]*\\u201D")
    private val LITERARY_ENDING_REGEX = Regex(
        "(?:\\u101E\\u100A\\u103A|\\u104F|(?<!\\u1021)\\u1019\\u100A\\u103A)(?=[\\u104B!?\\r\\n]|$)",
    )
    private val COLLOQUIAL_ENDING_REGEX = Regex(
        "(?:\\u1010\\u101A\\u103A|\\u1019\\u101A\\u103A|\\u1018\\u1030\\u1038)(?=[\\u104B!?\\r\\n]|$)",
    )
    private val ZAWGYI_PUA_REGEX = Regex("[\\uE000-\\uF8FF]")
    private val ZAWGYI_VISUAL_E_REGEX = Regex("(?<![\\u1000-\\u1021\\u1039\\u103B-\\u103E])\\u1031[\\u1000-\\u1021]")
    private val ZAWGYI_VISUAL_RA_REGEX = Regex("(?<![\\u1000-\\u1021\\u1039])\\u103C[\\u1000-\\u1021]")
    private val ZAWGYI_DOUBLE_MEDIAL_REGEX = Regex("\\u103B\\u103C|\\u103C\\u103B")
    private val ORPHAN_MYANMAR_MARK_REGEX = Regex(
        "(?<![\\u1000-\\u102A\\u102B-\\u103E\\u103F\\u104C-\\u105D\\u1060-\\u109F\\uAA60-\\uAA7F\\uA9E0-\\uA9FF])[\\u102B-\\u103E]",
    )

    private val LATIN_SOURCE_LANGUAGES = setOf(
        "en", "fr", "de", "es", "it", "pt", "nl", "sv", "no", "da", "fi", "pl", "cs",
    )
    private val CJK_LANGUAGES = setOf("zh", "ja", "ko")

    fun evaluate(
        block: ContentBlock,
        record: TranslationRecord,
        pair: LanguagePair,
        keepTerms: Set<String> = emptySet(),
    ): QaReport = evaluateText(
        sourceText = block.sourceText,
        translatedText = record.translatedText,
        pair = pair,
        expectedPlaceholders = block.expectedPlaceholders,
        warnings = record.warnings,
        keepTerms = keepTerms,
    )

    fun evaluateText(
        sourceText: String,
        translatedText: String?,
        pair: LanguagePair,
        expectedPlaceholders: List<String> = emptyList(),
        warnings: List<TranslationWarning> = emptyList(),
        keepTerms: Set<String> = emptySet(),
    ): QaReport {
        val rawSource = sourceText.trim()
        val rawTranslated = translatedText?.trim().orEmpty()
        val findings = mutableListOf<QaFinding>()

        val inlineDropped = TranslationWarning.INLINE_MARKUP_DROPPED in warnings
        val markerRepaired = TranslationWarning.MARKER_REPAIRED in warnings
        val copyThroughRetained = TranslationWarning.COPY_THROUGH_RETAINED in warnings
        if (inlineDropped) {
            findings += QaFinding(
                QaFlagReason.INLINE_MARKUP_DROPPED,
                "Stylistic inline markup was dropped on plain-text retry",
            )
        }
        if (markerRepaired) {
            findings += QaFinding(
                QaFlagReason.MARKER_REPAIRED,
                "Dropped image or note reference marker was re-appended at block end",
            )
        }
        if (copyThroughRetained) {
            findings += QaFinding(
                QaFlagReason.COPY_THROUGH_AFTER_RETRY,
                "Segment remained untranslated in source language after emphasis-stripped retry",
            )
        }

        // Check placeholder integrity first against raw text before stripping tokens.
        val sourceTokens = ANY_PLACEHOLDER_REGEX.findAll(rawSource).map { it.value }.toSet()
        val translatedTokens = ANY_PLACEHOLDER_REGEX.findAll(rawTranslated).map { it.value }.toList()
        if (inlineDropped) {
            val (emphasisTokens, nonEmphasisTokens) =
                InlineMarkupPolicy.partitionEmphasisPlaceholders(expectedPlaceholders)
            val remainingExpected = if (emphasisTokens.isNotEmpty()) nonEmphasisTokens else emptyList()
            val expectedSet = remainingExpected.toSet()
            val unexpected = translatedTokens.filter { it !in expectedSet }.distinct()
            val nonEmphasisIntact = if (markerRepaired) {
                InlineMarkupPolicy.findDroppedRepairableAtoms(rawTranslated, remainingExpected) != null
            } else {
                InlineMarkupPolicy.verifyExactOncePlaceholders(rawTranslated, remainingExpected)
            }
            if (!nonEmphasisIntact || unexpected.isNotEmpty()) {
                findings += QaFinding(
                    QaFlagReason.PLACEHOLDER_INTEGRITY,
                    "Placeholder integrity failed after emphasis fallback: ${unexpected.joinToString()}",
                )
            }
        } else if (markerRepaired && expectedPlaceholders.isNotEmpty()) {
            if (InlineMarkupPolicy.findDroppedRepairableAtoms(rawTranslated, expectedPlaceholders) == null) {
                findings += QaFinding(
                    QaFlagReason.PLACEHOLDER_INTEGRITY,
                    "Non-repairable placeholders did not match exact-once rules",
                )
            }
        } else if (expectedPlaceholders.isNotEmpty()) {
            val expectedSet = expectedPlaceholders.toSet()
            val unexpected = translatedTokens.filter { it !in expectedSet }.distinct()
            if (!InlineMarkupPolicy.verifyExactOncePlaceholders(rawTranslated, expectedPlaceholders) ||
                unexpected.isNotEmpty()
            ) {
                findings += QaFinding(
                    QaFlagReason.PLACEHOLDER_INTEGRITY,
                    "Expected inline placeholders did not match exact-once rules",
                )
            }
        } else {
            val stray = translatedTokens.filter { it !in sourceTokens }.distinct()
            if (stray.isNotEmpty()) {
                findings += QaFinding(
                    QaFlagReason.PLACEHOLDER_INTEGRITY,
                    "Unexpected placeholder token(s) emitted: ${stray.joinToString()}",
                )
            }
        }

        val sourcePlain = stripTokens(rawSource, sourceTokens)
        val translatedPlain = stripTokens(rawTranslated, translatedTokens.toSet())

        // 1. Empty or suspiciously short output.
        if (translatedPlain.isEmpty()) {
            findings += QaFinding(QaFlagReason.EMPTY_OR_TOO_SHORT, "Translated text is empty")
            return QaReport(findings)
        }
        if (sourcePlain.length >= MIN_LENGTH_CHECK_SOURCE_CHARS &&
            translatedPlain.length < (sourcePlain.length * MIN_LENGTH_RATIO).toInt()
        ) {
            findings += QaFinding(
                QaFlagReason.EMPTY_OR_TOO_SHORT,
                "Translated output length (${translatedPlain.length}) is <30% of source (${sourcePlain.length})",
            )
        }

        val targetIsBurmese = isBurmeseTag(pair.target)
        val sourceIsBurmese = isBurmeseTag(pair.source)

        // 2. Repetition loop / abnormal decoding expansion.
        detectRepetitionLoop(sourcePlain, translatedPlain, targetIsBurmese)?.let { detail ->
            findings += QaFinding(QaFlagReason.REPETITION_LOOP, detail)
        }

        // 3. Source script bleed.
        detectSourceScriptBleed(
            sourcePlain = sourcePlain,
            translatedPlain = translatedPlain,
            sourceLang = pair.source,
            targetLang = pair.target,
            sourceIsBurmese = sourceIsBurmese,
            targetIsBurmese = targetIsBurmese,
            keepTerms = keepTerms,
        )?.let { detail ->
            findings += QaFinding(QaFlagReason.SOURCE_SCRIPT_BLEED, detail)
        }

        // 4. Normalized numeral sequence mismatch.
        detectNumberMismatch(sourcePlain, translatedPlain)?.let { detail ->
            findings += QaFinding(QaFlagReason.NUMBER_MISMATCH, detail)
        }

        // 5 & 6. Burmese-specific register & Unicode/Zawgyi checks.
        if (targetIsBurmese) {
            detectBurmeseRegisterMix(translatedPlain)?.let { detail ->
                findings += QaFinding(QaFlagReason.BURMESE_REGISTER_MIX, detail)
            }
            detectNonUnicodeZawgyi(translatedPlain)?.let { detail ->
                findings += QaFinding(QaFlagReason.NON_UNICODE_ZAWGYI, detail)
            }
        }

        return QaReport(findings)
    }

    private fun detectRepetitionLoop(
        sourcePlain: String,
        translatedPlain: String,
        targetIsBurmese: Boolean,
    ): String? {
        val tokens = translatedPlain
            .split(TOKEN_SPLIT_REGEX)
            .filter { token -> token.length >= 2 && token.any { ch -> ch.isLetter() } }

        if (tokens.isNotEmpty()) {
            var runToken = tokens[0]
            var runLen = 1
            for (i in 1 until tokens.size) {
                if (tokens[i] == runToken) {
                    runLen++
                    if (runLen >= MIN_SINGLE_TOKEN_REPEAT) {
                        return "Token '$runToken' repeated $runLen+ consecutive times"
                    }
                } else {
                    runToken = tokens[i]
                    runLen = 1
                }
            }

            for (n in 2..6) {
                if (tokens.size < n * MIN_NGRAM_REPEAT) break
                var i = 0
                while (i <= tokens.size - n * MIN_NGRAM_REPEAT) {
                    val phrase = tokens.subList(i, i + n)
                    var repeats = 1
                    var nextIdx = i + n
                    while (nextIdx + n <= tokens.size && tokens.subList(nextIdx, nextIdx + n) == phrase) {
                        repeats++
                        if (repeats >= MIN_NGRAM_REPEAT) {
                            return "Phrase '${phrase.joinToString(" ")}' repeated $repeats consecutive times"
                        }
                        nextIdx += n
                    }
                    i++
                }
            }
        }

        val compact = translatedPlain.replace(WHITESPACE_RUN, "")
        val compactMatch = COMPACT_REPEAT_REGEX.find(compact)
        if (compactMatch != null) {
            return "Consecutive substring loop detected (${compactMatch.groupValues[1].take(16)})"
        }

        if (sourcePlain.length >= MIN_EXPANSION_SOURCE_CHARS) {
            val multiplier = if (targetIsBurmese) 3.5 else 3.0
            val maxExpected = (sourcePlain.length * multiplier).toInt()
            if (translatedPlain.length > maxExpected && translatedPlain.length - sourcePlain.length >= 200) {
                return "Abnormal expansion (${translatedPlain.length} chars vs ${sourcePlain.length} source)"
            }
        }
        return null
    }

    private fun detectSourceScriptBleed(
        sourcePlain: String,
        translatedPlain: String,
        sourceLang: String,
        targetLang: String,
        sourceIsBurmese: Boolean,
        targetIsBurmese: Boolean,
        keepTerms: Set<String>,
    ): String? {
        var filtered = translatedPlain
        for (term in keepTerms) {
            val clean = term.trim()
            if (clean.length >= 2) {
                filtered = filtered.replace(clean, " ", ignoreCase = true)
            }
        }

        val baseSourceLang = Locale.forLanguageTag(sourceLang.trim()).language.lowercase(Locale.ROOT)
        val baseTargetLang = Locale.forLanguageTag(targetLang.trim()).language.lowercase(Locale.ROOT)

        if (baseSourceLang !in CJK_LANGUAGES &&
            baseTargetLang !in CJK_LANGUAGES &&
            !CJK_IDEOGRAPH_REGEX.containsMatchIn(sourcePlain)
        ) {
            val cjkCount = CJK_IDEOGRAPH_REGEX.findAll(filtered).count()
            if (cjkCount > 0) {
                return "Unexpected CJK script leakage in output ($cjkCount char(s))"
            }
        }

        if (sourcePlain.length < MIN_BLEED_CHECK_CHARS || translatedPlain.length < MIN_BLEED_CHECK_CHARS) {
            return null
        }

        val latinWords = LATIN_WORD_REGEX.findAll(filtered).map { it.value }.toList()
        val latinChars = latinWords.sumOf { it.length }
        val myanmarChars = filtered.count { isMyanmarChar(it) }

        if (targetIsBurmese && baseSourceLang in LATIN_SOURCE_LANGUAGES) {
            val totalScript = latinChars + myanmarChars
            val latinShare = if (totalScript > 0) latinChars.toDouble() / totalScript else 0.0
            if ((latinWords.size >= 6 && latinShare >= 0.35) ||
                (myanmarChars == 0 && latinWords.size >= 4)
            ) {
                return "High untranslated Latin ratio in Burmese output (${latinWords.size} words)"
            }
        } else if (sourceIsBurmese && !targetIsBurmese) {
            val totalScript = latinChars + myanmarChars
            val myanmarShare = if (totalScript > 0) myanmarChars.toDouble() / totalScript else 0.0
            if ((myanmarChars >= 10 && myanmarShare >= 0.35) ||
                (latinChars == 0 && myanmarChars >= 10)
            ) {
                return "High untranslated Burmese script ratio in target output"
            }
        }
        return null
    }

    private fun detectNumberMismatch(sourcePlain: String, translatedPlain: String): String? {
        val sourceNums = extractNormalizedNumbers(sourcePlain)
        if (sourceNums.isEmpty()) return null
        val translatedNums = extractNormalizedNumbers(translatedPlain)
        if (sourceNums != translatedNums) {
            return "Numeric sequence mismatch (source=${sourceNums.joinToString()}, out=${translatedNums.joinToString()})"
        }
        return null
    }

    private fun extractNormalizedNumbers(text: String): List<String> {
        val normalizedDigits = normalizeMyanmarDigits(text)
        return NUMBER_REGEX.findAll(normalizedDigits)
            .map { match ->
                match.value.replace(GROUPING_COMMA_REGEX, "")
            }
            .sorted()
            .toList()
    }

    private fun normalizeMyanmarDigits(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch in '\u1040'..'\u1049') {
                sb.append(('0'.code + (ch.code - 0x1040)).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun detectBurmeseRegisterMix(translatedPlain: String): String? {
        if (translatedPlain.length < MIN_REGISTER_CHECK_CHARS) return null
        val narrativeOnly = QUOTED_DIALOGUE_REGEX.replace(translatedPlain, " ")
        val hasLiterary = LITERARY_ENDING_REGEX.containsMatchIn(narrativeOnly)
        val hasColloquial = COLLOQUIAL_ENDING_REGEX.containsMatchIn(narrativeOnly)
        return if (hasLiterary && hasColloquial) {
            "Mixed literary and colloquial Burmese sentence endings in non-quoted narrative"
        } else {
            null
        }
    }

    private fun detectNonUnicodeZawgyi(translatedPlain: String): String? {
        if (ZAWGYI_PUA_REGEX.containsMatchIn(translatedPlain)) {
            return "Contains Private Use Area (U+E000..U+F8FF) Zawgyi glyph codepoints"
        }
        if (ZAWGYI_VISUAL_E_REGEX.containsMatchIn(translatedPlain)) {
            return "Contains visual-order vowel-E (\\u1031) typical of Zawgyi encoding"
        }
        if (ZAWGYI_VISUAL_RA_REGEX.containsMatchIn(translatedPlain)) {
            return "Contains visual-order medial-Ra (\\u103C) typical of Zawgyi encoding"
        }
        if (ZAWGYI_DOUBLE_MEDIAL_REGEX.containsMatchIn(translatedPlain)) {
            return "Contains invalid Zawgyi medial ordering"
        }
        if ('\u25CC' in translatedPlain) {
            return "Contains literal dotted circle (U+25CC) indicating broken syllable"
        }
        if (ORPHAN_MYANMAR_MARK_REGEX.containsMatchIn(translatedPlain)) {
            return "Contains orphan Myanmar dependent mark without a preceding base character"
        }
        return null
    }

    private fun stripTokens(text: String, tokens: Set<String>): String {
        if (tokens.isEmpty()) return text.trim()
        var out = text
        for (token in tokens.sortedByDescending { it.length }) {
            out = out.replace(token, " ")
        }
        return out.replace(WHITESPACE_RUN, " ").trim()
    }

    private fun isMyanmarChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x1000..0x109F || code in 0xAA60..0xAA7F || code in 0xA9E0..0xA9FF
    }

    private fun isBurmeseTag(tag: String): Boolean {
        val normalized = tag.trim().lowercase(Locale.ROOT)
        return normalized == "my" ||
            normalized.startsWith("my-") ||
            normalized.startsWith("my_") ||
            normalized == "mya"
    }
}
