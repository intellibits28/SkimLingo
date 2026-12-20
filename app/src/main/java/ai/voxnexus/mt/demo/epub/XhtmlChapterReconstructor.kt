package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.util.Locale

internal data class ChapterFontCssConfig(
    val fontFamily: String,
    val relativeFontHref: String,
    val cssFormat: String,
    val targetLanguageTag: String,
)

internal data class ChapterReconstructionResult(
    val modifiedBytes: ByteArray?,
    val appliedBlocks: Int,
    val plainFallbackBlocks: Int,
    val originalKeptBlocks: Int,
    val warnings: List<EpubExportWarning>,
    val flaggedAppliedBlocks: Int = 0,
)

/**
 * Pure-JVM Stage 4 reflowable XHTML chapter reconstructor for [EpubOutputMode.BILINGUAL]
 * and [EpubOutputMode.TRANSLATION_ONLY].
 *
 * Indexes all block targets in a read-only pass matching [XhtmlBlockExtractor] paths BEFORE
 * mutating the DOM, preserves `<script>`, `<style>`, and `<svg>` untouched, and delegates inline
 * placeholder restoration/fallback to [InlinePlaceholderRestorer].
 */
internal object XhtmlChapterReconstructor {
    private val SILENT_METADATA_SUBTREES: Set<String> =
        setOf("head", "script", "style", "noscript", "template")
    private val PRESERVED_UNSUPPORTED_SUBTREES: Set<String> =
        setOf("table", "math", "pre", "svg", "video", "audio", "canvas", "iframe", "object")
    private val IGNORED_SUBTREES: Set<String> =
        SILENT_METADATA_SUBTREES + PRESERVED_UNSUPPORTED_SUBTREES

    private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val ELIGIBLE_BLOCK_TAGS = HEADING_TAGS + setOf(
        "p", "li", "blockquote", "figcaption", "dt", "dd",
    )
    private val NESTED_CONTAINER_BLOCK_TAGS =
        setOf("ul", "ol", "div", "section", "blockquote") + PRESERVED_UNSUPPORTED_SUBTREES
    private val IN_PLACE_BILINGUAL_CONTAINER_TAGS = setOf("li", "td", "th")
    private val SAFE_CSS_CLASS_REGEX = Regex("^[A-Za-z_-][A-Za-z0-9_-]*$")

    private sealed interface BlockTarget {
        data class ElementTarget(val element: Element) : BlockTarget
        data class InlineRunTarget(val container: Element, val runNodes: List<Node>) : BlockTarget
    }

    fun reconstruct(
        chapterBytes: ByteArray,
        chapterPath: String,
        document: TranslationDocument,
        chapterBlocks: List<ContentBlock>,
        metaByBlockId: Map<BlockId, EpubBlockReconstructionMeta>,
        recordsByBlockId: Map<BlockId, TranslationRecord>,
        options: EpubExportOptions,
        maxOutputBytes: Long,
        translatedChapterTitle: String? = null,
        updateHeadTitle: Boolean = false,
        fontCss: ChapterFontCssConfig? = null,
    ): ChapterReconstructionResult {
        if (chapterBlocks.isEmpty()) {
            return ChapterReconstructionResult(
                modifiedBytes = null,
                appliedBlocks = 0,
                plainFallbackBlocks = 0,
                originalKeptBlocks = 0,
                warnings = emptyList(),
            )
        }

        val dom = EpubContentXmlParser.parse(chapterBytes, chapterPath)
        val targets = indexChapterTargets(dom)
        val xhtmlNs = dom.documentElement?.namespaceURI
        val cssClass = options.bilingualTranslationClass.takeIf { SAFE_CSS_CLASS_REGEX.matches(it) }
            ?: EpubExportOptions.DEFAULT_TRANSLATION_CLASS

        val warnings = mutableListOf<EpubExportWarning>()
        var applied = 0
        var flaggedApplied = 0
        var plainFallback = 0
        var originalKept = 0

        for (block in chapterBlocks) {
            val record = recordsByBlockId[block.id]
            val isEligible = record != null &&
                record.documentId == document.id &&
                record.blockId == block.id &&
                record.sourceRevision == document.sourceRevision &&
                record.sourceHash == block.sourceHash &&
                record.status == BlockStatus.COMPLETED &&
                !record.translatedText.isNullOrBlank() &&
                record.failure == null

            if (!isEligible) {
                originalKept++
                warnings += EpubExportWarning(
                    code = EpubExportWarningCode.BLOCK_UNTRANSLATED_ORIGINAL_KEPT,
                    message = "Block has no valid completed translation; original source text preserved",
                    chapterPath = chapterPath,
                    blockId = block.id,
                )
                continue
            }

            val meta = metaByBlockId[block.id]
            val target = meta?.let { targets[it.elementPath] }
            if (meta == null || target == null) {
                originalKept++
                warnings += EpubExportWarning(
                    code = EpubExportWarningCode.BLOCK_TARGET_NOT_FOUND,
                    message = "Could not locate source XHTML target for block; original chapter node preserved",
                    chapterPath = chapterPath,
                    blockId = block.id,
                )
                continue
            }

            val allowDroppedEmphasis = ai.voxnexus.mt.demo.document.TranslationWarning.INLINE_MARKUP_DROPPED in record.warnings ||
                block.id in options.flaggedBlockIds
            val restoredNodes = when (
                val outcome = InlinePlaceholderRestorer.restore(
                    doc = dom,
                    translatedText = record.translatedText.orEmpty(),
                    expectedPlaceholders = block.expectedPlaceholders,
                    placeholders = meta.placeholders,
                    inlineTagsUsed = meta.inlineTagsUsed,
                    stripIds = options.mode == EpubOutputMode.BILINGUAL,
                    allowDroppedEmphasis = allowDroppedEmphasis,
                )
            ) {
                is InlinePlaceholderRestorer.PlaceholderRestoreOutcome.Restored -> outcome.nodes
                is InlinePlaceholderRestorer.PlaceholderRestoreOutcome.Repaired -> {
                    if (outcome.droppedEmphasis) plainFallback++
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.INLINE_MARKUP_DROPPED_PLAIN_FALLBACK,
                        message = "Repaired dropped marker(s) ${outcome.repairedTokens.joinToString()} (${outcome.reason})",
                        chapterPath = chapterPath,
                        blockId = block.id,
                    )
                    outcome.nodes
                }
                is InlinePlaceholderRestorer.PlaceholderRestoreOutcome.PlainTextFallback -> {
                    plainFallback++
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.INLINE_MARKUP_DROPPED_PLAIN_FALLBACK,
                        message = "Stylistic inline placeholders mismatched (${outcome.reason}); applied plain-text fallback",
                        chapterPath = chapterPath,
                        blockId = block.id,
                    )
                    outcome.nodes
                }
                is InlinePlaceholderRestorer.PlaceholderRestoreOutcome.PreserveOriginal -> {
                    originalKept++
                    warnings += EpubExportWarning(
                        code = EpubExportWarningCode.PLACEHOLDER_MISMATCH_ORIGINAL_KEPT,
                        message = "Inline placeholder verification failed (${outcome.reason}); original block preserved",
                        chapterPath = chapterPath,
                        blockId = block.id,
                    )
                    continue
                }
            }

            applyTranslatedNodes(
                dom = dom,
                xhtmlNs = xhtmlNs,
                target = target,
                blockTagName = meta.tagName,
                translatedNodes = restoredNodes,
                mode = options.mode,
                targetLanguageTag = options.targetLanguageTag,
                cssClass = cssClass,
            )
            applied++
            if (block.id in options.flaggedBlockIds) {
                flaggedApplied++
            }
        }

        if (applied == 0) {
            return ChapterReconstructionResult(
                modifiedBytes = null,
                appliedBlocks = 0,
                plainFallbackBlocks = plainFallback,
                originalKeptBlocks = originalKept,
                warnings = warnings.toList(),
            )
        }

        if (updateHeadTitle && !translatedChapterTitle.isNullOrBlank()) {
            ensureHeadTitle(dom, xhtmlNs, options.mode, translatedChapterTitle)
        }
        if (options.mode == EpubOutputMode.BILINGUAL && options.injectBilingualCss) {
            ensureBilingualCss(dom, xhtmlNs, cssClass)
        }
        if (fontCss != null) {
            ensureMyanmarFontCss(dom, xhtmlNs, cssClass, options.mode, fontCss)
        }
        val langTag = options.targetLanguageTag?.trim()?.takeIf { it.isNotEmpty() }
        if (options.mode == EpubOutputMode.TRANSLATION_ONLY && langTag != null) {
            dom.documentElement?.let { root ->
                root.setAttribute("lang", langTag)
                if (root.hasAttribute("xml:lang")) {
                    root.setAttribute("xml:lang", langTag)
                }
            }
        }

        val serialized = SafeXmlSerializer.serialize(dom, chapterPath, maxOutputBytes)
        return ChapterReconstructionResult(
            modifiedBytes = serialized,
            appliedBlocks = applied,
            plainFallbackBlocks = plainFallback,
            originalKeptBlocks = originalKept,
            warnings = warnings.toList(),
            flaggedAppliedBlocks = flaggedApplied,
        )
    }

    private fun applyTranslatedNodes(
        dom: Document,
        xhtmlNs: String?,
        target: BlockTarget,
        blockTagName: String,
        translatedNodes: List<Node>,
        mode: EpubOutputMode,
        targetLanguageTag: String?,
        cssClass: String,
    ) {
        val cleanLang = targetLanguageTag?.trim()?.takeIf { it.isNotEmpty() }
        when (mode) {
            EpubOutputMode.TRANSLATION_ONLY -> {
                when (target) {
                    is BlockTarget.ElementTarget -> {
                        val el = target.element
                        val preservedIgnored = mutableListOf<Node>()
                        val toRemove = mutableListOf<Node>()
                        var child = el.firstChild
                        while (child != null) {
                            if (child is Element && localName(child) in IGNORED_SUBTREES) {
                                preservedIgnored += child
                            } else {
                                toRemove += child
                            }
                            child = child.nextSibling
                        }
                        for (node in toRemove) {
                            el.removeChild(node)
                        }
                        for (node in preservedIgnored) {
                            el.removeChild(node)
                        }
                        for (node in translatedNodes) {
                            el.appendChild(node)
                        }
                        for (node in preservedIgnored) {
                            el.appendChild(node)
                        }
                        if (cleanLang != null) {
                            el.setAttribute("lang", cleanLang)
                        }
                    }
                    is BlockTarget.InlineRunTarget -> {
                        val container = target.container
                        val anchor = target.runNodes.lastOrNull()?.nextSibling
                        for (node in target.runNodes) {
                            if (node is Element && localName(node) in IGNORED_SUBTREES) continue
                            if (node.parentNode === container) {
                                container.removeChild(node)
                            }
                        }
                        for (node in translatedNodes) {
                            container.insertBefore(node, anchor)
                        }
                    }
                }
            }
            EpubOutputMode.BILINGUAL -> {
                when (target) {
                    is BlockTarget.ElementTarget -> {
                        val el = target.element
                        val normalizedTag = localName(el)
                        if (normalizedTag in IN_PLACE_BILINGUAL_CONTAINER_TAGS) {
                            val div = createXhtmlElement(dom, xhtmlNs, "div")
                            div.setAttribute("class", cssClass)
                            if (cleanLang != null) {
                                div.setAttribute("lang", cleanLang)
                            }
                            for (node in translatedNodes) {
                                div.appendChild(node)
                            }
                            el.appendChild(div)
                        } else {
                            val sibling = createXhtmlElement(dom, xhtmlNs, blockTagName)
                            val existingClass = el.getAttribute("class").trim()
                            val combinedClass = if (existingClass.isEmpty()) {
                                cssClass
                            } else {
                                "$existingClass $cssClass"
                            }
                            sibling.setAttribute("class", combinedClass)
                            if (cleanLang != null) {
                                sibling.setAttribute("lang", cleanLang)
                            }
                            for (node in translatedNodes) {
                                sibling.appendChild(node)
                            }
                            val parent = el.parentNode
                            if (parent != null) {
                                parent.insertBefore(sibling, el.nextSibling)
                            } else {
                                el.appendChild(sibling)
                            }
                        }
                    }
                    is BlockTarget.InlineRunTarget -> {
                        val container = target.container
                        val anchor = target.runNodes.lastOrNull()?.nextSibling
                        val div = createXhtmlElement(dom, xhtmlNs, "div")
                        div.setAttribute("class", cssClass)
                        if (cleanLang != null) {
                            div.setAttribute("lang", cleanLang)
                        }
                        for (node in translatedNodes) {
                            div.appendChild(node)
                        }
                        container.insertBefore(div, anchor)
                    }
                }
            }
        }
    }

    private fun ensureBilingualCss(dom: Document, xhtmlNs: String?, cssClass: String) {
        val root = dom.documentElement ?: return
        val existingStyles = root.getElementsByTagNameNS("*", "style")
        for (i in 0 until existingStyles.length) {
            val item = existingStyles.item(i)
            if (item is Element && item.getAttribute("data-skimlingo") == "bilingual") {
                return
            }
        }

        val styleEl = createXhtmlElement(dom, xhtmlNs, "style").apply {
            setAttribute("type", "text/css")
            setAttribute("data-skimlingo", "bilingual")
            textContent = ".$cssClass { opacity: 0.92; margin-top: 0.25em; }"
        }
        ensureHead(dom, xhtmlNs)?.appendChild(styleEl)
    }

    private fun ensureHeadTitle(
        dom: Document,
        xhtmlNs: String?,
        mode: EpubOutputMode,
        translatedChapterTitle: String,
    ) {
        val cleanTranslated = translatedChapterTitle.replace(Regex("\\s+"), " ").trim()
        if (cleanTranslated.isEmpty()) return
        val head = ensureHead(dom, xhtmlNs) ?: return
        val existingTitleEl = findFirstElement(head, "title")
        val existingText = existingTitleEl?.textContent?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val nextTitle = when (mode) {
            EpubOutputMode.TRANSLATION_ONLY -> cleanTranslated
            EpubOutputMode.BILINGUAL -> {
                if (existingText.isEmpty() ||
                    existingText.equals(cleanTranslated, ignoreCase = true) ||
                    cleanTranslated in existingText
                ) {
                    cleanTranslated
                } else {
                    "$existingText \u2014 $cleanTranslated"
                }
            }
        }
        if (existingTitleEl != null) {
            existingTitleEl.textContent = nextTitle
        } else {
            val titleEl = createXhtmlElement(dom, xhtmlNs, "title")
            titleEl.textContent = nextTitle
            head.appendChild(titleEl)
        }
    }

    private fun ensureMyanmarFontCss(
        dom: Document,
        xhtmlNs: String?,
        cssClass: String,
        mode: EpubOutputMode,
        fontCss: ChapterFontCssConfig,
    ) {
        val root = dom.documentElement ?: return
        val existingStyles = root.getElementsByTagNameNS("*", "style")
        for (i in 0 until existingStyles.length) {
            val item = existingStyles.item(i)
            if (item is Element && item.getAttribute("data-skimlingo") == "myanmar-font") {
                return
            }
        }

        val family = escapeCssSingleQuoted(fontCss.fontFamily)
        val href = escapeCssSingleQuoted(fontCss.relativeFontHref)
        val format = escapeCssSingleQuoted(fontCss.cssFormat)
        val fontFaceRule = "@font-face { " +
            "font-family: '$family'; " +
            "src: url('$href') format('$format'); " +
            "font-weight: normal; " +
            "font-style: normal; " +
            "}"
        val selectorRule = when (mode) {
            EpubOutputMode.BILINGUAL ->
                ".$cssClass, [lang=\"my\"], [lang^=\"my-\"] { font-family: '$family', sans-serif; line-height: 1.75; }"
            EpubOutputMode.TRANSLATION_ONLY ->
                "body, p, h1, h2, h3, h4, h5, h6, li, blockquote, td, th, figcaption, [lang=\"my\"], [lang^=\"my-\"] { " +
                    "font-family: '$family', sans-serif; line-height: 1.75; }"
        }
        val styleEl = createXhtmlElement(dom, xhtmlNs, "style").apply {
            setAttribute("type", "text/css")
            setAttribute("data-skimlingo", "myanmar-font")
            textContent = "$fontFaceRule\n$selectorRule"
        }
        ensureHead(dom, xhtmlNs)?.appendChild(styleEl)
    }

    private fun escapeCssSingleQuoted(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private fun ensureHead(dom: Document, xhtmlNs: String?): Element? {
        val root = dom.documentElement ?: return null
        findFirstElement(root, "head")?.let { return it }
        val body = findFirstElement(root, "body")
        val newHead = createXhtmlElement(dom, xhtmlNs, "head")
        if (body != null && body.parentNode === root) {
            root.insertBefore(newHead, body)
        } else {
            root.insertBefore(newHead, root.firstChild)
        }
        return newHead
    }

    /**
     * Read-only pass matching [XhtmlBlockExtractor]'s exact structural path generation.
     */
    private fun indexChapterTargets(doc: Document): Map<String, BlockTarget> {
        val root = doc.documentElement ?: return emptyMap()
        val body = findFirstElement(root, "body") ?: root
        val targets = LinkedHashMap<String, BlockTarget>()
        walkContainer(body, pathPrefix = localName(body), targets = targets)
        return targets
    }

    private fun walkContainer(
        element: Element,
        pathPrefix: String,
        targets: MutableMap<String, BlockTarget>,
    ) {
        val tagCounts = HashMap<String, Int>()
        var child = element.firstChild
        while (child != null) {
            if (child is Element) {
                val tag = localName(child)
                val ordinal = tagCounts[tag] ?: 0
                tagCounts[tag] = ordinal + 1
                val childPath = "$pathPrefix/$tag[$ordinal]"

                if (tag in IGNORED_SUBTREES) {
                    child = child.nextSibling
                    continue
                }

                if (tag in ELIGIBLE_BLOCK_TAGS) {
                    if (containsNestedEligibleBlock(child)) {
                        indexDirectInlineRuns(child, childPath, targets)
                        walkContainer(child, childPath, targets)
                    } else {
                        targets[childPath] = BlockTarget.ElementTarget(child)
                    }
                } else {
                    walkContainer(child, childPath, targets)
                }
            }
            child = child.nextSibling
        }
    }

    private fun indexDirectInlineRuns(
        container: Element,
        containerPath: String,
        targets: MutableMap<String, BlockTarget>,
    ) {
        val runNodes = mutableListOf<Node>()
        var runIndex = 0
        var child = container.firstChild
        while (child != null) {
            val isBlockChild = child is Element && (
                localName(child) in ELIGIBLE_BLOCK_TAGS ||
                    localName(child) in NESTED_CONTAINER_BLOCK_TAGS ||
                    containsNestedEligibleBlock(child)
                )
            if (isBlockChild) {
                if (runNodes.isNotEmpty()) {
                    targets["$containerPath#run[$runIndex]"] =
                        BlockTarget.InlineRunTarget(container, runNodes.toList())
                    runNodes.clear()
                    runIndex++
                }
            } else {
                runNodes += child
            }
            child = child.nextSibling
        }
        if (runNodes.isNotEmpty()) {
            targets["$containerPath#run[$runIndex]"] =
                BlockTarget.InlineRunTarget(container, runNodes.toList())
        }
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

    private fun createXhtmlElement(dom: Document, xhtmlNs: String?, tagName: String): Element =
        if (!xhtmlNs.isNullOrBlank()) {
            dom.createElementNS(xhtmlNs, tagName)
        } else {
            dom.createElement(tagName)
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
