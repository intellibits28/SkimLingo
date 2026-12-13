package ai.voxnexus.mt.demo.epub

import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class EpubManifestItem(
    val id: String,
    val resolvedPath: String,
    val mediaType: String,
    val properties: Set<String>,
)

data class EpubSpineChapter(
    val index: Int,
    val idref: String,
    val resolvedPath: String,
    val label: String?,
)

data class EpubPackageModel(
    val opfPath: String,
    val epubVersion: String?,
    val title: String?,
    val author: String?,
    val declaredLanguage: String?,
    val manifestById: Map<String, EpubManifestItem>,
    val spineChapters: List<EpubSpineChapter>,
    val navPath: String?,
    val ncxPath: String?,
)

/**
 * Pure-JVM Stage 2 OPF manifest/spine and TOC (`nav.xhtml` EPUB 3 + `NCX` EPUB 2 fallback) parser.
 */
internal class EpubPackageParser(
    private val config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    fun parse(zip: ZipFile): EpubPackageModel {
        val containerEntry = zip.getEntry(CONTAINER_PATH)
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MISSING_CONTAINER, "Missing $CONTAINER_PATH", CONTAINER_PATH),
            )
        val containerDoc = SafeXmlParser.parse(readBounded(zip, containerEntry, CONTAINER_PATH), CONTAINER_PATH)
        val opfPath = extractOpfPath(containerDoc)

        val opfEntry = zip.getEntry(opfPath)
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MISSING_OPF, "Missing OPF document: $opfPath", opfPath),
            )
        val opfDoc = SafeXmlParser.parse(readBounded(zip, opfEntry, opfPath), opfPath)
        val root = opfDoc.documentElement
        if (root == null || localName(root) != "package") {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MALFORMED_XML, "Expected <package> root element", opfPath),
            )
        }

        val version = root.getAttribute("version").trim().ifEmpty { null }
        val metadataEl = elementsByLocalName(root, "metadata").firstOrNull()
        val title = metadataEl?.let { firstChildText(it, "title") }
        val author = metadataEl?.let { firstChildText(it, "creator") }
        val declaredLanguage = metadataEl?.let { firstChildText(it, "language") }

        val manifestEl = elementsByLocalName(root, "manifest").firstOrNull()
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MALFORMED_XML, "OPF missing <manifest>", opfPath),
            )
        val manifestById = LinkedHashMap<String, EpubManifestItem>()
        for (item in elementsByLocalName(manifestEl, "item")) {
            val id = item.getAttribute("id").trim()
            val href = item.getAttribute("href").trim()
            val mediaType = item.getAttribute("media-type").trim().lowercase(Locale.ROOT)
            val props = item.getAttribute("properties")
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .map { it.lowercase(Locale.ROOT) }
                .toSet()
            if (id.isNotEmpty() && href.isNotEmpty()) {
                val resolved = EpubPathValidator.resolveRelativePath(opfPath, href)
                manifestById[id] = EpubManifestItem(id, resolved, mediaType, props)
            }
        }

        val spineEl = elementsByLocalName(root, "spine").firstOrNull()
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_SPINE, "OPF missing <spine>", opfPath),
            )
        val itemrefs = elementsByLocalName(spineEl, "itemref")
        if (itemrefs.isEmpty()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_SPINE, "OPF spine has no items", opfPath),
            )
        }

        val navPath = manifestById.values
            .firstOrNull { "nav" in it.properties }
            ?.resolvedPath
        val spineTocId = spineEl.getAttribute("toc").trim().ifEmpty { null }
        val ncxPath = spineTocId?.let { manifestById[it]?.resolvedPath }
            ?: manifestById.values.firstOrNull { it.mediaType == NCX_MEDIA_TYPE }?.resolvedPath

        val labelsByPath = LinkedHashMap<String, String>()
        if (navPath != null) {
            zip.getEntry(navPath)?.let { navEntry ->
                val navDoc = EpubContentXmlParser.parse(readBounded(zip, navEntry, navPath), navPath)
                extractNavLabels(navDoc, navPath, labelsByPath)
            }
        }
        if (ncxPath != null) {
            zip.getEntry(ncxPath)?.let { ncxEntry ->
                val ncxDoc = EpubContentXmlParser.parse(readBounded(zip, ncxEntry, ncxPath), ncxPath)
                extractNcxLabels(ncxDoc, ncxPath, labelsByPath)
            }
        }

        val spineChapters = ArrayList<EpubSpineChapter>(itemrefs.size)
        for ((index, itemref) in itemrefs.withIndex()) {
            val idref = itemref.getAttribute("idref").trim()
            val item = manifestById[idref]
                ?: throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.CORRUPT_ARCHIVE,
                        "Spine references unknown manifest item: $idref",
                        opfPath,
                    ),
                )
            if (zip.getEntry(item.resolvedPath) == null) {
                throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.CORRUPT_ARCHIVE,
                        "Missing spine resource: ${item.resolvedPath}",
                        item.resolvedPath,
                    ),
                )
            }
            val key = EpubPathValidator.normalizedCollisionKey(item.resolvedPath)
            spineChapters += EpubSpineChapter(
                index = index,
                idref = idref,
                resolvedPath = item.resolvedPath,
                label = labelsByPath[key],
            )
        }

        return EpubPackageModel(
            opfPath = opfPath,
            epubVersion = version,
            title = title,
            author = author,
            declaredLanguage = declaredLanguage,
            manifestById = manifestById,
            spineChapters = spineChapters,
            navPath = navPath,
            ncxPath = ncxPath,
        )
    }

    private fun extractNavLabels(navDoc: Document, navPath: String, out: MutableMap<String, String>) {
        val root = navDoc.documentElement ?: return
        val navElements = elementsByLocalName(root, "nav")
        val tocNav = navElements.firstOrNull { nav ->
            val attrs = nav.attributes
            (0 until attrs.length).any { i ->
                val attr = attrs.item(i)
                val attrLocal = (attr.localName ?: attr.nodeName.substringAfter(':')).lowercase(Locale.ROOT)
                attrLocal == "type" && attr.nodeValue?.trim()?.lowercase(Locale.ROOT) == "toc"
            }
        } ?: navElements.firstOrNull() ?: return

        for (anchor in elementsByLocalName(tocNav, "a")) {
            val href = anchor.getAttribute("href").trim()
            val label = collapseWhitespace(anchor.textContent.orEmpty())
            if (href.isEmpty() || label.isEmpty()) continue
            val resolved = EpubPathValidator.resolveRelativePath(navPath, href)
            val key = EpubPathValidator.normalizedCollisionKey(resolved)
            out.putIfAbsent(key, label)
        }
    }

    private fun extractNcxLabels(ncxDoc: Document, ncxPath: String, out: MutableMap<String, String>) {
        val root = ncxDoc.documentElement ?: return
        for (navPoint in elementsByLocalName(root, "navpoint")) {
            val labelEl = directChildByLocalName(navPoint, "navlabel")
            val textEl = labelEl?.let { directChildByLocalName(it, "text") }
            val contentEl = directChildByLocalName(navPoint, "content")
            val label = collapseWhitespace(textEl?.textContent.orEmpty())
            val src = contentEl?.getAttribute("src")?.trim().orEmpty()
            if (label.isEmpty() || src.isEmpty()) continue
            val resolved = EpubPathValidator.resolveRelativePath(ncxPath, src)
            val key = EpubPathValidator.normalizedCollisionKey(resolved)
            out.putIfAbsent(key, label)
        }
    }

    private fun extractOpfPath(containerDoc: Document): String {
        val root = containerDoc.documentElement
        if (root == null || localName(root) != "container") {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MALFORMED_XML, "Expected <container> root", CONTAINER_PATH),
            )
        }
        val rootfiles = elementsByLocalName(root, "rootfile")
        val chosen = rootfiles.firstOrNull {
            it.getAttribute("media-type").equals(OPF_MEDIA_TYPE, ignoreCase = true)
        } ?: rootfiles.firstOrNull()
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MISSING_OPF, "No <rootfile> in $CONTAINER_PATH", CONTAINER_PATH),
            )
        val fullPath = chosen.getAttribute("full-path").trim()
        if (fullPath.isEmpty()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MISSING_OPF, "Empty rootfile full-path", CONTAINER_PATH),
            )
        }
        return EpubPathValidator.validateEntryPath(fullPath)
    }

    internal fun readBounded(zip: ZipFile, entry: ZipEntry, entryPath: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        zip.getInputStream(entry).use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > config.maxSingleTextEntryBytes) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
                            "XML/XHTML entry exceeds limit (${config.maxSingleTextEntryBytes} bytes)",
                            entryPath,
                        ),
                    )
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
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

    private fun firstChildText(parent: Element, targetLocalName: String): String? =
        elementsByLocalName(parent, targetLocalName)
            .mapNotNull { collapseWhitespace(it.textContent.orEmpty()).ifEmpty { null } }
            .firstOrNull()

    private fun collapseWhitespace(text: String): String =
        text.replace(WHITESPACE_RUN, " ").trim()

    companion object {
        private const val CONTAINER_PATH = "META-INF/container.xml"
        private const val OPF_MEDIA_TYPE = "application/oebps-package+xml"
        private const val NCX_MEDIA_TYPE = "application/x-dtbncx+xml"
        private val WHITESPACE_RUN = Regex("\\s+")
    }
}
