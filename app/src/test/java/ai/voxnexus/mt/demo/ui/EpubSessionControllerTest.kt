package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubIntakeResult
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.epub.ValidatedEpubWorkspace
import ai.voxnexus.mt.demo.translation.BlockProgress
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslationOptions
import ai.voxnexus.mt.demo.translation.DocumentTranslationResult
import ai.voxnexus.mt.demo.translation.DocumentTranslator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class EpubSessionControllerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun fullLifecycleImportsTranslatesSwitchesModeExportsAndCleansUp() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cleaned = mutableListOf<String>()
        val sourceEpub = buildSampleEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "workspaces"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val fakeTranslator = object : DocumentTranslator {
            override suspend fun translate(
                document: ai.voxnexus.mt.demo.document.TranslationDocument,
                pair: DocumentLanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val selectedIds = options.selectedBlockIds
                val targetBlocks = document.blocks.filter {
                    selectedIds == null || it.id in selectedIds
                }
                val records = mutableListOf<TranslationRecord>()
                for ((idx, b) in targetBlocks.withIndex()) {
                    onPartialText(b.id, "tr:${b.sourceText}")
                    val rec = TranslationRecord(
                        documentId = document.id,
                        blockId = b.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = b.sourceHash,
                        pair = pair,
                        status = BlockStatus.COMPLETED,
                        translatedText = "tr:${b.sourceText}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                    onProgress(BlockProgress(idx + 1, targetBlocks.size, b.id))
                }
                return DocumentTranslationResult(
                    documentId = document.id,
                    sourceRevision = document.sourceRevision,
                    pair = pair,
                    records = records,
                    cancelled = false,
                    truncated = false,
                    aggregateMetrics = ProviderMetrics(wallMs = 10.0),
                )
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { fakeTranslator },
            workspaceCleaner = { ws: ValidatedEpubWorkspace ->
                cleaned += ws.workspaceId
                ws.workspaceDir.deleteRecursively()
            },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
        )

        controller.importBook { onProgress, isCancelled ->
            importer.importStream(sourceEpub::inputStream, "demo.epub", onProgress = onProgress, isCancelled = isCancelled)
        }
        advanceUntilIdle()

        val ready = controller.state.value
        assertEquals(EpubPhase.READY, ready.phase)
        assertEquals("Demo Book", ready.bookTitle)
        assertEquals(2, ready.chapters.size)
        assertEquals(3, ready.totalBlocks)
        assertTrue(ready.canTranslate)
        assertFalse(ready.canExport)

        // Toggle chapter 2 off -> only chapter 1 (2 blocks) selected
        controller.toggleChapter("OEBPS/ch2.xhtml")
        assertEquals(1, controller.state.value.selectedChapterCount)
        assertEquals(2, controller.state.value.selectedTotalBlocks)

        controller.translateOrStop()
        advanceUntilIdle()
        val translated = controller.state.value
        assertEquals(EpubPhase.TRANSLATED, translated.phase)
        assertEquals(2, translated.completedBlocks)
        assertTrue(translated.canExport)

        // Switching mode preserves already-translated blocks
        controller.setOutputMode(EpubOutputMode.TRANSLATION_ONLY)
        assertEquals(EpubOutputMode.TRANSLATION_ONLY, controller.state.value.outputMode)
        assertEquals(2, controller.state.value.completedBlocks)
        assertEquals("demo.my.translated.epub", controller.suggestedExportFileName())

        val outFile = File(tempFolder.root, "exported/demo.my.translated.epub")
        controller.exportBook { book, records, options, isCancelled ->
            pipeline.exportBook(book, records, outFile, options, isCancelled)
        }
        advanceUntilIdle()
        val exported = controller.state.value
        assertEquals(EpubPhase.EXPORTED, exported.phase)
        assertNotNull(exported.exportStats)
        assertEquals(2, exported.exportStats?.translatedBlocksApplied)
        assertTrue(outFile.isFile)

        controller.clearBook()
        assertEquals(EpubPhase.EMPTY, controller.state.value.phase)
        assertEquals(1, cleaned.size)
        assertNull(controller.state.value.bookTitle)
    }

    @Test
    fun cancellationMidTranslationRetainsCompletedPartialBlocks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceEpub = buildSampleEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "workspaces_cancel"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )

        var cancelled = false
        val slowTranslator = object : DocumentTranslator {
            override suspend fun translate(
                document: ai.voxnexus.mt.demo.document.TranslationDocument,
                pair: DocumentLanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val records = mutableListOf<TranslationRecord>()
                for ((idx, b) in document.blocks.withIndex()) {
                    if (cancelled) {
                        records += TranslationRecord(
                            document.id,
                            b.id,
                            document.sourceRevision,
                            b.sourceHash,
                            pair,
                            BlockStatus.CANCELLED,
                        )
                        continue
                    }
                    val rec = TranslationRecord(
                        document.id,
                        b.id,
                        document.sourceRevision,
                        b.sourceHash,
                        pair,
                        BlockStatus.COMPLETED,
                        translatedText = "tr:${b.sourceText}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                    delay(50)
                }
                return DocumentTranslationResult(
                    documentId = document.id,
                    sourceRevision = document.sourceRevision,
                    pair = pair,
                    records = records,
                    cancelled = cancelled,
                    truncated = false,
                    aggregateMetrics = ProviderMetrics(wallMs = 5.0),
                )
            }

            override fun cancel() {
                cancelled = true
            }
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { slowTranslator },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
        )
        controller.importBook { _, _ -> importer.importStream(sourceEpub::inputStream, "c.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        runCurrent()
        assertEquals(EpubPhase.TRANSLATING, controller.state.value.phase)
        controller.stopTranslation()
        advanceUntilIdle()

        val afterStop = controller.state.value
        assertEquals(EpubPhase.TRANSLATED, afterStop.phase)
        assertTrue(afterStop.stopped)
        assertTrue(afterStop.completedBlocks >= 1)
        assertTrue(afterStop.canExport)
    }

    @Test
    fun rejectedIntakeShowsSafeErrorAndNeutralMappingsCoverAllEnumValues() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { null },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
        )

        controller.importBook { _, _ ->
            EpubIntakeResult.Rejected(
                EpubValidationIssue(EpubValidationErrorCode.DRM_OR_ENCRYPTION_DETECTED, "drm secret path"),
            )
        }
        advanceUntilIdle()
        assertEquals(EpubPhase.EMPTY, controller.state.value.phase)
        assertEquals(R.string.epub_error_drm, controller.state.value.error?.id)

        // Verify neutral mapping coverage for every enum entry without crashing or missing cases
        for (code in EpubValidationErrorCode.entries) {
            val text = Messages.epub(EpubValidationIssue(code, "internal diagnostic"))
            assertTrue(text.id != 0)
        }
        for (kind in TranslationFailureKind.entries) {
            val text = Messages.translationFailure(TranslationFailure(kind, retryable = false, detail = "msg"))
            assertTrue(text.id != 0)
        }
    }

    private fun buildSampleEpub(): File {
        val file = File(tempFolder.root, "ctrl_${System.nanoTime()}.epub")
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
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Demo Book</dc:title><dc:language>en</dc:language></metadata>
                  <manifest>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
                </package>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Ch 1</h1><p>Body 1.</p></body></html>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/ch2.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml"><body><p>Body 2.</p></body></html>""".trimIndent(),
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
