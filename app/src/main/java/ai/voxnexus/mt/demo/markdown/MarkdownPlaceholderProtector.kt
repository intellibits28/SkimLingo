package ai.voxnexus.mt.demo.markdown

import ai.voxnexus.mt.demo.document.InlineMarkupPolicy

data class MarkdownAtomicPlaceholder(
    val token: String,
    val rawText: String,
    val insertedSpaceBefore: Boolean,
    val insertedSpaceAfter: Boolean,
)

data class MarkdownPairedLinkPlaceholder(
    val openToken: String,
    val closeToken: String,
    val suffix: String,
)

data class MarkdownProtectedText(
    val protectedText: String,
    val expectedPlaceholders: List<String>,
    val atomicPlaceholders: List<MarkdownAtomicPlaceholder>,
    val pairedLinks: List<MarkdownPairedLinkPlaceholder>,
    val hasTranslatableText: Boolean,
)

sealed interface MarkdownRestoreOutcome {
    data class Restored(val text: String) : MarkdownRestoreOutcome
    data class Failed(val reason: String) : MarkdownRestoreOutcome
}

/**
 * Protects inline Markdown spans (inline code, math, images, HTML tags/comments, URLs, and links)
 * using [InlineMarkupPolicy]-compatible ASCII tokens (`X<TYPE><N>X`).
 *
 * - Link label text stays translatable via paired `XLINK<N>X ... XLINKEND<N>X` when it contains prose,
 *   while the URL/reference destination is never sent to the translation model.
 * - Inline code, math, images, HTML tags, and URLs are replaced with atomic placeholders.
 * - Restoration fails closed if any placeholder token is missing, duplicated, reordered, or leaked.
 */
object MarkdownPlaceholderProtector {
    private val ANY_TOKEN_REGEX = Regex("X[A-Z]+[1-9][0-9]*X")
    private val URL_PREFIX_REGEX = Regex("^(?:https?://|mailto:)", RegexOption.IGNORE_CASE)
    private val EMAIL_AUTOLINK_REGEX = Regex("^<[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}>$")
    private val URL_AUTOLINK_REGEX = Regex("^<(?:https?://|mailto:)[^\\s>]+>$", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("^</?[A-Za-z][A-Za-z0-9-]*(?:\\s+[^<>]*?)?/?>")
    private val BARE_URL_REGEX = Regex("^https?://[^\\s<>\\]\\)]+(?:\\([^\\s<>\\)]*\\)[^\\s<>\\)\\]]*)*")

    fun protect(rawText: String, collisionSource: String = rawText): MarkdownProtectedText {
        val state = ProtectorState(collisionSource)
        val out = StringBuilder(rawText.length)
        scanAndProtect(
            input = rawText,
            out = out,
            state = state,
            allowLinks = true,
        )
        val protectedText = out.toString().trim()
        val hasTranslatable = hasTranslatableProse(protectedText)
        return MarkdownProtectedText(
            protectedText = protectedText,
            expectedPlaceholders = state.expectedTokens.toList(),
            atomicPlaceholders = state.atomicPlaceholders.toList(),
            pairedLinks = state.pairedLinks.toList(),
            hasTranslatableText = hasTranslatable,
        )
    }

    fun restore(translatedText: String, meta: MarkdownProtectedText): MarkdownRestoreOutcome {
        if (meta.expectedPlaceholders.isEmpty()) {
            return MarkdownRestoreOutcome.Restored(translatedText)
        }
        if (!InlineMarkupPolicy.verifyExactOncePlaceholders(translatedText, meta.expectedPlaceholders)) {
            return MarkdownRestoreOutcome.Failed("Expected placeholders were not preserved exact-once")
        }
        val expectedSet = meta.expectedPlaceholders.toSet()
        val stray = ANY_TOKEN_REGEX.findAll(translatedText)
            .map { it.value }
            .filter { it !in expectedSet }
            .toList()
        if (stray.isNotEmpty()) {
            return MarkdownRestoreOutcome.Failed("Unexpected placeholder tokens emitted: ${stray.joinToString()}")
        }

        // Validate paired link ordering before mutating
        val linkRanges = mutableListOf<IntRange>()
        for (link in meta.pairedLinks) {
            val openIdx = translatedText.indexOf(link.openToken)
            val closeIdx = translatedText.indexOf(link.closeToken)
            if (openIdx < 0 || closeIdx < 0 || closeIdx <= openIdx) {
                return MarkdownRestoreOutcome.Failed("Paired link placeholder order invalid for ${link.openToken}")
            }
            val span = openIdx..(closeIdx + link.closeToken.length)
            if (linkRanges.any { existing -> !(span.last <= existing.first || existing.last <= span.first) }) {
                return MarkdownRestoreOutcome.Failed("Overlapping paired link placeholders")
            }
            linkRanges += span
        }

        var result = translatedText

        // 1. Restore atomic tokens first (supports atomic code/math inside link labels too).
        for (atomic in meta.atomicPlaceholders) {
            val idx = result.indexOf(atomic.token)
            if (idx < 0) {
                return MarkdownRestoreOutcome.Failed("Missing atomic placeholder ${atomic.token}")
            }
            var start = idx
            var end = idx + atomic.token.length
            if (atomic.insertedSpaceBefore && start > 0 && result[start - 1] == ' ') {
                start--
            }
            if (atomic.insertedSpaceAfter && end < result.length && result[end] == ' ') {
                end++
            }
            result = buildString(result.length + atomic.rawText.length) {
                append(result, 0, start)
                append(atomic.rawText)
                append(result, end, result.length)
            }
        }

        // 2. Restore paired link tokens.
        for (link in meta.pairedLinks) {
            val openIdx = result.indexOf(link.openToken)
            val closeIdx = result.indexOf(link.closeToken)
            if (openIdx < 0 || closeIdx < 0 || closeIdx < openIdx + link.openToken.length) {
                return MarkdownRestoreOutcome.Failed("Paired link placeholder corrupted for ${link.openToken}")
            }
            val inner = result.substring(openIdx + link.openToken.length, closeIdx).trim()
            val reconstructed = "[$inner]${link.suffix}"
            result = buildString(result.length + reconstructed.length) {
                append(result, 0, openIdx)
                append(reconstructed)
                append(result, closeIdx + link.closeToken.length, result.length)
            }
        }

        // 3. Final leak check: none of the expected tokens may remain.
        for (token in meta.expectedPlaceholders) {
            if (token in result) {
                return MarkdownRestoreOutcome.Failed("Placeholder token leaked after restoration: $token")
            }
        }
        return MarkdownRestoreOutcome.Restored(result)
    }

    private fun scanAndProtect(
        input: String,
        out: StringBuilder,
        state: ProtectorState,
        allowLinks: Boolean,
    ) {
        var i = 0
        while (i < input.length) {
            val ch = input[i]

            // Backslash escape of ASCII punctuation: preserve verbatim
            if (ch == '\\' && i + 1 < input.length && isAsciiPunctuation(input[i + 1])) {
                out.append(ch).append(input[i + 1])
                i += 2
                continue
            }

            // Inline code span: `...` or ``...``
            if (ch == '`') {
                val codeEnd = findInlineCodeEnd(input, i)
                if (codeEnd > i) {
                    val raw = input.substring(i, codeEnd)
                    appendAtomic(input, i, codeEnd, raw, "CODE", out, state)
                    i = codeEnd
                    continue
                }
            }

            // Inline / display math: $$...$$ or $...$
            if (ch == '$') {
                val mathEnd = findMathEnd(input, i)
                if (mathEnd > i) {
                    val raw = input.substring(i, mathEnd)
                    appendAtomic(input, i, mathEnd, raw, "MATH", out, state)
                    i = mathEnd
                    continue
                }
            }

            // Image: ![alt](dest) or ![alt][ref]
            if (ch == '!' && i + 1 < input.length && input[i + 1] == '[') {
                val parsed = parseBracketConstruct(input, i + 1)
                if (parsed != null) {
                    val raw = input.substring(i, parsed.endExclusive)
                    appendAtomic(input, i, parsed.endExclusive, raw, "IMG", out, state)
                    i = parsed.endExclusive
                    continue
                }
            }

            // Link: [label](dest) or [label][ref]
            if (allowLinks && ch == '[') {
                val parsed = parseBracketConstruct(input, i)
                if (parsed != null) {
                    val rawLink = input.substring(i, parsed.endExclusive)
                    val labelProbeState = ProtectorState(state.collisionSource, state.countersCopy())
                    val labelOut = StringBuilder(parsed.label.length)
                    scanAndProtect(
                        input = parsed.label,
                        out = labelOut,
                        state = labelProbeState,
                        allowLinks = false,
                    )
                    val protectedLabel = labelOut.toString().trim()
                    val labelIsBareUrl = URL_PREFIX_REGEX.containsMatchIn(parsed.label.trim())
                    if (protectedLabel.isNotEmpty() && !labelIsBareUrl && hasTranslatableProse(protectedLabel)) {
                        val openToken = state.allocateToken("LINK")
                        val closeToken = pairedCloseToken(openToken)
                        state.expectedTokens += openToken
                        // Re-run label scan against real state so counters & atomic tokens align cleanly
                        val realLabelOut = StringBuilder(parsed.label.length)
                        scanAndProtect(
                            input = parsed.label,
                            out = realLabelOut,
                            state = state,
                            allowLinks = false,
                        )
                        state.expectedTokens += closeToken
                        state.pairedLinks += MarkdownPairedLinkPlaceholder(
                            openToken = openToken,
                            closeToken = closeToken,
                            suffix = parsed.suffix,
                        )
                        val prevChar = out.lastOrNull()
                        if (prevChar != null && !prevChar.isWhitespace() && prevChar.isLetterOrDigit()) {
                            out.append(' ')
                        }
                        out.append(openToken).append(' ')
                            .append(realLabelOut.toString().trim())
                            .append(' ').append(closeToken)
                        val nextChar = input.getOrNull(parsed.endExclusive)
                        if (nextChar != null && !nextChar.isWhitespace() && nextChar.isLetterOrDigit()) {
                            out.append(' ')
                        }
                    } else {
                        appendAtomic(input, i, parsed.endExclusive, rawLink, "LINK", out, state)
                    }
                    i = parsed.endExclusive
                    continue
                }
            }

            // HTML comment, autolink, or inline HTML tag
            if (ch == '<') {
                if (input.startsWith("<!--", i)) {
                    val commentClose = input.indexOf("-->", i + 4)
                    if (commentClose >= 0) {
                        val end = commentClose + 3
                        appendAtomic(input, i, end, input.substring(i, end), "HTML", out, state)
                        i = end
                        continue
                    }
                }
                val slice = input.substring(i)
                val autolinkMatch = URL_AUTOLINK_REGEX.find(slice) ?: EMAIL_AUTOLINK_REGEX.find(slice)
                if (autolinkMatch != null) {
                    val end = i + autolinkMatch.value.length
                    appendAtomic(input, i, end, autolinkMatch.value, "URL", out, state)
                    i = end
                    continue
                }
                val tagMatch = HTML_TAG_REGEX.find(slice)
                if (tagMatch != null) {
                    val end = i + tagMatch.value.length
                    appendAtomic(input, i, end, tagMatch.value, "HTML", out, state)
                    i = end
                    continue
                }
            }

            // Bare URL: https://... or http://...
            if ((ch == 'h' || ch == 'H') &&
                (input.startsWith("https://", i, ignoreCase = true) ||
                    input.startsWith("http://", i, ignoreCase = true))
            ) {
                val prev = if (i > 0) input[i - 1] else ' '
                if (!prev.isLetterOrDigit()) {
                    val urlMatch = BARE_URL_REGEX.find(input.substring(i))
                    if (urlMatch != null) {
                        var url = urlMatch.value
                        while (url.isNotEmpty() && url.last() in charArrayOf('.', ',', ';', ':', '!', '?')) {
                            url = url.dropLast(1)
                        }
                        if (url.length > "https://".length) {
                            val end = i + url.length
                            appendAtomic(input, i, end, url, "URL", out, state)
                            i = end
                            continue
                        }
                    }
                }
            }

            out.append(ch)
            i++
        }
    }

    private fun appendAtomic(
        input: String,
        start: Int,
        endExclusive: Int,
        rawText: String,
        typeUpper: String,
        out: StringBuilder,
        state: ProtectorState,
    ) {
        val token = state.allocateToken(typeUpper)
        val prevChar = out.lastOrNull()
        val insertedBefore = prevChar != null && !prevChar.isWhitespace() && prevChar.isLetterOrDigit()
        if (insertedBefore) out.append(' ')
        out.append(token)
        val nextChar = input.getOrNull(endExclusive)
        val insertedAfter = nextChar != null && !nextChar.isWhitespace() && nextChar.isLetterOrDigit()
        if (insertedAfter) out.append(' ')
        state.expectedTokens += token
        state.atomicPlaceholders += MarkdownAtomicPlaceholder(
            token = token,
            rawText = rawText,
            insertedSpaceBefore = insertedBefore,
            insertedSpaceAfter = insertedAfter,
        )
    }

    private fun findInlineCodeEnd(input: String, start: Int): Int {
        var tickCount = 0
        var p = start
        while (p < input.length && input[p] == '`') {
            tickCount++
            p++
        }
        if (tickCount == 0) return -1
        while (p < input.length) {
            if (input[p] == '`') {
                var run = 0
                while (p + run < input.length && input[p + run] == '`') {
                    run++
                }
                if (run == tickCount) {
                    return p + run
                }
                p += run
            } else {
                p++
            }
        }
        return -1
    }

    private fun findMathEnd(input: String, start: Int): Int {
        if (start + 1 < input.length && input[start + 1] == '$') {
            var p = start + 2
            while (p + 1 < input.length) {
                if (input[p] == '\\') {
                    p += 2
                    continue
                }
                if (input[p] == '$' && input[p + 1] == '$') {
                    if (p > start + 2) return p + 2
                }
                p++
            }
            return -1
        }
        // Single-dollar inline math with currency guard
        if (start + 1 >= input.length || input[start + 1].isWhitespace()) return -1
        var p = start + 1
        while (p < input.length) {
            val ch = input[p]
            if (ch == '\\') {
                p += 2
                continue
            }
            if (ch == '\n') return -1
            if (ch == '$') {
                val prevWs = input[p - 1].isWhitespace()
                val nextDigit = p + 1 < input.length && input[p + 1].isDigit()
                val nextDollar = p + 1 < input.length && input[p + 1] == '$'
                if (!prevWs && !nextDigit && !nextDollar && p > start + 1) {
                    return p + 1
                }
                return -1
            }
            p++
        }
        return -1
    }

    private data class ParsedBracketConstruct(
        val label: String,
        val suffix: String,
        val endExclusive: Int,
    )

    private fun parseBracketConstruct(input: String, openBracketIdx: Int): ParsedBracketConstruct? {
        if (openBracketIdx < 0 || openBracketIdx >= input.length || input[openBracketIdx] != '[') return null
        var i = openBracketIdx + 1
        var depth = 1
        while (i < input.length && depth > 0) {
            val ch = input[i]
            when {
                ch == '\\' && i + 1 < input.length -> i += 2
                ch == '`' -> {
                    val codeEnd = findInlineCodeEnd(input, i)
                    i = if (codeEnd > i) codeEnd else i + 1
                }
                ch == '[' -> {
                    depth++
                    i++
                }
                ch == ']' -> {
                    depth--
                    i++
                }
                ch == '\n' -> return null
                else -> i++
            }
        }
        if (depth != 0) return null
        val closeBracketIdx = i - 1
        val label = input.substring(openBracketIdx + 1, closeBracketIdx)
        if (i >= input.length) return null

        return when (input[i]) {
            '(' -> {
                var p = i + 1
                var parenDepth = 1
                var inSingle = false
                var inDouble = false
                while (p < input.length && parenDepth > 0) {
                    val c = input[p]
                    when {
                        c == '\\' && p + 1 < input.length -> p += 2
                        c == '\n' -> return null
                        c == '"' && !inSingle -> {
                            inDouble = !inDouble
                            p++
                        }
                        c == '\'' && !inDouble -> {
                            inSingle = !inSingle
                            p++
                        }
                        !inSingle && !inDouble && c == '(' -> {
                            parenDepth++
                            p++
                        }
                        !inSingle && !inDouble && c == ')' -> {
                            parenDepth--
                            p++
                        }
                        else -> p++
                    }
                }
                if (parenDepth != 0) return null
                val suffix = input.substring(i, p)
                ParsedBracketConstruct(label = label, suffix = suffix, endExclusive = p)
            }
            '[' -> {
                var p = i + 1
                while (p < input.length) {
                    val c = input[p]
                    if (c == '\\' && p + 1 < input.length) {
                        p += 2
                        continue
                    }
                    if (c == '\n' || c == '[') return null
                    if (c == ']') {
                        val end = p + 1
                        return ParsedBracketConstruct(
                            label = label,
                            suffix = input.substring(i, end),
                            endExclusive = end,
                        )
                    }
                    p++
                }
                null
            }
            else -> null
        }
    }

    private fun hasTranslatableProse(protectedText: String): Boolean {
        val stripped = ANY_TOKEN_REGEX.replace(protectedText, " ")
        return stripped.any { it.isLetterOrDigit() }
    }

    private fun pairedCloseToken(openToken: String): String {
        val digitsStart = openToken.indexOfFirst { it.isDigit() }
        val prefix = openToken.substring(0, digitsStart)
        val suffix = openToken.substring(digitsStart)
        return "${prefix}END$suffix"
    }

    private fun isAsciiPunctuation(ch: Char): Boolean =
        ch in '!'..'/' || ch in ':'..'@' || ch in '['..'`' || ch in '{'..'~'

    private class ProtectorState(
        val collisionSource: String,
        private val counters: MutableMap<String, Int> = HashMap(),
    ) {
        val expectedTokens = mutableListOf<String>()
        val atomicPlaceholders = mutableListOf<MarkdownAtomicPlaceholder>()
        val pairedLinks = mutableListOf<MarkdownPairedLinkPlaceholder>()

        fun countersCopy(): MutableMap<String, Int> = HashMap(counters)

        fun allocateToken(typeUpper: String): String {
            var n = (counters[typeUpper] ?: 0) + 1
            while (true) {
                val open = "X${typeUpper}${n}X"
                val close = "X${typeUpper}END${n}X"
                if (open !in collisionSource && close !in collisionSource) {
                    counters[typeUpper] = n
                    return open
                }
                n++
            }
        }
    }
}
