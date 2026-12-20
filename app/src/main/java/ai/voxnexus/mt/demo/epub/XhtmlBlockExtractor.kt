package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.document.PreservedBlockNote
import ai.voxnexus.mt.demo.document.Separation
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.util.Locale

/** Adapter-owned inline placeholder metadata reserved for Stage 4 XHTML reconstruction. */
data class InlinePlaceholderMeta(
    val openToken: String,
    val closeToken: String?,
    val tagName: String,
    val attributes: Map<String, String>,
    val rawInnerText: String = "",
    val isNoteReference: Boolean = false,
)

internal data class ExtractedXhtmlBlock(
    val elementPath: String,
    val tagName: String,
    val kind: ContentKind,
    val separation: Separation,
    val sourceText: String,
    val expectedPlaceholders: List<String>,
    val placeholders: List<InlinePlaceholderMeta>,
    val inlineTagsUsed: Set<String>,
)

internal data class ChapterExtractionOutcome(
    val blocks: List<ExtractedXhtmlBlock>,
    val preservedNotes: List<PreservedBlockNote>,
)

/**
 * Pure-JVM reflowable XHTML semantic block extractor.
 *
 * - Extracts eligible readable blocks (`h1`-`h6`, `p`, `li`, `blockquote`, `figcaption`, `dt`, `dd`)
 *   in exact DOM reading order while normalizing internal layout whitespace.
 * - Skips silent metadata (`<head>`, `<script>`, `<style>`, `<noscript>`, `<template>`) and
 *   preserves unsupported structural/media subtrees (`<table>`, `<math>`, `<pre>`, `<svg>`, `<video>`,
 *   `<audio>`, `<canvas>`, `<iframe>`, `<object>`) unchanged while recording [PreservedBlockNote]s.
 * - Avoids duplicate extraction when eligible containers wrap inner block elements (e.g. `<blockquote><p>`).
 * - Protects supported inline elements (`em`, `strong`, `i`, `b`, `a`, `sup`, `sub`, `mark`, `img`) with
 *   collision-free ASCII tokens conforming to [InlineMarkupPolicy.PLACEHOLDER_TOKEN_PATTERN].
 */
internal object XhtmlBlockExtractor {
    private val SILENT_METADATA_SUBTREES: Set<String> =
        setOf("head", "script", "style", "noscript", "template")

    private val PRESERVED_UNSUPPORTED_TAGS: Map<String, PreservedBlockKind> = mapOf(
        "table" to PreservedBlockKind.TABLE,
        "math" to PreservedBlockKind.MATH,
        "pre" to PreservedBlockKind.PREFORMATTED_CODE,
        "svg" to PreservedBlockKind.SVG_OR_MEDIA,
        "video" to PreservedBlockKind.SVG_OR_MEDIA,
        "audio" to PreservedBlockKind.SVG_OR_MEDIA,
        "canvas" to PreservedBlockKind.SVG_OR_MEDIA,
        "iframe" to PreservedBlockKind.SVG_OR_MEDIA,
        "object" to PreservedBlockKind.SVG_OR_MEDIA,
    )

    private val BLOCK_ATOMIC_PRESERVED_TAGS: Set<String> = setOf("table", "math", "pre")
    private val MEDIA_PRESERVED_TAGS: Set<String> =
        setOf("svg", "video", "audio", "canvas", "iframe", "object")
    private val IGNORED_SUBTREES: Set<String> =
        SILENT_METADATA_SUBTREES + PRESERVED_UNSUPPORTED_TAGS.keys

    private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val ELIGIBLE_BLOCK_TAGS = HEADING_TAGS + setOf(
        "p", "li", "blockquote", "figcaption", "dt", "dd",
    )

    private val WHITESPACE_RUN = Regex("\\s+")
    private val NOTE_REF_INNER_REGEX = Regex("^(?:\\[?\\d{1,4}\\]?|[*\u2020\u2021\u00A7]+)$")

    fun extractChapter(xhtmlBytes: ByteArray, chapterPath: String): List<ExtractedXhtmlBlock> =
        extractChapterWithReport(xhtmlBytes, chapterPath).blocks

    fun extractChapterWithReport(xhtmlBytes: ByteArray, chapterPath: String): ChapterExtractionOutcome {
        val doc = EpubContentXmlParser.parse(xhtmlBytes, chapterPath)
        return extractDocumentWithReport(doc, chapterPath)
    }

    fun extractDocument(doc: Document): List<ExtractedXhtmlBlock> =
        extractDocumentWithReport(doc, "").blocks

    fun extractDocumentWithReport(doc: Document, chapterPath: String): ChapterExtractionOutcome {
        val root = doc.documentElement ?: return ChapterExtractionOutcome(emptyList(), emptyList())
        val body = findFirstElement(root, "body") ?: root
        val results = mutableListOf<ExtractedXhtmlBlock>()
        val notes = mutableListOf<PreservedBlockNote>()
        walkContainer(
            element = body,
            pathPrefix = localName(body),
            chapterPath = chapterPath,
            results = results,
            notes = notes,
        )
        return ChapterExtractionOutcome(blocks = results, preservedNotes = notes)
    }

    private fun walkContainer(
        element: Element,
        pathPrefix: String,
        chapterPath: String,
        results: MutableList<ExtractedXhtmlBlock>,
        notes: MutableList<PreservedBlockNote>,
    ) {
        val tagCounts = HashMap<String, Int>()
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                val tag = localName(child)
                val ordinal = tagCounts[tag] ?: 0
                tagCounts[tag] = ordinal + 1
                val childPath = "$pathPrefix/$tag[$ordinal]"

                if (tag in SILENT_METADATA_SUBTREES) {
                    child = child.nextSibling
                    continue
                }
                val preservedKind = PRESERVED_UNSUPPORTED_TAGS[tag]
                if (preservedKind != null) {
                    notes += PreservedBlockNote(
                        chapterKey = chapterPath,
                        kind = preservedKind,
                        location = if (chapterPath.isNotEmpty()) "$chapterPath#$childPath" else childPath,
                        tagOrSyntax = "<$tag>",
                        preview = summarizePreview(child),
                    )
                    child = child.nextSibling
                    continue
                }

                if (tag in ELIGIBLE_BLOCK_TAGS) {
                    if (containsNestedEligibleBlock(child)) {
                        // Avoid duplicating parent container text when it wraps child blocks like <blockquote><p> or <li><p>.
                        extractDirectInlineRunsIfAny(child, tag, childPath, chapterPath, results, notes)
                        walkContainer(child, childPath, chapterPath, results, notes)
                    } else {
                        extractLeafBlock(child, tag, childPath, chapterPath, notes)?.let { results += it }
                    }
                } else {
                    walkContainer(child, childPath, chapterPath, results, notes)
                }
            }
            child = child.nextSibling
        }
    }

    private fun extractDirectInlineRunsIfAny(
        container: Element,
        containerTag: String,
        containerPath: String,
        chapterPath: String,
        results: MutableList<ExtractedXhtmlBlock>,
        notes: MutableList<PreservedBlockNote>,
    ) {
        val runNodes = mutableListOf<Node>()
        var runIndex = 0
        var child = container.firstChild
        while (child != null) {
            val childTag = if (child is Element) localName(child) else null
            val isBlockChild = childTag != null && (
                childTag in ELIGIBLE_BLOCK_TAGS ||
                    childTag in setOf("ul", "ol", "div", "section", "table", "blockquote") ||
                    childTag in PRESERVED_UNSUPPORTED_TAGS ||
                    containsNestedEligibleBlock(child as Element)
                )
            if (isBlockChild) {
                if (runNodes.isNotEmpty()) {
                    extractFromNodes(
                        nodes = runNodes,
                        blockTag = containerTag,
                        elementPath = "$containerPath#run[$runIndex]",
                        chapterPath = chapterPath,
                        notes = notes,
                    )?.let { results += it }
                    runNodes.clear()
                    runIndex++
                }
            } else {
                runNodes += child
            }
            child = child.nextSibling
        }
        if (runNodes.isNotEmpty()) {
            extractFromNodes(
                nodes = runNodes,
                blockTag = containerTag,
                elementPath = "$containerPath#run[$runIndex]",
                chapterPath = chapterPath,
                notes = notes,
            )?.let { results += it }
        }
    }

    private fun extractLeafBlock(
        element: Element,
        tag: String,
        elementPath: String,
        chapterPath: String,
        notes: MutableList<PreservedBlockNote>,
    ): ExtractedXhtmlBlock? {
        val unsupportedTag = findDescendantTag(element, BLOCK_ATOMIC_PRESERVED_TAGS)
        if (unsupportedTag != null) {
            val kind = PRESERVED_UNSUPPORTED_TAGS.getValue(unsupportedTag)
            notes += PreservedBlockNote(
                chapterKey = chapterPath,
                kind = kind,
                location = if (chapterPath.isNotEmpty()) "$chapterPath#$elementPath" else elementPath,
                tagOrSyntax = "<$tag><$unsupportedTag>",
                preview = summarizePreview(element),
            )
            return null
        }

        val mediaTags = collectDescendantTags(element, MEDIA_PRESERVED_TAGS)
        for (mediaTag in mediaTags) {
            notes += PreservedBlockNote(
                chapterKey = chapterPath,
                kind = PreservedBlockKind.SVG_OR_MEDIA,
                location = if (chapterPath.isNotEmpty()) "$chapterPath#$elementPath/$mediaTag" else "$elementPath/$mediaTag",
                tagOrSyntax = "<$mediaTag>",
                preview = null,
            )
        }

        val children = mutableListOf<Node>()
        var child = element.firstChild
        while (child != null) {
            children += child
            child = child.nextSibling
        }
        return extractFromNodes(children, tag, elementPath, chapterPath, notes)
    }

    private fun extractFromNodes(
        nodes: List<Node>,
        blockTag: String,
        elementPath: String,
        chapterPath: String,
        notes: MutableList<PreservedBlockNote>,
    ): ExtractedXhtmlBlock? {
        val unsupportedInlineTag = nodes.firstNotNullOfOrNull { node ->
            when {
                node is Element && localName(node) in BLOCK_ATOMIC_PRESERVED_TAGS -> localName(node)
                node is Element && localName(node) !in SILENT_METADATA_SUBTREES ->
                    findDescendantTag(node, BLOCK_ATOMIC_PRESERVED_TAGS)
                else -> null
            }
        }
        if (unsupportedInlineTag != null) {
            val kind = PRESERVED_UNSUPPORTED_TAGS.getValue(unsupportedInlineTag)
            notes += PreservedBlockNote(
                chapterKey = chapterPath,
                kind = kind,
                location = if (chapterPath.isNotEmpty()) "$chapterPath#$elementPath" else elementPath,
                tagOrSyntax = "<$blockTag><$unsupportedInlineTag>",
                preview = null,
            )
            return null
        }

        val rawPlainText = buildRawTextSnapshot(nodes)
        val rawOutput = StringBuilder()
        val placeholders = mutableListOf<InlinePlaceholderMeta>()
        val expectedTokens = mutableListOf<String>()
        val tagsUsed = LinkedHashSet<String>()
        val counters = HashMap<String, Int>()

        for (node in nodes) {
            appendInlineNode(
                node = node,
                out = rawOutput,
                rawPlainText = rawPlainText,
                counters = counters,
                placeholders = placeholders,
                expectedTokens = expectedTokens,
                tagsUsed = tagsUsed,
            )
        }

        val normalized = rawOutput.toString().replace(WHITESPACE_RUN, " ").trim()
        if (normalized.isEmpty()) return null
        if (tagsUsed == setOf("img") &&
            InlineMarkupPolicy.stripPlaceholderTokens(normalized, expectedTokens).isEmpty()
        ) {
            notes += PreservedBlockNote(
                chapterKey = chapterPath,
                kind = PreservedBlockKind.SVG_OR_MEDIA,
                location = if (chapterPath.isNotEmpty()) "$chapterPath#$elementPath" else elementPath,
                tagOrSyntax = "<img>",
                preview = null,
            )
            return null
        }

        val (kind, separation) = classifyBlock(blockTag)
        return ExtractedXhtmlBlock(
            elementPath = elementPath,
            tagName = blockTag,
            kind = kind,
            separation = separation,
            sourceText = normalized,
            expectedPlaceholders = expectedTokens.toList(),
            placeholders = placeholders.toList(),
            inlineTagsUsed = tagsUsed.toSet(),
        )
    }

    private fun appendInlineNode(
        node: Node,
        out: StringBuilder,
        rawPlainText: String,
        counters: MutableMap<String, Int>,
        placeholders: MutableList<InlinePlaceholderMeta>,
        expectedTokens: MutableList<String>,
        tagsUsed: MutableSet<String>,
    ) {
        when (node.nodeType) {
            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                out.append(node.nodeValue.orEmpty())
            }
            Node.ELEMENT_NODE -> {
                val el = node as Element
                val tag = localName(el)
                if (tag in IGNORED_SUBTREES) return
                if (tag == "br") {
                    out.append(' ')
                    return
                }
                if (tag in InlineMarkupPolicy.ALLOWED_INLINE_TAGS) {
                    val childNodes = childNodesOf(el)
                    val attrs = extractAttributes(el)
                    val noteLabel = buildRawTextSnapshot(childNodes).replace(WHITESPACE_RUN, " ").trim()
                    if (tag == "a" && isNoteReferenceAnchor(noteLabel, attrs)) {
                        val (openToken, _) = nextCollisionFreeTokens(
                            tag = "note",
                            hasInnerText = false,
                            rawPlainText = rawPlainText,
                            counters = counters,
                        )
                        tagsUsed += tag
                        placeholders += InlinePlaceholderMeta(
                            openToken = openToken,
                            closeToken = null,
                            tagName = tag,
                            attributes = attrs,
                            rawInnerText = noteLabel,
                            isNoteReference = true,
                        )
                        expectedTokens += openToken
                        appendSpacedToken(out, openToken)
                        return
                    }

                    val innerTextBuilder = StringBuilder()
                    val nestedPlaceholders = mutableListOf<InlinePlaceholderMeta>()
                    val nestedTokens = mutableListOf<String>()
                    val nestedTags = LinkedHashSet<String>()

                    for (child in childNodes) {
                        appendInlineNode(
                            node = child,
                            out = innerTextBuilder,
                            rawPlainText = rawPlainText,
                            counters = counters,
                            placeholders = nestedPlaceholders,
                            expectedTokens = nestedTokens,
                            tagsUsed = nestedTags,
                        )
                    }

                    val innerNormalized = innerTextBuilder.toString().replace(WHITESPACE_RUN, " ").trim()
                    val (openToken, closeToken) = nextCollisionFreeTokens(
                        tag = tag,
                        hasInnerText = innerNormalized.isNotEmpty(),
                        rawPlainText = rawPlainText,
                        counters = counters,
                    )

                    tagsUsed += tag
                    tagsUsed += nestedTags
                    placeholders += InlinePlaceholderMeta(openToken, closeToken, tag, attrs)
                    placeholders += nestedPlaceholders

                    if (closeToken == null) {
                        expectedTokens += openToken
                        appendSpacedToken(out, openToken)
                    } else {
                        expectedTokens += openToken
                        expectedTokens += nestedTokens
                        expectedTokens += closeToken
                        appendSpacedToken(out, openToken)
                        out.append(' ').append(innerNormalized).append(' ')
                        out.append(closeToken).append(' ')
                    }
                } else {
                    var child = el.firstChild
                    while (child != null) {
                        appendInlineNode(
                            node = child,
                            out = out,
                            rawPlainText = rawPlainText,
                            counters = counters,
                            placeholders = placeholders,
                            expectedTokens = expectedTokens,
                            tagsUsed = tagsUsed,
                        )
                        child = child.nextSibling
                    }
                }
            }
        }
    }

    private fun appendSpacedToken(out: StringBuilder, token: String) {
        if (out.isNotEmpty() && !out.last().isWhitespace()) {
            out.append(' ')
        }
        out.append(token)
        out.append(' ')
    }

    private fun nextCollisionFreeTokens(
        tag: String,
        hasInnerText: Boolean,
        rawPlainText: String,
        counters: MutableMap<String, Int>,
    ): Pair<String, String?> {
        val typeUpper = tag.uppercase(Locale.ROOT)
        var n = (counters[typeUpper] ?: 0) + 1
        while (true) {
            val open = "X${typeUpper}${n}X"
            val close = if (hasInnerText) "X${typeUpper}END${n}X" else null
            val collides = open in rawPlainText || (close != null && close in rawPlainText)
            if (!collides) {
                counters[typeUpper] = n
                return open to close
            }
            n++
        }
    }

    private fun buildRawTextSnapshot(nodes: List<Node>): String {
        val sb = StringBuilder()
        fun collect(n: Node) {
            if (n.nodeType == Node.TEXT_NODE || n.nodeType == Node.CDATA_SECTION_NODE) {
                sb.append(n.nodeValue.orEmpty())
            } else if (n is Element && localName(n) !in IGNORED_SUBTREES) {
                var c = n.firstChild
                while (c != null) {
                    collect(c)
                    c = c.nextSibling
                }
            }
        }
        nodes.forEach(::collect)
        return sb.toString()
    }

    private fun extractAttributes(el: Element): Map<String, String> {
        val attrs = el.attributes
        if (attrs.length == 0) return emptyMap()
        val map = LinkedHashMap<String, String>(attrs.length)
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            map[attr.nodeName] = attr.nodeValue.orEmpty()
        }
        return map
    }

    private fun childNodesOf(el: Element): List<Node> {
        val children = mutableListOf<Node>()
        var child = el.firstChild
        while (child != null) {
            children += child
            child = child.nextSibling
        }
        return children
    }

    private fun isNoteReferenceAnchor(
        innerLabel: String,
        attrs: Map<String, String>,
    ): Boolean {
        val epubType = attrs.entries.firstOrNull { (k, _) ->
            k.equals("epub:type", ignoreCase = true) || k.equals("type", ignoreCase = true)
        }?.value.orEmpty().lowercase(Locale.ROOT)
        val role = attrs.entries.firstOrNull { (k, _) ->
            k.equals("role", ignoreCase = true)
        }?.value.orEmpty().lowercase(Locale.ROOT)
        if ("noteref" in epubType || "doc-noteref" in role) {
            return true
        }
        if (!NOTE_REF_INNER_REGEX.matches(innerLabel)) return false
        val href = attrs.entries.firstOrNull { (k, _) ->
            k.equals("href", ignoreCase = true)
        }?.value.orEmpty().lowercase(Locale.ROOT)
        val cssClass = attrs.entries.firstOrNull { (k, _) ->
            k.equals("class", ignoreCase = true)
        }?.value.orEmpty().lowercase(Locale.ROOT)
        return "#" in href || "note" in href || "fn" in href || "note" in cssClass || "foot" in cssClass
    }

    private fun containsNestedEligibleBlock(element: Element): Boolean {
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                val tag = localName(child)
                if (tag !in IGNORED_SUBTREES && (tag in ELIGIBLE_BLOCK_TAGS || containsNestedEligibleBlock(child))) {
                    return true
                }
            }
            child = child.nextSibling
        }
        return false
    }

    private fun findDescendantTag(element: Element, targetTags: Set<String>): String? {
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                val tag = localName(child)
                if (tag !in SILENT_METADATA_SUBTREES) {
                    if (tag in targetTags) return tag
                    findDescendantTag(child, targetTags)?.let { return it }
                }
            }
            child = child.nextSibling
        }
        return null
    }

    private fun collectDescendantTags(element: Element, targetTags: Set<String>): List<String> {
        val found = mutableListOf<String>()
        fun walk(el: Element) {
            var child = el.firstChild
            while (child != null) {
                if (child is Element) {
                    val tag = localName(child)
                    if (tag !in SILENT_METADATA_SUBTREES) {
                        if (tag in targetTags) {
                            found += tag
                        } else {
                            walk(child)
                        }
                    }
                }
                child = child.nextSibling
            }
        }
        walk(element)
        return found
    }

    private fun summarizePreview(element: Element): String? {
        val raw = element.textContent.orEmpty().replace(WHITESPACE_RUN, " ").trim()
        return raw.takeIf { it.isNotEmpty() }?.take(72)
    }

    private fun classifyBlock(tag: String): Pair<ContentKind, Separation> = when {
        tag in HEADING_TAGS -> ContentKind.HEADING to Separation.HEADING
        tag == "p" -> ContentKind.PARAGRAPH to Separation.PARAGRAPH
        tag == "li" -> ContentKind.LIST_ITEM to Separation.LIST_ITEM
        tag == "blockquote" -> ContentKind.BLOCKQUOTE to Separation.PARAGRAPH
        tag == "figcaption" -> ContentKind.CAPTION to Separation.PARAGRAPH
        tag == "dt" || tag == "dd" -> ContentKind.DEFINITION to Separation.PARAGRAPH
        tag == "td" || tag == "th" -> ContentKind.TABLE_CELL to Separation.PARAGRAPH
        else -> ContentKind.TEXT to Separation.PARAGRAPH
    }

    private fun findFirstElement(root: Element, targetLocalName: String): Element? {
        if (localName(root) == targetLocalName) return root
        var child = root.firstChild
        while (child != null) {
            if (child is Element) {
                findFirstElement(child, targetLocalName)?.let { return it }
            }
            child = child.nextSibling
        }
        return null
    }

    private fun localName(element: Element): String =
        (element.localName ?: element.tagName.substringAfter(':')).lowercase(Locale.ROOT)
}
