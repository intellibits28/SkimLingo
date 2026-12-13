package ai.voxnexus.mt.demo.epub

import org.w3c.dom.Document
import org.xml.sax.EntityResolver
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Hardened XML parser for Stage 1 EPUB metadata files (`META-INF/container.xml`, `.opf`).
 * Blocks XXE, entity expansion, and external DTD resolution on both OpenJDK and Android runtimes.
 */
internal object SafeXmlParser {
    private val FORBIDDEN_PROLOGUE_TOKEN = Regex("<!\\s*(ENTITY|DOCTYPE)\\b", RegexOption.IGNORE_CASE)

    fun parse(bytes: ByteArray, entryPath: String): Document {
        val prologueText = String(bytes, StandardCharsets.UTF_8)
        if (FORBIDDEN_PROLOGUE_TOKEN.containsMatchIn(prologueText)) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.UNSAFE_XML,
                    "XML entity or DOCTYPE declarations are disallowed in EPUB package XML",
                    entryPath,
                ),
            )
        }

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            isExpandEntityReferences = false
            runCatching { isXIncludeAware = false }
            setOptionalFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setOptionalFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setOptionalFeature("http://xml.org/sax/features/external-general-entities", false)
            setOptionalFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setOptionalFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            setOptionalAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
            setOptionalAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
        }

        return try {
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver(
                    EntityResolver { _, _ ->
                        throw SecurityException("External XML entity resolution is disabled")
                    },
                )
                setErrorHandler(
                    object : ErrorHandler {
                        override fun warning(exception: SAXParseException) {}
                        override fun error(exception: SAXParseException) {
                            throw exception
                        }
                        override fun fatalError(exception: SAXParseException) {
                            throw exception
                        }
                    },
                )
            }
            ByteArrayInputStream(bytes).use { stream -> builder.parse(stream) }
        } catch (e: EpubValidationException) {
            throw e
        } catch (e: SecurityException) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.UNSAFE_XML, "Blocked unsafe XML entity access", entryPath),
                e,
            )
        } catch (e: Exception) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.MALFORMED_XML,
                    "Malformed XML in $entryPath: ${e.message?.take(120) ?: e.javaClass.simpleName}",
                    entryPath,
                ),
                e,
            )
        }
    }

    private fun DocumentBuilderFactory.setOptionalFeature(name: String, value: Boolean) {
        runCatching { setFeature(name, value) }
    }

    private fun DocumentBuilderFactory.setOptionalAttribute(name: String, value: Any) {
        runCatching { setAttribute(name, value) }
    }
}
