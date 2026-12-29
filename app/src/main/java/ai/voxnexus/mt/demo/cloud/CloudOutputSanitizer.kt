package ai.voxnexus.mt.demo.cloud

/**
 * Strips leaked model reasoning blocks (<thought>...</thought>,
 * <think>...</think>, and unopened leading reasoning ending at
 * </thought> or </think>, as seen with gemma-4-26b-a4b-it) from
 * Cloud responses while preserving protected Markdown code spans,
 * fenced code blocks, placeholders, and legitimate translation text.
 */
object CloudOutputSanitizer {

    private data class TagMatch(
        val start: Int,
        val endExclusive: Int,
        val name: String,
        val isClosing: Boolean,
    )

    private val TAG_REGEX = Regex(
        """<\s*(/)?\s*(thought|think)\s*>""",
        RegexOption.IGNORE_CASE,
    )

    private val FENCE_START_REGEX = Regex("""^[ ]{0,3}(`{3,}|~{3,})(.*)$""")

    fun sanitize(raw: String): String {
        val protected = protectedCodeRanges(raw)
        val initialTags = findUnprotectedTags(raw, protected)
        if (initialTags.isEmpty()) return MyanmarUnicodeNormalizer.normalize(raw)

        val afterMatched = stripMatchedBlocks(raw, initialTags)
        val strippedMatched = afterMatched != raw

        val remainingProtected = protectedCodeRanges(afterMatched)
        val remainingTags = findUnprotectedTags(afterMatched, remainingProtected)

        val lastClosing = remainingTags.lastOrNull { it.isClosing }
        if (lastClosing != null) {
            return MyanmarUnicodeNormalizer.normalize(
                afterMatched.substring(lastClosing.endExclusive).trim(),
            )
        }

        val firstOpening = remainingTags.firstOrNull { !it.isClosing }
        if (firstOpening != null && afterMatched.substring(0, firstOpening.start).isBlank()) {
            return ""
        }

        val stripped = if (strippedMatched) afterMatched.trim() else raw
        return MyanmarUnicodeNormalizer.normalize(stripped)
    }

    private fun stripMatchedBlocks(text: String, tags: List<TagMatch>): String {
        val stack = ArrayDeque<TagMatch>()
        val removeRanges = mutableListOf<IntRange>()
        for (tag in tags) {
            if (!tag.isClosing) {
                stack.addLast(tag)
            } else {
                val matchIdx = stack.indexOfLast { it.name == tag.name }
                if (matchIdx >= 0) {
                    lateinit var open: TagMatch
                    while (stack.size > matchIdx) {
                        open = stack.removeLast()
                    }
                    if (stack.isEmpty()) {
                        removeRanges += (open.start until tag.endExclusive)
                    }
                }
            }
        }
        if (removeRanges.isEmpty()) return text
        val out = StringBuilder(text.length)
        var cursor = 0
        for (range in removeRanges) {
            if (range.first > cursor) {
                out.append(text, cursor, range.first)
            }
            if (range.last + 1 > cursor) {
                cursor = range.last + 1
            }
        }
        if (cursor < text.length) {
            out.append(text, cursor, text.length)
        }
        return out.toString()
    }

    private fun findUnprotectedTags(text: String, protected: List<IntRange>): List<TagMatch> {
        val result = mutableListOf<TagMatch>()
        for (m in TAG_REGEX.findAll(text)) {
            val start = m.range.first
            val endExclusive = m.range.last + 1
            if (!intersectsAny(start, endExclusive, protected)) {
                result += TagMatch(
                    start = start,
                    endExclusive = endExclusive,
                    name = m.groupValues[2].lowercase(),
                    isClosing = m.groupValues[1].isNotEmpty(),
                )
            }
        }
        return result
    }

    private fun intersectsAny(start: Int, endExclusive: Int, ranges: List<IntRange>): Boolean {
        val end = endExclusive - 1
        for (r in ranges) {
            if (r.first > end) break
            if (start <= r.last && end >= r.first) return true
        }
        return false
    }

    private fun protectedCodeRanges(text: String): List<IntRange> {
        val fenced = findFencedCodeRanges(text)
        val inline = findInlineCodeRanges(text, fenced)
        return (fenced + inline).sortedBy { it.first }
    }

    private fun findFencedCodeRanges(text: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var lineStart = 0
        var openFenceChar = '\u0000'
        var openFenceLen = 0
        var openStart = -1

        while (lineStart <= text.length) {
            val nlIdx = text.indexOf('\n', lineStart)
            val lineEnd = if (nlIdx >= 0) nlIdx else text.length
            val line = text.substring(lineStart, lineEnd).trimEnd('\r')

            if (openStart < 0) {
                val m = FENCE_START_REGEX.matchEntire(line)
                if (m != null) {
                    val fence = m.groupValues[1]
                    val info = m.groupValues[2]
                    if (fence[0] != '`' || '`' !in info) {
                        openFenceChar = fence[0]
                        openFenceLen = fence.length
                        openStart = lineStart
                    }
                }
            } else {
                val trimmed = line.trimStart(' ')
                val indent = line.length - trimmed.length
                if (
                    indent <= 3 &&
                    trimmed.isNotEmpty() &&
                    trimmed.all { it == openFenceChar } &&
                    trimmed.length >= openFenceLen
                ) {
                    ranges += (openStart until lineEnd)
                    openStart = -1
                    openFenceChar = '\u0000'
                    openFenceLen = 0
                }
            }
            if (nlIdx < 0) break
            lineStart = nlIdx + 1
        }
        if (openStart >= 0) {
            ranges += (openStart until text.length)
        }
        return ranges
    }

    private fun findInlineCodeRanges(text: String, fenced: List<IntRange>): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var i = 0
        while (i < text.length) {
            val fence = fenced.firstOrNull { i in it }
            if (fence != null) {
                i = fence.last + 1
                continue
            }
            if (text[i] == '`') {
                val openStart = i
                var count = 0
                while (i < text.length && text[i] == '`') {
                    count++
                    i++
                }
                var search = i
                var closeEnd = -1
                while (search < text.length) {
                    val insideFence = fenced.firstOrNull { search in it }
                    if (insideFence != null) break
                    if (text[search] == '`') {
                        var runLen = 0
                        while (search < text.length && text[search] == '`') {
                            runLen++
                            search++
                        }
                        if (runLen == count) {
                            closeEnd = search
                            break
                        }
                    } else {
                        search++
                    }
                }
                if (closeEnd > 0) {
                    ranges += (openStart until closeEnd)
                    i = closeEnd
                }
            } else {
                i++
            }
        }
        return ranges
    }
}
