package ai.voxnexus.mt.demo.txt

data class RepairedTxtParagraph(
    val text: String,
    val surroundedByBlankLines: Boolean,
)

/**
 * Pure-JVM conservative hard-wrap repair for webpage-copied `.txt` files.
 *
 * - Blank lines always separate paragraphs (never joined across blank lines).
 * - Never joins list items, chapter headings, dialogue lines (starting with quotes/dashes),
 *   or newly indented lines.
 * - Joins adjacent lines inside a blank-line group only when:
 *   1. Current line does not end with sentence-ending punctuation and next line starts lowercase, OR
 *   2. Document exhibits a uniform fixed wrap width `W` (50..110) and joining the first word of the
 *      next line onto the current line would exceed `W - 2` (with complete dialogue turns guarded).
 */
object TxtHardWrapRepair {
    private val LIST_ITEM_LINE_REGEX = Regex(
        "^(?:[-*+\\u2022\\u2013\\u2014]\\s+|\\d+[.)]\\s+|[A-Za-z][.)]\\s+|\\([0-9A-Za-z]+\\)\\s+|\\[[ xX]\\]\\s+).*$",
    )
    private val DIALOGUE_OPEN_CHARS = setOf(
        '"', '\'', '\u201C', '\u2018', '\u00AB', '\u300C', '\u300E', '\u2014', '\u2013',
    )
    private val SENTENCE_END_CHARS = setOf(
        '.', '!', '?', ':', '\u2026', '\u3002', '\uFF01', '\uFF1F', '\u104B',
    )
    private val CLOSING_QUOTE_BRACKET_CHARS = setOf(
        '"', '\'', ')', ']', '\u201D', '\u2019', '\u00BB', '\u300D', '\u300F',
    )
    private val WHITESPACE_RUN = Regex("\\s+")

    fun repair(rawText: String): List<RepairedTxtParagraph> {
        val normalized = rawText.replace("\r\n", "\n").replace('\r', '\n')
        val rawLines = normalized.split('\n')

        val groups = splitIntoBlankSeparatedGroups(rawLines)
        if (groups.isEmpty()) return emptyList()

        val uniformWrapWidth = detectUniformWrapWidth(groups)
        val out = ArrayList<RepairedTxtParagraph>(groups.size)

        for (group in groups) {
            val lines = group.lines
            if (lines.size == 1) {
                val clean = lines[0].trim()
                if (clean.isNotEmpty()) {
                    out += RepairedTxtParagraph(
                        text = clean,
                        surroundedByBlankLines = group.blankBefore && group.blankAfter,
                    )
                }
                continue
            }

            val currentBuf = StringBuilder(lines[0].trim())
            var currentLastRawLine = lines[0]
            var segmentsInGroup = 0

            for (idx in 1 until lines.size) {
                val nextRaw = lines[idx]
                if (shouldJoin(currentLastRawLine, currentBuf.toString(), nextRaw, uniformWrapWidth)) {
                    currentBuf.append(' ').append(nextRaw.trim())
                } else {
                    val finished = currentBuf.toString().trim()
                    if (finished.isNotEmpty()) {
                        out += RepairedTxtParagraph(
                            text = finished,
                            surroundedByBlankLines = false,
                        )
                        segmentsInGroup++
                    }
                    currentBuf.clear()
                    currentBuf.append(nextRaw.trim())
                }
                currentLastRawLine = nextRaw
            }
            val tail = currentBuf.toString().trim()
            if (tail.isNotEmpty()) {
                out += RepairedTxtParagraph(
                    text = tail,
                    surroundedByBlankLines = (segmentsInGroup == 0) && group.blankBefore && group.blankAfter,
                )
            }
        }
        return out
    }

    internal fun isListLikeLine(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.isNotEmpty() && LIST_ITEM_LINE_REGEX.matches(trimmed)
    }

    internal fun isDialogueLine(line: String): Boolean {
        val trimmed = line.trimStart()
        if (trimmed.isEmpty()) return false
        val first = trimmed[0]
        return first in DIALOGUE_OPEN_CHARS || trimmed.startsWith("--") || trimmed.startsWith("- ")
    }

    internal fun endsWithSentencePunctuation(text: String): Boolean {
        var idx = text.trimEnd().lastIndex
        while (idx >= 0 && text[idx] in CLOSING_QUOTE_BRACKET_CHARS) {
            idx--
        }
        if (idx < 0) return false
        return text[idx] in SENTENCE_END_CHARS
    }

    private data class LineGroup(
        val lines: List<String>,
        val blankBefore: Boolean,
        val blankAfter: Boolean,
    )

    private fun splitIntoBlankSeparatedGroups(rawLines: List<String>): List<LineGroup> {
        val groups = mutableListOf<LineGroup>()
        var i = 0
        var seenAnyLine = false
        var hadLeadingBlank = true

        while (i < rawLines.size) {
            if (rawLines[i].isBlank()) {
                hadLeadingBlank = true
                i++
                continue
            }
            val blankBefore = !seenAnyLine || hadLeadingBlank
            seenAnyLine = true
            val groupLines = mutableListOf<String>()
            while (i < rawLines.size && rawLines[i].isNotBlank()) {
                groupLines += rawLines[i]
                i++
            }
            val blankAfter = i >= rawLines.size || rawLines[i].isBlank()
            groups += LineGroup(
                lines = groupLines,
                blankBefore = blankBefore,
                blankAfter = blankAfter,
            )
            hadLeadingBlank = false
        }
        return groups
    }

    private fun detectUniformWrapWidth(groups: List<LineGroup>): Int? {
        val widths = mutableListOf<Int>()
        for (group in groups) {
            if (group.lines.size < 2) continue
            for (idx in 0 until group.lines.lastIndex) {
                val line = group.lines[idx]
                if (isListLikeLine(line) || isDialogueLine(line)) continue
                val len = line.trimEnd().length
                if (len >= 35) widths += len
            }
        }
        if (widths.size < 3) {
            val hasSingleLongGroup = groups.any { it.lines.size >= 3 }
            if (!hasSingleLongGroup || widths.size < 2) return null
        }
        val sorted = widths.sorted()
        val p85Idx = ((sorted.size - 1) * 0.85).toInt().coerceIn(0, sorted.lastIndex)
        val candidateWidth = sorted[p85Idx]
        if (candidateWidth !in 50..110) return null

        val matching = sorted.count { it in (candidateWidth - 18)..(candidateWidth + 4) }
        return if (matching.toDouble() / sorted.size.toDouble() >= 0.65) candidateWidth else null
    }

    private fun shouldJoin(
        currRaw: String,
        currAccumulated: String,
        nextRaw: String,
        uniformWrapWidth: Int?,
    ): Boolean {
        val currTrimmed = currRaw.trimEnd()
        val nextTrimmed = nextRaw.trimStart()
        if (currTrimmed.isEmpty() || nextTrimmed.isEmpty()) return false

        // Never join chapter headings
        if (TxtChapterDetector.isChapterHeadingLine(currTrimmed.trim(), surroundedByBlankLines = false) ||
            TxtChapterDetector.isChapterHeadingLine(nextTrimmed.trim(), surroundedByBlankLines = false)
        ) {
            return false
        }

        // Never join dialogue lines starting with quotes or dashes
        if (isDialogueLine(nextTrimmed)) return false

        // Never join list items (allow indented lowercase continuation on a list item)
        if (isListLikeLine(nextTrimmed)) return false
        if (isListLikeLine(currTrimmed)) {
            val nextIndented = hasIndent(nextRaw)
            val nextStartsLower = nextTrimmed.firstOrNull()?.isLowerCase() == true
            if (!(nextIndented && nextStartsLower && !endsWithSentencePunctuation(currTrimmed))) {
                return false
            }
        }

        // Indented start on next line (when current wasn't indented) signals a new paragraph
        if (!hasIndent(currRaw) && hasIndent(nextRaw) && !isListLikeLine(currTrimmed)) {
            return false
        }

        // Rule A: Current line has no sentence-ending punctuation and next line starts lowercase
        val endsSentence = endsWithSentencePunctuation(currTrimmed)
        val nextStartsLower = nextTrimmed.firstOrNull()?.isLowerCase() == true
        if (!endsSentence && nextStartsLower) {
            return true
        }

        // Rule B: Uniform fixed-width wrap across the file (guard complete dialogue turns)
        if (uniformWrapWidth != null) {
            if (isDialogueLine(currAccumulated) && endsSentence) {
                return false
            }
            val minLineLen = (uniformWrapWidth - 18).coerceAtLeast(35)
            val firstNextWordLen = nextTrimmed.split(WHITESPACE_RUN, limit = 2).firstOrNull()?.length ?: 0
            if (currTrimmed.length >= minLineLen &&
                firstNextWordLen > 0 &&
                currTrimmed.length + 1 + firstNextWordLen >= uniformWrapWidth - 2
            ) {
                return true
            }
        }

        return false
    }

    private fun hasIndent(line: String): Boolean = line.startsWith("  ") || line.startsWith("\t")
}
