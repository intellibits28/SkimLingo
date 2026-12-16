package ai.voxnexus.mt.demo.translation

import kotlin.math.ceil

/**
 * Pure-Kotlin script-aware source token estimator for chunk budgeting.
 *
 * Uses lightweight code-point heuristics because the native GGUF engine enforces a 512-token
 * encoder ceiling (508 usable text tokens after 4 control tokens) and a 512-token decoder ceiling
 * without exposing a pre-translation tokenizer call.
 */
object TokenBudgetEstimator {
    /**
     * Default estimated source-token budget per chunk (~180 tokens).
     * Stays well below the 508 usable encoder tokens and 512 decoder tokens while leaving margin for
     * target-script expansion (e.g. English -> Burmese) and per-chunk glossary tokens.
     */
    const val DEFAULT_CHUNK_TOKEN_BUDGET: Int = 180

    /**
     * Minimum estimated token count eligible for recursive halving retry
     * (~80 ASCII chars or ~17 non-ASCII CJK/Thai/Myanmar characters).
     */
    const val MIN_ADAPTIVE_SUBCHUNK_TOKENS: Int = 20

    /** Starting heuristic for ASCII characters (~4 chars per token). */
    const val ASCII_CHARS_PER_TOKEN: Double = 4.0

    /** Starting heuristic for non-ASCII scripts such as CJK, Thai, and Myanmar (~1.2 tokens/char). */
    const val NON_ASCII_TOKENS_PER_CHAR: Double = 1.2

    /** Fixed estimated encoder token cost per `X<TYPE><N>X` placeholder token. */
    const val PLACEHOLDER_FIXED_TOKEN_COST: Double = 4.0

    /**
     * Documented per-chunk headroom reserved inside the 508/512 token envelope for runtime
     * `XNAME<N>X` glossary substitutions applied per chunk by `GlossaryTranslationProvider`.
     */
    const val GLOSSARY_HEADROOM_TOKENS: Int = 24

    internal val PLACEHOLDER_TOKEN_REGEX: Regex = Regex("X[A-Z]+[1-9][0-9]*X")

    fun estimateTokens(text: String): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0

        var total = 0.0
        var idx = 0
        val matches = PLACEHOLDER_TOKEN_REGEX.findAll(trimmed).iterator()
        var nextMatch = if (matches.hasNext()) matches.next() else null

        while (idx < trimmed.length) {
            if (nextMatch != null && idx == nextMatch.range.first) {
                total += PLACEHOLDER_FIXED_TOKEN_COST
                idx = nextMatch.range.last + 1
                nextMatch = if (matches.hasNext()) matches.next() else null
                continue
            }
            val cp = Character.codePointAt(trimmed, idx)
            total += if (cp <= 0x7F) {
                1.0 / ASCII_CHARS_PER_TOKEN
            } else {
                NON_ASCII_TOKENS_PER_CHAR
            }
            idx += Character.charCount(cp)
        }
        return ceil(total).toInt().coerceAtLeast(1)
    }

    /**
     * Returns the largest UTF-16 end index in `1..text.length` aligned to code-point and
     * placeholder boundaries whose estimated token count does not exceed [maxTokens].
     * Always advances past at least one code point or placeholder token to guarantee progress.
     */
    fun prefixEndForTokenBudget(text: String, maxTokens: Int): Int {
        require(maxTokens > 0) { "maxTokens must be positive" }
        if (text.isEmpty()) return 0

        val placeholderRanges = PLACEHOLDER_TOKEN_REGEX.findAll(text).map { it.range }.toList()
        var rangeIdx = 0
        var total = 0.0
        var idx = 0
        var bestEnd = 0

        while (idx < text.length) {
            while (rangeIdx < placeholderRanges.size && placeholderRanges[rangeIdx].last < idx) {
                rangeIdx++
            }
            val activeRange = placeholderRanges.getOrNull(rangeIdx)
            val nextIdx: Int
            val stepCost: Double
            if (activeRange != null && idx == activeRange.first) {
                nextIdx = activeRange.last + 1
                stepCost = PLACEHOLDER_FIXED_TOKEN_COST
            } else {
                val cp = Character.codePointAt(text, idx)
                nextIdx = idx + Character.charCount(cp)
                stepCost = if (cp <= 0x7F) 1.0 / ASCII_CHARS_PER_TOKEN else NON_ASCII_TOKENS_PER_CHAR
            }

            val nextTotal = total + stepCost
            if (ceil(nextTotal).toInt().coerceAtLeast(1) > maxTokens) {
                return if (bestEnd > 0) bestEnd else nextIdx
            }
            total = nextTotal
            idx = nextIdx
            bestEnd = nextIdx
        }
        return text.length
    }
}
