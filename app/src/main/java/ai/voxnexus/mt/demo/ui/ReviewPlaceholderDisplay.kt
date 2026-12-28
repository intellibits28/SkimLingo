package ai.voxnexus.mt.demo.ui

/**
 * Display-only formatter for inline placeholder sentinel tokens in the review screen.
 *
 * Keeps persisted translations, QA checks, and export strings untouched while
 * rendering readable badges such as `[code 1]` instead of raw `XCODE1X` tokens.
 */
sealed interface ReviewDisplaySegment {
    data class Plain(val text: String) : ReviewDisplaySegment
    data class Sentinel(val rawToken: String, val label: String) : ReviewDisplaySegment
}

object ReviewPlaceholderDisplay {
    private val TOKEN_REGEX = Regex("X([A-Z]+?)(END)?([1-9][0-9]*)X")

    private val ATOMIC_TAG_LABELS = mapOf(
        "CODE" to "code",
        "MATH" to "math",
        "IMG" to "image",
        "NOTE" to "note",
        "HTML" to "html",
        "URL" to "url",
        "NAME" to "term",
    )

    private val PAIRED_TAG_LABELS = mapOf(
        "LINK" to "link",
        "A" to "link",
        "BOLD" to "bold",
        "STRONG" to "bold",
        "B" to "bold",
        "ITALIC" to "italic",
        "EM" to "italic",
        "I" to "italic",
        "MARK" to "highlight",
        "STRIKE" to "strike",
        "SUP" to "sup",
        "SUB" to "sub",
    )

    fun tokenize(text: String): List<ReviewDisplaySegment> {
        if (text.isEmpty()) return emptyList()

        val result = mutableListOf<ReviewDisplaySegment>()
        val plainBuffer = StringBuilder()
        var cursor = 0

        for (match in TOKEN_REGEX.findAll(text)) {
            val tag = match.groupValues[1]
            val isEnd = match.groupValues[2] == "END"
            val index = match.groupValues[3]
            val label = formatLabel(tag = tag, isEnd = isEnd, index = index) ?: continue

            if (match.range.first > cursor) {
                plainBuffer.append(text, cursor, match.range.first)
            }
            if (plainBuffer.isNotEmpty()) {
                result.add(ReviewDisplaySegment.Plain(plainBuffer.toString()))
                plainBuffer.setLength(0)
            }
            result.add(ReviewDisplaySegment.Sentinel(rawToken = match.value, label = label))
            cursor = match.range.last + 1
        }

        if (cursor < text.length) {
            plainBuffer.append(text, cursor, text.length)
        }
        if (plainBuffer.isNotEmpty()) {
            result.add(ReviewDisplaySegment.Plain(plainBuffer.toString()))
        }
        return result
    }

    fun formatPlain(text: String): String {
        if (text.isEmpty()) return ""
        return tokenize(text).joinToString(separator = "") { segment ->
            when (segment) {
                is ReviewDisplaySegment.Plain -> segment.text
                is ReviewDisplaySegment.Sentinel -> segment.label
            }
        }
    }

    fun containsSentinelTokens(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        return TOKEN_REGEX.findAll(text).any { match ->
            val tag = match.groupValues[1]
            val isEnd = match.groupValues[2] == "END"
            val index = match.groupValues[3]
            formatLabel(tag = tag, isEnd = isEnd, index = index) != null
        }
    }

    private fun formatLabel(tag: String, isEnd: Boolean, index: String): String? {
        if (isEnd) {
            val pairedName = PAIRED_TAG_LABELS[tag] ?: return null
            return "[/$pairedName $index]"
        }
        val tagName = ATOMIC_TAG_LABELS[tag] ?: PAIRED_TAG_LABELS[tag] ?: return null
        return "[$tagName $index]"
    }
}
