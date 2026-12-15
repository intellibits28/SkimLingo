package ai.voxnexus.mt.demo.txt

import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.book.BookIntakeResult
import ai.voxnexus.mt.demo.book.BookReconstructionPayload
import ai.voxnexus.mt.demo.book.BookTranslationPipeline
import ai.voxnexus.mt.demo.book.BookWorkspace
import ai.voxnexus.mt.demo.book.BookWorkspaceImporter
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.translation.BlockProgress
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslationOptions
import ai.voxnexus.mt.demo.translation.DocumentTranslationResult
import ai.voxnexus.mt.demo.translation.DocumentTranslator
import ai.voxnexus.mt.demo.ui.EpubPhase
import ai.voxnexus.mt.demo.ui.EpubSessionController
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
import java.nio.charset.Charset
import ai.voxnexus.mt.demo.ui.LanguagePair as UiLanguagePair

class TxtAdapterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun workspaceFor(name: String): BookWorkspace = BookWorkspace(
        workspaceId = "ws-txt-1",
        workspaceDir = tempFolder.root,
        sourceCopyFile = File(tempFolder.root, "source.txt"),
        displayName = name,
        sourceRevision = SourceRevision("txt-v1:100:def"),
        sourceSha256 = "def456",
        format = BookFormat.TEXT,
    )

    @Test
    fun cleanTxtWithVariousChapterHeadingPatterns() {
        val cleanBook = """
            Chapter 1: Arrival

            The boat reached the quiet harbor before sunrise.

            CHAPTER 2

            Mist clung to the wooden piers along the bay.

            PART III

            A short all-caps title below follows next.

            THE NORTHERN ROAD

            They packed their bags and walked north.

            4. Harbor Lights

            Lanterns flickered along the stone seawall.
        """.trimIndent()

        val extraction = TxtInputAdapter().extract(workspaceFor("novel.txt"), cleanBook)
        assertTrue(extraction is BookExtractionResult.Success)
        val book = (extraction as BookExtractionResult.Success).book
        assertEquals(5, book.chapters.size)
        assertEquals("Chapter 1: Arrival", book.chapters[0].label)
        assertEquals("CHAPTER 2", book.chapters[1].label)
        assertEquals("PART III", book.chapters[2].label)
        assertEquals("THE NORTHERN ROAD", book.chapters[3].label)
        assertEquals("4. Harbor Lights", book.chapters[4].label)
        assertEquals(5, book.document.blocks.count { it.kind == ContentKind.HEADING })
    }

    @Test
    fun webpageCopyHardWrapRepairAndSingleChapterFallback() {
        val webpageCopy = """
            When copying articles from older web pages, sentences are often broken
            mid-clause across multiple short lines even though they belong
            together in the very same paragraph.

            Here is a uniformly wrapped paragraph where the first sentence reaches
            the fixed column width right before the next sentence begins on line 2.
            Keeping the two sentences in one paragraph preserves natural flow.

            - First bullet item
            - Second bullet item
        """.trimIndent()

        val extraction = TxtInputAdapter().extract(workspaceFor("webpage.txt"), webpageCopy) as BookExtractionResult.Success
        val book = extraction.book
        assertEquals(1, book.chapters.size)
        assertEquals("webpage", book.chapters[0].label)
        assertEquals(4, book.document.blocks.size)

        assertEquals(
            "When copying articles from older web pages, sentences are often broken mid-clause across multiple short lines even though they belong together in the very same paragraph.",
            book.document.blocks[0].sourceText,
        )
        assertEquals(
            "Here is a uniformly wrapped paragraph where the first sentence reaches the fixed column width right before the next sentence begins on line 2. Keeping the two sentences in one paragraph preserves natural flow.",
            book.document.blocks[1].sourceText,
        )
        assertEquals("- First bullet item", book.document.blocks[2].sourceText)
        assertEquals("- Second bullet item", book.document.blocks[3].sourceText)
    }

    @Test
    fun dialogueLinesAreNeverJoinedTogetherOrIntoNarration() {
        val dialogueTxt = """
            The door creaked open in the dark hallway.
            "Who is there?" asked Mina quietly.
            "Only me," replied Ko Latt from the porch.
            \u201CWait until the rain stops,\u201D she whispered.
            \u2014 I have to leave before dawn.
            -- Then take the lantern with you.
        """.trimIndent()
            .replace("\\u201C", "\u201C")
            .replace("\\u201D", "\u201D")
            .replace("\\u2014", "\u2014")

        val repaired = TxtHardWrapRepair.repair(dialogueTxt)
        assertEquals(6, repaired.size)
        assertEquals("The door creaked open in the dark hallway.", repaired[0].text)
        assertEquals("\"Who is there?\" asked Mina quietly.", repaired[1].text)
        assertEquals("\"Only me,\" replied Ko Latt from the porch.", repaired[2].text)
        assertEquals("\u201CWait until the rain stops,\u201D she whispered.", repaired[3].text)
        assertEquals("\u2014 I have to leave before dawn.", repaired[4].text)
        assertEquals("-- Then take the lantern with you.", repaired[5].text)
    }

    @Test
    fun nonUtf8TxtImportsWithFallbackNoticeAndExportsBilingualAndTranslationOnly() {
        val cp1252Text = "Chapter 1\r\n\r\n\u201CHello,\u201D she said \u2014 welcome to the caf\u00e9.\r\n"
        val cp1252Bytes = cp1252Text.toByteArray(Charset.forName("windows-1252"))

        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream({ cp1252Bytes.inputStream() }, "story.txt")
        assertTrue(intake is BookIntakeResult.Valid)
        val valid = intake as BookIntakeResult.Valid
        assertEquals(BookFormat.TEXT, valid.workspace.format)
        assertEquals("windows-1252", valid.workspace.detectedEncoding)
        assertTrue(valid.workspace.encodingFallbackUsed)

        val pipeline = BookTranslationPipeline()
        val extraction = pipeline.extractLoadedBook(valid.workspace, valid.decodedText) as BookExtractionResult.Success
        val book = extraction.book
        val model = (book.payload as BookReconstructionPayload.Text).model
        val pair = LanguagePair("en", "my")
        val records = listOf(
            TranslationRecord(
                documentId = book.document.id,
                blockId = book.document.blocks[0].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = book.document.blocks[0].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "\u1021\u1001\u1014\u103a\u1038 \u1041",
            ),
            TranslationRecord(
                documentId = book.document.id,
                blockId = book.document.blocks[1].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = book.document.blocks[1].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b\u104b",
            ),
        )

        assertEquals(
            "story_my_bilingual.txt",
            pipeline.suggestedExportFileName("story.txt", EpubOutputMode.BILINGUAL, "my", BookFormat.TEXT),
        )
        assertEquals(
            "story_my.txt",
            pipeline.suggestedExportFileName("story.txt", EpubOutputMode.TRANSLATION_ONLY, "my", BookFormat.TEXT),
        )

        val bilingualOut = File(tempFolder.root, "story_my_bilingual.txt")
        val bilingualRes = pipeline.exportBook(book, records, bilingualOut, EpubExportOptions(mode = EpubOutputMode.BILINGUAL))
        assertTrue(bilingualRes is EpubExportResult.Success)
        assertEquals(
            "Chapter 1\n\n\u1021\u1001\u1014\u103a\u1038 \u1041\n\n\u201CHello,\u201D she said \u2014 welcome to the caf\u00e9.\n\n\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b\u104b\n",
            bilingualOut.readText(),
        )

        val trOnlyOut = File(tempFolder.root, "story_my.txt")
        val trOnlyRes = TxtOutputAdapter().export(
            document = book.document,
            model = model,
            records = records,
            outputFile = trOnlyOut,
            options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY),
        )
        assertTrue(trOnlyRes is EpubExportResult.Success)
        assertEquals("\u1021\u1001\u1014\u103a\u1038 \u1041\n\n\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b\u104b\n", trOnlyOut.readText())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun controllerReusesPersistenceAndCacheForMarkdownAndTxt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        var translateCalls = 0
        val fakeTranslator = object : DocumentTranslator {
            override suspend fun translate(
                document: TranslationDocument,
                pair: LanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val records = mutableListOf<TranslationRecord>()
                for ((idx, block) in document.blocks.withIndex()) {
                    val existing = options.existingRecords[block.id]
                    if (existing != null) {
                        records += existing
                        continue
                    }
                    translateCalls++
                    val rec = TranslationRecord(
                        documentId = document.id,
                        blockId = block.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = block.sourceHash,
                        pair = pair,
                        status = BlockStatus.COMPLETED,
                        translatedText = "\u1018\u102c\u101e\u102c\u1015\u103c\u1014\u103a ${idx + 1}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                    onProgress(BlockProgress(idx + 1, document.blocks.size, block.id))
                }
                return DocumentTranslationResult(
                    documentId = document.id,
                    sourceRevision = document.sourceRevision,
                    pair = pair,
                    records = records,
                    cancelled = false,
                    truncated = false,
                    aggregateMetrics = ai.voxnexus.mt.demo.document.ProviderMetrics(wallMs = 5.0),
                )
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { UiLanguagePair("en", "my") },
            translatorFactory = { fakeTranslator },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
        )

        val mdBytes = "# Notes\n\nFirst paragraph.\n".toByteArray()
        controller.importAnyBook { onProgress, isCancelled ->
            importer.importStream({ mdBytes.inputStream() }, "notes.md", onProgress = onProgress, isCancelled = isCancelled)
        }
        advanceUntilIdle()
        assertEquals(BookFormat.MARKDOWN, controller.state.value.bookFormat)
        assertEquals("notes_my_bilingual.md", controller.suggestedExportFileName())

        controller.translateOrStop()
        advanceUntilIdle()
        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertEquals(2, translateCalls)

        // Re-import identical content -> resumes from persisted segment_states
        controller.clearBook()
        advanceUntilIdle()
        controller.importAnyBook { onProgress, isCancelled ->
            importer.importStream({ mdBytes.inputStream() }, "notes_copy.md", onProgress = onProgress, isCancelled = isCancelled)
        }
        advanceUntilIdle()
        assertEquals(2, controller.state.value.restoredBlocksCount)
        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertFalse(controller.state.value.encodingFallbackUsed)

        // Import a different document sharing the same 2 blocks -> hits translation_cache!
        val mdBytes2 = "# Notes\n\nFirst paragraph.\n\nNew paragraph.\n".toByteArray()
        controller.clearBook()
        advanceUntilIdle()
        controller.importAnyBook { onProgress, isCancelled ->
            importer.importStream({ mdBytes2.inputStream() }, "notes_v2.md", onProgress = onProgress, isCancelled = isCancelled)
        }
        advanceUntilIdle()
        assertEquals(2, controller.state.value.cacheHitsCount)
        assertEquals(2, controller.state.value.restoredBlocksCount)
        assertEquals(3, controller.state.value.totalBlocks)
    }
}
