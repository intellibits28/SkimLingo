package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import ai.voxnexus.mt.demo.ui.EpubPhase
import ai.voxnexus.mt.demo.ui.EpubSessionController
import ai.voxnexus.mt.demo.ui.LanguagePair
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class EpubPersistenceAndCacheTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun segmentStatusWireValuesResumePolicyAndEntityMappersRoundTrip() {
        assertEquals(SegmentStatus.PENDING, SegmentStatus.fromWireValue("pending"))
        assertEquals(SegmentStatus.DONE, SegmentStatus.fromWireValue("done"))
        assertEquals(SegmentStatus.FAILED, SegmentStatus.fromWireValue("failed"))
        assertEquals(SegmentStatus.FLAGGED, SegmentStatus.fromWireValue("flagged"))
        assertEquals(SegmentStatus.EDITED, SegmentStatus.fromWireValue("edited"))
        assertEquals(SegmentStatus.PENDING, SegmentStatus.fromWireValue("unknown"))

        assertFalse(SegmentStatus.PENDING.isReusableForResume)
        assertTrue(SegmentStatus.DONE.isReusableForResume)
        assertFalse(SegmentStatus.FAILED.isReusableForResume)
        assertFalse(SegmentStatus.FLAGGED.isReusableForResume)
        assertTrue(SegmentStatus.EDITED.isReusableForResume)

        val job = BookJobRecord(
            jobId = "job-1",
            bookSha256 = "abc123",
            displayName = "demo.epub",
            bookTitle = "Demo",
            sourceLang = "en",
            targetLang = "my",
            outputMode = EpubOutputMode.TRANSLATION_ONLY,
            selectedChapters = listOf("OEBPS/ch1.xhtml", "OEBPS/100%25.xhtml"),
            totalBlocks = 10,
            completedBlocks = 4,
            failedBlocks = 1,
            flaggedBlocks = 2,
            status = BookJobStatus.PAUSED_THERMAL,
            createdAtMs = 100L,
            updatedAtMs = 200L,
        )
        assertEquals(job, BookJobEntity.fromRecord(job).toRecord())

        val segment = SegmentStateRecord(
            segmentId = "job-1::blk-1",
            jobId = "job-1",
            blockId = BlockId("blk-1"),
            spineIndex = 0,
            blockOrder = 3,
            chapterPath = "OEBPS/ch1.xhtml",
            blockSourceHash = "blockHash",
            sourceHash = "cacheHash",
            sourceText = "Hello",
            translation = "Mingalaba",
            status = SegmentStatus.EDITED,
            attempts = 2,
            qaFlags = "NONE",
            updatedAtMs = 300L,
        )
        assertEquals(segment, SegmentStateEntity.fromRecord(segment).toRecord())

        val cacheEntry = TranslationCacheEntry(
            sourceHash = "cacheHash",
            sourceLang = "en",
            targetLang = "my",
            translation = "Mingalaba",
            updatedAtMs = 400L,
        )
        assertEquals(cacheEntry, TranslationCacheEntity.fromEntry(cacheEntry).toEntry())
    }

    @Test
    fun cacheIsStrictlyKeyedBySourceHashSourceLangAndTargetLang() = runTest {
        val store = InMemoryEpubPersistenceStore()
        val plainHash = TranslationCacheKeys.cacheSourceHash("Hello world")
        val placeholderHash = TranslationCacheKeys.cacheSourceHash("Hello world", listOf("XB1X"))
        assertNotEquals(plainHash, placeholderHash)

        store.putCachedTranslation(
            TranslationCacheEntry(
                sourceHash = plainHash,
                sourceLang = "en",
                targetLang = "my",
                translation = "my-hello",
                updatedAtMs = 1000L,
            ),
        )

        assertNotNull(store.getCachedTranslation(plainHash, "en", "my"))
        assertNull(store.getCachedTranslation(plainHash, "en", "fr"))
        assertNull(store.getCachedTranslation(plainHash, "zh", "my"))
        assertNull(store.getCachedTranslation(placeholderHash, "en", "my"))
    }

    @Test
    fun chunkingVersionBumpMissesStaleCacheAndPreservesEditedSegments() = runTest {
        assertEquals(3, TranslationCacheKeys.CHUNKING_VERSION)
        val hashV1 = TranslationCacheKeys.cacheSourceHash("Hello world", chunkingVersion = 1)
        val hashV2 = TranslationCacheKeys.cacheSourceHash("Hello world", chunkingVersion = 2)
        val hashV3 = TranslationCacheKeys.cacheSourceHash("Hello world", chunkingVersion = 3)
        assertEquals(TranslationCacheKeys.cacheSourceHash("Hello world"), hashV3)
        assertNotEquals(hashV1, hashV2)
        assertNotEquals(hashV2, hashV3)

        val store = InMemoryEpubPersistenceStore()
        store.putCachedTranslation(
            TranslationCacheEntry(
                sourceHash = hashV2,
                sourceLang = "en",
                targetLang = "my",
                translation = "v2-cached",
                updatedAtMs = 50L,
            ),
        )
        assertNotNull(store.getCachedTranslation(hashV2, "en", "my"))
        assertNull(store.getCachedTranslation(hashV3, "en", "my"))

        val book = loadBook(buildEpub(listOf("One", "Two", "Three")), "chunk_bump.epub")
        val pair = DocumentLanguagePair("en", "my")
        val blocks = book.document.blocks
        assertEquals(3, blocks.size)

        // Simulate a book persisted under legacy chunkingVersion = 2 (640-char budget)
        val coordinatorV2 = EpubPersistenceCoordinator(store, chunkingVersion = 2)
        val initial = coordinatorV2.rehydrateBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 100L)
        coordinatorV2.persistBlockOutcome(
            jobId = initial.jobId,
            book = book,
            record = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[0].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[0].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "v2-done-One",
            ),
            previousAttempts = 0,
            nowMs = 110L,
        )
        coordinatorV2.persistBlockOutcome(
            jobId = initial.jobId,
            book = book,
            record = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[1].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[1].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "v2-flagged-Two",
            ),
            previousAttempts = 0,
            qaFlags = "REPETITION_LOOP",
            nowMs = 120L,
        )
        coordinatorV2.markSegmentEdited(initial.jobId, book, blocks[2].id, pair, "user-edited-Three", nowMs = 130L)

        // Rehydrate under current chunkingVersion = 3 (script-aware 180-token budget)
        val coordinatorV3 = EpubPersistenceCoordinator(store)
        val upgraded = coordinatorV3.rehydrateBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 200L)

        assertEquals(0, upgraded.cacheHitCount)
        assertEquals(1, upgraded.reusableRecords.size)
        assertNull(upgraded.reusableRecords[blocks[0].id])
        assertNull(upgraded.reusableRecords[blocks[1].id])
        assertEquals("user-edited-Three", upgraded.reusableRecords[blocks[2].id]?.translatedText)

        val saved = store.loadSegments(initial.jobId).associateBy { it.blockId }
        assertEquals(SegmentStatus.PENDING, saved[blocks[0].id]?.status)
        assertNull(saved[blocks[0].id]?.translation)
        assertEquals(SegmentStatus.PENDING, saved[blocks[1].id]?.status)
        assertNull(saved[blocks[1].id]?.translation)
        assertEquals(SegmentStatus.EDITED, saved[blocks[2].id]?.status)
        assertEquals("user-edited-Three", saved[blocks[2].id]?.translation)
    }

    @Test
    fun coordinatorHandlesPendingDoneFailedFlaggedAndEditedTransitions() = runTest {
        val store = InMemoryEpubPersistenceStore()
        val coordinator = EpubPersistenceCoordinator(store)
        val book = loadBook(buildEpub(listOf("One", "Two", "Three", "Four")), "state.epub")
        val pair = DocumentLanguagePair("en", "my")
        val initial = coordinator.rehydrateBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 100L)

        assertEquals(0, initial.reusableRecords.size)
        val blocks = book.document.blocks
        assertEquals(4, blocks.size)
        assertEquals(listOf(SegmentStatus.PENDING, SegmentStatus.PENDING, SegmentStatus.PENDING, SegmentStatus.PENDING), store.loadSegments(initial.jobId).map { it.status })

        // Block 0 -> DONE (written to cache)
        coordinator.persistBlockOutcome(
            jobId = initial.jobId,
            book = book,
            record = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[0].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[0].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "tr-One",
            ),
            previousAttempts = 0,
            nowMs = 110L,
        )
        // Block 1 -> FAILED
        coordinator.persistBlockOutcome(
            jobId = initial.jobId,
            book = book,
            record = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[1].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[1].sourceHash,
                pair = pair,
                status = BlockStatus.FAILED,
                failure = TranslationFailure(TranslationFailureKind.OUTPUT_TRUNCATED, retryable = false),
            ),
            previousAttempts = 0,
            nowMs = 120L,
        )
        // Block 2 -> COMPLETED then FLAGGED (must NOT be auto-reused)
        coordinator.persistBlockOutcome(
            jobId = initial.jobId,
            book = book,
            record = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[2].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[2].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "bad-Three",
            ),
            previousAttempts = 0,
            nowMs = 130L,
        )
        coordinator.markSegmentFlagged(initial.jobId, blocks[2].id, "bad-Three", "TOO_SHORT", nowMs = 140L)

        // Block 3 -> EDITED manually by user
        coordinator.markSegmentEdited(initial.jobId, book, blocks[3].id, pair, "edited-Four", nowMs = 150L)

        val rehydrated = coordinator.rehydrateBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 200L)
        assertEquals(2, rehydrated.reusableRecords.size)
        assertEquals("tr-One", rehydrated.reusableRecords[blocks[0].id]?.translatedText)
        assertEquals("edited-Four", rehydrated.reusableRecords[blocks[3].id]?.translatedText)
        assertEquals(1, rehydrated.failedCount)
        assertEquals(1, rehydrated.flaggedCount)

        val savedStatuses = store.loadSegments(initial.jobId).associate { it.blockId to it.status }
        assertEquals(SegmentStatus.DONE, savedStatuses[blocks[0].id])
        assertEquals(SegmentStatus.FAILED, savedStatuses[blocks[1].id])
        assertEquals(SegmentStatus.FLAGGED, savedStatuses[blocks[2].id])
        assertEquals(SegmentStatus.EDITED, savedStatuses[blocks[3].id])
    }

    @Test
    fun restartResumeRehydratesAndSkipsCompletedSegmentsAcrossControllers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildEpub(listOf("First block", "Second block", "Third block"))
        val importer1 = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_run1"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val importer2 = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_run2"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val completedCallsRun1 = mutableListOf<String>()
        val provider1 = object : TranslationProvider {
            override val providerId: String = "fake-1"
            override val supportedLanguages: List<String> = listOf("en", "my")
            @Volatile var cancelled = false
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                if (cancelled) return ProviderResult.Cancelled("", ProviderMetrics(wallMs = 1.0))
                delay(200L)
                return if (cancelled) {
                    ProviderResult.Cancelled("", ProviderMetrics(wallMs = 5.0))
                } else {
                    completedCallsRun1 += request.text
                    ProviderResult.Completed("my:${request.text}", truncated = false, metrics = ProviderMetrics(wallMs = 200.0))
                }
            }
            override fun cancel() { cancelled = true }
        }

        val controller1 = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider1) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            persistenceStore = store,
        )
        controller1.importBook { _, _ -> importer1.importStream(epubFile::inputStream, "resume.epub") }
        advanceUntilIdle()
        assertEquals(EpubPhase.READY, controller1.state.value.phase)

        controller1.translateOrStop()
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(1, controller1.state.value.completedBlocks)
        controller1.stopTranslation()
        advanceUntilIdle()
        assertEquals(EpubPhase.TRANSLATED, controller1.state.value.phase)
        assertTrue(controller1.state.value.stopped)
        assertEquals(listOf("First block"), completedCallsRun1)

        // Simulate process restart: new controller + new workspace import of the same EPUB
        val providerCallsRun2 = mutableListOf<String>()
        val provider2 = object : TranslationProvider {
            override val providerId: String = "fake-2"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                providerCallsRun2 += request.text
                return ProviderResult.Completed("my:${request.text}", truncated = false, metrics = ProviderMetrics(wallMs = 10.0))
            }
            override fun cancel() {}
        }

        val controller2 = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider2) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            persistenceStore = store,
        )
        controller2.importBook { _, _ -> importer2.importStream(epubFile::inputStream, "resume.epub") }
        advanceUntilIdle()

        val resumedState = controller2.state.value
        assertEquals(EpubPhase.TRANSLATED, resumedState.phase)
        assertEquals(1, resumedState.completedBlocks)
        assertEquals(1, resumedState.restoredBlocksCount)
        assertTrue(resumedState.canExport)

        controller2.translateOrStop()
        advanceUntilIdle()

        val finished = controller2.state.value
        assertEquals(EpubPhase.TRANSLATED, finished.phase)
        assertEquals(3, finished.completedBlocks)
        // First block was skipped via existingRecords; only remaining two blocks called the engine
        assertEquals(listOf("Second block", "Third block"), providerCallsRun2)
    }

    @Test
    fun crossBookTranslationCacheHitsMatchingLanguagePairAndMissesOtherTargetLanguage() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val bookAFile = buildEpub(listOf("Chapter 1", "Shared paragraph.", "Book A ending."))
        val bookBFile = buildEpub(listOf("Chapter 1", "Shared paragraph.", "Book B ending."))

        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_cache"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        var activePair = LanguagePair("en", "my")
        val translatedCalls = mutableListOf<String>()
        val provider = object : TranslationProvider {
            override val providerId: String = "fake-cache"
            override val supportedLanguages: List<String> = listOf("en", "my", "zh")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                translatedCalls += "${request.pair.target}:${request.text}"
                return ProviderResult.Completed(
                    "${request.pair.target}:${request.text}",
                    truncated = false,
                    metrics = ProviderMetrics(wallMs = 5.0),
                )
            }
            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { activePair },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
        )

        // Translate Book A in en -> my
        controller.importBook { _, _ -> importer.importStream(bookAFile::inputStream, "a.epub") }
        advanceUntilIdle()
        controller.translateOrStop()
        advanceUntilIdle()
        assertEquals(3, translatedCalls.size)

        // Import Book B in en -> my -> hits cache for 2 matching blocks
        translatedCalls.clear()
        controller.importBook { _, _ -> importer.importStream(bookBFile::inputStream, "b.epub") }
        advanceUntilIdle()
        assertEquals(2, controller.state.value.completedBlocks)
        assertEquals(2, controller.state.value.cacheHitsCount)

        controller.translateOrStop()
        advanceUntilIdle()
        assertEquals(3, controller.state.value.completedBlocks)
        assertEquals(listOf("my:Book B ending."), translatedCalls)

        // Switch target language to en -> zh -> cache must NOT leak my translations
        translatedCalls.clear()
        activePair = LanguagePair("en", "zh")
        controller.onLanguagePairChanged()
        advanceUntilIdle()
        assertEquals(EpubPhase.READY, controller.state.value.phase)
        assertEquals(0, controller.state.value.completedBlocks)
        assertEquals(0, controller.state.value.cacheHitsCount)

        controller.translateOrStop()
        advanceUntilIdle()
        assertEquals(3, controller.state.value.completedBlocks)
        assertEquals(
            listOf("zh:Chapter 1", "zh:Shared paragraph.", "zh:Book B ending."),
            translatedCalls,
        )
    }

    private fun loadBook(file: File, name: String): LoadedEpubBook {
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "load_${System.nanoTime()}"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val valid = importer.importStream(file::inputStream, name) as ai.voxnexus.mt.demo.epub.EpubIntakeResult.Valid
        val extracted = EpubInputAdapter().extract(valid.workspace) as ai.voxnexus.mt.demo.epub.EpubExtractionResult.Success
        return LoadedEpubBook(valid.workspace, extracted.document, extracted.reconstruction)
    }

    private fun buildEpub(paragraphs: List<String>): File {
        val file = File(tempFolder.root, "book_${System.nanoTime()}.epub")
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
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Book</dc:title><dc:language>en</dc:language></metadata>
                  <manifest>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>""".trimIndent(),
            )
            val body = paragraphs.joinToString("") { text -> "<p>$text</p>" }
            writeDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml"><body>$body</body></html>""".trimIndent(),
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
