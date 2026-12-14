package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class EpubM4ExportPolishTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun relativizePathResolvesFlatSiblingAndNestedChapterPaths() {
        assertEquals(
            "../fonts/NotoSansMyanmar-Regular.otf",
            EpubPathValidator.relativizePath("OEBPS/text/ch1.xhtml", "OEBPS/fonts/NotoSansMyanmar-Regular.otf"),
        )
        assertEquals(
            "fonts/NotoSansMyanmar-Regular.otf",
            EpubPathValidator.relativizePath("OEBPS/ch0.xhtml", "OEBPS/fonts/NotoSansMyanmar-Regular.otf"),
        )
        assertEquals(
            "fonts/NotoSansMyanmar-Regular.otf",
            EpubPathValidator.relativizePath("ch0.xhtml", "fonts/NotoSansMyanmar-Regular.otf"),
        )
        assertEquals(
            "../../fonts/NotoSansMyanmar-Regular.otf",
            EpubPathValidator.relativizePath("OEBPS/text/part1/ch1.xhtml", "OEBPS/fonts/NotoSansMyanmar-Regular.otf"),
        )
    }

    @Test
    fun bundledBurmeseFontAssetExistsAndHasValidOpenTypeHeader() {
        val fontFile = resolveAssetFontFile()
        assertTrue("Expected bundled NotoSansMyanmar-Regular.otf at ${fontFile.path}", fontFile.isFile)
        val bytes = fontFile.readBytes()
        assertTrue("Font must not be empty", bytes.size > 10_000)
        assertEquals('O'.code.toByte(), bytes[0])
        assertEquals('T'.code.toByte(), bytes[1])
        assertEquals('T'.code.toByte(), bytes[2])
        assertEquals('O'.code.toByte(), bytes[3])
    }

    @Test
    fun burmeseTargetEmbedsFontManifestCssRelativePathsAndAutoTranslatedHeadingsInBilingualAndTranslationOnlyModes() {
        val fontBytes = resolveAssetFontFile().readBytes()
        val embeddedFont = EmbeddedEpubFont(bytes = fontBytes)
        val sourceEpub = buildMultiDepthEpub()
        val extracted = EpubInputAdapter().extract(sourceEpub, SourceRevision("rev:m4:1"), DocumentId("doc:m4:1"))
            as EpubExtractionResult.Success

        val ch0Heading = extracted.document.blocks.first {
            it.structure.parentKey == "OEBPS/ch0.xhtml" && it.kind == ContentKind.HEADING
        }
        val ch1Heading = extracted.document.blocks.first {
            it.structure.parentKey == "OEBPS/text/ch1.xhtml" && it.kind == ContentKind.HEADING
        }
        val ch1Body = extracted.document.blocks.first {
            it.structure.parentKey == "OEBPS/text/ch1.xhtml" && it.kind != ContentKind.HEADING
        }

        val myTitle0 = "\u1014\u102D\u1012\u102B\u1014\u103A\u1038"
        val myTitle1 = "\u1021\u1001\u1014\u103A\u1038 \u1041"
        val myBody1 = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C XEM1X \u1000\u1019\u1039\u1018\u102C XEMEND1X\u104B"
        val pair = LanguagePair("en", "my")
        val records = listOf(
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = ch0Heading.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = ch0Heading.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = myTitle0,
            ),
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = ch1Heading.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = ch1Heading.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "$myTitle1 XEM1X extra XEMEND1X",
            ),
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = ch1Body.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = ch1Body.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = myBody1,
            ),
        )

        val adapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L })

        val bilingualOut = File(tempFolder.root, "out/book_my_bilingual.epub")
        val bilingualResult = adapter.export(
            sourceArchiveFile = sourceEpub,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = records,
            outputFile = bilingualOut,
            options = EpubExportOptions(
                mode = EpubOutputMode.BILINGUAL,
                targetLanguageTag = "my",
                embeddedFont = embeddedFont,
            ),
        ) as EpubExportResult.Success

        assertEquals("OEBPS/fonts/NotoSansMyanmar-Regular.otf", bilingualResult.stats.embeddedFontPath)
        assertTrue(
            (EpubArchiveValidator().validate(bilingualOut) as EpubArchiveValidator.ValidationOutcome.Valid)
                .warnings.isEmpty(),
        )

        ZipFile(bilingualOut).use { zip ->
            val fontEntry = zip.getEntry("OEBPS/fonts/NotoSansMyanmar-Regular.otf")
            assertNotNull(fontEntry)
            assertArrayEquals(fontBytes, zip.getInputStream(fontEntry).readBytes())

            val opfText = String(zip.getInputStream(zip.getEntry("OEBPS/package.opf")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(opfText.contains("href=\"fonts/NotoSansMyanmar-Regular.otf\""))
            assertTrue(opfText.contains("media-type=\"font/otf\""))
            assertTrue(opfText.contains("(\u1019\u103C\u1014\u103A\u1019\u102C\u1018\u102C\u101E\u102C\u1015\u103C\u1014\u103A)"))

            val ch0Text = String(zip.getInputStream(zip.getEntry("OEBPS/ch0.xhtml")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(ch0Text.contains("@font-face"))
            assertTrue(ch0Text.contains("url('fonts/NotoSansMyanmar-Regular.otf') format('opentype')"))
            assertTrue(ch0Text.contains("font-family: 'Noto Sans Myanmar'"))
            assertTrue(ch0Text.contains("<title>Intro \u2014 $myTitle0</title>"))

            val ch1Text = String(zip.getInputStream(zip.getEntry("OEBPS/text/ch1.xhtml")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(ch1Text.contains("url('../fonts/NotoSansMyanmar-Regular.otf') format('opentype')"))
            assertTrue(ch1Text.contains("<title>Chapter One \u2014 $myTitle1 extra</title>"))

            val ncxText = String(zip.getInputStream(zip.getEntry("OEBPS/toc.ncx")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(ncxText.contains("Intro \u2014 $myTitle0"))
            assertTrue(ncxText.contains("Chapter One \u2014 $myTitle1 extra"))

            val navText = String(zip.getInputStream(zip.getEntry("OEBPS/nav.xhtml")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(navText.contains("Intro \u2014 $myTitle0"))
            assertTrue(navText.contains("Chapter One \u2014 $myTitle1 extra"))
        }

        val trOnlyOut = File(tempFolder.root, "out/book_my.epub")
        val trOnlyResult = adapter.export(
            sourceArchiveFile = sourceEpub,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = records,
            outputFile = trOnlyOut,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                targetLanguageTag = "my",
                embeddedFont = embeddedFont,
            ),
        ) as EpubExportResult.Success

        assertEquals("OEBPS/fonts/NotoSansMyanmar-Regular.otf", trOnlyResult.stats.embeddedFontPath)
        assertTrue(
            (EpubArchiveValidator().validate(trOnlyOut) as EpubArchiveValidator.ValidationOutcome.Valid)
                .warnings.isEmpty(),
        )

        ZipFile(trOnlyOut).use { zip ->
            val ch1Text = String(zip.getInputStream(zip.getEntry("OEBPS/text/ch1.xhtml")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(ch1Text.contains("lang=\"my\""))
            assertTrue(ch1Text.contains("url('../fonts/NotoSansMyanmar-Regular.otf') format('opentype')"))
            assertTrue(ch1Text.contains("body, p, h1"))
            assertTrue(ch1Text.contains("<title>$myTitle1 extra</title>"))

            val ncxText = String(zip.getInputStream(zip.getEntry("OEBPS/toc.ncx")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(ncxText.contains("<text>$myTitle0</text>"))
            assertTrue(ncxText.contains("<text>$myTitle1 extra</text>"))
            assertFalse(ncxText.contains("XEM1X"))
        }
    }

    @Test
    fun nonBurmeseTargetOmitsFontBinaryManifestItemAndFontFaceCssAndUpdatesEnglishOpfTitle() {
        val fontBytes = resolveAssetFontFile().readBytes()
        val sourceEpub = buildMultiDepthEpub(sourceLanguage = "zh")
        val extracted = EpubInputAdapter().extract(sourceEpub, SourceRevision("rev:m4:2"), DocumentId("doc:m4:2"))
            as EpubExtractionResult.Success

        val firstBlock = extracted.document.blocks.first()
        val records = listOf(
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = firstBlock.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = firstBlock.sourceHash,
                pair = LanguagePair("zh", "en"),
                status = BlockStatus.COMPLETED,
                translatedText = "Introduction",
            ),
        )

        val outFile = File(tempFolder.root, "out/book_en.epub")
        val result = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
            sourceArchiveFile = sourceEpub,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = records,
            outputFile = outFile,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                targetLanguageTag = "en",
                // Even if caller passes a font payload, non-Burmese exports must NOT embed it.
                embeddedFont = EmbeddedEpubFont(bytes = fontBytes),
            ),
        ) as EpubExportResult.Success

        assertNull(result.stats.embeddedFontPath)
        assertTrue(
            (EpubArchiveValidator().validate(outFile) as EpubArchiveValidator.ValidationOutcome.Valid)
                .warnings.isEmpty(),
        )

        ZipFile(outFile).use { zip ->
            assertNull(zip.getEntry("OEBPS/fonts/NotoSansMyanmar-Regular.otf"))
            val opfText = String(zip.getInputStream(zip.getEntry("OEBPS/package.opf")).readBytes(), StandardCharsets.UTF_8)
            assertFalse(opfText.contains("NotoSansMyanmar"))
            assertTrue(opfText.contains(">en<"))
            assertTrue(opfText.contains("<dc:title>Multi Depth Sample (English translation)</dc:title>"))

            val ch0Text = String(zip.getInputStream(zip.getEntry("OEBPS/ch0.xhtml")).readBytes(), StandardCharsets.UTF_8)
            assertFalse(ch0Text.contains("@font-face"))
            assertFalse(ch0Text.contains("Noto Sans Myanmar"))
        }
    }

    @Test
    fun fontPathCollisionSelectsUniqueNonCollidingHrefAndOpfTitleSuffixIsIdempotent() {
        val fontBytes = resolveAssetFontFile().readBytes()
        val collidingEpub = buildMultiDepthEpub(
            includeExistingFontCollision = true,
            bookTitle = "Already Tagged (\u1019\u103C\u1014\u103A\u1019\u102C\u1018\u102C\u101E\u102C\u1015\u103C\u1014\u103A)",
        )
        val extracted = EpubInputAdapter().extract(collidingEpub, SourceRevision("rev:m4:3"), DocumentId("doc:m4:3"))
            as EpubExtractionResult.Success

        val firstBlock = extracted.document.blocks.first()
        val records = listOf(
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = firstBlock.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = firstBlock.sourceHash,
                pair = LanguagePair("en", "my"),
                status = BlockStatus.COMPLETED,
                translatedText = "\u1014\u102D\u1012\u102B\u1014\u103A\u1038",
            ),
        )

        val outFile = File(tempFolder.root, "out/collision_my.epub")
        val result = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
            sourceArchiveFile = collidingEpub,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = records,
            outputFile = outFile,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                targetLanguageTag = "my",
                embeddedFont = EmbeddedEpubFont(bytes = fontBytes),
            ),
        ) as EpubExportResult.Success

        assertEquals("OEBPS/fonts/skimlingo_NotoSansMyanmar-Regular.otf", result.stats.embeddedFontPath)
        assertTrue(
            (EpubArchiveValidator().validate(outFile) as EpubArchiveValidator.ValidationOutcome.Valid)
                .warnings.isEmpty(),
        )

        ZipFile(outFile).use { zip ->
            assertNotNull(zip.getEntry("OEBPS/fonts/NotoSansMyanmar-Regular.otf"))
            assertNotNull(zip.getEntry("OEBPS/fonts/skimlingo_NotoSansMyanmar-Regular.otf"))
            val opfText = String(zip.getInputStream(zip.getEntry("OEBPS/package.opf")).readBytes(), StandardCharsets.UTF_8)
            val suffix = "(\u1019\u103C\u1014\u103A\u1019\u102C\u1018\u102C\u101E\u102C\u1015\u103C\u1014\u103A)"
            assertEquals(1, opfText.split(suffix).size - 1)
        }
    }

    private fun resolveAssetFontFile(): File {
        val candidates = listOf(
            File("app/src/main/assets/fonts/epub/NotoSansMyanmar-Regular.otf"),
            File("src/main/assets/fonts/epub/NotoSansMyanmar-Regular.otf"),
        )
        return candidates.firstOrNull { it.isFile } ?: candidates.first()
    }

    private fun buildMultiDepthEpub(
        sourceLanguage: String = "en",
        bookTitle: String = "Multi Depth Sample",
        includeExistingFontCollision: Boolean = false,
    ): File {
        val file = File(tempFolder.root, "m4_${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { zos ->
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
            val collisionManifest = if (includeExistingFontCollision) {
                "<item id=\"existing-font\" href=\"fonts/NotoSansMyanmar-Regular.otf\" media-type=\"font/otf\"/>"
            } else {
                ""
            }
            writeDeflated(
                zos,
                "OEBPS/package.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>$bookTitle</dc:title>
                    <dc:language>$sourceLanguage</dc:language>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="ch0" href="ch0.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    $collisionManifest
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch0"/>
                    <itemref idref="ch1"/>
                  </spine>
                </package>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><a href="ch0.xhtml">Intro</a></li>
                        <li><a href="text/ch1.xhtml">Chapter One</a></li>
                      </ol>
                    </nav>
                  </body>
                </html>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/toc.ncx",
                """<?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np0"><navLabel><text>Intro</text></navLabel><content src="ch0.xhtml"/></navPoint>
                    <navPoint id="np1"><navLabel><text>Chapter One</text></navLabel><content src="text/ch1.xhtml"/></navPoint>
                  </navMap>
                </ncx>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/ch0.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>Intro</title></head>
                  <body>
                    <h1>Intro</h1>
                  </body>
                </html>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/text/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>Chapter One</title></head>
                  <body>
                    <h1>Chapter One</h1>
                    <p>Hello <em>world</em>.</p>
                  </body>
                </html>""".trimIndent(),
            )
            if (includeExistingFontCollision) {
                zos.putNextEntry(ZipEntry("OEBPS/fonts/NotoSansMyanmar-Regular.otf").apply { method = ZipEntry.DEFLATED })
                zos.write(byteArrayOf(0, 1, 2, 3))
                zos.closeEntry()
            }
        }
        return file
    }

    private fun writeDeflated(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path).apply { method = ZipEntry.DEFLATED })
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }
}
