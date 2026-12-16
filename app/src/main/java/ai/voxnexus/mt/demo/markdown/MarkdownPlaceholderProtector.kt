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

data class MarkdownPairedEmphasisPlaceholder(
    val openToken: String,
    val closeToken: String,
    val delimiter: String,
    val insertedSpaceBefore: Boolean = false,
    val insertedSpaceAfter: Boolean = false,
)

data class MarkdownProtectedText(
    val protectedText: String,
    val expectedPlaceholders: List<String>,
    val atomicPlaceholders: List<MarkdownAtomicPlaceholder>,
    val pairedLinks: List<MarkdownPairedLinkPlaceholder>,
    val hasTranslatableText: Boolean,
    val pairedEmphasis: List<MarkdownPairedEmphasisPlaceholder> = emptyList(),
)

sealed interface MarkdownRestoreOutcome {
    data class Restored(val text: String) : MarkdownRestoreOutcome
    data class Repaired(
        val text: String,
        val repairedTokens: List<String>,
        val droppedEmphasis: Boolean,
    ) : MarkdownRestoreOutcome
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
    private val EMAIL_AUTOLINK_REGEX = Regex("^<[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}>")
    private val URL_AUTOLINK_REGEX = Regex("^<(?:https?://|mailto:)[^\\s<>]+>", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("^</?[A-Za-z][A-Za-z0-9-]*(?:\\s+[^<>]*?)?/?>")
    private val BARE_URL_REGEX = Regex("^https?://[^\\s<>\\]\\)]+(?:\\([^\\s<>\\)]*\\)[^\\s<>\\)\\]]*)*")
    private val FOOTNOTE_REF_REGEX = Regex("^\\[\\^[A-Za-z0-9_.-]+\\]")

    fun protect(rawText: String, collisionSource: String = rawText): MarkdownProtectedText {
        val state = ProtectorState(collisionSource)
        val out = StringBuilder(rawText.length)
        scanAndProtect(
            input = rawText,
            out = out,
            state = state,
            allowLinks = true,
            activeEmphasis = emptySet(),
        )
        val protectedText = out.toString().trim()
        val hasTranslatable = hasTranslatableProse(protectedText)
        return MarkdownProtectedText(
            protectedText = protectedText,
            expectedPlaceholders = state.expectedTokens.toList(),
            atomicPlaceholders = state.atomicPlaceholders.toList(),
            pairedLinks = state.pairedLinks.toList(),
            hasTranslatableText = hasTranslatable,
            pairedEmphasis = state.pairedEmphasis.toList(),
        )
    }

    fun restore(
        translatedText: String,
        meta: MarkdownProtectedText,
        allowDroppedEmphasis: Boolean = false,
    ): MarkdownRestoreOutcome {
        if (meta.expectedPlaceholders.isEmpty()) {
            if (ANY_TOKEN_REGEX.containsMatchIn(translatedText)) {
                return MarkdownRestoreOutcome.Failed("Unexpected placeholder token in plain Markdown block")
            }
            return MarkdownRestoreOutcome.Restored(translatedText)
        }
        val exactOutcome = attemptExactRestore(
            translatedText = translatedText,
            expectedPlaceholders = meta.expectedPlaceholders,
            atomics = meta.atomicPlaceholders,
            pairedSpecs = buildPairedSpecs(meta.pairedLinks, meta.pairedEmphasis),
        )
        if (exactOutcome is MarkdownRestoreOutcome.Restored) {
            return exactOutcome
        }
        val failureReason = (exactOutcome as MarkdownRestoreOutcome.Failed).reason
        return attemptRepairRestore(
            translatedText = translatedText,
            meta = meta,
            allowDroppedEmphasis = allowDroppedEmphasis,
            originalReason = failureReason,
        )
    }

    private fun buildPairedSpecs(
        pairedLinks: List<MarkdownPairedLinkPlaceholder>,
        pairedEmphasis: List<MarkdownPairedEmphasisPlaceholder>,
    ): List<PairedSpec> = buildList {
        for (link in pairedLinks) {
            add(
                PairedSpec(
                    openToken = link.openToken,
                    closeToken = link.closeToken,
                    openMd = "[",
                    closeMd = "]${link.suffix}",
                    insertedSpaceBefore = false,
                    insertedSpaceAfter = false,
                ),
            )
        }
        for (emp in pairedEmphasis) {
            add(
                PairedSpec(
                    openToken = emp.openToken,
                    closeToken = emp.closeToken,
                    openMd = emp.delimiter,
                    closeMd = emp.delimiter,
                    insertedSpaceBefore = emp.insertedSpaceBefore,
                    insertedSpaceAfter = emp.insertedSpaceAfter,
                ),
            )
        }
    }

    private fun attemptExactRestore(
        translatedText: String,
        expectedPlaceholders: List<String>,
        atomics: List<MarkdownAtomicPlaceholder>,
        pairedSpecs: List<PairedSpec>,
    ): MarkdownRestoreOutcome {
        if (!InlineMarkupPolicy.verifyExactOncePlaceholders(translatedText, expectedPlaceholders)) {
            return MarkdownRestoreOutcome.Failed("Expected placeholders were not preserved exact-once")
        }
        val expectedSet = expectedPlaceholders.toSet()
        val stray = ANY_TOKEN_REGEX.findAll(translatedText)
            .map { it.value }
            .filter { it !in expectedSet }
            .toList()
        if (stray.isNotEmpty()) {
            return MarkdownRestoreOutcome.Failed("Unexpected placeholder tokens emitted: ${stray.joinToString()}")
        }

        // Validate balanced nesting and non-crossing order across all paired placeholders before mutating.
        val tokenEvents = ArrayList<PairedEvent>(pairedSpecs.size * 2)
        for (spec in pairedSpecs) {
            val openIdx = translatedText.indexOf(spec.openToken)
            val closeIdx = translatedText.indexOf(spec.closeToken)
            if (openIdx < 0 || closeIdx < 0 || closeIdx <= openIdx) {
                return MarkdownRestoreOutcome.Failed("Paired placeholder order invalid for ${spec.openToken}")
            }
            tokenEvents += PairedEvent(openIdx, spec, isOpen = true)
            tokenEvents += PairedEvent(closeIdx, spec, isOpen = false)
        }
        tokenEvents.sortBy { it.index }
        val stack = ArrayDeque<PairedSpec>(pairedSpecs.size)
        for (event in tokenEvents) {
            if (event.isOpen) {
                stack.addLast(event.spec)
            } else {
                if (stack.isEmpty() || stack.removeLast() !== event.spec) {
                    return MarkdownRestoreOutcome.Failed(
                        "Crossed or unbalanced paired placeholder near ${event.spec.closeToken}",
                    )
                }
            }
        }
        if (stack.isNotEmpty()) {
            return MarkdownRestoreOutcome.Failed("Unclosed paired placeholder ${stack.last().openToken}")
        }

        var result = translatedText

        // 1. Restore atomic tokens first (supports atomic code/math inside links and emphasis too).
        for (atomic in atomics) {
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

        // 2. Restore paired tokens (links and emphasis) innermost-first.
        val remainingPaired = pairedSpecs.toMutableList()
        while (remainingPaired.isNotEmpty()) {
            var bestIdx = -1
            var bestOpen = -1
            var bestClose = -1
            var bestLen = Int.MAX_VALUE
            for (idx in remainingPaired.indices) {
                val spec = remainingPaired[idx]
                val openIdx = result.indexOf(spec.openToken)
                val closeIdx = result.indexOf(spec.closeToken)
                if (openIdx < 0 || closeIdx < 0 || closeIdx < openIdx + spec.openToken.length) {
                    return MarkdownRestoreOutcome.Failed("Paired placeholder corrupted for ${spec.openToken}")
                }
                val spanLen = closeIdx - openIdx
                if (spanLen < bestLen) {
                    bestLen = spanLen
                    bestIdx = idx
                    bestOpen = openIdx
                    bestClose = closeIdx
                }
            }
            val spec = remainingPaired.removeAt(bestIdx)
            val inner = result.substring(bestOpen + spec.openToken.length, bestClose).trim()
            if (inner.isEmpty()) {
                return MarkdownRestoreOutcome.Failed("Empty content inside ${spec.openToken}")
            }
            var start = bestOpen
            var end = bestClose + spec.closeToken.length
            if (spec.insertedSpaceBefore && start > 0 && result[start - 1] == ' ') {
                start--
            }
            if (spec.insertedSpaceAfter && end < result.length && result[end] == ' ') {
                end++
            }
            val reconstructed = "${spec.openMd}$inner${spec.closeMd}"
            result = buildString(result.length + reconstructed.length) {
                append(result, 0, start)
                append(reconstructed)
                append(result, end, result.length)
            }
        }

        // 3. Final leak check: none of the expected tokens may remain.
        for (token in expectedPlaceholders) {
            if (token in result) {
                return MarkdownRestoreOutcome.Failed("Placeholder token leaked after restoration: $token")
            }
        }
        return MarkdownRestoreOutcome.Restored(result)
    }

    private fun attemptRepairRestore(
        translatedText: String,
        meta: MarkdownProtectedText,
        allowDroppedEmphasis: Boolean,
        originalReason: String,
    ): MarkdownRestoreOutcome {
        val droppedRepairable = mutableListOf<MarkdownAtomicPlaceholder>()
        val survivingAtomics = mutableListOf<MarkdownAtomicPlaceholder>()
        for (atomic in meta.atomicPlaceholders) {
            val count = countOccurrences(translatedText, atomic.token)
            if (InlineMarkupPolicy.isRepairableAtomPlaceholder(atomic.token)) {
                when (count) {
                    1 -> survivingAtomics += atomic
                    0 -> droppedRepairable += atomic
                    else -> return MarkdownRestoreOutcome.Failed(originalReason)
                }
            } else {
                if (count != 1) {
                    return MarkdownRestoreOutcome.Failed(originalReason)
                }
                survivingAtomics += atomic
            }
        }

        for (link in meta.pairedLinks) {
            if (countOccurrences(translatedText, link.openToken) != 1 ||
                countOccurrences(translatedText, link.closeToken) != 1
            ) {
                return MarkdownRestoreOutcome.Failed(originalReason)
            }
        }

        val survivingEmphasis = if (allowDroppedEmphasis) {
            emptyList()
        } else {
            for (emp in meta.pairedEmphasis) {
                if (countOccurrences(translatedText, emp.openToken) != 1 ||
                    countOccurrences(translatedText, emp.closeToken) != 1
                ) {
                    return MarkdownRestoreOutcome.Failed(originalReason)
                }
            }
            meta.pairedEmphasis
        }

        if (droppedRepairable.isEmpty() && !allowDroppedEmphasis) {
            return MarkdownRestoreOutcome.Failed(originalReason)
        }

        val survivingTokenSet = buildSet {
            for (a in survivingAtomics) add(a.token)
            for (l in meta.pairedLinks) {
                add(l.openToken)
                add(l.closeToken)
            }
            for (e in survivingEmphasis) {
                add(e.openToken)
                add(e.closeToken)
            }
        }
        val droppedEmphasis = allowDroppedEmphasis && meta.pairedEmphasis.isNotEmpty()
        if (droppedRepairable.isEmpty() && !droppedEmphasis) {
            return MarkdownRestoreOutcome.Failed(originalReason)
        }

        val cleaned = InlineMarkupPolicy.cleanPlaceholderDebris(translatedText, keepTokens = survivingTokenSet)
        if (cleaned.isBlank()) {
            return MarkdownRestoreOutcome.Failed("$originalReason; cleaned output empty")
        }

        val survivingExpected = meta.expectedPlaceholders.filter { it in survivingTokenSet }
        val baseOutcome = attemptExactRestore(
            translatedText = cleaned,
            expectedPlaceholders = survivingExpected,
            atomics = survivingAtomics,
            pairedSpecs = buildPairedSpecs(meta.pairedLinks, survivingEmphasis),
        )
        val restoredBase = when (baseOutcome) {
            is MarkdownRestoreOutcome.Restored -> baseOutcome.text
            is MarkdownRestoreOutcome.Failed -> return MarkdownRestoreOutcome.Failed(baseOutcome.reason)
            is MarkdownRestoreOutcome.Repaired -> baseOutcome.text
        }
        if (ANY_TOKEN_REGEX.containsMatchIn(restoredBase) || restoredBase.isBlank()) {
            return MarkdownRestoreOutcome.Failed("Placeholder token leaked after repair")
        }

        val withAppended = if (droppedRepairable.isEmpty()) {
            restoredBase
        } else {
            val suffix = droppedRepairable.joinToString(" ") { it.rawText }
            "$restoredBase $suffix"
        }
        if (ANY_TOKEN_REGEX.containsMatchIn(withAppended)) {
            return MarkdownRestoreOutcome.Failed("Placeholder token leaked in repaired suffix")
        }
        return MarkdownRestoreOutcome.Repaired(
            text = withAppended,
            repairedTokens = droppedRepairable.map { it.token },
            droppedEmphasis = droppedEmphasis,
        )
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var index = haystack.indexOf(needle)
        while (index >= 0) {
            count++
            index = haystack.indexOf(needle, index + needle.length)
        }
        return count
    }

    private fun scanAndProtect(
        input: String,
        out: StringBuilder,
        state: ProtectorState,
        allowLinks: Boolean,
        activeEmphasis: Set<String> = emptySet(),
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

            // Footnote reference: [^id] (but not [^id]: definition at line start)
            if (ch == '[' && input.startsWith("[^", i)) {
                val noteMatch = FOOTNOTE_REF_REGEX.find(input.substring(i))
                if (noteMatch != null) {
                    val end = i + noteMatch.value.length
                    if (end >= input.length || input[end] != ':') {
                        appendAtomic(input, i, end, noteMatch.value, "NOTE", out, state)
                        i = end
                        continue
                    }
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
                        activeEmphasis = activeEmphasis,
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
                            activeEmphasis = activeEmphasis,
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

            // Inline emphasis: **...**, __...__, *...*, _..._, ==...==, ~~...~~
            if (ch == '*' || ch == '_' || ch == '=' || ch == '~') {
                val runLen = countDelimiterRun(input, i, ch)
                if (runLen >= 3) {
                    // Conservatively leave triple/long delimiter runs unprotected rather than splitting them.
                    out.append(input, i, i + runLen)
                    i += runLen
                    continue
                }
                val spec = emphasisSpecFor(ch, runLen)
                if (spec != null &&
                    spec.type !in activeEmphasis &&
                    isLeftFlankingOpener(input, i, spec.delimiter)
                ) {
                    val contentStart = i + spec.delimiter.length
                    val closePos = findEmphasisClose(input, contentStart, spec.delimiter)
                    if (closePos > contentStart) {
                        val innerRaw = input.substring(contentStart, closePos)
                        val endExclusive = closePos + spec.delimiter.length
                        val nextActive = activeEmphasis + spec.type
                        val probeState = ProtectorState(state.collisionSource, state.countersCopy())
                        val probeOut = StringBuilder(innerRaw.length)
                        scanAndProtect(
                            input = innerRaw,
                            out = probeOut,
                            state = probeState,
                            allowLinks = allowLinks,
                            activeEmphasis = nextActive,
                        )
                        val probeProtected = probeOut.toString().trim()
                        if (probeProtected.isNotEmpty() && hasTranslatableProse(probeProtected)) {
                            val openToken = state.allocateToken(spec.type)
                            val closeToken = pairedCloseToken(openToken)
                            state.expectedTokens += openToken
                            val realInnerOut = StringBuilder(innerRaw.length)
                            scanAndProtect(
                                input = innerRaw,
                                out = realInnerOut,
                                state = state,
                                allowLinks = allowLinks,
                                activeEmphasis = nextActive,
                            )
                            state.expectedTokens += closeToken
                            val prevChar = out.lastOrNull()
                            val insertedBefore =
                                prevChar != null && !prevChar.isWhitespace() && prevChar.isLetterOrDigit()
                            val nextChar = input.getOrNull(endExclusive)
                            val insertedAfter =
                                nextChar != null && !nextChar.isWhitespace() && nextChar.isLetterOrDigit()
                            state.pairedEmphasis += MarkdownPairedEmphasisPlaceholder(
                                openToken = openToken,
                                closeToken = closeToken,
                                delimiter = spec.delimiter,
                                insertedSpaceBefore = insertedBefore,
                                insertedSpaceAfter = insertedAfter,
                            )
                            if (insertedBefore) out.append(' ')
                            out.append(openToken).append(' ')
                                .append(realInnerOut.toString().trim())
                                .append(' ').append(closeToken)
                            if (insertedAfter) out.append(' ')
                        } else {
                            appendAtomic(
                                input = input,
                                start = i,
                                endExclusive = endExclusive,
                                rawText = input.substring(i, endExclusive),
                                typeUpper = spec.type,
                                out = out,
                                state = state,
                            )
                        }
                        i = endExclusive
                        continue
                    }
                }
                out.append(input, i, i + runLen)
                i += runLen
                continue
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

    private data class EmphasisSpec(
        val delimiter: String,
        val type: String,
    )

    private data class PairedSpec(
        val openToken: String,
        val closeToken: String,
        val openMd: String,
        val closeMd: String,
        val insertedSpaceBefore: Boolean,
        val insertedSpaceAfter: Boolean,
    )

    private data class PairedEvent(
        val index: Int,
        val spec: PairedSpec,
        val isOpen: Boolean,
    )

    private fun countDelimiterRun(input: String, start: Int, delimiterChar: Char): Int {
        var count = 0
        while (start + count < input.length && input[start + count] == delimiterChar) {
            count++
        }
        return count
    }

    private fun emphasisSpecFor(ch: Char, runLen: Int): EmphasisSpec? = when {
        ch == '*' && runLen == 2 -> EmphasisSpec("**", "BOLD")
        ch == '_' && runLen == 2 -> EmphasisSpec("__", "BOLD")
        ch == '*' && runLen == 1 -> EmphasisSpec("*", "ITALIC")
        ch == '_' && runLen == 1 -> EmphasisSpec("_", "ITALIC")
        ch == '=' && runLen == 2 -> EmphasisSpec("==", "MARK")
        ch == '~' && runLen == 2 -> EmphasisSpec("~~", "STRIKE")
        else -> null
    }

    private fun isLeftFlankingOpener(input: String, start: Int, delimiter: String): Boolean {
        val after = input.getOrNull(start + delimiter.length) ?: return false
        if (after.isWhitespace()) return false
        val before = input.getOrNull(start - 1)
        val markerChar = delimiter[0]
        if (markerChar == '=' || markerChar == '~') {
            return after != markerChar
        }
        if (markerChar == '_') {
            if (isWordChar(before)) return false
        }
        if (delimiter == "*" && before != null && before.isDigit() && after.isDigit()) {
            return false
        }
        return !isFlankingPunctuation(after) || before == null || before.isWhitespace() || isFlankingPunctuation(before)
    }

    private fun isRightFlankingCloser(input: String, start: Int, delimiter: String): Boolean {
        val before = input.getOrNull(start - 1) ?: return false
        if (before.isWhitespace()) return false
        val after = input.getOrNull(start + delimiter.length)
        val markerChar = delimiter[0]
        if (markerChar == '=' || markerChar == '~') {
            return before != markerChar
        }
        if (markerChar == '_') {
            if (isWordChar(after)) return false
        }
        if (delimiter == "*" && before.isDigit() && after != null && after.isDigit()) {
            return false
        }
        return !isFlankingPunctuation(before) || after == null || after.isWhitespace() || isFlankingPunctuation(after)
    }

    private fun findEmphasisClose(input: String, contentStart: Int, delimiter: String): Int {
        val markerChar = delimiter[0]
        var p = contentStart
        while (p < input.length) {
            val ch = input[p]
            if (ch == '\n') return -1
            if (ch == '\\' && p + 1 < input.length && isAsciiPunctuation(input[p + 1])) {
                p += 2
                continue
            }
            if (ch == '`') {
                val codeEnd = findInlineCodeEnd(input, p)
                if (codeEnd > p) {
                    p = codeEnd
                    continue
                }
            }
            if (ch == '$') {
                val mathEnd = findMathEnd(input, p)
                if (mathEnd > p) {
                    p = mathEnd
                    continue
                }
            }
            if (ch == '!' && p + 1 < input.length && input[p + 1] == '[') {
                val img = parseBracketConstruct(input, p + 1)
                if (img != null) {
                    p = img.endExclusive
                    continue
                }
            }
            if (ch == '[' && input.startsWith("[^", p)) {
                val noteMatch = FOOTNOTE_REF_REGEX.find(input.substring(p))
                if (noteMatch != null) {
                    val end = p + noteMatch.value.length
                    if (end >= input.length || input[end] != ':') {
                        p = end
                        continue
                    }
                }
            }
            if (ch == '[') {
                val link = parseBracketConstruct(input, p)
                if (link != null) {
                    p = link.endExclusive
                    continue
                }
            }
            if (ch == '<') {
                if (input.startsWith("<!--", p)) {
                    val commentClose = input.indexOf("-->", p + 4)
                    if (commentClose >= 0) {
                        p = commentClose + 3
                        continue
                    }
                }
                val slice = input.substring(p)
                val autolinkMatch = URL_AUTOLINK_REGEX.find(slice) ?: EMAIL_AUTOLINK_REGEX.find(slice)
                if (autolinkMatch != null) {
                    p += autolinkMatch.value.length
                    continue
                }
                val tagMatch = HTML_TAG_REGEX.find(slice)
                if (tagMatch != null) {
                    p += tagMatch.value.length
                    continue
                }
            }
            if ((ch == 'h' || ch == 'H') &&
                (input.startsWith("https://", p, ignoreCase = true) ||
                    input.startsWith("http://", p, ignoreCase = true))
            ) {
                val prev = if (p > 0) input[p - 1] else ' '
                if (!prev.isLetterOrDigit()) {
                    val urlMatch = BARE_URL_REGEX.find(input.substring(p))
                    if (urlMatch != null) {
                        var url = urlMatch.value
                        while (url.isNotEmpty() && url.last() in charArrayOf('.', ',', ';', ':', '!', '?')) {
                            url = url.dropLast(1)
                        }
                        if (url.length > "https://".length) {
                            p += url.length
                            continue
                        }
                    }
                }
            }
            if (ch == markerChar) {
                val closeRun = countDelimiterRun(input, p, markerChar)
                if (closeRun == delimiter.length) {
                    val canClose = p > contentStart && isRightFlankingCloser(input, p, delimiter)
                    val canOpen = isLeftFlankingOpener(input, p, delimiter)
                    if (canOpen && !canClose) {
                        return -1
                    }
                    if (canClose) {
                        return p
                    }
                }
                p += closeRun
                continue
            }
            p++
        }
        return -1
    }

    private fun isWordChar(ch: Char?): Boolean = ch != null && (ch.isLetterOrDigit() || ch == '_')

    private fun isFlankingPunctuation(ch: Char): Boolean =
        isAsciiPunctuation(ch) || Character.getType(ch) in PUNCTUATION_CHAR_TYPES

    private fun isAsciiPunctuation(ch: Char): Boolean =
        ch in '!'..'/' || ch in ':'..'@' || ch in '['..'`' || ch in '{'..'~'

    private class ProtectorState(
        val collisionSource: String,
        private val counters: MutableMap<String, Int> = HashMap(),
    ) {
        val expectedTokens = mutableListOf<String>()
        val atomicPlaceholders = mutableListOf<MarkdownAtomicPlaceholder>()
        val pairedLinks = mutableListOf<MarkdownPairedLinkPlaceholder>()
        val pairedEmphasis = mutableListOf<MarkdownPairedEmphasisPlaceholder>()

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

    private val PUNCTUATION_CHAR_TYPES = setOf(
        Character.CONNECTOR_PUNCTUATION.toInt(),
        Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt(),
    )
}
