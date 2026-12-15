package ai.voxnexus.mt.demo.book

import java.util.Locale

object BookFormatDetector {
    private val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "mdown", "mkd")
    private val TEXT_EXTENSIONS = setOf("txt", "text")

    private val FENCE_LINE_REGEX = Regex("^ {0,3}(?:`{3,}|~{3,}).*$")
    private val ATX_HEADING_REGEX = Regex("^ {0,3}#{1,6}\\s+\\S.*$")
    private val TABLE_SEPARATOR_REGEX = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$")
    private val INLINE_LINK_REGEX = Regex("\\[[^\\]\\n]+\\]\\([^)\\s\\n]+(?:\\s+\"[^\"\\n]*\")?\\)")
    private val IMAGE_SYNTAX_REGEX = Regex("!\\[[^\\]\\n]*\\]\\([^)\\s\\n]+\\)")
    private val INLINE_CODE_REGEX = Regex("`[^`\\n]+`")
    private val BOLD_SPAN_REGEX = Regex("\\*\\*[^*\\n]+\\*\\*")

    fun extensionOf(displayName: String): String {
        val clean = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val dot = clean.lastIndexOf('.')
        if (dot < 0 || dot == clean.lastIndex) return ""
        return clean.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun isMarkdownExtension(displayName: String): Boolean = extensionOf(displayName) in MARKDOWN_EXTENSIONS

    fun isTextExtension(displayName: String): Boolean = extensionOf(displayName) in TEXT_EXTENSIONS

    fun isZipMagic(headerBytes: ByteArray): Boolean =
        headerBytes.size >= 4 &&
            headerBytes[0] == 0x50.toByte() &&
            headerBytes[1] == 0x4B.toByte() &&
            headerBytes[2] == 0x03.toByte() &&
            headerBytes[3] == 0x04.toByte()

    fun detectFromExtensionAndMagic(displayName: String, headerBytes: ByteArray): BookFormat? {
        val ext = extensionOf(displayName)
        return when {
            ext == "epub" -> BookFormat.EPUB
            ext in MARKDOWN_EXTENSIONS -> BookFormat.MARKDOWN
            ext in TEXT_EXTENSIONS -> BookFormat.TEXT
            isZipMagic(headerBytes) -> BookFormat.EPUB
            else -> null
        }
    }

    fun resolveTextFormat(displayName: String, decodedText: String): BookFormat {
        if (isMarkdownExtension(displayName)) return BookFormat.MARKDOWN
        return if (looksLikeMarkdown(decodedText)) BookFormat.MARKDOWN else BookFormat.TEXT
    }

    fun looksLikeMarkdown(text: String): Boolean {
        if (text.isBlank()) return false
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').lines()
        var score = 0
        var headingCount = 0
        var hasFencedCode = false
        var hasPipeTable = false

        for (i in lines.indices) {
            val line = lines[i]
            if (!hasFencedCode && FENCE_LINE_REGEX.matches(line)) {
                hasFencedCode = true
                score += 3
            }
            if (ATX_HEADING_REGEX.matches(line)) {
                headingCount++
                if (headingCount <= 2) score += 2
            }
            if (!hasPipeTable &&
                i + 1 < lines.size &&
                line.contains('|') &&
                TABLE_SEPARATOR_REGEX.matches(lines[i + 1])
            ) {
                hasPipeTable = true
                score += 3
            }
            if (score >= 3) return true
        }

        val linkMatches = INLINE_LINK_REGEX.findAll(text).take(2).count()
        score += linkMatches * 2
        if (IMAGE_SYNTAX_REGEX.containsMatchIn(text)) score += 2
        if (INLINE_CODE_REGEX.containsMatchIn(text)) score += 1
        if (BOLD_SPAN_REGEX.containsMatchIn(text)) score += 1

        return score >= 3
    }
}
