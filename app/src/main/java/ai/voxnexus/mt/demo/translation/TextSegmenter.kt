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
    private val PLACEHOLDER_PARTS_REGEX = Regex("^X([A-Z]+?)(END)?([1-9][0-9]*)X$")
    private val HTML_MARKUP_LIKE = Regex("</?[A-Za-z][A-Za-z0-9]*(?:\\s[^>]*)?>")
    private val CLAUSE_PUNCTUATION = charArrayOf(';', ':', ',', '\u2014', '\u2013')
    private val CJK_OR_SEA_CLAUSE_PUNCTUATION = charArrayOf(
        '\uFF0C', '\uFF1B', '\uFF1A', '\u3001', '\u3002', '\uFF01', '\uFF1F', '\u104A', '\u104B',
    )
    private val SENTENCE_END_PUNCTUATION = charArrayOf(
        '.', '!', '?', '\u3002', '\uFF01', '\uFF1F', '\u104B',
    )

    private data class TokenSpan(
        val start: Int,
        val endExclusive: Int,
        val key: String,
        val isEnd: Boolean,
    )

    fun hasPlaceholders(
        text: String,
        expectedPlaceholders: List<String> = emptyList(),
    ): Boolean = expectedPlaceholders.isNotEmpty() || PLACEHOLDER_TOKEN_IN_TEXT.containsMatchIn(text)

    fun isTokenChunkableText(text: String): Boolean =
        '\n' !in text &&
            '\r' !in text &&
            !HTML_MARKUP_LIKE.containsMatchIn(text)

    fun isPlainChunkableText(text: String, expectedPlaceholders: List<String>): Boolean =
        expectedPlaceholders.isEmpty() &&
            '\n' !in text &&
            '\r' !in text &&
            !PLACEHOLDER_TOKEN_IN_TEXT.containsMatchIn(text) &&
            !HTML_MARKUP_LIKE.containsMatchIn(text)

    /**
     * Paragraph-first splitting under [maxTokens] using [TokenBudgetEstimator].
     *
     * - Plain blocks split at sentence boundaries, then clause punctuation (including CJK/SEA marks),
     *   then word/grapheme boundaries, and hard-cut only as a last resort without ever slicing a token.
     * - Placeholder-bearing blocks split ONLY at sentence boundaries where paired-placeholder nesting
     *   depth is 0; if no safe boundary exists (or a single sentence exceeds budget), the block or unit
     *   is kept whole rather than risking split placeholders.
     */
    fun chunkByTokenBudget(
        text: String,
        sourceLanguage: String,
        maxTokens: Int = DocumentTranslationOptions.DEFAULT_CHUNK_TOKEN_BUDGET,
        expectedPlaceholders: List<String> = emptyList(),
    ): List<String> {
        require(maxTokens > 0) { "maxTokens must be positive" }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (TokenBudgetEstimator.estimateTokens(trimmed) <= maxTokens) return listOf(trimmed)
        if (!isTokenChunkableText(trimmed)) return listOf(trimmed)

        val containsPlaceholders = hasPlaceholders(trimmed, expectedPlaceholders)
        val units = if (containsPlaceholders) {
            placeholderSafeSentenceUnits(trimmed, sourceLanguage, expectedPlaceholders)
        } else {
            sentences(trimmed, sourceLanguage)
        }
        if (containsPlaceholders && units.size <= 1) {
            return listOf(trimmed)
        }

        val sourceJoiner = joiner(sourceLanguage)
        val out = mutableListOf<String>()
        val current = StringBuilder()

        for (unit in units) {
            val unitTokens = TokenBudgetEstimator.estimateTokens(unit)
            if (unitTokens > maxTokens) {
                if (current.isNotEmpty()) {
                    out += current.toString()
                    current.clear()
                }
                if (containsPlaceholders) {
                    // Never clause-split or hard-cut inside a placeholder-bearing sentence.
                    out += unit
                } else {
                    out += splitOverlongSentenceByTokens(unit, sourceLanguage, maxTokens)
                }
            } else if (current.isEmpty()) {
                current.append(unit)
            } else if (TokenBudgetEstimator.estimateTokens(current.toString() + sourceJoiner + unit) <= maxTokens) {
                current.append(sourceJoiner).append(unit)
            } else {
                out += current.toString()
                current.clear()
                current.append(unit)
            }
        }
        if (current.isNotEmpty()) {
            out += current.toString()
        }
        return if (out.size <= 1) listOf(trimmed) else out
    }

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

    internal fun placeholderSafeSentenceUnits(
        text: String,
        sourceLanguage: String,
        expectedPlaceholders: List<String> = emptyList(),
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        val spans = parseTokenSpans(trimmed)
        val openKeys = HashSet<String>()
        val endKeys = HashSet<String>()
        for (span in spans) {
            if (span.isEnd) endKeys += span.key else openKeys += span.key
        }
        for (token in expectedPlaceholders) {
            val match = PLACEHOLDER_PARTS_REGEX.matchEntire(token.trim()) ?: continue
            val key = "${match.groupValues[1]}:${match.groupValues[3]}"
            if (match.groupValues[2].isNotEmpty()) endKeys += key else openKeys += key
        }
        if (endKeys.any { it !in openKeys }) {
            return listOf(trimmed)
        }
        val pairedKeys = openKeys intersect endKeys
        if (pairedKeys.isEmpty()) {
            return safePlainSentencesAvoidingTokens(trimmed, sourceLanguage, spans)
        }

        val spanByStart = spans.associateBy { it.start }
        val rawBoundaries = sentenceBreakOffsets(trimmed, sourceLanguage)
        if (rawBoundaries.isEmpty()) return listOf(trimmed)

        val safeSplits = mutableListOf<Int>()
        var lastSplit = 0
        for (rawPos in rawBoundaries) {
            if (rawPos <= lastSplit || rawPos >= trimmed.length) continue
            if (spans.any { rawPos > it.start && rawPos < it.endExclusive }) continue

            val openAtPos = openPairKeysAt(spans, pairedKeys, rawPos)
            val candidateSplit = if (openAtPos.isEmpty()) {
                rawPos
            } else {
                advancePastClosingTokensIfDepthZero(trimmed, rawPos, openAtPos, pairedKeys, spanByStart)
            }
            if (candidateSplit != null && candidateSplit > lastSplit && candidateSplit < trimmed.length) {
                if (spans.any { candidateSplit > it.start && candidateSplit < it.endExclusive }) continue
                if (openPairKeysAt(spans, pairedKeys, candidateSplit).isEmpty()) {
                    safeSplits += candidateSplit
                    lastSplit = candidateSplit
                }
            }
        }

        if (safeSplits.isEmpty()) return listOf(trimmed)

        val units = mutableListOf<String>()
        var start = 0
        for (split in safeSplits) {
            val piece = trimmed.substring(start, split).trim()
            if (piece.isNotEmpty()) units += piece
            start = split
        }
        val tail = trimmed.substring(start).trim()
        if (tail.isNotEmpty()) units += tail

        // Defensive check: never return units that leave a paired placeholder open or mismatched.
        for (unit in units) {
            val unitSpans = parseTokenSpans(unit)
            val openInUnit = openPairKeysAt(unitSpans, pairedKeys, unit.length)
            if (openInUnit.isNotEmpty()) return listOf(trimmed)
            val unitEndKeys = unitSpans.filter { it.isEnd && it.key in pairedKeys }.map { it.key }.toSet()
            val unitStartKeys = unitSpans.filter { !it.isEnd && it.key in pairedKeys }.map { it.key }.toSet()
            if (unitEndKeys != unitStartKeys) return listOf(trimmed)
        }
        return units.ifEmpty { listOf(trimmed) }
    }

    private fun safePlainSentencesAvoidingTokens(
        text: String,
        sourceLanguage: String,
        spans: List<TokenSpan>,
    ): List<String> {
        val rawBoundaries = sentenceBreakOffsets(text, sourceLanguage)
        if (rawBoundaries.isEmpty()) return listOf(text)
        val safeSplits = rawBoundaries.filter { pos ->
            spans.none { pos > it.start && pos < it.endExclusive }
        }
        if (safeSplits.isEmpty()) return listOf(text)
        val out = mutableListOf<String>()
        var start = 0
        for (split in safeSplits) {
            val piece = text.substring(start, split).trim()
            if (piece.isNotEmpty()) out += piece
            start = split
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) out += tail
        return out.ifEmpty { listOf(text) }
    }

    private fun parseTokenSpans(text: String): List<TokenSpan> =
        PLACEHOLDER_TOKEN_IN_TEXT.findAll(text).mapNotNull { match ->
            val parts = PLACEHOLDER_PARTS_REGEX.matchEntire(match.value) ?: return@mapNotNull null
            TokenSpan(
                start = match.range.first,
                endExclusive = match.range.last + 1,
                key = "${parts.groupValues[1]}:${parts.groupValues[3]}",
                isEnd = parts.groupValues[2].isNotEmpty(),
            )
        }.toList()

    private fun openPairKeysAt(
        spans: List<TokenSpan>,
        pairedKeys: Set<String>,
        offset: Int,
    ): MutableSet<String> {
        val open = LinkedHashSet<String>()
        for (span in spans) {
            if (span.endExclusive > offset) break
            if (span.key !in pairedKeys) continue
            if (span.isEnd) {
                open.remove(span.key)
            } else {
                open.add(span.key)
            }
        }
        return open
    }

    private fun advancePastClosingTokensIfDepthZero(
        text: String,
        startOffset: Int,
        initialOpen: Set<String>,
        pairedKeys: Set<String>,
        spanByStart: Map<Int, TokenSpan>,
    ): Int? {
        val simulatedOpen = LinkedHashSet(initialOpen)
        var probe = startOffset
        while (probe < text.length && simulatedOpen.isNotEmpty()) {
            while (probe < text.length && text[probe].isWhitespace()) {
                probe++
            }
            val span = spanByStart[probe] ?: return null
            if (!span.isEnd || span.key !in pairedKeys || span.key !in simulatedOpen) {
                return null
            }
            simulatedOpen.remove(span.key)
            probe = span.endExclusive
        }
        if (simulatedOpen.isNotEmpty()) return null
        while (probe < text.length && text[probe] in SENTENCE_END_PUNCTUATION) {
            probe++
        }
        return probe.takeIf { it < text.length }
    }

    private fun sentenceBreakOffsets(text: String, sourceLanguage: String): List<Int> {
        val it = BreakIterator.getSentenceInstance(Locale.forLanguageTag(sourceLanguage))
        it.setText(text)
        val out = mutableListOf<Int>()
        var boundary = it.next()
        while (boundary != BreakIterator.DONE) {
            if (boundary in 1 until text.length) {
                out += boundary
            }
            boundary = it.next()
        }
        return out
    }

    private fun splitOverlongSentenceByTokens(
        sentence: String,
        sourceLanguage: String,
        maxTokens: Int,
    ): List<String> {
        val out = mutableListOf<String>()
        var rest = sentence.trim()
        val locale = Locale.forLanguageTag(sourceLanguage)
        while (rest.isNotEmpty()) {
            if (TokenBudgetEstimator.estimateTokens(rest) <= maxTokens) {
                out += rest
                break
            }
            val maxEnd = TokenBudgetEstimator.prefixEndForTokenBudget(rest, maxTokens)
            if (maxEnd >= rest.length) {
                out += rest
                break
            }
            val minEnd = TokenBudgetEstimator
                .prefixEndForTokenBudget(rest, (maxTokens / 2).coerceAtLeast(1))
                .coerceAtMost(maxEnd - 1)
                .coerceAtLeast(0)

            var cut = -1
            for (i in (maxEnd - 1) downTo minEnd) {
                val ch = rest[i]
                val isCjkOrSeaClause = ch in CJK_OR_SEA_CLAUSE_PUNCTUATION
                val isDash = ch == '\u2014' || ch == '\u2013'
                val isAsciiClauseWithSpace = ch in CLAUSE_PUNCTUATION &&
                    i + 1 < rest.length &&
                    rest[i + 1].isWhitespace()
                if (isCjkOrSeaClause || isDash || isAsciiClauseWithSpace) {
                    cut = i + 1
                    break
                }
            }
            if (cut <= 0) {
                cut = lastWhitespaceBreakIn(rest, minEnd, maxEnd)
            }
            if (cut <= 0) {
                val lineIt = BreakIterator.getLineInstance(locale)
                lineIt.setText(rest)
                val boundary = lineIt.preceding((maxEnd + 1).coerceAtMost(rest.length))
                if (boundary != BreakIterator.DONE && boundary in (minEnd + 1)..maxEnd) {
                    cut = boundary
                }
            }
            if (cut <= 0) {
                val charIt = BreakIterator.getCharacterInstance(locale)
                charIt.setText(rest)
                val graphemeEnd = charIt.preceding((maxEnd + 1).coerceAtMost(rest.length))
                cut = when {
                    graphemeEnd != BreakIterator.DONE && graphemeEnd > 0 -> graphemeEnd
                    else -> {
                        val nextGrapheme = charIt.following(0)
                        if (nextGrapheme != BreakIterator.DONE && nextGrapheme > 0) nextGrapheme else maxEnd
                    }
                }
            }
            cut = avoidCuttingInsidePlaceholder(rest, cut).coerceIn(1, rest.length)
            val piece = rest.substring(0, cut).trim()
            if (piece.isNotEmpty()) out += piece
            rest = rest.substring(cut).trim()
        }
        return out
    }

    private fun lastWhitespaceBreakIn(text: String, minEnd: Int, maxEnd: Int): Int {
        for (i in maxEnd.coerceAtMost(text.length) downTo (minEnd + 1)) {
            if (i > 0 && text[i - 1].isWhitespace() && !text[i.coerceAtMost(text.length - 1)].isWhitespace()) {
                return i - 1
            }
            if (i < text.length && text[i].isWhitespace()) {
                return i
            }
        }
        return -1
    }

    private fun avoidCuttingInsidePlaceholder(text: String, proposedCut: Int): Int {
        if (proposedCut <= 0 || proposedCut >= text.length) return proposedCut
        for (match in PLACEHOLDER_TOKEN_IN_TEXT.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (proposedCut in (start + 1) until end) {
                return if (start > 0) start else end
            }
        }
        return proposedCut
    }

    private fun splitOverlongSentence(sentence: String, maxChars: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = sentence.trim()
        while (rest.length > maxChars) {
            val minSplit = maxChars / 2
            var cut = -1
            for (i in (maxChars - 1) downTo minSplit) {
                val ch = rest[i]
                val isCjkOrSeaClause = ch in CJK_OR_SEA_CLAUSE_PUNCTUATION
                val isDash = ch == '\u2014' || ch == '\u2013'
                val isPunctWithSpace = ch in CLAUSE_PUNCTUATION && i + 1 < rest.length && rest[i + 1].isWhitespace()
                if (isCjkOrSeaClause || isDash || isPunctWithSpace) {
                    cut = i + 1
                    break
                }
            }
            if (cut <= 0) {
                cut = rest.lastIndexOf(' ', maxChars).takeIf { it > minSplit } ?: maxChars
            }
            cut = avoidCuttingInsidePlaceholder(rest, cut).coerceIn(1, rest.length)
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
            var cut = rest.lastIndexOf(' ', maxChars).takeIf { it > maxChars / 2 } ?: maxChars
            cut = avoidCuttingInsidePlaceholder(rest, cut).coerceIn(1, rest.length)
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
