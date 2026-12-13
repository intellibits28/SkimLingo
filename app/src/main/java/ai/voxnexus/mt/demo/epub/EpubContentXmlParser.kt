package ai.voxnexus.mt.demo.epub

import org.w3c.dom.Document
import java.nio.charset.StandardCharsets

/**
 * Hardened XML parser for EPUB content and navigation documents (`nav.xhtml`, `toc.ncx`, chapter XHTML).
 *
 * - Always rejects `<!ENTITY` declarations (blocks XXE, parameter entities, and entity-expansion bombs).
 * - Permits ONLY benign, subset-free EPUB 3 HTML5 (`<!DOCTYPE html>`) and standard EPUB 2 W3C XHTML /
 *   NISO NCX PUBLIC DOCTYPE declarations by stripping them in memory without network/DTD resolution,
 *   then delegates strict parsing to [SafeXmlParser].
 * - Rejects any arbitrary or `SYSTEM`-only `<!DOCTYPE` or internal subset `[...]` as [EpubValidationErrorCode.UNSAFE_XML].
 */
internal object EpubContentXmlParser {
    private val ENTITY_DECL = Regex("<!\\s*ENTITY\\b", RegexOption.IGNORE_CASE)
    private val BENIGN_HTML5_DOCTYPE = Regex("<!DOCTYPE\\s+html\\s*>", RegexOption.IGNORE_CASE)
    private val BENIGN_XHTML_PUBLIC_DOCTYPE = Regex(
        "<!DOCTYPE\\s+html\\s+PUBLIC\\s+\"-//W3C//DTD\\s+XHTML[^\"]*\"(?:\\s+\"https?://www\\.w3\\.org/[^\"]*\")?\\s*>",
        RegexOption.IGNORE_CASE,
    )
    private val BENIGN_NCX_PUBLIC_DOCTYPE = Regex(
        "<!DOCTYPE\\s+ncx\\s+PUBLIC\\s+\"-//NISO//DTD\\s+ncx[^\"]*\"(?:\\s+\"https?://www\\.daisy\\.org/[^\"]*\")?\\s*>",
        RegexOption.IGNORE_CASE,
    )

    private val SAFE_HTML_ENTITIES = mapOf(
        "&nbsp;" to "&#160;",
        "&mdash;" to "&#8212;",
        "&ndash;" to "&#8211;",
        "&hellip;" to "&#8230;",
        "&lsquo;" to "&#8216;",
        "&rsquo;" to "&#8217;",
        "&ldquo;" to "&#8220;",
        "&rdquo;" to "&#8221;",
        "&copy;" to "&#169;",
        "&times;" to "&#215;",
    )

    fun parse(bytes: ByteArray, entryPath: String): Document {
        val raw = String(bytes, StandardCharsets.UTF_8)
        if (ENTITY_DECL.containsMatchIn(raw)) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.UNSAFE_XML,
                    "XML entity declarations are disallowed in EPUB content documents",
                    entryPath,
                ),
            )
        }

        var sanitized = raw
            .replace(BENIGN_HTML5_DOCTYPE, "")
            .replace(BENIGN_XHTML_PUBLIC_DOCTYPE, "")
            .replace(BENIGN_NCX_PUBLIC_DOCTYPE, "")

        for ((named, numeric) in SAFE_HTML_ENTITIES) {
            if (named in sanitized) {
                sanitized = sanitized.replace(named, numeric)
            }
        }

        return SafeXmlParser.parse(sanitized.toByteArray(StandardCharsets.UTF_8), entryPath)
    }
}
