package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Pure-JVM Stage 4 restorer for [InlineMarkupPolicy] (`X<TYPE><N>X`) placeholders.
 *
 * Enforces exact-once verification and balanced nesting:
 * - Non-droppable tags (`<a>` links/footnotes) ALWAYS fail closed to [PlaceholderRestoreOutcome.PreserveOriginal]
 *   on any placeholder mismatch or invalid nesting.
 * - Stylistic-only tags (`em`, `strong`, `i`, `b`, `sup`, `sub`) degrade deterministically to
 *   [PlaceholderRestoreOutcome.PlainTextFallback] with placeholder tokens stripped.
 */
internal object InlinePlaceholderRestorer {
    private val COLLAPSE_SPACES = Regex(" {2,}")
    private val ANY_PLACEHOLDER_TOKEN = Regex("X[A-Z]+[1-9][0-9]*X")

    sealed interface PlaceholderRestoreOutcome {
        data class Restored(val nodes: List<Node>) : PlaceholderRestoreOutcome
        data class Repaired(
            val nodes: List<Node>,
            val repairedTokens: List<String>,
            val droppedEmphasis: Boolean,
            val reason: String,
        ) : PlaceholderRestoreOutcome
        data class PlainTextFallback(val nodes: List<Node>, val reason: String) : PlaceholderRestoreOutcome
        data class PreserveOriginal(val reason: String) : PlaceholderRestoreOutcome
    }

    private data class TokenMatch(
        val start: Int,
        val end: Int,
        val token: String,
        val meta: InlinePlaceholderMeta,
        val isOpen: Boolean,
    )

    private data class OpenStackFrame(
        val meta: InlinePlaceholderMeta,
        val element: Element,
    )

    fun restore(
        doc: Document,
        translatedText: String,
        expectedPlaceholders: List<String>,
        placeholders: List<InlinePlaceholderMeta>,
        inlineTagsUsed: Set<String>,
        stripIds: Boolean,
        allowDroppedEmphasis: Boolean = false,
    ): PlaceholderRestoreOutcome {
        if (expectedPlaceholders.isEmpty() && placeholders.isEmpty()) {
            return if (ANY_PLACEHOLDER_TOKEN.containsMatchIn(translatedText)) {
                PlaceholderRestoreOutcome.PreserveOriginal("Unexpected placeholder token in plain block")
            } else {
                PlaceholderRestoreOutcome.Restored(listOf(doc.createTextNode(translatedText)))
            }
        }

        val effectiveExpected = if (expectedPlaceholders.isNotEmpty()) {
            expectedPlaceholders
        } else {
            placeholders.flatMap { meta ->
                listOfNotNull(meta.openToken, meta.closeToken)
            }
        }

        val mismatchReason = attemptRestore(
            doc = doc,
            translatedText = translatedText,
            expectedPlaceholders = effectiveExpected,
            placeholders = placeholders,
            stripIds = stripIds,
        ).let { result ->
            when (result) {
                is AttemptResult.Success -> return PlaceholderRestoreOutcome.Restored(result.nodes)
                is AttemptResult.Failure -> result.reason
            }
        }

        return repairOrFallback(
            doc = doc,
            translatedText = translatedText,
            effectiveExpected = effectiveExpected,
            placeholders = placeholders,
            inlineTagsUsed = inlineTagsUsed,
            stripIds = stripIds,
            allowDroppedEmphasis = allowDroppedEmphasis,
            mismatchReason = mismatchReason,
        )
    }

    private fun repairOrFallback(
        doc: Document,
        translatedText: String,
        effectiveExpected: List<String>,
        placeholders: List<InlinePlaceholderMeta>,
        inlineTagsUsed: Set<String>,
        stripIds: Boolean,
        allowDroppedEmphasis: Boolean,
        mismatchReason: String,
    ): PlaceholderRestoreOutcome {
        val metaByToken = LinkedHashMap<String, InlinePlaceholderMeta>(placeholders.size * 2)
        for (meta in placeholders) {
            metaByToken[meta.openToken] = meta
            meta.closeToken?.let { metaByToken[it] = meta }
        }

        val droppedRepairable = mutableListOf<InlinePlaceholderMeta>()
        val survivingMetas = mutableListOf<InlinePlaceholderMeta>()
        var droppedEmphasis = false

        for (meta in placeholders) {
            val isRepairable = meta.tagName == "img" ||
                meta.isNoteReference ||
                InlineMarkupPolicy.isRepairableAtomPlaceholder(meta.openToken)
            val isEmphasisOrStylistic = InlineMarkupPolicy.isEmphasisPlaceholder(meta.openToken) ||
                meta.tagName.lowercase() in InlineMarkupPolicy.STYLISTIC_RETRY_TAGS
            val openPresentExactOnce = countOccurrences(translatedText, meta.openToken) == 1
            val closePresentExactOnce = meta.closeToken == null || countOccurrences(translatedText, meta.closeToken) == 1
            val metaPresent = openPresentExactOnce && closePresentExactOnce

            when {
                isRepairable -> {
                    if (metaPresent) {
                        survivingMetas += meta
                    } else if (meta.openToken !in translatedText && meta.closeToken == null) {
                        droppedRepairable += meta
                    } else {
                        return PlaceholderRestoreOutcome.PreserveOriginal(mismatchReason)
                    }
                }
                isEmphasisOrStylistic -> {
                    if (metaPresent && !allowDroppedEmphasis) {
                        survivingMetas += meta
                    } else if (allowDroppedEmphasis ||
                        InlineMarkupPolicy.mismatchActionFor(inlineTagsUsed.ifEmpty { placeholders.map { it.tagName }.toSet() }) ==
                        InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING
                    ) {
                        if (metaPresent && !allowDroppedEmphasis) {
                            survivingMetas += meta
                        } else {
                            droppedEmphasis = true
                        }
                    } else {
                        return PlaceholderRestoreOutcome.PreserveOriginal(mismatchReason)
                    }
                }
                else -> {
                    // Structural link or unknown tag must remain exact-once intact
                    if (!metaPresent) {
                        return PlaceholderRestoreOutcome.PreserveOriginal(mismatchReason)
                    }
                    survivingMetas += meta
                }
            }
        }

        val tagsForPolicy = inlineTagsUsed.ifEmpty {
            placeholders.map { it.tagName }.toSet()
        }
        if (droppedRepairable.isEmpty() && !allowDroppedEmphasis) {
            return if (InlineMarkupPolicy.mismatchActionFor(tagsForPolicy) ==
                InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING
            ) {
                val cleaned = stripPlaceholderTokens(translatedText, effectiveExpected, placeholders)
                if (cleaned.isBlank() || ANY_PLACEHOLDER_TOKEN.containsMatchIn(cleaned)) {
                    PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; plain fallback invalid")
                } else {
                    PlaceholderRestoreOutcome.PlainTextFallback(
                        nodes = listOf(doc.createTextNode(cleaned)),
                        reason = mismatchReason,
                    )
                }
            } else {
                PlaceholderRestoreOutcome.PreserveOriginal(mismatchReason)
            }
        }

        if (droppedRepairable.isEmpty() && !droppedEmphasis) {
            return if (InlineMarkupPolicy.mismatchActionFor(tagsForPolicy) ==
                InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING
            ) {
                val cleaned = stripPlaceholderTokens(translatedText, effectiveExpected, placeholders)
                if (cleaned.isBlank() || ANY_PLACEHOLDER_TOKEN.containsMatchIn(cleaned)) {
                    PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; plain fallback invalid")
                } else {
                    PlaceholderRestoreOutcome.PlainTextFallback(
                        nodes = listOf(doc.createTextNode(cleaned)),
                        reason = mismatchReason,
                    )
                }
            } else {
                PlaceholderRestoreOutcome.PreserveOriginal(mismatchReason)
            }
        }

        val survivingTokens = survivingMetas.flatMap { listOfNotNull(it.openToken, it.closeToken) }
        val survivingTokenSet = survivingTokens.toSet()
        val survivingExpected = effectiveExpected.filter { it in survivingTokenSet }
        val cleanedText = InlineMarkupPolicy.cleanPlaceholderDebris(translatedText, keepTokens = survivingTokenSet)
        if (cleanedText.isBlank()) {
            return PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; cleaned output empty")
        }

        val baseNodes: MutableList<Node> = if (survivingMetas.isEmpty()) {
            if (ANY_PLACEHOLDER_TOKEN.containsMatchIn(cleanedText)) {
                return PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; placeholder debris remained")
            }
            mutableListOf(doc.createTextNode(cleanedText))
        } else {
            when (
                val survivingOutcome = attemptRestore(
                    doc = doc,
                    translatedText = cleanedText,
                    expectedPlaceholders = survivingExpected,
                    placeholders = survivingMetas,
                    stripIds = stripIds,
                )
            ) {
                is AttemptResult.Success -> survivingOutcome.nodes.toMutableList()
                is AttemptResult.Failure -> {
                    // If dropped emphasis failed due to surviving emphasis tokens interacting, try stripping all emphasis
                    val nonEmphasisSurviving = survivingMetas.filterNot {
                        InlineMarkupPolicy.isEmphasisPlaceholder(it.openToken) ||
                            it.tagName.lowercase() in InlineMarkupPolicy.STYLISTIC_RETRY_TAGS
                    }
                    if (nonEmphasisSurviving.size == survivingMetas.size) {
                        return PlaceholderRestoreOutcome.PreserveOriginal(survivingOutcome.reason)
                    }
                    val strictSet = nonEmphasisSurviving.flatMap { listOfNotNull(it.openToken, it.closeToken) }.toSet()
                    val strictExpected = effectiveExpected.filter { it in strictSet }
                    val strictCleaned = InlineMarkupPolicy.cleanPlaceholderDebris(translatedText, keepTokens = strictSet)
                    if (strictCleaned.isBlank()) {
                        return PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; cleaned output empty")
                    }
                    droppedEmphasis = true
                    if (nonEmphasisSurviving.isEmpty()) {
                        if (ANY_PLACEHOLDER_TOKEN.containsMatchIn(strictCleaned)) {
                            return PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; placeholder debris remained")
                        }
                        mutableListOf(doc.createTextNode(strictCleaned))
                    } else {
                        when (
                            val retrySurviving = attemptRestore(
                                doc = doc,
                                translatedText = strictCleaned,
                                expectedPlaceholders = strictExpected,
                                placeholders = nonEmphasisSurviving,
                                stripIds = stripIds,
                            )
                        ) {
                            is AttemptResult.Success -> retrySurviving.nodes.toMutableList()
                            is AttemptResult.Failure -> return PlaceholderRestoreOutcome.PreserveOriginal(retrySurviving.reason)
                        }
                    }
                }
            }
        }

        if (containsPlaceholderTokenInNodes(baseNodes)) {
            return PlaceholderRestoreOutcome.PreserveOriginal("Placeholder debris remained in restored nodes")
        }

        val xhtmlNs = doc.documentElement?.namespaceURI
        for (dropped in droppedRepairable) {
            baseNodes += doc.createTextNode(" ")
            baseNodes += createInlineElement(doc, xhtmlNs, dropped, stripIds)
        }

        return if (droppedRepairable.isNotEmpty()) {
            PlaceholderRestoreOutcome.Repaired(
                nodes = baseNodes,
                repairedTokens = droppedRepairable.map { it.openToken },
                droppedEmphasis = droppedEmphasis,
                reason = mismatchReason,
            )
        } else {
            PlaceholderRestoreOutcome.PlainTextFallback(
                nodes = baseNodes,
                reason = mismatchReason,
            )
        }
    }

    private sealed interface AttemptResult {
        data class Success(val nodes: List<Node>) : AttemptResult
        data class Failure(val reason: String) : AttemptResult
    }

    private fun attemptRestore(
        doc: Document,
        translatedText: String,
        expectedPlaceholders: List<String>,
        placeholders: List<InlinePlaceholderMeta>,
        stripIds: Boolean,
    ): AttemptResult {
        if (!InlineMarkupPolicy.verifyExactOncePlaceholders(translatedText, expectedPlaceholders)) {
            return AttemptResult.Failure("Inline placeholders failed exact-once verification")
        }

        val tokenToMeta = LinkedHashMap<String, Pair<InlinePlaceholderMeta, Boolean>>(placeholders.size * 2)
        for (meta in placeholders) {
            if (!InlineMarkupPolicy.PLACEHOLDER_TOKEN_PATTERN.matches(meta.openToken)) {
                return AttemptResult.Failure("Malformed open placeholder token: ${meta.openToken}")
            }
            if (tokenToMeta.put(meta.openToken, meta to true) != null) {
                return AttemptResult.Failure("Duplicate open placeholder metadata: ${meta.openToken}")
            }
            val close = meta.closeToken
            if (close != null) {
                if (!InlineMarkupPolicy.PLACEHOLDER_TOKEN_PATTERN.matches(close)) {
                    return AttemptResult.Failure("Malformed close placeholder token: $close")
                }
                if (tokenToMeta.put(close, meta to false) != null) {
                    return AttemptResult.Failure("Duplicate close placeholder metadata: $close")
                }
            }
        }

        val matches = ArrayList<TokenMatch>(expectedPlaceholders.size)
        for (token in expectedPlaceholders) {
            val (meta, isOpen) = tokenToMeta[token]
                ?: return AttemptResult.Failure("Missing reconstruction metadata for placeholder token: $token")
            val index = translatedText.indexOf(token)
            if (index < 0) {
                return AttemptResult.Failure("Missing placeholder token: $token")
            }
            matches += TokenMatch(
                start = index,
                end = index + token.length,
                token = token,
                meta = meta,
                isOpen = isOpen,
            )
        }
        for (meta in placeholders) {
            if (meta.openToken !in tokenToMeta || expectedPlaceholders.none { it == meta.openToken }) {
                return AttemptResult.Failure("Expected placeholders omit metadata open token: ${meta.openToken}")
            }
            val close = meta.closeToken
            if (close != null && expectedPlaceholders.none { it == close }) {
                return AttemptResult.Failure("Expected placeholders omit metadata close token: $close")
            }
        }

        matches.sortBy { it.start }
        for (i in 1 until matches.size) {
            if (matches[i].start < matches[i - 1].end) {
                return AttemptResult.Failure("Overlapping placeholder tokens in translated text")
            }
        }

        val xhtmlNs = doc.documentElement?.namespaceURI
        val rootNodes = ArrayList<Node>()
        val stack = ArrayDeque<OpenStackFrame>()
        var cursor = 0

        fun appendToCurrentParent(node: Node) {
            if (stack.isEmpty()) {
                rootNodes += node
            } else {
                stack.last().element.appendChild(node)
            }
        }

        for (match in matches) {
            if (match.start > cursor) {
                val segment = translatedText.substring(cursor, match.start)
                if (segment.isNotEmpty()) {
                    appendToCurrentParent(doc.createTextNode(segment))
                }
            }
            if (match.isOpen) {
                val element = createInlineElement(doc, xhtmlNs, match.meta, stripIds)
                if (match.meta.closeToken == null) {
                    appendToCurrentParent(element)
                } else {
                    stack.addLast(OpenStackFrame(match.meta, element))
                }
            } else {
                val frame = stack.removeLastOrNull()
                    ?: return AttemptResult.Failure("Unexpected close token without matching open token: ${match.token}")
                if (frame.meta !== match.meta) {
                    return AttemptResult.Failure("Crossed inline placeholder nesting near ${match.token}")
                }
                appendToCurrentParent(frame.element)
            }
            cursor = match.end
        }

        if (cursor < translatedText.length) {
            val tail = translatedText.substring(cursor)
            if (tail.isNotEmpty()) {
                appendToCurrentParent(doc.createTextNode(tail))
            }
        }
        if (stack.isNotEmpty()) {
            return AttemptResult.Failure("Unclosed inline placeholder token: ${stack.last().meta.openToken}")
        }

        return AttemptResult.Success(rootNodes)
    }

    private fun createInlineElement(
        doc: Document,
        xhtmlNs: String?,
        meta: InlinePlaceholderMeta,
        stripIds: Boolean,
    ): Element {
        val el = if (!xhtmlNs.isNullOrBlank()) {
            doc.createElementNS(xhtmlNs, meta.tagName)
        } else {
            doc.createElement(meta.tagName)
        }
        for ((attrName, attrValue) in meta.attributes) {
            if (stripIds && (attrName.equals("id", ignoreCase = true) || attrName.equals("xml:id", ignoreCase = true))) {
                continue
            }
            el.setAttribute(attrName, attrValue)
        }
        if (meta.closeToken == null && meta.rawInnerText.isNotEmpty()) {
            el.appendChild(doc.createTextNode(meta.rawInnerText))
        }
        return el
    }

    private fun containsPlaceholderTokenInNodes(nodes: List<Node>): Boolean {
        fun hasToken(node: Node): Boolean {
            if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
                if (ANY_PLACEHOLDER_TOKEN.containsMatchIn(node.nodeValue.orEmpty())) return true
            }
            var child = node.firstChild
            while (child != null) {
                if (hasToken(child)) return true
                child = child.nextSibling
            }
            return false
        }
        return nodes.any(::hasToken)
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

    private fun stripPlaceholderTokens(
        text: String,
        expectedPlaceholders: List<String>,
        placeholders: List<InlinePlaceholderMeta>,
    ): String {
        val tokensToStrip = LinkedHashSet<String>(expectedPlaceholders.size + placeholders.size * 2)
        tokensToStrip += expectedPlaceholders
        for (meta in placeholders) {
            tokensToStrip += meta.openToken
            meta.closeToken?.let { tokensToStrip += it }
        }
        var stripped = text
        for (token in tokensToStrip.sortedByDescending { it.length }) {
            stripped = stripped.replace(token, " ")
        }
        return stripped.replace(COLLAPSE_SPACES, " ").trim()
    }
}
