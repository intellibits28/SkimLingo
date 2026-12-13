package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.SourceRevision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubInputAdapterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsEpub3WithNavLabelsAndFollowsSpineOrderNotFilenameOrder() {
        val epub = writeZip("epub3_spine.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            addDeflated(
                "OEBPS/package.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Spine Test Book</dc:title>
                    <dc:creator>Test Author</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ch_a" href="text/a_chapter2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch_z" href="text/z_intro.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch_z"/>
                    <itemref idref="ch_a"/>
                  </spine>
                </package>""".trimIndent(),
            )
            addDeflated(
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><a href="text/z_intro.xhtml#top">Introduction</a></li>
                        <li><a href="text/a_chapter2.xhtml">Second   Chapter</a></li>
                      </ol>
                    </nav>
                  </body>
                </html>""".trimIndent(),
            )
            addDeflated(
                "OEBPS/text/z_intro.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>
                    <h1>Intro Heading</h1>
                    <p>Intro <em>text</em> here.</p>
                  </body>
                </html>""".trimIndent(),
            )
            addDeflated(
                "OEBPS/text/a_chapter2.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>
                    <p>Second chapter body.</p>
                  </body>
                </html>""".trimIndent(),
            )
        }

        val adapter = EpubInputAdapter()
        val first = adapter.extract(epub, SourceRevision("epub-v1:1:abc"), DocumentId("epub:1"))
        val second = adapter.extract(epub, SourceRevision("epub-v1:1:abc"), DocumentId("epub:1"))

        assertTrue(first is EpubExtractionResult.Success)
        val success = first as EpubExtractionResult.Success
        val doc = success.document

        assertEquals("epub", doc.sourceFormat)
        assertEquals("Spine Test Book", doc.metadata?.title)
        assertEquals("Test Author", doc.metadata?.author)
        assertEquals("en", doc.metadata?.declaredLanguage)
        assertEquals(
            listOf("OEBPS/text/z_intro.xhtml", "OEBPS/text/a_chapter2.xhtml"),
            doc.metadata?.sections?.map { it.key },
        )
        assertEquals(
            listOf("Introduction", "Second Chapter"),
            doc.metadata?.sections?.map { it.label },
        )

        assertEquals(listOf(0, 1, 2), doc.blocks.map { it.order })
        assertEquals(listOf(ContentKind.HEADING, ContentKind.PARAGRAPH, ContentKind.PARAGRAPH), doc.blocks.map { it.kind })
        assertEquals(
            listOf("Intro Heading", "Intro XEM1X text XEMEND1X here.", "Second chapter body."),
            doc.blocks.map { it.sourceText },
        )
        assertEquals(listOf("XEM1X", "XEMEND1X"), doc.blocks[1].expectedPlaceholders)
        assertTrue(InlineMarkupPolicy.verifyExactOncePlaceholders(doc.blocks[1].sourceText, doc.blocks[1].expectedPlaceholders))
        assertEquals("OEBPS/text/z_intro.xhtml", doc.blocks[0].structure.parentKey)
        assertEquals(0, doc.blocks[0].structure.ordinalWithinParent)
        assertEquals(1, doc.blocks[1].structure.ordinalWithinParent)
        assertEquals(0, doc.blocks[2].structure.ordinalWithinParent)

        // Repeat extraction yields identical structural BlockIds and sourceHashes.
        val repeat = (second as EpubExtractionResult.Success).document
        assertEquals(doc.blocks.map { it.id }, repeat.blocks.map { it.id })
        assertEquals(doc.blocks.map { it.sourceHash }, repeat.blocks.map { it.sourceHash })
    }

    @Test
    fun extractsEpub2WithNcxChapterLabelsAndBenignNcxDoctype() {
        val epub = writeZip("epub2_ncx.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            addDeflated(
                "content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="2.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>EPUB 2 Classic</dc:title>
                    <dc:language>my</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                  </spine>
                </package>""".trimIndent(),
            )
            addDeflated(
                "toc.ncx",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" "http://www.daisy.org/z3986/2005/ncx-2005-1.dtd">
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np1" playOrder="1">
                      <navLabel><text>Chapter One NCX</text></navLabel>
                      <content src="ch1.xhtml#sec1"/>
                    </navPoint>
                  </navMap>
                </ncx>""".trimIndent(),
            )
            addDeflated(
                "ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body><p>Old format paragraph.</p></body>
                </html>""".trimIndent(),
            )
        }

        val result = EpubInputAdapter().extract(epub, SourceRevision("epub-v1:2:def"), DocumentId("epub:2"))
        assertTrue(result is EpubExtractionResult.Success)
        val doc = (result as EpubExtractionResult.Success).document
        assertEquals("Chapter One NCX", doc.metadata?.sections?.single()?.label)
        assertEquals("Old format paragraph.", doc.blocks.single().sourceText)
    }

    @Test
    fun handlesEmptyOrSvgOnlyChaptersWithoutFailing() {
        val epub = writeZip("svg_only.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            addDeflated(
                "content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Cover Only</dc:title></metadata>
                  <manifest><item id="cover" href="cover.xhtml" media-type="application/xhtml+xml"/></manifest>
                  <spine><itemref idref="cover"/></spine>
                </package>""".trimIndent(),
            )
            addDeflated(
                "cover.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body><svg xmlns="http://www.w3.org/2000/svg"><image href="cover.jpg"/></svg></body>
                </html>""".trimIndent(),
            )
        }

        val result = EpubInputAdapter().extract(epub, SourceRevision("epub-v1:3:ghi"), DocumentId("epub:3"))
        assertTrue(result is EpubExtractionResult.Success)
        assertTrue((result as EpubExtractionResult.Success).document.blocks.isEmpty())
    }

    @Test
    fun rejectsUnsafeOrMalformedTocAndChapterXhtml() {
        val unsafeNav = writeZip("unsafe_nav.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            addDeflated(
                "content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Bad Nav</dc:title></metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>""".trimIndent(),
            )
            addDeflated(
                "nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <html xmlns="http://www.w3.org/1999/xhtml"><body>&xxe;</body></html>""".trimIndent(),
            )
            addDeflated("ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Ok</p></body></html>")
        }

        val navResult = EpubInputAdapter().extract(unsafeNav, SourceRevision("r"), DocumentId("d"))
        assertTrue(navResult is EpubExtractionResult.Failure)
        assertEquals(EpubValidationErrorCode.UNSAFE_XML, (navResult as EpubExtractionResult.Failure).issue.code)

        val malformedChapter = writeZip("bad_ch.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            addDeflated(
                "content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Bad Ch</dc:title></metadata>
                  <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>""".trimIndent(),
            )
            addDeflated("ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Unclosed")
        }

        val chResult = EpubInputAdapter().extract(malformedChapter, SourceRevision("r"), DocumentId("d"))
        assertTrue(chResult is EpubExtractionResult.Failure)
        assertEquals(EpubValidationErrorCode.MALFORMED_XML, (chResult as EpubExtractionResult.Failure).issue.code)
    }

    @Test
    fun stage2EpubPackageHasZeroEngineTextAdapterOrUiDependencies() {
        val stage2Classes = listOf(
            EpubContentXmlParser::class.java,
            EpubPackageParser::class.java,
            EpubManifestItem::class.java,
            EpubSpineChapter::class.java,
            EpubPackageModel::class.java,
            XhtmlBlockExtractor::class.java,
            InlinePlaceholderMeta::class.java,
            ExtractedXhtmlBlock::class.java,
            EpubBlockReconstructionMeta::class.java,
            EpubExtractionMetadata::class.java,
            EpubExtractionResult::class.java,
            EpubInputAdapter::class.java,
        )
        val forbiddenPrefixes = listOf(
            "ai.voxnexus.mt.demo.engine.",
            "ai.voxnexus.mt.demo.document.text.",
            "ai.voxnexus.mt.demo.ui.",
            "androidx.room.",
            "androidx.work.",
        )

        stage2Classes.forEach { clazz ->
            clazz.declaredFields.forEach { field ->
                assertNoForbiddenType(field.genericType, forbiddenPrefixes, "${clazz.simpleName}.${field.name}")
            }
            clazz.declaredMethods.forEach { method ->
                assertNoForbiddenType(method.genericReturnType, forbiddenPrefixes, "${clazz.simpleName}.${method.name}()")
                method.genericParameterTypes.forEach { param ->
                    assertNoForbiddenType(param, forbiddenPrefixes, "${clazz.simpleName}.${method.name}(param)")
                }
            }
        }
    }

    private fun writeZip(fileName: String, build: ZipBuilder.() -> Unit): File {
        val outFile = tempFolder.newFile(fileName)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos -> ZipBuilder(zos).build() }
        outFile.writeBytes(baos.toByteArray())
        return outFile
    }

    private class ZipBuilder(private val zos: ZipOutputStream) {
        fun addStored(path: String, bytes: ByteArray) {
            val crc = CRC32().apply { update(bytes) }.value
            val entry = ZipEntry(path).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = bytes.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(entry)
            zos.write(bytes)
            zos.closeEntry()
        }

        fun addDeflated(path: String, text: String) {
            zos.putNextEntry(ZipEntry(path))
            zos.write(text.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
    }

    private fun assertNoForbiddenType(type: Type, forbiddenPrefixes: List<String>, location: String) {
        when (type) {
            is Class<*> -> {
                val name = type.name
                assertTrue(
                    "$location must not reference forbidden type $name",
                    forbiddenPrefixes.none { name.startsWith(it) },
                )
            }
            is ParameterizedType -> {
                assertNoForbiddenType(type.rawType, forbiddenPrefixes, location)
                type.actualTypeArguments.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
            is WildcardType -> {
                type.upperBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
                type.lowerBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
        }
    }
}
