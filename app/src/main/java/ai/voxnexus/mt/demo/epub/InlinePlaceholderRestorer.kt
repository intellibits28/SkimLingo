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

    sealed interface PlaceholderRestoreOutcome {
        data class Restored(val nodes: List<Node>) : PlaceholderRestoreOutcome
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
    ): PlaceholderRestoreOutcome {
        if (expectedPlaceholders.isEmpty() && placeholders.isEmpty()) {
            return PlaceholderRestoreOutcome.Restored(listOf(doc.createTextNode(translatedText)))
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

        val tagsForPolicy = inlineTagsUsed.ifEmpty {
            placeholders.map { it.tagName }.toSet()
        }
        return when (InlineMarkupPolicy.mismatchActionFor(tagsForPolicy)) {
            InlineMarkupPolicy.MismatchAction.FAIL_PRESERVE_ORIGINAL -> {
                PlaceholderRestoreOutcome.PreserveOriginal(mismatchReason)
            }
            InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING -> {
                val cleaned = stripPlaceholderTokens(translatedText, effectiveExpected, placeholders)
                if (cleaned.isBlank()) {
                    PlaceholderRestoreOutcome.PreserveOriginal("$mismatchReason; plain fallback became empty")
                } else {
                    PlaceholderRestoreOutcome.PlainTextFallback(
                        nodes = listOf(doc.createTextNode(cleaned)),
                        reason = mismatchReason,
                    )
                }
            }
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

        fun createInlineElement(meta: InlinePlaceholderMeta): Element {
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
            return el
        }

        for (match in matches) {
            if (match.start > cursor) {
                val segment = translatedText.substring(cursor, match.start)
                if (segment.isNotEmpty()) {
                    appendToCurrentParent(doc.createTextNode(segment))
                }
            }
            if (match.isOpen) {
                val element = createInlineElement(match.meta)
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
