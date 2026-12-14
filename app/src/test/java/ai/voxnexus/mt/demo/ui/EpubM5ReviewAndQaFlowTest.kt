package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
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

@OptIn(ExperimentalCoroutinesApi::class)
class EpubM5ReviewAndQaFlowTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun qaFlagsRepetitionLoopSupportsEditRetryAcceptKeepOriginalAndPersistsIntoExportedEpub() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_m5"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val cleanLine = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B \u1000\u1019\u1039\u1018\u102C\u104B"
        val loopedLine = ("\u1006\u101B\u102C\u104A ").repeat(12) + "\u101F\u102F \u1019\u1031\u1038\u101E\u100A\u103A\u104B"
        val fixedLine2 = "\u1000\u103B\u103D\u1014\u103A\u102F\u1015\u103A\u101E\u100A\u103A \u1021\u102D\u1019\u103A\u1010\u103D\u1004\u103A \u101B\u103E\u102D\u101E\u100A\u103A\u104B"
        var returnCleanLoopOnRetry = false

        val provider = object : TranslationProvider {
            override val providerId: String = "fake-m5"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult = when {
                "First" in request.text -> ProviderResult.Completed(
                    text = cleanLine,
                    truncated = false,
                    metrics = ProviderMetrics(wallMs = 5.0),
                )
                "Second" in request.text -> ProviderResult.Completed(
                    text = if (returnCleanLoopOnRetry) fixedLine2 else loopedLine,
                    truncated = false,
                    metrics = ProviderMetrics(wallMs = 5.0),
                )
                else -> ProviderResult.Completed(
                    text = "PART",
                    truncated = true,
                    metrics = ProviderMetrics(wallMs = 5.0),
                )
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "m5.epub") }
        advanceUntilIdle()
        controller.translateOrStop()
        advanceUntilIdle()

        val afterRun = controller.state.value
        assertEquals(EpubPhase.TRANSLATED, afterRun.phase)
        assertEquals(1, afterRun.passedBlocks)
        assertEquals(1, afterRun.flaggedBlocks)
        assertEquals(1, afterRun.failedBlocks)
        assertEquals(2, afterRun.reviewItems.size)

        val flaggedItem = afterRun.reviewItems.first { it.status == SegmentStatus.FLAGGED }
        val failedItem = afterRun.reviewItems.first { it.status == SegmentStatus.FAILED }
        assertTrue(QaFlagReason.REPETITION_LOOP in flaggedItem.qaFlags)

        // Flagged block must NOT be written into reusable translation cache.
        val flaggedHash = TranslationCacheKeys.cacheSourceHash(flaggedItem.sourceText)
        assertNull(store.getCachedTranslation(flaggedHash, "en", "my"))

        // 1. Edit FAILED block -> EDITED, updates cache & review list
        val editedLine3 = "\u1010\u1010\u102D\u101A \u1005\u102C\u1000\u103C\u1031\u102C\u1004\u103A\u1038 \u1015\u103C\u102E\u1038\u1006\u102F\u1036\u1038\u101E\u100A\u103A\u104B"
        controller.editSegmentTranslation(failedItem.blockId, editedLine3)
        advanceUntilIdle()
        val afterEdit = controller.state.value
        assertEquals(2, afterEdit.passedBlocks)
        assertEquals(1, afterEdit.editedBlocks)
        assertEquals(0, afterEdit.failedBlocks)
        assertEquals(1, afterEdit.flaggedBlocks)
        val editedHash = TranslationCacheKeys.cacheSourceHash(failedItem.sourceText)
        assertEquals(editedLine3, store.getCachedTranslation(editedHash, "en", "my")?.translation)

        // 2. Retranslate FLAGGED block -> provider returns clean text -> DONE, clears flag, writes cache
        returnCleanLoopOnRetry = true
        controller.retranslateSegment(flaggedItem.blockId)
        advanceUntilIdle()
        val afterRetry = controller.state.value
        assertEquals(3, afterRetry.passedBlocks)
        assertEquals(0, afterRetry.flaggedBlocks)
        assertEquals(0, afterRetry.failedBlocks)
        assertEquals(1, afterRetry.editedBlocks)
        assertEquals(fixedLine2, store.getCachedTranslation(flaggedHash, "en", "my")?.translation)

        // 3. Rehydrate in fresh controller -> edited block is preserved and exports into XHTML!
        val controller2 = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
        )
        controller2.importBook { _, _ -> importer.importStream(epubFile::inputStream, "m5.epub") }
        advanceUntilIdle()
        assertEquals(3, controller2.state.value.completedBlocks)
        assertEquals(1, controller2.state.value.editedBlocks)

        val outFile = File(tempFolder.root, "out/m5_my.epub")
        controller2.exportBook("m5_my.epub") { book, records, options, isCancelled ->
            pipeline.exportBook(
                book = book,
                records = records,
                outputFile = outFile,
                options = EpubExportOptions(
                    mode = EpubOutputMode.TRANSLATION_ONLY,
                    targetLanguageTag = options.targetLanguageTag,
                ),
                isCancelled = isCancelled,
            )
        }
        advanceUntilIdle()
        assertEquals(EpubPhase.EXPORTED, controller2.state.value.phase)
        ZipFile(outFile).use { zip ->
            val chText = String(zip.getInputStream(zip.getEntry("OEBPS/ch1.xhtml")).readBytes(), StandardCharsets.UTF_8)
            assertTrue(chText.contains(editedLine3))
            assertTrue(chText.contains(fixedLine2))
        }

        // 4. Test Keep Original on edited block -> removes translation from active records and review list
        controller2.keepOriginalSegment(failedItem.blockId)
        advanceUntilIdle()
        assertEquals(2, controller2.state.value.completedBlocks)
        assertEquals(0, controller2.state.value.editedBlocks)
        assertTrue(controller2.state.value.reviewItems.isEmpty())
    }

    @Test
    fun acceptFlaggedSegmentPromotesSegmentToDoneAndCachesTranslation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_m5_accept"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val loopedLine = ("\u1006\u101B\u102C\u104A ").repeat(10) + "\u101F\u102F \u1019\u1031\u1038\u101E\u100A\u103A\u104B"
        val cleanLine = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B\u104B"
        val provider = object : TranslationProvider {
            override val providerId: String = "fake-accept"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult = if ("Second" in request.text) {
                ProviderResult.Completed(loopedLine, truncated = false, metrics = ProviderMetrics(wallMs = 2.0))
            } else {
                ProviderResult.Completed(cleanLine, truncated = false, metrics = ProviderMetrics(wallMs = 2.0))
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "accept.epub") }
        advanceUntilIdle()
        controller.translateOrStop()
        advanceUntilIdle()

        assertEquals(1, controller.state.value.flaggedBlocks)
        val flaggedItem = controller.state.value.reviewItems.single()
        controller.acceptFlaggedSegment(flaggedItem.blockId)
        advanceUntilIdle()

        assertEquals(0, controller.state.value.flaggedBlocks)
        assertEquals(3, controller.state.value.passedBlocks)
        assertTrue(controller.state.value.reviewItems.isEmpty())
        val hash = TranslationCacheKeys.cacheSourceHash(flaggedItem.sourceText)
        assertEquals(loopedLine, store.getCachedTranslation(hash, "en", "my")?.translation)
    }

    private fun buildThreeBlockEpub(): File {
        val file = File(tempFolder.root, "m5_${System.nanoTime()}.epub")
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
            writeDeflated(
                zos,
                "OEBPS/package.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>M5 Sample</dc:title><dc:language>en</dc:language></metadata>
                  <manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>
                    <p>First short block.</p>
                    <p>Second block stalls during decoding.</p>
                    <p>Third block truncates at first try.</p>
                  </body>
                </html>""".trimIndent(),
            )
        }
        return file
    }

    private fun writeDeflated(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path).apply { method = ZipEntry.DEFLATED })
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }
}
