package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.EpubArchiveSafetyLimits
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class XhtmlChapterReconstructorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun bilingualReconstructionPreservesOriginalsStripsSiblingIdsAndKeepsListTableStructure() {
        val chapterXhtml = """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <head><title>Ch 1</title></head>
          <body>
            <h1 id="h1-main">Chapter Title</h1>
            <p id="p1" class="lead">Hello &amp; welcome <em id="em1">friend</em>.</p>
            <ol>
              <li id="li1">First item</li>
            </ol>
            <table>
              <tr><th id="th1">Header</th><td id="td1">Cell &lt;data&gt;</td></tr>
            </table>
            <blockquote>Direct lead<p>Quoted paragraph</p></blockquote>
            <svg xmlns="http://www.w3.org/2000/svg"><text>KEEP_SVG</text></svg>
          </body>
        </html>""".trimIndent()

        val (doc, meta, chapterBytes) = extractSingleChapter(chapterXhtml)
        val pair = LanguagePair("en", "my")
        val translations = listOf(
            "အခန်း ခေါင်းစဉ်",
            "မင်္ဂလာပါ & ကြိုဆိုပါတယ် XEM1X မိတ်ဆွေ XEMEND1X။",
            "ပထမ အချက်",
            "တိုက်ရိုက် ဦးဆောင်စာ",
            "ကိုးကား စာပိုဒ်",
        )
        val records = doc.blocks.mapIndexed { idx, block ->
            completedRecord(doc.id, block.id, doc.sourceRevision, block.sourceHash, pair, translations[idx])
        }.associateBy { it.blockId }

        val result = XhtmlChapterReconstructor.reconstruct(
            chapterBytes = chapterBytes,
            chapterPath = "OEBPS/ch1.xhtml",
            document = doc,
            chapterBlocks = doc.blocks,
            metaByBlockId = meta.blocksById,
            recordsByBlockId = records,
            options = EpubExportOptions(
                mode = EpubOutputMode.BILINGUAL,
                targetLanguageTag = "my",
            ),
            maxOutputBytes = EpubArchiveSafetyLimits.MAX_SINGLE_TEXT_ENTRY_BYTES,
        )

        val modifiedBytes = result.modifiedBytes
        assertNotNull(modifiedBytes)
        assertEquals(doc.blocks.size, result.appliedBlocks)
        assertEquals(0, result.plainFallbackBlocks)
        assertEquals(0, result.originalKeptBlocks)
        assertTrue(result.warnings.isEmpty())

        val parsed = EpubContentXmlParser.parse(modifiedBytes!!, "OEBPS/ch1.xhtml")
        val root = parsed.documentElement
        val styles = elementsByLocalName(root, "style")
        assertTrue(styles.any { it.getAttribute("data-skimlingo") == "bilingual" })

        val headings = elementsByLocalName(root, "h1")
        assertEquals(2, headings.size)
        assertEquals("h1-main", headings[0].getAttribute("id"))
        assertEquals("skimlingo-tr", headings[1].getAttribute("class"))
        assertEquals("my", headings[1].getAttribute("lang"))
        assertEquals("", headings[1].getAttribute("id"))

        val paragraphs = elementsByLocalName(root, "p")
        // Original p1 + translated p1 + original Quoted paragraph + translated Quoted paragraph
        assertEquals(4, paragraphs.size)
        assertEquals("p1", paragraphs[0].getAttribute("id"))
        assertEquals("lead skimlingo-tr", paragraphs[1].getAttribute("class"))
        assertEquals("", paragraphs[1].getAttribute("id"))
        val clonedEm = elementsByLocalName(paragraphs[1], "em").single()
        assertEquals("", clonedEm.getAttribute("id"))
        assertEquals("မိတ်ဆွေ", clonedEm.textContent.trim())

        // <li>, <th>, <td> keep exact count so list numbering & table columns stay valid
        val listItems = elementsByLocalName(root, "li")
        assertEquals(1, listItems.size)
        assertTrue(listItems[0].textContent.contains("First item"))
        assertTrue(listItems[0].textContent.contains("ပထမ အချက်"))

        assertEquals(1, elementsByLocalName(root, "th").size)
        assertEquals(1, elementsByLocalName(root, "td").size)
        assertEquals("Header", elementsByLocalName(root, "th").single().textContent.trim())
        assertEquals("Cell <data>", elementsByLocalName(root, "td").single().textContent.trim())

        // Untouched SVG preserved
        assertEquals("KEEP_SVG", elementsByLocalName(root, "svg").single().textContent.trim())
    }

    @Test
    fun translationOnlyPreservesAttributesAndIgnoredSubtrees() {
        val chapterXhtml = """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" lang="en" xml:lang="en">
          <body>
            <p id="p-keep">Visit <a id="fn-link" href="notes.xhtml#n1">Note 1</a>.<script type="text/javascript">keepJs();</script></p>
            <svg xmlns="http://www.w3.org/2000/svg"><text>DIAGRAM</text></svg>
          </body>
        </html>""".trimIndent()

        val (doc, meta, chapterBytes) = extractSingleChapter(chapterXhtml)
        val block = doc.blocks.single()
        val pair = LanguagePair("en", "my")
        val record = completedRecord(
            doc.id,
            block.id,
            doc.sourceRevision,
            block.sourceHash,
            pair,
            "ကြည့်ပါ XA1X မှတ်ချက် ၁ XAEND1X။",
        )

        val result = XhtmlChapterReconstructor.reconstruct(
            chapterBytes = chapterBytes,
            chapterPath = "OEBPS/ch1.xhtml",
            document = doc,
            chapterBlocks = doc.blocks,
            metaByBlockId = meta.blocksById,
            recordsByBlockId = mapOf(block.id to record),
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                targetLanguageTag = "my",
            ),
            maxOutputBytes = EpubArchiveSafetyLimits.MAX_SINGLE_TEXT_ENTRY_BYTES,
        )

        val bytes = result.modifiedBytes!!
        assertEquals(1, result.appliedBlocks)

        val parsed = EpubContentXmlParser.parse(bytes, "OEBPS/ch1.xhtml")
        val root = parsed.documentElement
        assertEquals("my", root.getAttribute("lang"))
        assertEquals("my", root.getAttribute("xml:lang"))

        val p = elementsByLocalName(root, "p").single()
        assertEquals("p-keep", p.getAttribute("id"))
        assertEquals("my", p.getAttribute("lang"))
        assertFalse(p.textContent.contains("Visit"))
        assertTrue(p.textContent.contains("ကြည့်ပါ"))

        val anchor = elementsByLocalName(p, "a").single()
        assertEquals("fn-link", anchor.getAttribute("id"))
        assertEquals("notes.xhtml#n1", anchor.getAttribute("href"))
        assertEquals("မှတ်ချက် ၁", anchor.textContent.trim())

        assertEquals("keepJs();", elementsByLocalName(p, "script").single().textContent.trim())
        assertEquals("DIAGRAM", elementsByLocalName(root, "svg").single().textContent.trim())
    }

    @Test
    fun placeholderMismatchPreservesLinksAndDegradesStylisticMarkupSafely() {
        val chapterXhtml = """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <body>
            <p>Read <a href="ref.xhtml">reference</a> now.</p>
            <p>Stylistic <em>emphasis</em> and <strong>bold</strong>.</p>
            <p>Inverted <em>first</em> <strong>second</strong>.</p>
          </body>
        </html>""".trimIndent()

        val (doc, meta, chapterBytes) = extractSingleChapter(chapterXhtml)
        val pair = LanguagePair("en", "my")
        val records = mapOf(
            // Missing XA1X/XAEND1X on <a> -> MUST preserve original, never silently drop link
            doc.blocks[0].id to completedRecord(
                doc.id,
                doc.blocks[0].id,
                doc.sourceRevision,
                doc.blocks[0].sourceHash,
                pair,
                "ယခု အညွှန်း ကို ဖတ်ပါ။",
            ),
            // Missing XEM1X/XEMEND1X stylistic-only -> plain-text fallback with remaining tokens stripped
            doc.blocks[1].id to completedRecord(
                doc.id,
                doc.blocks[1].id,
                doc.sourceRevision,
                doc.blocks[1].sourceHash,
                pair,
                "စတိုင် အလေးထား နှင့် XSTRONG1X စာလုံးမည်း XSTRONGEND1X။",
            ),
            // Crossed/inverted nesting of stylistic tokens -> degrades safely to plain text
            doc.blocks[2].id to completedRecord(
                doc.id,
                doc.blocks[2].id,
                doc.sourceRevision,
                doc.blocks[2].sourceHash,
                pair,
                "XEM1X XSTRONG1X ပြောင်းပြန် XEMEND1X XSTRONGEND1X",
            ),
        )

        val result = XhtmlChapterReconstructor.reconstruct(
            chapterBytes = chapterBytes,
            chapterPath = "OEBPS/ch1.xhtml",
            document = doc,
            chapterBlocks = doc.blocks,
            metaByBlockId = meta.blocksById,
            recordsByBlockId = records,
            options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY),
            maxOutputBytes = EpubArchiveSafetyLimits.MAX_SINGLE_TEXT_ENTRY_BYTES,
        )

        assertEquals(2, result.appliedBlocks)
        assertEquals(2, result.plainFallbackBlocks)
        assertEquals(1, result.originalKeptBlocks)
        assertEquals(
            listOf(
                EpubExportWarningCode.PLACEHOLDER_MISMATCH_ORIGINAL_KEPT,
                EpubExportWarningCode.INLINE_MARKUP_DROPPED_PLAIN_FALLBACK,
                EpubExportWarningCode.INLINE_MARKUP_DROPPED_PLAIN_FALLBACK,
            ),
            result.warnings.map { it.code },
        )

        val parsed = EpubContentXmlParser.parse(result.modifiedBytes!!, "OEBPS/ch1.xhtml")
        val paragraphs = elementsByLocalName(parsed.documentElement, "p")
        // Block 0 still has original <a> link intact
        val preservedAnchor = elementsByLocalName(paragraphs[0], "a").single()
        assertEquals("ref.xhtml", preservedAnchor.getAttribute("href"))
        assertEquals("reference", preservedAnchor.textContent.trim())
        // Blocks 1 & 2 degraded cleanly with zero raw placeholder tokens leaked
        assertEquals("စတိုင် အလေးထား နှင့် စာလုံးမည်း ။", paragraphs[1].textContent.trim())
        assertEquals("ပြောင်းပြန်", paragraphs[2].textContent.trim())
    }

    @Test
    fun restoresEmptyAnchorPlaceholderCleanly() {
        val chapterXhtml = """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml">
          <body>
            <p>Anchor <a id="bm1"/> marker.</p>
          </body>
        </html>""".trimIndent()

        val (doc, meta, chapterBytes) = extractSingleChapter(chapterXhtml)
        val block = doc.blocks.single()
        val pair = LanguagePair("en", "my")
        val record = completedRecord(
            doc.id,
            block.id,
            doc.sourceRevision,
            block.sourceHash,
            pair,
            "ကျောက်ဆူး XA1X အမှတ်အသား။",
        )

        val result = XhtmlChapterReconstructor.reconstruct(
            chapterBytes = chapterBytes,
            chapterPath = "OEBPS/ch1.xhtml",
            document = doc,
            chapterBlocks = doc.blocks,
            metaByBlockId = meta.blocksById,
            recordsByBlockId = mapOf(block.id to record),
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL),
            maxOutputBytes = EpubArchiveSafetyLimits.MAX_SINGLE_TEXT_ENTRY_BYTES,
        )

        val parsed = EpubContentXmlParser.parse(result.modifiedBytes!!, "OEBPS/ch1.xhtml")
        val paragraphs = elementsByLocalName(parsed.documentElement, "p")
        assertEquals(2, paragraphs.size)
        val origAnchor = elementsByLocalName(paragraphs[0], "a").single()
        val clonedAnchor = elementsByLocalName(paragraphs[1], "a").single()
        assertEquals("bm1", origAnchor.getAttribute("id"))
        assertEquals("", clonedAnchor.getAttribute("id"))
    }

    private fun extractSingleChapter(chapterXhtml: String): Triple<
        ai.voxnexus.mt.demo.document.TranslationDocument,
        EpubExtractionMetadata,
        ByteArray,
    > {
        val chapterBytes = chapterXhtml.toByteArray(StandardCharsets.UTF_8)
        val epubFile = File(tempFolder.root, "single_chapter_${System.nanoTime()}.epub")
        ZipOutputStream(epubFile.outputStream()).use { zos ->
            val mimetypeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            zos.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetypeBytes.size.toLong()
                    compressedSize = mimetypeBytes.size.toLong()
                    crc = CRC32().apply { update(mimetypeBytes) }.value
                },
            )
            zos.write(mimetypeBytes)
            zos.closeEntry()

            writeDeflated(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/package.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Book</dc:title><dc:language>en</dc:language></metadata>
                  <manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>""".trimIndent(),
            )
            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml").apply { method = ZipEntry.DEFLATED })
            zos.write(chapterBytes)
            zos.closeEntry()
        }

        val extracted = EpubInputAdapter().extract(epubFile, SourceRevision("rev:1"), DocumentId("doc:1"))
            as EpubExtractionResult.Success
        return Triple(extracted.document, extracted.reconstruction, chapterBytes)
    }

    private fun completedRecord(
        documentId: DocumentId,
        blockId: ai.voxnexus.mt.demo.document.BlockId,
        sourceRevision: SourceRevision,
        sourceHash: String,
        pair: LanguagePair,
        translatedText: String,
    ) = TranslationRecord(
        documentId = documentId,
        blockId = blockId,
        sourceRevision = sourceRevision,
        sourceHash = sourceHash,
        pair = pair,
        status = BlockStatus.COMPLETED,
        translatedText = translatedText,
    )

    private fun writeDeflated(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path).apply { method = ZipEntry.DEFLATED })
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }

    private fun elementsByLocalName(parent: Element, name: String): List<Element> {
        val nodes = parent.getElementsByTagNameNS("*", "*")
        val out = ArrayList<Element>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element && (node.localName ?: node.tagName.substringAfter(':')).equals(name, ignoreCase = true)) {
                out += node
            }
        }
        return out
    }
}
