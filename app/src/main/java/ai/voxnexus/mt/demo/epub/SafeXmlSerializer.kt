package ai.voxnexus.mt.demo.epub

import org.w3c.dom.Document
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import javax.xml.XMLConstants
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Hardened DOM-to-UTF-8 serializer for Stage 4 EPUB XHTML, OPF, and TOC reconstruction.
 * Disables external DTD/stylesheet access and enforces [EpubSafetyConfig.maxSingleTextEntryBytes].
 */
internal object SafeXmlSerializer {
    fun serialize(doc: Document, entryPath: String, maxBytes: Long): ByteArray {
        val factory = TransformerFactory.newInstance().apply {
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
            runCatching { setAttribute("http://javax.xml.XMLConstants/property/accessExternalStylesheet", "") }
        }
        val transformer = factory.newTransformer().apply {
            setOutputProperty(OutputKeys.METHOD, "xml")
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        }
        val out = ByteArrayOutputStream()
        try {
            out.writer(StandardCharsets.UTF_8).use { writer ->
                transformer.transform(DOMSource(doc), StreamResult(writer))
                writer.flush()
            }
        } catch (e: Exception) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Failed serializing XML for $entryPath: ${e.message?.take(120) ?: e.javaClass.simpleName}",
                    entryPath,
                ),
                e,
            )
        }
        val bytes = out.toByteArray()
        if (bytes.size.toLong() > maxBytes) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
                    "Reconstructed XML entry exceeds limit ($maxBytes bytes)",
                    entryPath,
                ),
            )
        }
        return bytes
    }
}
