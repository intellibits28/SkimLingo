package ai.voxnexus.mt.demo.qa

import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.book.BookReconstructionPayload
import ai.voxnexus.mt.demo.book.BookTranslationPipeline
import ai.voxnexus.mt.demo.book.BookWorkspace
import ai.voxnexus.mt.demo.book.BookWorkspaceImporter
import ai.voxnexus.mt.demo.book.LoadedBook
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationWarning
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubIntakeResult
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.epub.XhtmlBlockExtractor
import ai.voxnexus.mt.demo.markdown.MarkdownInputAdapter
import ai.voxnexus.mt.demo.markdown.MarkdownOutputAdapter
import ai.voxnexus.mt.demo.persistence.EpubPersistenceCoordinator
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.persistence.TranslationCacheEntry
import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
import ai.voxnexus.mt.demo.translation.CopyThroughDetector
import ai.voxnexus.mt.demo.translation.DocumentTranslationOptions
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import ai.voxnexus.mt.demo.ui.EpubSessionController
import ai.voxnexus.mt.demo.ui.LanguagePair as UiLanguagePair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class Stage2FormattingAndCopyThroughTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun mdWorkspace(name: String = "plan.md"): BookWorkspace = BookWorkspace(
        workspaceId = "ws-stage2",
        workspaceDir = tempFolder.root,
        sourceCopyFile = File(tempFolder.root, name),
        displayName = name,
        sourceRevision = SourceRevision("md-v1:256:stage2"),
        sourceSha256 = "b".repeat(64),
        format = BookFormat.MARKDOWN,
    )

    @Test
    fun copyThroughDetectorIdentifiesEnglishProseAndIgnoresCodeNumbersAndNames() {
        val pair = LanguagePair("en", "my")
        val taskHeading = "XBOLD1X Task 1.2: Global Zero-Credential Redaction Pipe XBOLDEND1X"
        assertTrue(CopyThroughDetector.isCopyThrough(taskHeading, taskHeading, listOf("XBOLD1X", "XBOLDEND1X"), pair))

        val sentence = "This action plan details the step-by-step implementation for **Ronin Kernel**."
        assertTrue(CopyThroughDetector.isCopyThrough(sentence, sentence, emptyList(), pair))

        // Must NOT fire on code, identifiers, numbers, or short proper names
        val nonProseCases = listOf(
            "src/intent_engine.cpp",
            "VAULT_LOOKUP",
            "MainActivity.kt",
            "2026-12-16",
            "12345",
            "v5.1.x",
            "John Smith",
            "Ronin Kernel",
            "XCODE1X XURL1X",
        )
        for (sample in nonProseCases) {
            assertFalse(
                "Must not classify as copy-through: $sample",
                CopyThroughDetector.isCopyThrough(sample, sample, emptyList(), pair),
            )
        }

        // Genuine Burmese translation with proper noun retained must NOT trigger copy-through
        val burmeseOut = "XBOLD1X \u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038 \u1041.\u1042: Global Vault \u1000\u102c\u1000\u103d\u101a\u103a\u101b\u1031\u1038 \u1015\u102d\u102f\u1000\u103a XBOLDEND1X"
        assertFalse(CopyThroughDetector.isCopyThrough(taskHeading, burmeseOut, listOf("XBOLD1X", "XBOLDEND1X"), pair))
    }

    @Test
    fun regressionBoldTaskHeadingsAndCodeParagraphRecoverViaEmphasisFallbackAndFlagQa() = runTest {
        val md = """
            # Action Plan

            - [ ] **Task 1.1: Update Non-Destructive State Machine**
            - [ ] **Task 1.2: Global Zero-Credential Redaction Pipe**
            - [ ] **Task 2.1: Bilingual Intent Exemplar Corpus Definition**

            Replace brittle keyword comparisons with **EmbeddingGemma 2** vector routing, avoiding `myX-Semantic` complexity.

            **Important note** stays bold cleanly.
        """.trimIndent() + "\n"

        val book = (MarkdownInputAdapter().extract(mdWorkspace(), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        val pair = LanguagePair("en", "my")
        val calls = mutableListOf<String>()

        val modelSim = object : TranslationProvider {
            override val providerId: String = "sim-copy-through"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                calls += request.text
                val out = when {
                    // Task lines & long EmbeddingGemma paragraph copy through verbatim when bold placeholders are present
                    ("Task " in request.text || "EmbeddingGemma" in request.text) && "XBOLD1X" in request.text ->
                        request.text
                    // Once XBOLD markers are stripped (keeping XCODE1X!), model translates into Burmese
                    "Task 1.1:" in request.text ->
                        "\u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038 \u1041.\u1041: \u1016\u103b\u1000\u103a\u1006\u102e\u1038\u1019\u103e\u102f\u1019\u101b\u103e\u102d\u101e\u1031\u102c State \u1005\u1000\u103a"
                    "Task 1.2:" in request.text ->
                        "\u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038 \u1041.\u1042: \u101c\u103b\u103e\u102d\u102f\u1037\u101d\u103e\u1000\u103a\u1001\u103b\u1000\u103a \u1016\u102f\u1036\u1038\u1000\u103d\u101a\u103a\u101b\u1031\u1038"
                    "Task 2.1:" in request.text ->
                        "\u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038 \u1042.\u1041: \u1018\u102c\u101e\u102c\u1005\u1000\u102c\u1038\u1014\u103e\u1005\u103a\u1019\u103b\u102d\u102f\u1038 \u1014\u1019\u1030\u1014\u102c"
                    "EmbeddingGemma" in request.text ->
                        "EmbeddingGemma 2 \u1000\u102d\u102f\u101e\u102f\u1036\u1038\u1015\u103c\u102e\u1038 XCODE1X \u1000\u102d\u102f \u101b\u103e\u1031\u102c\u1004\u103a\u101b\u103e\u102c\u1038\u1015\u102b\u104b"
                    "Important note" in request.text ->
                        "XBOLD1X \u1021\u101b\u1031\u1038\u1000\u103c\u102e\u1038\u1019\u103e\u1010\u103a\u1001\u103b\u1000\u103a XBOLDEND1X \u1000\u103b\u1014\u103a\u101b\u103e\u102d\u101e\u100a\u103a\u104b"
                    else -> "\u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038\u1021\u1005\u102e\u1021\u1005\u1009\u103a"
                }
                return ProviderResult.Completed(out, truncated = false, metrics = ProviderMetrics(wallMs = 2.0))
            }
            override fun cancel() {}
        }

        val res = SequentialDocumentTranslator(modelSim, clock = { 0L }).translate(
            document = book.document,
            pair = pair,
            options = DocumentTranslationOptions(maxChunkTokens = 180),
        )
        assertTrue(res.records.all { it.status == BlockStatus.COMPLETED })
        // Task lines + EmbeddingGemma paragraph got INLINE_MARKUP_DROPPED; Important note stayed clean with bold intact!
        val flaggedIds = res.records
            .filter { TranslationWarning.INLINE_MARKUP_DROPPED in it.warnings }
            .map { it.blockId }
            .toSet()
        assertEquals(4, flaggedIds.size)
        // Verify code placeholder XCODE1X remained protected on retry
        assertTrue(calls.any { "EmbeddingGemma" in it && "XBOLD1X" !in it && "XCODE1X" in it })

        // Verify QA evaluator accepts the emphasis-dropped + code-preserved translation and flags INLINE_MARKUP_DROPPED
        val codeBlock = book.document.blocks[4]
        val codeRecord = res.records.first { it.blockId == codeBlock.id }
        val qa = TranslationQaEvaluator.evaluate(codeBlock, codeRecord, pair)
        assertTrue(QaFlagReason.INLINE_MARKUP_DROPPED in qa.reasons)
        assertFalse(QaFlagReason.PLACEHOLDER_INTEGRITY in qa.reasons)

        // Export TRANSLATION_ONLY -> all 3 Task lines + EmbeddingGemma are Burmese, code intact, bold intact on last line, zero leaks!
        val exported = MarkdownOutputAdapter().renderToString(
            document = book.document,
            model = model,
            records = res.records,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                flaggedBlockIds = flaggedIds,
            ),
        )
        assertFalse("Task 1.1" in exported.content)
        assertFalse("Task 1.2" in exported.content)
        assertFalse("Task 2.1" in exported.content)
        assertTrue("`myX-Semantic`" in exported.content)
        assertTrue("**\u1021\u101b\u1031\u1038\u1000\u103c\u102e\u1038\u1019\u103e\u1010\u103a\u1001\u103b\u1000\u103a**" in exported.content)
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(exported.content))
    }

    @Test
    fun markdownDroppedImageAndFootnoteRepairedAtBlockEndWithZeroLeaks() = runTest {
        val md = "Inspect ![diagram](arch.png) before step[^note1] **important**.\n"
        val book = (MarkdownInputAdapter().extract(mdWorkspace("repair.md"), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        val block = book.document.blocks.single()
        assertTrue("Expected XIMG and XNOTE tokens in ${block.expectedPlaceholders}", block.expectedPlaceholders.any { it.startsWith("XIMG") })
        assertTrue(block.expectedPlaceholders.any { it.startsWith("XNOTE") })

        val pair = LanguagePair("en", "my")
        val dropAtomsAndEmphasis = object : TranslationProvider {
            override val providerId: String = "drop-atoms"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult {
                return ProviderResult.Completed(
                    text = "\u1021\u1006\u1004\u103a\u1037\u1000\u102d\u102f \u1005\u1005\u103a\u1006\u1031\u1038\u1015\u102b\u104b",
                    truncated = false,
                    metrics = ProviderMetrics(wallMs = 1.0),
                )
            }
            override fun cancel() {}
        }

        val res = SequentialDocumentTranslator(dropAtomsAndEmphasis, clock = { 0L }).translate(book.document, pair)
        val record = res.records.single()
        assertEquals(BlockStatus.COMPLETED, record.status)
        assertTrue(TranslationWarning.INLINE_MARKUP_DROPPED in record.warnings)
        assertTrue(TranslationWarning.MARKER_REPAIRED in record.warnings)

        val qa = TranslationQaEvaluator.evaluate(block, record, pair)
        assertTrue(QaFlagReason.INLINE_MARKUP_DROPPED in qa.reasons)
        assertTrue(QaFlagReason.MARKER_REPAIRED in qa.reasons)
        assertFalse(QaFlagReason.PLACEHOLDER_INTEGRITY in qa.reasons)

        val exported = MarkdownOutputAdapter().renderToString(
            document = book.document,
            model = model,
            records = res.records,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                flaggedBlockIds = setOf(block.id),
            ),
        )
        assertTrue("![diagram](arch.png)" in exported.content)
        assertTrue("[^note1]" in exported.content)
        assertTrue(exported.content.trimEnd().endsWith("[^note1]") || exported.content.trimEnd().endsWith("![diagram](arch.png)"))
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(exported.content))
    }

    @Test
    fun epubPreservesMarkHighlightAndRepairsDroppedImageAndNoteReference() = runTest {
        val xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <p>Keep <mark>key highlight</mark> here.</p>
                <p>See icon <img src="star.png" alt="star"/> and note<a epub:type="noteref" href="#fn1">1</a> now.</p>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val extracted = XhtmlBlockExtractor.extractChapter(xhtml, "OEBPS/ch1.xhtml")
        assertEquals(2, extracted.size)
        assertTrue("XMARK1X" in extracted[0].expectedPlaceholders)
        assertTrue(extracted[1].expectedPlaceholders.any { it.startsWith("XIMG") })
        assertTrue(extracted[1].expectedPlaceholders.any { it.startsWith("XNOTE") })

        val epubBytes = buildMinimalEpub(
            ch1Body = """
                <p>Keep <mark>key highlight</mark> here.</p>
                <p>See icon <img src="star.png" alt="star"/> and note<a epub:type="noteref" href="#fn1">1</a> now.</p>
            """.trimIndent(),
        )
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "epub_ws"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream(epubBytes::inputStream, "stage2_mark.epub") as EpubIntakeResult.Valid
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )
        val docRes = pipeline.extractLoadedBook(intake.workspace)
        val extractedDoc = docRes as ai.voxnexus.mt.demo.epub.EpubExtractionResult.Success
        val book = LoadedEpubBook(intake.workspace, extractedDoc.document, extractedDoc.reconstruction)

        val provider = object : TranslationProvider {
            override val providerId: String = "epub-mark-repair"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult {
                val out = if ("XMARK1X" in request.text) {
                    request.text.replace("key highlight", "\u1021\u1013\u102d\u1000\u1021\u1001\u103b\u1000\u103a")
                        .replace("Keep", "\u1011\u102d\u1014\u103a\u1038\u101e\u102d\u1019\u103a\u1038")
                        .replace("here.", "\u1024\u1010\u103d\u1004\u103a\u104b")
                } else {
                    // Drop both XIMG1X and XNOTE1X to test repair re-append
                    "\u1021\u102d\u102f\u1004\u103a\u1000\u103d\u1014\u103a\u1014\u103e\u1004\u103a\u1037 \u1019\u103e\u1010\u103a\u1001\u103b\u1000\u103a\u1000\u102d\u102f \u1000\u103c\u100a\u103a\u1037\u1015\u102b\u104b"
                }
                return ProviderResult.Completed(out, truncated = false, metrics = ProviderMetrics(wallMs = 1.0))
            }
            override fun cancel() {}
        }

        val trRes = pipeline.translateBook(book, SequentialDocumentTranslator(provider, clock = { 0L }), LanguagePair("en", "my"))
        assertEquals(BlockStatus.COMPLETED, trRes.records[0].status)
        assertEquals(BlockStatus.COMPLETED, trRes.records[1].status)
        assertTrue(TranslationWarning.MARKER_REPAIRED in trRes.records[1].warnings)

        val outEpub = File(tempFolder.root, "stage2_out.epub")
        val exported = pipeline.exportBook(
            book = book,
            records = trRes.records,
            outputFile = outEpub,
            options = EpubExportOptions(
                mode = EpubOutputMode.TRANSLATION_ONLY,
                targetLanguageTag = "my",
                flaggedBlockIds = setOf(book.document.blocks[1].id),
            ),
        ) as EpubExportResult.Success

        ZipFile(exported.outputFile).use { zip ->
            val ch1Xml = zip.getInputStream(zip.getEntry("OEBPS/ch1.xhtml")).readBytes().toString(StandardCharsets.UTF_8)
            assertTrue(
                "Expected <mark> around translated highlight in: $ch1Xml",
                Regex("<mark[^>]*>\\s*\u1021\u1013\u102d\u1000\u1021\u1001\u103b\u1000\u103a\\s*</mark>").containsMatchIn(ch1Xml),
            )
            assertTrue("src=\"star.png\"" in ch1Xml)
            assertTrue("href=\"#fn1\"" in ch1Xml)
            assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(ch1Xml))
        }
    }

    @Test
    fun processingVersionAndCopyThroughCacheGuardInvalidateStaleSegmentsAndReportUntrackedEdited() = runTest {
        assertEquals(2, TranslationCacheKeys.PROCESSING_VERSION)
        val md = """
            # Ch 1

            **Task 1.1: Update Non-Destructive State Machine**

            First **edited** note.

            # Ch 2

            Clean **second** paragraph.
        """.trimIndent() + "\n"

        val book = (MarkdownInputAdapter().extract(mdWorkspace("cache.md"), md) as BookExtractionResult.Success).book
        val store = InMemoryEpubPersistenceStore()
        val pair = LanguagePair("en", "my")
        val legacyCoord = EpubPersistenceCoordinator(store, processingVersion = 1)
        val legacyState = legacyCoord.rehydrateLoadedBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 10L)

        // Simulate legacy v1 DONE copy-through output AND a legacy v1 EDITED segment AND a v1 cache entry
        val taskBlock = book.document.blocks[1]
        val editedBlock = book.document.blocks[2]
        legacyCoord.persistLoadedBlockOutcome(
            jobId = legacyState.jobId,
            book = book,
            record = ai.voxnexus.mt.demo.document.TranslationRecord(
                documentId = book.document.id,
                blockId = taskBlock.id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = taskBlock.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = taskBlock.sourceText, // English copy-through stored as DONE under v1!
            ),
            previousAttempts = 0,
            nowMs = 20L,
        )
        legacyCoord.markLoadedSegmentEdited(legacyState.jobId, book, editedBlock.id, pair, "user custom edit", nowMs = 30L)

        // Rehydrate under Stage 2 (processingVersion = 2):
        // - Legacy v1 copy-through DONE segment is invalidated to PENDING (NOT reused!)
        // - Legacy v1 EDITED segment IS preserved, AND FormattingTracker reports it UNTRACKED (never false 0!)
        val currentCoord = EpubPersistenceCoordinator(store)
        val upgraded = currentCoord.rehydrateLoadedBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 100L)
        assertNull("Pre-Stage-2 copy-through segment must not be reused", upgraded.reusableRecords[taskBlock.id])
        assertEquals(SegmentStatus.PENDING, upgraded.segmentsByBlock[taskBlock.id]?.status)
        assertEquals("user custom edit", upgraded.reusableRecords[editedBlock.id]?.translatedText)
        assertEquals(SegmentStatus.EDITED, upgraded.segmentsByBlock[editedBlock.id]?.status)

        val expectedHashes = book.document.blocks.associate { it.id to currentCoord.expectedCacheSourceHash(it) }
        val summary = FormattingTracker.summarize(
            blocks = book.document.blocks,
            chapterKeyForBlock = { book.chapterPathFor(it) },
            chapterTitlesByKey = book.chapters.associate { it.key to it.label.orEmpty() },
            totalSections = book.chapters.size,
            segmentStates = upgraded.segmentsByBlock,
            records = upgraded.reusableRecords,
            expectedTrackedSourceHashes = expectedHashes,
        )
        assertEquals(0, summary.formattingLostSectionsCount)
        assertEquals(1, summary.untrackedSegmentsCount)
        assertEquals(1, summary.untrackedSectionsCount)
        assertTrue(summary.affectedChapters.any { it.untrackedCount == 1 })

        // Even under same hash, cache hit returning copy-through is rejected
        val sameHash = currentCoord.expectedCacheSourceHash(taskBlock)
        store.putCachedTranslation(TranslationCacheEntry(sameHash, "en", "my", taskBlock.sourceText, 200L))
        val recheck = currentCoord.rehydrateLoadedBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 300L)
        assertNull(recheck.reusableRecords[taskBlock.id])
    }

    @Test
    fun controllerPreExportSummaryMatchesReviewCountsAndCountsTruncatedHtmlBlocks() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val md = """
                # Chapter One

                **Task 1.1: Global Vault Redaction Pipeline Setup**

                First line  
                <span>${"Overlong HTML block bypassing chunking ".repeat(20)}</span>

                # Chapter Two

                Normal **clean** sentence here.
            """.trimIndent() + "\n"
            val mdFile = File(tempFolder.root, "ctrl.md")
            mdFile.writeText(md)
            val importer = BookWorkspaceImporter(
                workspaceRoot = File(tempFolder.root, "book_ws"),
                freeSpaceProvider = { 512L * 1024L * 1024L },
            )
            val provider = object : TranslationProvider {
                override val providerId: String = "ctrl-sim"
                override val supportedLanguages: List<String> = listOf("en", "my")
                override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult {
                    return when {
                        "Task 1.1" in request.text && "XBOLD1X" in request.text ->
                            ProviderResult.Completed(request.text, truncated = false, metrics = ProviderMetrics(1.0))
                        "Task 1.1" in request.text ->
                            ProviderResult.Completed("\u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038 \u1041.\u1041", truncated = false, metrics = ProviderMetrics(1.0))
                        "Overlong HTML" in request.text ->
                            ProviderResult.Completed("[PART]", truncated = true, metrics = ProviderMetrics(1.0))
                        else ->
                            ProviderResult.Completed(
                                request.text.replace("clean", "\u101e\u1014\u103a\u1037\u101b\u103e\u1004\u103a\u1038"),
                                truncated = false,
                                metrics = ProviderMetrics(1.0),
                            )
                    }
                }
                override fun cancel() {}
            }
            val controller = EpubSessionController(
                scope = this,
                pairProvider = { UiLanguagePair("en", "my") },
                translatorFactory = { SequentialDocumentTranslator(provider) },
                ioDispatcher = mainDispatcher,
                defaultDispatcher = mainDispatcher,
                persistenceStore = InMemoryEpubPersistenceStore(),
                providerFactory = { provider },
            )

            controller.importAnyBook { onProgress, isCancelled ->
                importer.importStream(mdFile::inputStream, "ctrl.md", mdFile.length(), onProgress, isCancelled)
            }
            advanceUntilIdle()
            controller.translateOrStop()
            advanceUntilIdle()

            val state = controller.state.value
            val summary = state.preExportSummary
            assertNotNull(summary)
            summary!!
            assertEquals(state.passedBlocks, summary.passedCount)
            assertEquals(state.flaggedBlocks, summary.flaggedCount)
            assertEquals(state.failedBlocks, summary.failedCount)
            assertEquals(state.editedBlocks, summary.editedCount)
            assertEquals(state.chapters.size, summary.totalSections)
            assertTrue(summary.failedCount >= 1)
            assertTrue(summary.formattingLostSectionsCount >= 1)
            assertTrue(summary.isDraft)
            assertTrue(summary.affectedChapters.any { it.chapterTitle == "Chapter One" })
            assertTrue(summary.failedCountsByError.isNotEmpty())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun summarizeFailedErrorsGroupsOrdersAndNormalizesBlankDetails() {
        val grouped = FormattingTracker.summarizeFailedErrors(
            listOf(
                "cloud-outcome-unknown",
                "output-truncated",
                "cloud-outcome-unknown",
                "   ",
                null,
                "cloud-outcome-unknown",
                "alpha-err",
            ),
        )
        assertEquals(
            linkedMapOf(
                "cloud-outcome-unknown" to 3,
                "unknown" to 2,
                "alpha-err" to 1,
                "output-truncated" to 1,
            ),
            grouped,
        )
        assertEquals(listOf("cloud-outcome-unknown", "unknown", "alpha-err", "output-truncated"), grouped.keys.toList())
        assertTrue(FormattingTracker.summarizeFailedErrors(emptyList()).isEmpty())
    }

    private fun buildMinimalEpub(ch1Body: String): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun addStored(name: String, data: ByteArray) {
                val entry = ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = data.size.toLong()
                    compressedSize = data.size.toLong()
                    crc = CRC32().apply { update(data) }.value
                }
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
            fun addDeflated(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            addDeflated(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:1234</dc:identifier><dc:title>Mark Test</dc:title><dc:language>en</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="ch1"/></spine></package>""",
            )
            addDeflated(
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="ch1.xhtml">Chapter One</a></li></ol></nav></body></html>""",
            )
            addDeflated(
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Ch1</title></head><body>$ch1Body</body></html>""",
            )
        }
        return baos.toByteArray()
    }
}
