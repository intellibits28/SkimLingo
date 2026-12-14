package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.EpubOutputMode
import org.w3c.dom.Element
import java.util.Locale

internal data class ManifestFontItem(
    val id: String,
    val href: String,
    val mediaType: String,
)

/**
 * Pure-JVM Stage 4 / M4 updater for OPF metadata/manifest and EPUB TOC (`nav.xhtml` / `NCX`).
 */
internal object OpfAndTocUpdater {
    private const val OPF_NS = "http://www.idpf.org/2007/opf"
    private const val DC_NS = "http://purl.org/dc/elements/1.1/"
    private val WHITESPACE_RUN = Regex("\\s+")

    fun updateOpfLanguage(
        opfBytes: ByteArray,
        opfPath: String,
        mode: EpubOutputMode,
        targetLanguageTag: String,
        maxBytes: Long,
    ): ByteArray? = updateOpfPackage(
        opfBytes = opfBytes,
        opfPath = opfPath,
        mode = mode,
        targetLanguageTag = targetLanguageTag,
        updateLanguage = true,
        updateTitle = false,
        maxBytes = maxBytes,
        manifestFontItem = null,
    )

    fun updateOpfPackage(
        opfBytes: ByteArray,
        opfPath: String,
        mode: EpubOutputMode,
        targetLanguageTag: String?,
        updateLanguage: Boolean,
        updateTitle: Boolean,
        maxBytes: Long,
        manifestFontItem: ManifestFontItem? = null,
    ): ByteArray? {
        val cleanTarget = targetLanguageTag?.trim().orEmpty()
        val shouldUpdateLanguage = updateLanguage && cleanTarget.isNotEmpty()
        val shouldUpdateTitle = updateTitle && cleanTarget.isNotEmpty()
        if (!shouldUpdateLanguage && !shouldUpdateTitle && manifestFontItem == null) {
            return null
        }

        val doc = SafeXmlParser.parse(opfBytes, opfPath)
        val root = doc.documentElement ?: return null
        val metadataEl = elementsByLocalName(root, "metadata").firstOrNull()

        var modified = false
        if (shouldUpdateLanguage && metadataEl != null) {
            val languageEls = elementsByLocalName(metadataEl, "language")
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
        }

        if (shouldUpdateTitle && metadataEl != null) {
            val titleEl = elementsByLocalName(metadataEl, "title").firstOrNull()
            if (titleEl != null) {
                val existingTitle = collapseWhitespace(titleEl.textContent.orEmpty())
                val suffix = formatOpfTitleSuffix(cleanTarget)
                if (existingTitle.isNotEmpty() && !existingTitle.endsWith(suffix)) {
                    titleEl.textContent = "$existingTitle $suffix"
                    modified = true
                }
            }
        }

        if (manifestFontItem != null) {
            val manifestEl = elementsByLocalName(root, "manifest").firstOrNull()
            if (manifestEl != null) {
                val existingItems = elementsByLocalName(manifestEl, "item")
                val normalizedHref = EpubPathValidator.normalizedCollisionKey(manifestFontItem.href)
                val alreadyListed = existingItems.any { item ->
                    val rawHref = item.getAttribute("href").trim()
                    rawHref.isNotEmpty() && EpubPathValidator.normalizedCollisionKey(rawHref) == normalizedHref
                }
                if (!alreadyListed) {
                    val existingIds = existingItems.mapNotNull {
                        it.getAttribute("id").trim().takeIf { id -> id.isNotEmpty() }
                    }.toHashSet()
                    var candidateId = manifestFontItem.id
                    var suffixCounter = 2
                    while (candidateId in existingIds) {
                        candidateId = "${manifestFontItem.id}-$suffixCounter"
                        suffixCounter++
                    }
                    val manifestNs = manifestEl.namespaceURI ?: OPF_NS
                    val newItem = if (manifestNs.isNotBlank()) {
                        doc.createElementNS(manifestNs, "item")
                    } else {
                        doc.createElement("item")
                    }
                    newItem.setAttribute("id", candidateId)
                    newItem.setAttribute("href", manifestFontItem.href)
                    newItem.setAttribute("media-type", manifestFontItem.mediaType)
                    manifestEl.appendChild(newItem)
                    modified = true
                }
            }
        }

        return if (modified) SafeXmlSerializer.serialize(doc, opfPath, maxBytes) else null
    }

    private fun formatOpfTitleSuffix(targetLanguageTag: String): String {
        val clean = targetLanguageTag.trim()
        val normalized = clean.lowercase(Locale.ROOT)
        return when {
            isBurmeseLanguageTag(clean) ->
                "(\u1019\u103C\u1014\u103A\u1019\u102C\u1018\u102C\u101E\u102C\u1015\u103C\u1014\u103A)"
            normalized == "en" || normalized.startsWith("en-") || normalized.startsWith("en_") ->
                "(English translation)"
            else -> "($clean translation)"
        }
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
                "$originalLabel \u2014 $translatedLabel"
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
