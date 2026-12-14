package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.glossary.GlossaryJsonCodec
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class EpubM6GlossarySessionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun controllerAppliesGlossaryThroughExportFlagsDroppedTokensAndInvalidatesOnUpdate() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )
        val seenRequests = mutableListOf<String>()
        var dropNext = false

        val fakeProvider = object : TranslationProvider {
            override val providerId: String = "fake"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                seenRequests += request.text
                val out = if (dropNext) {
                    dropNext = false
                    "\u1019\u103C\u101D\u1000\u103A \u1005\u102C\u1015\u102D\u102F\u1012\u103A"
                } else {
                    val replacedCalm = request.text.replace(
                        "Calm winter weather.",
                        "\u1021\u1031\u1038\u1001\u103B\u1019\u103A\u1038\u101E\u1031\u102C \u1006\u1031\u102C\u1004\u103A\u1038\u101B\u102C\u101E\u102E",
                    )
                    "\u1018\u102C\u101E\u102C\u1015\u103C\u1014\u103A: $replacedCalm"
                }
                return ProviderResult.Completed(out, truncated = false, metrics = ProviderMetrics(wallMs = 5.0))
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(fakeProvider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
            providerFactory = { fakeProvider },
        )

        val epubFile = buildEpub(
            listOf(
                "Victor saw Victor in Geneva.",
                "Calm winter weather.",
                "Victor returned again.",
            ),
        )
        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "frankenstein.epub") }
        advanceUntilIdle()

        assertEquals(listOf("Victor"), controller.state.value.glossaryCandidates.map { it.term })
        assertEquals("frankenstein_my_bilingual.epub", controller.state.value.suggestedExportFileName)

        controller.saveGlossaryEntry(
            id = null,
            sourceTerm = "Victor",
            targetTerm = "\u1017\u1005\u103A\u1010\u102C",
            caseSensitive = false,
        )
        advanceUntilIdle()
        assertEquals(1, controller.state.value.glossaryEntries.size)

        controller.translateOrStop()
        advanceUntilIdle()

        assertTrue(seenRequests.any { it.contains("XNAME1X saw XNAME1X in Geneva.") })
        assertTrue(controller.state.value.canExport)

        val bilingualOut = tempFolder.newFile("out_bi.epub")
        controller.exportBook { book, records, options, cancelled ->
            pipeline.exportBook(book, records, bilingualOut, options) { cancelled() }
        }
        advanceUntilIdle()
        assertEquals(EpubPhase.EXPORTED, controller.state.value.phase)
        val bilingualXhtml = readZipEntry(bilingualOut, "OEBPS/ch1.xhtml")
        assertTrue(bilingualXhtml.contains("\u1017\u1005\u103A\u1010\u102C"))
        assertFalse(bilingualXhtml.contains("XNAME1X"))

        controller.setOutputMode(EpubOutputMode.TRANSLATION_ONLY)
        assertEquals("frankenstein_my.epub", controller.state.value.suggestedExportFileName)
        val trOnlyOut = tempFolder.newFile("out_tr.epub")
        controller.exportBook { book, records, options, cancelled ->
            pipeline.exportBook(book, records, trOnlyOut, options) { cancelled() }
        }
        advanceUntilIdle()
        val trOnlyXhtml = readZipEntry(trOnlyOut, "OEBPS/ch1.xhtml")
        assertTrue(trOnlyXhtml.contains("\u1017\u1005\u103A\u1010\u102C"))
        assertFalse(trOnlyXhtml.contains("Calm winter weather."))

        // Editing glossary invalidates matching non-edited blocks (blocks 0 and 2), keeping block 1 completed.
        val victorId = controller.state.value.glossaryEntries.first().id
        controller.saveGlossaryEntry(
            id = victorId,
            sourceTerm = "Victor",
            targetTerm = "\u1017\u102D\u102F\u1000\u103A\u1010\u102C",
            caseSensitive = false,
        )
        advanceUntilIdle()
        assertEquals(1, controller.state.value.completedBlocks)

        // Next translation simulates dropped XNAME1X on block 0 -> triggers GLOSSARY_TOKEN_DROPPED QA flag.
        dropNext = true
        controller.translateOrStop()
        advanceUntilIdle()
        assertTrue(
            controller.state.value.flaggedCountsByReason.containsKey(QaFlagReason.GLOSSARY_TOKEN_DROPPED),
        )
    }

    @Test
    fun controllerExportsAndImportsGlossaryJsonAndInvalidatesAffectedSegments() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_json"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )
        val fakeProvider = object : TranslationProvider {
            override val providerId: String = "fake-json"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult = ProviderResult.Completed(
                text = "my:${request.text}",
                truncated = false,
                metrics = ProviderMetrics(wallMs = 5.0),
            )
            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(fakeProvider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
            providerFactory = { fakeProvider },
        )

        val epubFile = buildEpub(listOf("Welcome to Geneva.", "Quiet ocean view."))
        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "json_test.epub") }
        advanceUntilIdle()
        controller.translateOrStop()
        advanceUntilIdle()
        assertEquals(2, controller.state.value.completedBlocks)
        assertEquals("skimlingo_glossary_en_my.json", controller.suggestedGlossaryFileName())

        val seedJson = GlossaryJsonCodec.encode(
            "en",
            "my",
            listOf(
                ai.voxnexus.mt.demo.glossary.GlossaryEntry(
                    id = "seed",
                    sourceTerm = "Geneva",
                    targetTerm = "\u1002\u103B\u1014\u102E\u1017\u102C",
                    sourceLang = "en",
                    targetLang = "my",
                ),
            ),
        )
        controller.importGlossaryJson(seedJson)
        advanceUntilIdle()

        assertEquals(1, controller.state.value.glossaryEntries.size)
        assertTrue(controller.state.value.glossaryStatus != null)
        // Only "Welcome to Geneva." is invalidated; "Quiet ocean view." stays completed.
        assertEquals(1, controller.state.value.completedBlocks)
        val exportedJson = controller.exportGlossaryJson()
        assertTrue(exportedJson.contains("Geneva"))
    }

    private fun readZipEntry(zipFile: File, entryPath: String): String =
        ZipFile(zipFile).use { zip ->
            zip.getInputStream(zip.getEntry(entryPath)).readBytes().toString(StandardCharsets.UTF_8)
        }

    private fun buildEpub(paragraphs: List<String>): File {
        val body = paragraphs.joinToString("\n") { "    <p>$it</p>" }
        val entries = mapOf(
            "META-INF/container.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""".toByteArray(StandardCharsets.UTF_8),
            "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:m6-sess-1</dc:identifier>
    <dc:title>Frankenstein</dc:title>
    <dc:language>en</dc:language>
  </metadata>
  <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
  <spine><itemref idref="ch1"/></spine>
</package>""".toByteArray(StandardCharsets.UTF_8),
            "OEBPS/ch1.xhtml" to """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch 1</title></head><body>
$body
</body></html>""".toByteArray(StandardCharsets.UTF_8),
        )
        val out = tempFolder.newFile("m6_${System.nanoTime()}.epub")
        ZipOutputStream(out.outputStream()).use { zip ->
            val mimetypeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            val crc = CRC32().apply { update(mimetypeBytes) }.value
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetypeBytes.size.toLong()
                compressedSize = mimetypeBytes.size.toLong()
                this.crc = crc
            }
            zip.putNextEntry(mimeEntry)
            zip.write(mimetypeBytes)
            zip.closeEntry()
            for ((path, data) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out
    }
}
