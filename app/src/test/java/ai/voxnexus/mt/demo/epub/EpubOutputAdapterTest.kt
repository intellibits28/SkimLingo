package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class EpubOutputAdapterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportsValidBilingualEpubWithMimetypeFirstStoredPreservedResourcesAndOpfDualLanguage() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val cssBytes = "body { font-family: serif; }".toByteArray(StandardCharsets.UTF_8)
        val sourceEpub = buildSampleEpub(
            name = "source_bilingual.epub",
            mimetypeFirstAndStored = true,
            pngBytes = pngBytes,
            cssBytes = cssBytes,
        )

        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "workspaces"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream(sourceEpub::inputStream, "sample.epub") as EpubIntakeResult.Valid
        val extracted = EpubInputAdapter().extract(intake.workspace) as EpubExtractionResult.Success

        val pair = LanguagePair("en", "my")
        // Translate chapter 1 fully, leave chapter 2 partially untranslated/failed
        val ch1Blocks = extracted.document.blocks.filter { it.structure.parentKey == "OEBPS/text/ch1.xhtml" }
        val ch2Blocks = extracted.document.blocks.filter { it.structure.parentKey == "OEBPS/text/ch2.xhtml" }
        val records = mutableListOf<TranslationRecord>()
        records += TranslationRecord(
            documentId = extracted.document.id,
            blockId = ch1Blocks[0].id,
            sourceRevision = extracted.document.sourceRevision,
            sourceHash = ch1Blocks[0].sourceHash,
            pair = pair,
            status = BlockStatus.COMPLETED,
            translatedText = "အခန်း ၁",
        )
        records += TranslationRecord(
            documentId = extracted.document.id,
            blockId = ch1Blocks[1].id,
            sourceRevision = extracted.document.sourceRevision,
            sourceHash = ch1Blocks[1].sourceHash,
            pair = pair,
            status = BlockStatus.COMPLETED,
            translatedText = "မင်္ဂလာ XEM1X ကမ္ဘာ XEMEND1X။",
        )
        records += TranslationRecord(
            documentId = extracted.document.id,
            blockId = ch2Blocks[0].id,
            sourceRevision = extracted.document.sourceRevision,
            sourceHash = ch2Blocks[0].sourceHash,
            pair = pair,
            status = BlockStatus.FAILED,
            failure = TranslationFailure(TranslationFailureKind.INFERENCE_ERROR, retryable = true, detail = "boom"),
        )

        val exportedFile = File(tempFolder.root, "out/bilingual_out.epub")
        val adapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L })
        val outcome = adapter.export(
            workspace = intake.workspace,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = records,
            outputFile = exportedFile,
            options = EpubExportOptions(
                mode = EpubOutputMode.BILINGUAL,
                targetLanguageTag = "my",
                chapterTitleTranslations = mapOf(
                    "OEBPS/text/ch1.xhtml" to "အခန်း ၁",
                ),
            ),
        )

        assertTrue(outcome is EpubExportResult.Success)
        val success = outcome as EpubExportResult.Success
        assertEquals(EpubOutputMode.BILINGUAL, success.mode)
        assertEquals(2, success.stats.translatedBlocksApplied)
        assertEquals(1, success.stats.originalKeptBlocks)
        assertEquals(1, success.stats.chaptersModified)
        assertTrue(success.warnings.any { it.code == EpubExportWarningCode.BLOCK_UNTRANSLATED_ORIGINAL_KEPT })

        // Stage 1 validator accepts exported EPUB with ZERO warnings
        val validated = EpubArchiveValidator().validate(exportedFile) as EpubArchiveValidator.ValidationOutcome.Valid
        assertTrue(validated.warnings.isEmpty())

        // Raw ZIP order & mimetype STORED verification
        assertMimetypeIsFirstStoredAndUncompressed(exportedFile)

        // Binary asset, stylesheet, and untouched chapter 2 preserved byte-for-byte
        ZipFile(sourceEpub).use { srcZip ->
            ZipFile(exportedFile).use { outZip ->
                assertArrayEquals(pngBytes, outZip.getInputStream(outZip.getEntry("OEBPS/images/cover.png")).readBytes())
                assertArrayEquals(cssBytes, outZip.getInputStream(outZip.getEntry("OEBPS/styles/main.css")).readBytes())
                assertArrayEquals(
                    srcZip.getInputStream(srcZip.getEntry("OEBPS/text/ch2.xhtml")).readBytes(),
                    outZip.getInputStream(outZip.getEntry("OEBPS/text/ch2.xhtml")).readBytes(),
                )
                val opfText = String(
                    outZip.getInputStream(outZip.getEntry("OEBPS/package.opf")).readBytes(),
                    StandardCharsets.UTF_8,
                )
                assertTrue(opfText.contains(">en<"))
                assertTrue(opfText.contains(">my<"))
            }
        }

        val reExtracted = EpubInputAdapter().extract(exportedFile, SourceRevision("out:1"), DocumentId("doc:out"))
            as EpubExtractionResult.Success
        assertEquals("Chapter One — အခန်း ၁", reExtracted.document.metadata?.sections?.first()?.label)
    }

    @Test
    fun exportsTranslationOnlyRoundTripNormalizingNonStandardSourceMimetypeAndUpdatingTocAndOpf() {
        val pngBytes = byteArrayOf(1, 2, 3, 4)
        val cssBytes = "p { margin: 0; }".toByteArray(StandardCharsets.UTF_8)
        val nonStandardSource = buildSampleEpub(
            name = "nonstandard_source.epub",
            mimetypeFirstAndStored = false,
            pngBytes = pngBytes,
            cssBytes = cssBytes,
        )

        val extracted = EpubInputAdapter().extract(nonStandardSource, SourceRevision("rev:1"), DocumentId("doc:1"))
            as EpubExtractionResult.Success
        val pair = LanguagePair("en", "my")
        val translatedMap = listOf("အခန်း တစ်", "မင်္ဂလာ XEM1X ကမ္ဘာ XEMEND1X။", "ဒုတိယ အခန်း")
        val records = extracted.document.blocks.mapIndexed { idx, block ->
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = block.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = translatedMap[idx],
            )
        }

        val exportedFile = File(tempFolder.root, "out/translation_only.epub")
        val outcome = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
            sourceArchiveFile = nonStandardSource,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = records,
            outputFile = exportedFile,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                targetLanguageTag = "my",
                chapterTitleTranslations = mapOf(
                    "OEBPS/text/ch1.xhtml" to "အခန်း တစ်",
                    "OEBPS/text/ch2.xhtml" to "ဒုတိယ အခန်း",
                ),
            ),
        )

        assertTrue(outcome is EpubExportResult.Success)
        val success = outcome as EpubExportResult.Success
        assertEquals(3, success.stats.translatedBlocksApplied)
        assertEquals(2, success.stats.chaptersModified)

        val validation = EpubArchiveValidator().validate(exportedFile) as EpubArchiveValidator.ValidationOutcome.Valid
        assertTrue(validation.warnings.isEmpty())
        assertEquals("my", validation.summary.declaredLanguage)
        assertMimetypeIsFirstStoredAndUncompressed(exportedFile)

        val reExtracted = EpubInputAdapter().extract(exportedFile, SourceRevision("out:2"), DocumentId("doc:out2"))
            as EpubExtractionResult.Success
        assertEquals(
            listOf("အခန်း တစ်", "မင်္ဂလာ XEM1X ကမ္ဘာ XEMEND1X ။", "ဒုတိယ အခန်း"),
            reExtracted.document.blocks.map { it.sourceText },
        )
        assertEquals(
            listOf("အခန်း တစ်", "ဒုတိယ အခန်း"),
            reExtracted.document.metadata?.sections?.map { it.label },
        )
    }

    @Test
    fun enforcesSafetyGuardsAndLeavesNoLeftoverTempOrPartialOutputFiles() {
        val source = buildSampleEpub("safety_source.epub", mimetypeFirstAndStored = true, byteArrayOf(1), byteArrayOf(2))
        val extracted = EpubInputAdapter().extract(source, SourceRevision("r1"), DocumentId("d1"))
            as EpubExtractionResult.Success
        val outDir = File(tempFolder.root, "safety_out").apply { mkdirs() }
        val targetOut = File(outDir, "result.epub")

        // 1. Insufficient storage margin
        val lowSpaceAdapter = EpubOutputAdapter(
            config = EpubSafetyConfig(freeSpaceMarginBytes = 64L * 1024L * 1024L),
            freeSpaceProvider = { 1024L },
        )
        val lowSpaceResult = lowSpaceAdapter.export(source, extracted.document, extracted.reconstruction, emptyList(), targetOut)
        assertEquals(
            EpubValidationErrorCode.INSUFFICIENT_STORAGE,
            (lowSpaceResult as EpubExportResult.Failure).issue.code,
        )
        assertEquals(emptyList<String>(), outDir.list()?.toList().orEmpty())

        // 2. Cancelled mid-export
        var checks = 0
        val cancelResult = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
            sourceArchiveFile = source,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = emptyList(),
            outputFile = targetOut,
            isCancelled = {
                checks++
                checks >= 3
            },
        )
        assertEquals(EpubValidationErrorCode.CANCELLED, (cancelResult as EpubExportResult.Failure).issue.code)
        assertFalse(targetOut.exists())
        assertEquals(emptyList<String>(), outDir.list()?.toList().orEmpty())

        // 3. Reject overwriting source archive
        val overwriteResult = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
            sourceArchiveFile = source,
            document = extracted.document,
            reconstruction = extracted.reconstruction,
            records = emptyList(),
            outputFile = source,
        )
        assertEquals(EpubValidationErrorCode.IO_ERROR, (overwriteResult as EpubExportResult.Failure).issue.code)

        // 4. Compressed output size limit
        val tinyCompressedResult = EpubOutputAdapter(
            config = EpubSafetyConfig(maxCompressedArchiveBytes = 100L, freeSpaceMarginBytes = 0L),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        ).export(source, extracted.document, extracted.reconstruction, emptyList(), targetOut)
        assertEquals(
            EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
            (tinyCompressedResult as EpubExportResult.Failure).issue.code,
        )
        assertEquals(emptyList<String>(), outDir.list()?.toList().orEmpty())
    }

    @Test
    fun stage4EpubClassesHaveZeroDisallowedEngineTextUiRoomOrWorkDependencies() {
        val stage4Classes = listOf(
            "ai.voxnexus.mt.demo.epub.EpubExportOptions",
            "ai.voxnexus.mt.demo.epub.EpubOutputAdapter",
            "ai.voxnexus.mt.demo.epub.AndroidEpubExporter",
        )
        val forbiddenPrefixes = listOf(
            "ai.voxnexus.mt.demo.engine",
            "ai.voxnexus.mt.demo.document.text",
            "ai.voxnexus.mt.demo.ui",
            "androidx.room",
            "androidx.work",
        )
        for (className in stage4Classes) {
            val clazz = Class.forName(className)
            val referenced = buildList {
                addAll(clazz.declaredFields.map { it.type.name })
                addAll(clazz.declaredMethods.flatMap { listOf(it.returnType.name) + it.parameterTypes.map { p -> p.name } })
                addAll(clazz.declaredConstructors.flatMap { it.parameterTypes.map { p -> p.name } })
            }
            for (name in referenced) {
                for (prefix in forbiddenPrefixes) {
                    assertFalse("$className must not reference $prefix (found $name)", name.startsWith(prefix))
                }
            }
        }
    }

    private fun assertMimetypeIsFirstStoredAndUncompressed(epubFile: File) {
        val entryNames = mutableListOf<String>()
        ZipInputStream(epubFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryNames += entry.name
                if (entryNames.size == 1) {
                    assertEquals("mimetype", entry.name)
                    assertEquals(ZipEntry.STORED, entry.method)
                    val content = zis.readBytes()
                    assertArrayEquals("application/epub+zip".toByteArray(StandardCharsets.US_ASCII), content)
                }
                entry = zis.nextEntry
            }
        }
        assertEquals(1, entryNames.count { it == "mimetype" })

        // Verify local file header magic + uncompressed payload at offset 30 for strict EPUB OCF compliance
        val raw = epubFile.readBytes()
        val expected = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
        val filenameLen = (raw[26].toInt() and 0xFF) or ((raw[27].toInt() and 0xFF) shl 8)
        val extraLen = (raw[28].toInt() and 0xFF) or ((raw[29].toInt() and 0xFF) shl 8)
        assertEquals("mimetype".length, filenameLen)
        assertEquals(0, extraLen)
        assertArrayEquals(expected, raw.copyOfRange(30 + filenameLen, 30 + filenameLen + expected.size))
    }

    private fun buildSampleEpub(
        name: String,
        mimetypeFirstAndStored: Boolean,
        pngBytes: ByteArray,
        cssBytes: ByteArray,
    ): File {
        val file = File(tempFolder.root, name)
        ZipOutputStream(file.outputStream()).use { zos ->
            val mimetypeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            if (mimetypeFirstAndStored) {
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
            }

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
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Sample Book</dc:title>
                    <dc:creator>Author</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img" href="images/cover.png" media-type="image/png"/>
                    <item id="css" href="styles/main.css" media-type="text/css"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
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
                        <li><a href="text/ch1.xhtml">Chapter One</a></li>
                        <li><a href="text/ch2.xhtml">Chapter Two</a></li>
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
                    <navPoint id="np1"><navLabel><text>Chapter One</text></navLabel><content src="text/ch1.xhtml"/></navPoint>
                    <navPoint id="np2"><navLabel><text>Chapter Two</text></navLabel><content src="text/ch2.xhtml"/></navPoint>
                  </navMap>
                </ncx>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/text/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>
                    <h1>Chapter One</h1>
                    <p>Hello <em>world</em>.</p>
                  </body>
                </html>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/text/ch2.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>
                    <p>Second chapter sentence.</p>
                  </body>
                </html>""".trimIndent(),
            )
            zos.putNextEntry(ZipEntry("OEBPS/images/cover.png").apply { method = ZipEntry.DEFLATED })
            zos.write(pngBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("OEBPS/styles/main.css").apply { method = ZipEntry.DEFLATED })
            zos.write(cssBytes)
            zos.closeEntry()

            if (!mimetypeFirstAndStored) {
                // Intentionally place compressed mimetype last
                writeDeflated(zos, "mimetype", "application/epub+zip")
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
