package ai.voxnexus.mt.demo.cloud

/**
 * Pure-Kotlin UTN #11 Myanmar Unicode combining-mark canonicalizer.
 *
 * Reorders dependent medials, vowels, anusvara, asat, dot below, and visarga
 * after each Myanmar base character into canonical logical order so Android /
 * HarfBuzz shaping does not emit dotted circles for reordered Cloud output
 * (while preserving Kinzi U+1004 U+103A U+1039, stacked U+1039+C clusters,
 * and X<TYPE><N>X placeholders verbatim). Pure 7-bit ASCII source.
 */
object MyanmarUnicodeNormalizer {

    private val PLACEHOLDER_REGEX = Regex("X[A-Z]+[1-9][0-9]*X")

    fun normalize(text: String): String {
        if (!containsMyanmar(text)) return text
        val protectedRanges = PLACEHOLDER_REGEX.findAll(text).map { it.range }.toList()
        val out = StringBuilder(text.length)
        var i = 0
        var rangeIdx = 0
        while (i < text.length) {
            while (rangeIdx < protectedRanges.size && protectedRanges[rangeIdx].last < i) {
                rangeIdx++
            }
            if (rangeIdx < protectedRanges.size && i in protectedRanges[rangeIdx]) {
                val end = protectedRanges[rangeIdx].last + 1
                out.append(text, i, end)
                i = end
                continue
            }
            val ch = text[i]
            out.append(ch)
            i++
            if (!isMyanmarBase(ch)) continue

            // Collect contiguous dependent marks following this Myanmar base,
            // stopping before virama (\u1039) or an asat (\u103A) paired with
            // an immediately following virama (e.g. Kinzi \u1004\u103A\u1039).
            val marks = mutableListOf<Char>()
            var j = i
            while (j < text.length) {
                while (rangeIdx < protectedRanges.size && protectedRanges[rangeIdx].last < j) {
                    rangeIdx++
                }
                if (rangeIdx < protectedRanges.size && j in protectedRanges[rangeIdx]) {
                    break
                }
                val next = text[j]
                if (next == '\u200B') {
                    val afterZwsp = nextNonZwspMarkIdx(text, j, protectedRanges, rangeIdx)
                    if (afterZwsp >= 0) {
                        j = afterZwsp
                        continue
                    }
                    break
                }
                if (next == '\u1039') break
                if (next == '\u103A' && j + 1 < text.length && isProtectedAsatPairFollower(text[j + 1])) break
                if (markRank(next) < 0) break
                marks.add(next)
                j++
            }
            if (marks.isNotEmpty()) {
                val sorted = marks.sortedWith(compareBy { markRank(it) })
                var prev = '\u0000'
                for (mark in sorted) {
                    if (mark != prev) {
                        out.append(mark)
                        prev = mark
                    }
                }
                i = j
            }
        }
        return out.toString()
    }

    private fun nextNonZwspMarkIdx(
        text: String,
        zwspIdx: Int,
        protectedRanges: List<IntRange>,
        rangeIdxStart: Int,
    ): Int {
        var k = zwspIdx + 1
        while (k < text.length && text[k] == '\u200B') {
            k++
        }
        if (k >= text.length) return -1
        for (rIdx in rangeIdxStart until protectedRanges.size) {
            val r = protectedRanges[rIdx]
            if (r.first > k) break
            if (k in r) return -1
        }
        val candidate = text[k]
        if (candidate == '\u103A' && k + 1 < text.length && isProtectedAsatPairFollower(text[k + 1])) {
            return -1
        }
        return if (markRank(candidate) >= 0) k else -1
    }

    /**
     * Preserves Kinzi (\u103A\u1039) and Burmese contractions like \u1014\u103A\u102F
     * (e.g. "kywan-nup") intact without pulling \u103A past \u102F/\u1030/\u1039.
     */
    private fun isProtectedAsatPairFollower(nextChar: Char): Boolean =
        nextChar == '\u1039' || nextChar == '\u102F' || nextChar == '\u1030'

    private fun containsMyanmar(text: String): Boolean {
        for (ch in text) {
            if (ch.code in 0x1000..0x109F) return true
        }
        return false
    }

    private fun isMyanmarBase(ch: Char): Boolean {
        val code = ch.code
        return code in 0x1000..0x102A ||
            code == 0x103F ||
            code in 0x104C..0x1055 ||
            code in 0x105A..0x105D ||
            code == 0x1061 ||
            code == 0x1065 ||
            code == 0x1066 ||
            code in 0x106E..0x1070 ||
            code in 0x1075..0x1081 ||
            code == 0x108E ||
            code in 0xAA60..0xAA7B ||
            code in 0xA9E0..0xA9FE
    }

    /**
     * Unicode UTN #11 logical ordering weights for dependent Myanmar marks.
     * Same-slot mutually exclusive vowels share a rank so Kotlin's stable sort
     * preserves relative ordering.
     */
    private fun markRank(ch: Char): Int = when (ch.code) {
        0x103B -> 10 // Medial Ya
        0x103C -> 11 // Medial Ra
        0x103D -> 12 // Medial Wa
        0x103E -> 13 // Medial Ha
        0x1031 -> 20 // Vowel Sign E
        0x102D, 0x102E -> 30 // Vowel Sign I / II
        0x102F, 0x1030 -> 40 // Vowel Sign U / UU
        0x102B, 0x102C -> 50 // Vowel Sign Tall AA / AA
        0x1032 -> 60 // Vowel Sign AI
        0x1036 -> 70 // Sign Anusvara
        0x103A -> 80 // Sign Asat
        0x1037 -> 90 // Sign Dot Below
        0x1038 -> 100 // Sign Visarga
        else -> -1
    }
}
