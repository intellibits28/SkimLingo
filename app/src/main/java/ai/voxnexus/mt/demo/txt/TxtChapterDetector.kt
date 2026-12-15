package ai.voxnexus.mt.demo.txt

/**
 * Pure-JVM conservative chapter heading detector for plain text files.
 */
object TxtChapterDetector {
    private val QUOTE_OR_DASH_START = setOf(
        '"', '\'', '\u201C', '\u2018', '\u00AB', '\u300C', '\u300E', '\u2014', '\u2013',
    )

    private val EXPLICIT_HEADING_REGEX = Regex(
        "^(?:chapter|part|book|section)\\s+(?:\\d+(?:\\.\\d+)*|[ivxlcdm]+|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty)(?:\\s*[:.\\-\\u2013\\u2014]\\s*.*|\\s+.*)?$",
        RegexOption.IGNORE_CASE,
    )

    private val MATTER_HEADING_REGEX = Regex(
        "^(?:prologue|epilogue|introduction|preface|foreword|afterword)(?:\\s*[:.\\-\\u2013\\u2014]\\s*.*)?$",
        RegexOption.IGNORE_CASE,
    )

    private val NUMBERED_HEADING_REGEX = Regex(
        "^\\d{1,3}(?:\\.\\d{1,3})?[.)]?\\s+[A-Z].*$",
    )

    private val ROMAN_HEADING_REGEX = Regex(
        "^[IVXLCDM]{1,6}\\.(?:\\s+[A-Z0-9].*)?$",
    )

    private val WHITESPACE_RUN = Regex("\\s+")

    fun isChapterHeadingLine(line: String, surroundedByBlankLines: Boolean): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.length > 120) return false
        val first = trimmed[0]
        if (first in QUOTE_OR_DASH_START || trimmed.startsWith("--") || trimmed.startsWith("- ")) {
            return false
        }
        val last = trimmed.last()
        if (last == ',' || last == ';') return false

        if (EXPLICIT_HEADING_REGEX.matches(trimmed)) {
            return true
        }

        if (!surroundedByBlankLines) return false

        if (trimmed.length <= 80 && MATTER_HEADING_REGEX.matches(trimmed)) {
            return true
        }

        if (trimmed.length <= 80 && ROMAN_HEADING_REGEX.matches(trimmed)) {
            val words = trimmed.split(WHITESPACE_RUN)
            if (words.size <= 10) return true
        }

        if (trimmed.length <= 80 && last != '.' && last != '?' && NUMBERED_HEADING_REGEX.matches(trimmed)) {
            val words = trimmed.split(WHITESPACE_RUN)
            if (words.size <= 10) return true
        }

        return isAllCapsShortHeading(trimmed)
    }

    private fun isAllCapsShortHeading(trimmed: String): Boolean {
        if (trimmed.length !in 3..60) return false
        val last = trimmed.last()
        if (last == '.' || last == ',' || last == ';' || last == '?') return false
        var upperAscii = 0
        var lettersOrSpaces = 0
        for (ch in trimmed) {
            if (ch in 'a'..'z' || (ch.isLetter() && ch.isLowerCase())) return false
            if (ch in 'A'..'Z') upperAscii++
            if (ch.isLetter() || ch == ' ') lettersOrSpaces++
        }
        if (upperAscii < 2) return false
        return lettersOrSpaces.toDouble() / trimmed.length.toDouble() >= 0.60
    }
}
