package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.EpubOutputMode
import org.w3c.dom.Element
import java.util.Locale

/**
 * Pure-JVM Stage 4 updater for OPF `<dc:language>` metadata and EPUB TOC (`nav.xhtml` / `NCX`).
 */
internal object OpfAndTocUpdater {
    private const val DC_NS = "http://purl.org/dc/elements/1.1/"
    private val WHITESPACE_RUN = Regex("\\s+")

    fun updateOpfLanguage(
        opfBytes: ByteArray,
        opfPath: String,
        mode: EpubOutputMode,
        targetLanguageTag: String,
        maxBytes: Long,
    ): ByteArray? {
        val cleanTarget = targetLanguageTag.trim()
        if (cleanTarget.isEmpty()) return null

        val doc = SafeXmlParser.parse(opfBytes, opfPath)
        val root = doc.documentElement ?: return null
        val metadataEl = elementsByLocalName(root, "metadata").firstOrNull() ?: return null
        val languageEls = elementsByLocalName(metadataEl, "language")

        var modified = false
        when (mode) {
            EpubOutputMode.TRANSLATION_ONLY -> {
                val firstLang = languageEls.firstOrNull()
                if (firstLang != null) {
                    if (!firstLang.textContent.trim().equals(cleanTarget, ignoreCase = false)) {
                        firstLang.textContent = cleanTarget
                        modified = true
                    }
                } else {
                    val created = doc.createElementNS(DC_NS, "dc:language")
                    created.textContent = cleanTarget
                    metadataEl.appendChild(created)
                    modified = true
                }
            }
            EpubOutputMode.BILINGUAL -> {
                val alreadyDeclared = languageEls.any {
                    it.textContent.trim().equals(cleanTarget, ignoreCase = true)
                }
                if (!alreadyDeclared) {
                    val created = doc.createElementNS(DC_NS, "dc:language")
                    created.textContent = cleanTarget
                    metadataEl.appendChild(created)
                    modified = true
                }
            }
        }

        return if (modified) SafeXmlSerializer.serialize(doc, opfPath, maxBytes) else null
    }

    fun updateNavToc(
        navBytes: ByteArray,
        navPath: String,
        mode: EpubOutputMode,
        translatedLabelsByNormalizedPath: Map<String, String>,
        maxBytes: Long,
    ): ByteArray? {
        if (translatedLabelsByNormalizedPath.isEmpty()) return null

        val doc = EpubContentXmlParser.parse(navBytes, navPath)
        val root = doc.documentElement ?: return null
        val navElements = elementsByLocalName(root, "nav")
        val tocNav = navElements.firstOrNull { nav ->
            val attrs = nav.attributes
            (0 until attrs.length).any { i ->
                val attr = attrs.item(i)
                val attrLocal = (attr.localName ?: attr.nodeName.substringAfter(':')).lowercase(Locale.ROOT)
                attrLocal == "type" && attr.nodeValue?.trim()?.lowercase(Locale.ROOT) == "toc"
            }
        } ?: navElements.firstOrNull() ?: return null

        var modified = false
        for (anchor in elementsByLocalName(tocNav, "a")) {
            val href = anchor.getAttribute("href").trim()
            if (href.isEmpty()) continue
            val resolved = runCatching { EpubPathValidator.resolveRelativePath(navPath, href) }.getOrNull() ?: continue
            val key = EpubPathValidator.normalizedCollisionKey(resolved)
            val translatedLabel = translatedLabelsByNormalizedPath[key]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val currentLabel = collapseWhitespace(anchor.textContent.orEmpty())
            val nextLabel = formatTocLabel(currentLabel, translatedLabel, mode)
            if (nextLabel != currentLabel) {
                anchor.textContent = nextLabel
                modified = true
            }
        }

        return if (modified) SafeXmlSerializer.serialize(doc, navPath, maxBytes) else null
    }

    fun updateNcxToc(
        ncxBytes: ByteArray,
        ncxPath: String,
        mode: EpubOutputMode,
        translatedLabelsByNormalizedPath: Map<String, String>,
        maxBytes: Long,
    ): ByteArray? {
        if (translatedLabelsByNormalizedPath.isEmpty()) return null

        val doc = EpubContentXmlParser.parse(ncxBytes, ncxPath)
        val root = doc.documentElement ?: return null

        var modified = false
        for (navPoint in elementsByLocalName(root, "navpoint")) {
            val labelEl = directChildByLocalName(navPoint, "navlabel") ?: continue
            val textEl = directChildByLocalName(labelEl, "text") ?: continue
            val contentEl = directChildByLocalName(navPoint, "content") ?: continue
            val src = contentEl.getAttribute("src").trim()
            if (src.isEmpty()) continue

            val resolved = runCatching { EpubPathValidator.resolveRelativePath(ncxPath, src) }.getOrNull() ?: continue
            val key = EpubPathValidator.normalizedCollisionKey(resolved)
            val translatedLabel = translatedLabelsByNormalizedPath[key]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val currentLabel = collapseWhitespace(textEl.textContent.orEmpty())
            val nextLabel = formatTocLabel(currentLabel, translatedLabel, mode)
            if (nextLabel != currentLabel) {
                textEl.textContent = nextLabel
                modified = true
            }
        }

        return if (modified) SafeXmlSerializer.serialize(doc, ncxPath, maxBytes) else null
    }

    private fun formatTocLabel(
        originalLabel: String,
        translatedLabel: String,
        mode: EpubOutputMode,
    ): String = when (mode) {
        EpubOutputMode.TRANSLATION_ONLY -> translatedLabel
        EpubOutputMode.BILINGUAL -> {
            if (originalLabel.isEmpty() || originalLabel == translatedLabel || translatedLabel in originalLabel) {
                translatedLabel
            } else {
                "$originalLabel — $translatedLabel"
            }
        }
    }

    private fun localName(element: Element): String =
        (element.localName ?: element.tagName.substringAfter(':')).lowercase(Locale.ROOT)

    private fun elementsByLocalName(parent: Element, targetLocalName: String): List<Element> {
        val nodes = parent.getElementsByTagNameNS("*", "*")
        val out = ArrayList<Element>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element && localName(node) == targetLocalName) {
                out += node
            }
        }
        return out
    }

    private fun directChildByLocalName(parent: Element, targetLocalName: String): Element? {
        var child = parent.firstChild
        while (child != null) {
            if (child is Element && localName(child) == targetLocalName) return child
            child = child.nextSibling
        }
        return null
    }

    private fun collapseWhitespace(text: String): String =
        text.replace(WHITESPACE_RUN, " ").trim()
}
