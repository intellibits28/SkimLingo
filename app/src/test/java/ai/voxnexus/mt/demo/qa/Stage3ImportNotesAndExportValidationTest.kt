package ai.voxnexus.mt.demo.qa

import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.book.BookReconstructionPayload
import ai.voxnexus.mt.demo.book.BookWorkspaceImporter
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubArchiveValidator
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExportWarningCode
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubSafetyConfig
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.markdown.MarkdownInputAdapter
import ai.voxnexus.mt.demo.markdown.MarkdownOutputAdapter
import ai.voxnexus.mt.demo.persistence.EpubPersistenceCoordinator
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import ai.voxnexus.mt.demo.txt.TxtInputAdapter
import ai.voxnexus.mt.demo.txt.TxtOutputAdapter
import ai.voxnexus.mt.demo.ui.EpubSessionController
import ai.voxnexus.mt.demo.ui.LanguagePair as UiLanguagePair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class Stage3ImportNotesAndExportValidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun epubImportPreservesTableMathMlAndPreBlocksListsPerChapterNotesAndRecomputesOnReopen() = runTest {
        val ch1Body = """
            <h1>Chapter One</h1>
            <p>Normal prose line.</p>
            <table><tr><th>Key</th><td>Value</td></tr></table>
            <math xmlns="http://www.w3.org/1998/Math/MathML"><mrow><mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup></mrow></math>
            <pre><code>fun main() {
  println("ok")
}</code></pre>
            <p>Inline formula <math xmlns="http://www.w3.org/1998/Math/MathML"><mi>x</mi></math> end.</p>
        """.trimIndent()
        val ch2Body = """
            <h2>Chapter Two</h2>
            <blockquote>Lead quote<pre>indented()</pre><p>Inner quote</p></blockquote>
            <svg xmlns="http://www.w3.org/2000/svg"><text>FIG</text></svg>
        """.trimIndent()

        val epubFile = File(tempFolder.root, "stage3_import.epub").apply {
            writeBytes(buildTwoChapterEpub(ch1Body, ch2Body))
        }
        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_epub"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream(epubFile::inputStream, "stage3_import.epub", epubFile.length())
            as ai.voxnexus.mt.demo.book.BookIntakeResult.Valid

        val pipeline = ai.voxnexus.mt.demo.book.BookTranslationPipeline()
        val book = (pipeline.extractLoadedBook(intake.workspace) as BookExtractionResult.Success).book

        // Only 4 translatable blocks (h1, p in ch1; h2, blockquote/p in ch2) - inline-math <p> & nested <pre> not mangled!
        assertEquals(
            listOf("Chapter One", "Normal prose line.", "Chapter Two", "Lead quote", "Inner quote"),
            book.document.blocks.map { it.sourceText },
        )

        val report = book.importReport
        assertEquals(6, report.totalPreservedCount)
        assertEquals(2, report.chaptersWithNotes.size)

        val ch1Notes = report.chaptersWithNotes.first { it.chapterKey == "OEBPS/ch1.xhtml" }
        assertEquals(4, ch1Notes.totalCount)
        assertEquals(1, ch1Notes.countsByKind[PreservedBlockKind.TABLE])
        assertEquals(2, ch1Notes.countsByKind[PreservedBlockKind.MATH])
        assertEquals(1, ch1Notes.countsByKind[PreservedBlockKind.PREFORMATTED_CODE])
        assertTrue(ch1Notes.notes.any { it.location == "OEBPS/ch1.xhtml#body/table[0]" })
        assertTrue(ch1Notes.notes.any { it.location == "OEBPS/ch1.xhtml#body/math[0]" })
        assertTrue(ch1Notes.notes.any { it.location == "OEBPS/ch1.xhtml#body/pre[0]" })
        assertTrue(ch1Notes.notes.any { it.location == "OEBPS/ch1.xhtml#body/p[1]" })

        val ch2Notes = report.chaptersWithNotes.first { it.chapterKey == "OEBPS/ch2.xhtml" }
        assertEquals(2, ch2Notes.totalCount)
        assertEquals(1, ch2Notes.countsByKind[PreservedBlockKind.PREFORMATTED_CODE])
        assertEquals(1, ch2Notes.countsByKind[PreservedBlockKind.SVG_OR_MEDIA])

        // Translate cleanly and export both BILINGUAL and TRANSLATION_ONLY
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val store = InMemoryEpubPersistenceStore()
            val provider = object : TranslationProvider {
                override val providerId: String = "epub-s3"
                override val supportedLanguages: List<String> = listOf("en", "my")
                override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult =
                    ProviderResult.Completed(
                        "\u1019\u103c\u1014\u103a\u1019\u102c:${request.text}",
                        truncated = false,
                        metrics = ProviderMetrics(1.0),
                    )
                override fun cancel() {}
            }
            val controller = EpubSessionController(
                scope = this,
                pairProvider = { UiLanguagePair("en", "my") },
                translatorFactory = { SequentialDocumentTranslator(provider) },
                ioDispatcher = mainDispatcher,
                defaultDispatcher = mainDispatcher,
                persistenceStore = store,
                providerFactory = { provider },
            )
            controller.importAnyBook { onProgress, isCancelled ->
                importer.importStream(epubFile::inputStream, "stage3_import.epub", epubFile.length(), onProgress, isCancelled)
            }
            advanceUntilIdle()
            controller.translateOrStop()
            advanceUntilIdle()

            val stateAfterTranslate = controller.state.value
            assertEquals(0, stateAfterTranslate.failedBlocks)
            assertEquals(6, stateAfterTranslate.importReport.totalPreservedCount)
            assertEquals(6, stateAfterTranslate.preExportSummary?.preservedUnsupportedCount)

            // Mark block 0 as EDITED, reopen in fresh controller -> import notes preserved AND EDITED untouched
            val editedId = book.document.blocks.first().id
            controller.editSegmentTranslation(editedId, "\u1021\u1001\u1014\u103a\u1038 \u1041")
            advanceUntilIdle()

            val reopenedController = EpubSessionController(
                scope = this,
                pairProvider = { UiLanguagePair("en", "my") },
                translatorFactory = { SequentialDocumentTranslator(provider) },
                ioDispatcher = mainDispatcher,
                defaultDispatcher = mainDispatcher,
                persistenceStore = store,
                providerFactory = { provider },
            )
            reopenedController.importAnyBook { onProgress, isCancelled ->
                importer.importStream(epubFile::inputStream, "stage3_import.epub", epubFile.length(), onProgress, isCancelled)
            }
            advanceUntilIdle()
            val reopenedState = reopenedController.state.value
            assertEquals(6, reopenedState.importReport.totalPreservedCount)
            assertEquals(6, reopenedState.preExportSummary?.preservedUnsupportedCount)
            assertEquals(1, reopenedState.editedBlocks)
            val jobId = TranslationCacheKeys.jobId(intake.workspace.sourceSha256, "en", "my")
            val storedEdited = store.loadSegments(jobId).first { it.blockId == editedId }
            assertEquals(SegmentStatus.EDITED, storedEdited.status)
            assertEquals("\u1021\u1001\u1014\u103a\u1038 \u1041", storedEdited.translation)

            // Verify both bilingual and translation-only exports preserve table, math, pre verbatim!
            val records = book.document.blocks.mapIndexed { idx, b ->
                TranslationRecord(
                    documentId = book.document.id,
                    blockId = b.id,
                    sourceRevision = book.document.sourceRevision,
                    sourceHash = b.sourceHash,
                    pair = LanguagePair("en", "my"),
                    status = BlockStatus.COMPLETED,
                    translatedText = "\u1018\u102c\u101e\u102c$idx",
                )
            }
            for (mode in listOf(EpubOutputMode.BILINGUAL, EpubOutputMode.TRANSLATION_ONLY)) {
                val outFile = File(tempFolder.root, "out_${mode.name}.epub")
                val exportRes = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
                    sourceArchiveFile = epubFile,
                    document = book.document,
                    reconstruction = (book.payload as BookReconstructionPayload.Epub).metadata,
                    records = records,
                    outputFile = outFile,
                    options = EpubExportOptions(mode = mode, targetLanguageTag = "my"),
                )
                assertTrue("Export failed for $mode: $exportRes", exportRes is EpubExportResult.Success)
                ZipFile(outFile).use { zip ->
                    val ch1Out = zip.getInputStream(zip.getEntry("OEBPS/ch1.xhtml")).readBytes().toString(StandardCharsets.UTF_8)
                    val ch2Out = zip.getInputStream(zip.getEntry("OEBPS/ch2.xhtml")).readBytes().toString(StandardCharsets.UTF_8)
                    assertTrue("<table> preserved in $mode", "<th>Key</th><td>Value</td>" in ch1Out)
                    assertTrue("<math> preserved in $mode", "<mi>E</mi><mo>=</mo>" in ch1Out)
                    assertTrue("Inline math <p> preserved in $mode", "Inline formula <math" in ch1Out)
                    assertTrue("<pre> newline preserved in $mode", "fun main() {\n  println(\"ok\")\n}" in ch1Out)
                    assertTrue("Nested <pre> in blockquote preserved in $mode", "<pre>indented()</pre>" in ch2Out)
                    assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(ch1Out + ch2Out))
                }
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun markdownImportReportsFrontMatterCodeMathHtmlAndImagesWhilePipeTablesStayTranslatable() {
        val md = """
            ---
            title: Stage Three Doc
            ---

            # Intro

            ```kotlin
            val x = 1
            ```

            ${"$$"}
            x^2 + y^2 = z^2
            ${"$$"}

            <table><tr><td>raw html table</td></tr></table>

            ![arch](diagram.png)

            | Col A | Col B |
            | --- | --- |
            | Alpha | Beta |
        """.trimIndent() + "\n"

        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_md_notes"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream({ md.byteInputStream() }, "notes.md", md.length.toLong())
            as ai.voxnexus.mt.demo.book.BookIntakeResult.Valid
        val extracted = MarkdownInputAdapter().extract(intake.workspace, md) as BookExtractionResult.Success
        val report = extracted.book.importReport

        assertEquals(5, report.totalPreservedCount)
        assertEquals(1, report.countsByKind[PreservedBlockKind.FRONT_MATTER])
        assertEquals(1, report.countsByKind[PreservedBlockKind.PREFORMATTED_CODE])
        assertEquals(1, report.countsByKind[PreservedBlockKind.MATH])
        assertEquals(1, report.countsByKind[PreservedBlockKind.TABLE])
        assertEquals(1, report.countsByKind[PreservedBlockKind.SVG_OR_MEDIA])
        // GFM pipe table cells & heading remain translatable blocks
        assertTrue(extracted.book.document.blocks.any { it.sourceText == "Alpha" })
    }

    @Test
    fun epubExportValidationRejectsMissingSpinePlaceholderLeakAndBadMimetypeAndProtectsExistingFile() {
        val sourceBytes = buildTwoChapterEpub(
            ch1Body = "<p>First chapter line.</p>",
            ch2Body = "<p>Second chapter line.</p>",
        )
        val sourceFile = File(tempFolder.root, "val_src.epub").apply { writeBytes(sourceBytes) }
        val extracted = EpubInputAdapter().extract(
            sourceFile,
            ai.voxnexus.mt.demo.document.SourceRevision("epub:v1"),
            ai.voxnexus.mt.demo.document.DocumentId("doc:val"),
        ) as ai.voxnexus.mt.demo.epub.EpubExtractionResult.Success
        val pair = LanguagePair("en", "my")
        val records = extracted.document.blocks.mapIndexed { idx, b ->
            TranslationRecord(
                documentId = extracted.document.id,
                blockId = b.id,
                sourceRevision = extracted.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "\u1018\u102c\u101e\u102c $idx",
            )
        }

        val sentinel = "PREVIOUS_GOOD_EXPORT".toByteArray(StandardCharsets.UTF_8)
        val outDir = File(tempFolder.root, "atomic_epub_out").apply { mkdirs() }
        val outFile = File(outDir, "book_my.epub")

        fun assertCorruptionFailsPreservingSentinel(corruptHook: (File) -> Unit, expectedMsgFragment: String) {
            outFile.writeBytes(sentinel)
            val adapter = EpubOutputAdapter(
                config = EpubSafetyConfig(),
                freeSpaceProvider = { 512L * 1024L * 1024L },
                postWriteTempHook = corruptHook,
            )
            val res = adapter.export(
                sourceArchiveFile = sourceFile,
                document = extracted.document,
                reconstruction = extracted.reconstruction,
                records = records,
                outputFile = outFile,
                options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY, targetLanguageTag = "my"),
            )
            assertTrue("Expected Failure, got $res", res is EpubExportResult.Failure)
            val failure = res as EpubExportResult.Failure
            assertEquals(EpubValidationErrorCode.EXPORT_VALIDATION_FAILED, failure.issue.code)
            assertTrue(
                "Unexpected failure message: ${failure.issue.message}",
                expectedMsgFragment in failure.issue.message,
            )
            assertArrayEquals("Existing output file must stay untouched", sentinel, outFile.readBytes())
            assertEquals(listOf("book_my.epub"), outDir.list()?.toList().orEmpty())
        }

        // 1. Missing spine item
        assertCorruptionFailsPreservingSentinel(
            corruptHook = { tmp ->
                rewriteZipWithoutEntry(tmp, "OEBPS/ch2.xhtml")
            },
            expectedMsgFragment = "OEBPS/ch2.xhtml",
        )

        // 2. Placeholder leak in XHTML text node
        assertCorruptionFailsPreservingSentinel(
            corruptHook = { tmp ->
                replaceZipEntryText(tmp, "OEBPS/ch1.xhtml") { xml ->
                    xml.replace("\u1018\u102c\u101e\u102c 0", "Leaked XBOLD1X token")
                }
            },
            expectedMsgFragment = "XBOLD1X",
        )

        // 3. Compressed / non-first mimetype
        assertCorruptionFailsPreservingSentinel(
            corruptHook = { tmp ->
                compressMimetypeInZip(tmp)
            },
            expectedMsgFragment = "mimetype",
        )

        // 4. Clean export atomically replaces sentinel AND tolerates base64 data URI containing XABC1X
        val srcWithDataUri = File(tempFolder.root, "val_data_uri.epub").apply {
            writeBytes(
                buildTwoChapterEpub(
                    ch1Body = """<p>Caption <img src="data:image/png;base64,AAAAXABC1XAAAA==" alt="ok"/> line.</p>""",
                    ch2Body = "<p>Second chapter line.</p>",
                ),
            )
        }
        val exData = EpubInputAdapter().extract(
            srcWithDataUri,
            ai.voxnexus.mt.demo.document.SourceRevision("epub:v2"),
            ai.voxnexus.mt.demo.document.DocumentId("doc:uri"),
        ) as ai.voxnexus.mt.demo.epub.EpubExtractionResult.Success
        val recsData = exData.document.blocks.mapIndexed { idx, b ->
            TranslationRecord(
                documentId = exData.document.id,
                blockId = b.id,
                sourceRevision = exData.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = if (idx == 0) "\u1015\u102f\u1036 XIMG1X \u1005\u102c\u104b" else "\u1012\u102f\u1010\u102d\u101a",
            )
        }
        outFile.writeBytes(sentinel)
        val okRes = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }).export(
            sourceArchiveFile = srcWithDataUri,
            document = exData.document,
            reconstruction = exData.reconstruction,
            records = recsData,
            outputFile = outFile,
            options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY, targetLanguageTag = "my"),
        )
        assertTrue("Clean export failed: $okRes", okRes is EpubExportResult.Success)
        assertFalse(outFile.readBytes().contentEquals(sentinel))
        assertTrue(EpubArchiveValidator().validate(outFile) is EpubArchiveValidator.ValidationOutcome.Valid)

        // 5. One oversized failing chapter warns and preserves its original while second chapter exports translated
        val longCh1Source = File(tempFolder.root, "fallback_ch1.epub").apply {
            writeBytes(
                buildTwoChapterEpub(
                    ch1Body = "<p>${"Oversized chapter one sentence. ".repeat(35)}</p>",
                    ch2Body = "<p>Compact chapter two sentence.</p>",
                ),
            )
        }
        val exFallback = EpubInputAdapter().extract(
            longCh1Source,
            ai.voxnexus.mt.demo.document.SourceRevision("epub:fb"),
            ai.voxnexus.mt.demo.document.DocumentId("doc:fb"),
        ) as ai.voxnexus.mt.demo.epub.EpubExtractionResult.Success
        val fbRecords = exFallback.document.blocks.mapIndexed { idx, b ->
            TranslationRecord(
                documentId = exFallback.document.id,
                blockId = b.id,
                sourceRevision = exFallback.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = if (idx == 0) "X".repeat(1400) else "\u1000\u103b\u1005\u103a\u101c\u1005\u103a",
            )
        }
        val fbOut = File(outDir, "fallback_ok.epub")
        val fbRes = EpubOutputAdapter(
            config = EpubSafetyConfig(maxSingleTextEntryBytes = 1500L),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        ).export(
            sourceArchiveFile = longCh1Source,
            document = exFallback.document,
            reconstruction = exFallback.reconstruction,
            records = fbRecords,
            outputFile = fbOut,
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL, targetLanguageTag = "my"),
        )
        assertTrue("Expected Success with chapter fallback: $fbRes", fbRes is EpubExportResult.Success)
        val fbSuccess = fbRes as EpubExportResult.Success
        assertTrue(fbSuccess.warnings.any { it.code == EpubExportWarningCode.CHAPTER_FALLBACK_ORIGINAL_KEPT && it.chapterPath == "OEBPS/ch1.xhtml" })
        ZipFile(fbOut).use { zip ->
            val ch1Xml = zip.getInputStream(zip.getEntry("OEBPS/ch1.xhtml")).readBytes().toString(StandardCharsets.UTF_8)
            val ch2Xml = zip.getInputStream(zip.getEntry("OEBPS/ch2.xhtml")).readBytes().toString(StandardCharsets.UTF_8)
            assertFalse("XXXX" in ch1Xml)
            assertTrue("Oversized chapter one sentence." in ch1Xml)
            assertTrue("\u1000\u103b\u1005\u103a\u101c\u1005\u103a" in ch2Xml)
        }
    }

    @Test
    fun markdownAndTxtValidationRejectsPlaceholderLeakInvalidUtf8AndEmptyOutputWithoutClobbering() {
        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_md_txt"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val sentinel = "OLD_GOOD_TEXT\n".toByteArray(StandardCharsets.UTF_8)

        // Markdown leak + bad UTF-8 + empty -> fails and keeps OLD_GOOD_TEXT
        val mdSource = "# Heading\n\nParagraph text.\n"
        val mdIntake = importer.importStream({ mdSource.byteInputStream() }, "check.md", mdSource.length.toLong())
            as ai.voxnexus.mt.demo.book.BookIntakeResult.Valid
        val mdBook = (MarkdownInputAdapter().extract(mdIntake.workspace, mdSource) as BookExtractionResult.Success).book
        val mdModel = (mdBook.payload as BookReconstructionPayload.Markdown).model
        val mdRecords = mdBook.document.blocks.mapIndexed { idx, b ->
            TranslationRecord(
                documentId = mdBook.document.id,
                blockId = b.id,
                sourceRevision = mdBook.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = LanguagePair("en", "my"),
                status = BlockStatus.COMPLETED,
                translatedText = "\u1019\u103c\u1014\u103a $idx",
            )
        }
        val mdOut = File(tempFolder.root, "out_check.md")

        val mdBadCases: List<(File) -> Unit> = listOf(
            { f -> f.writeText("Broken XBOLD1X leak\n", StandardCharsets.UTF_8) },
            { f -> f.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41)) },
            { f -> f.writeText("", StandardCharsets.UTF_8) },
        )
        for (corrupt in mdBadCases) {
            mdOut.writeBytes(sentinel)
            val res = MarkdownOutputAdapter(postWriteTempHook = corrupt).export(
                document = mdBook.document,
                model = mdModel,
                records = mdRecords,
                outputFile = mdOut,
            )
            assertTrue(res is EpubExportResult.Failure)
            assertEquals(EpubValidationErrorCode.EXPORT_VALIDATION_FAILED, (res as EpubExportResult.Failure).issue.code)
            assertArrayEquals(sentinel, mdOut.readBytes())
        }

        val mdOk = MarkdownOutputAdapter().export(mdBook.document, mdModel, mdRecords, mdOut)
        assertTrue(mdOk is EpubExportResult.Success)
        assertTrue("\u1019\u103c\u1014\u103a 0" in mdOut.readText(StandardCharsets.UTF_8))

        // TXT record carrying leaked XNAME1X fails validation and preserves sentinel
        val txtSource = "Chapter 1\n\nSimple body line.\n"
        val txtIntake = importer.importStream({ txtSource.byteInputStream() }, "check.txt", txtSource.length.toLong())
            as ai.voxnexus.mt.demo.book.BookIntakeResult.Valid
        val txtBook = (TxtInputAdapter().extract(txtIntake.workspace, txtSource) as BookExtractionResult.Success).book
        val txtModel = (txtBook.payload as BookReconstructionPayload.Text).model
        val txtLeakedRecords = txtBook.document.blocks.mapIndexed { idx, b ->
            TranslationRecord(
                documentId = txtBook.document.id,
                blockId = b.id,
                sourceRevision = txtBook.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = LanguagePair("en", "my"),
                status = BlockStatus.COMPLETED,
                translatedText = if (idx == 1) "Bad XNAME1X leak" else "\u1021\u1001\u1014\u103a\u1038 \u1041",
            )
        }
        val txtOut = File(tempFolder.root, "out_check.txt").apply { writeBytes(sentinel) }
        val txtFail = TxtOutputAdapter().export(txtBook.document, txtModel, txtLeakedRecords, txtOut)
        assertEquals(
            EpubValidationErrorCode.EXPORT_VALIDATION_FAILED,
            (txtFail as EpubExportResult.Failure).issue.code,
        )
        assertArrayEquals(sentinel, txtOut.readBytes())

        val txtCleanRecords = txtBook.document.blocks.mapIndexed { idx, b ->
            TranslationRecord(
                documentId = txtBook.document.id,
                blockId = b.id,
                sourceRevision = txtBook.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = LanguagePair("en", "my"),
                status = BlockStatus.COMPLETED,
                translatedText = "\u1018\u102c\u101e\u102c $idx",
            )
        }
        val txtOk = TxtOutputAdapter().export(txtBook.document, txtModel, txtCleanRecords, txtOut)
        assertTrue(txtOk is EpubExportResult.Success)
        assertTrue("\u1018\u102c\u101e\u102c 1" in txtOut.readText(StandardCharsets.UTF_8))
    }

    @Test
    fun preflightCountsEqualReviewCountsOnMixedFixtureAndFlagsCopyThroughRemainsAfterRetry() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val ch1Body = """
                <h1>Chapter One</h1>
                <p>Clean normal sentence.</p>
                <p>Read <strong>bold emphasis</strong> carefully.</p>
                <p><strong>Task 1.2: Vault Auth Check</strong></p>
                <p>Failing segment line.</p>
                <p>Original kept line.</p>
                <p>Edited segment line.</p>
                <table><tr><th>A</th><td>B</td></tr></table>
                <pre><code>code()</code></pre>
            """.trimIndent()
            val epubBytes = buildSingleChapterEpub(ch1Body)
            val epubFile = File(tempFolder.root, "mixed_preflight.epub").apply { writeBytes(epubBytes) }
            val importer = BookWorkspaceImporter(
                workspaceRoot = File(tempFolder.root, "ws_mixed"),
                freeSpaceProvider = { 512L * 1024L * 1024L },
            )
            val store = InMemoryEpubPersistenceStore()
            val provider = object : TranslationProvider {
                override val providerId: String = "mixed-s3"
                override val supportedLanguages: List<String> = listOf("en", "my")
                override suspend fun translate(request: TranslationRequest, onPartial: (PartialTranslation) -> Unit): ProviderResult {
                    return when {
                        // Emphasis-fallback success (loses bold on retry -> FLAGGED INLINE_MARKUP_DROPPED)
                        "bold emphasis" in request.text && "XSTRONG1X" in request.text ->
                            ProviderResult.Completed(request.text, truncated = false, metrics = ProviderMetrics(1.0))
                        "bold emphasis" in request.text ->
                            ProviderResult.Completed("\u1005\u102c\u101c\u102f\u1036\u1038\u1019\u100a\u103a\u1038\u1000\u102d\u102f \u1016\u1010\u103a\u1015\u102b", truncated = false, metrics = ProviderMetrics(1.0))
                        // Copy-through remains BOTH on initial and after emphasis-stripped retry (Task 1.2 short heading!)
                        "Task 1.2" in request.text ->
                            ProviderResult.Completed(request.text, truncated = false, metrics = ProviderMetrics(1.0))
                        // Failed block
                        "Failing segment" in request.text ->
                            ProviderResult.Failed(TranslationFailure(TranslationFailureKind.INFERENCE_ERROR, false, "boom"))
                        else ->
                            ProviderResult.Completed("\u1019\u103c\u1014\u103a\u1019\u102c: ${request.text.take(8)}", truncated = false, metrics = ProviderMetrics(1.0))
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
                persistenceStore = store,
                providerFactory = { provider },
            )
            controller.importAnyBook { onProgress, isCancelled ->
                importer.importStream(epubFile::inputStream, "mixed_preflight.epub", epubFile.length(), onProgress, isCancelled)
            }
            advanceUntilIdle()
            controller.translateOrStop()
            advanceUntilIdle()

            // Review edits on two blocks: keep original on block 5, edit block 6
            val stateAfterRun = controller.state.value
            val reviewOrFailedIds = stateAfterRun.reviewItems.associateBy { it.blockOrder }
            assertEquals(3, stateAfterRun.flaggedBlocks + stateAfterRun.failedBlocks)

            // Verify Task 1.2 (blockOrder == 3) is FLAGGED with COPY_THROUGH_AFTER_RETRY
            val task12Item = reviewOrFailedIds[3]
            assertNotNull(task12Item)
            assertEquals(SegmentStatus.FLAGGED, task12Item!!.status)
            assertTrue(
                "Expected COPY_THROUGH_AFTER_RETRY in ${task12Item.qaFlags}",
                QaFlagReason.COPY_THROUGH_AFTER_RETRY in task12Item.qaFlags,
            )

            // Locate blocks 5 ("Original kept line.") and 6 ("Edited segment line.") via coordinator job segments
            val jobSegs = store.loadSegments(
                TranslationCacheKeys.jobId(
                    (importer.importStream(epubFile::inputStream, "mixed_preflight.epub", epubFile.length())
                        as ai.voxnexus.mt.demo.book.BookIntakeResult.Valid).workspace.sourceSha256,
                    "en",
                    "my",
                ),
            )
            val originalKeptSeg = jobSegs.first { "Original kept line" in it.sourceText }
            val editedSeg = jobSegs.first { "Edited segment line" in it.sourceText }

            controller.keepOriginalSegment(originalKeptSeg.blockId)
            advanceUntilIdle()
            controller.editSegmentTranslation(editedSeg.blockId, "\u1015\u103c\u1004\u103a\u1006\u1004\u103a\u1001\u103b\u1000\u103a")
            advanceUntilIdle()

            val finalState = controller.state.value
            val summary = finalState.preExportSummary!!
            // Single source of truth parity
            assertEquals(finalState.passedBlocks, summary.passedCount)
            assertEquals(finalState.flaggedBlocks, summary.flaggedCount)
            assertEquals(finalState.failedBlocks, summary.failedCount)
            assertEquals(finalState.editedBlocks, summary.editedCount)
            assertEquals(finalState.importReport.totalPreservedCount, summary.preservedUnsupportedCount)

            // Exact expected counts on this mixed 7-translatable-block + 2-preserved-block fixture:
            // Blocks: 0(DONE), 1(DONE), 2(FLAGGED INLINE_MARKUP_DROPPED), 3(FLAGGED COPY_THROUGH_AFTER_RETRY),
            // 4(FAILED), 5(PENDING/keepOriginal), 6(EDITED)
            // + Preserved: <table>, <pre> = 2
            assertEquals(7, summary.totalSegments)
            assertEquals(3, summary.passedCount) // b0 + b1 + b6(edited)
            assertEquals(1, summary.editedCount) // b6
            assertEquals(2, summary.flaggedCount) // b2 + b3
            assertEquals(1, summary.failedCount) // b4
            assertEquals(4, summary.translatedCount) // b0 + b1 + b2 + b6
            assertEquals(3, summary.keptOriginalCount) // b3(copy-through) + b4(failed) + b5(keepOriginal)
            assertEquals(1, summary.copyThroughAfterRetryCount) // b3
            assertEquals(2, summary.preservedUnsupportedCount) // <table> + <pre>
            assertTrue(summary.isDraft)
            assertTrue(summary.affectedChapters.single().copyThroughCount == 1)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun rewriteZipWithoutEntry(zipFile: File, excludedPath: String) {
        val outBytes = ByteArrayOutputStream()
        ZipFile(zipFile).use { zip ->
            ZipOutputStream(outBytes).use { zos ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name == excludedPath) continue
                    val data = zip.getInputStream(entry).readBytes()
                    val copy = ZipEntry(entry.name)
                    if (entry.name == "mimetype") {
                        copy.method = ZipEntry.STORED
                        copy.size = data.size.toLong()
                        copy.compressedSize = data.size.toLong()
                        copy.crc = CRC32().apply { update(data) }.value
                    } else {
                        copy.method = ZipEntry.DEFLATED
                    }
                    zos.putNextEntry(copy)
                    zos.write(data)
                    zos.closeEntry()
                }
            }
        }
        zipFile.writeBytes(outBytes.toByteArray())
    }

    private fun replaceZipEntryText(zipFile: File, targetPath: String, transform: (String) -> String) {
        val outBytes = ByteArrayOutputStream()
        ZipFile(zipFile).use { zip ->
            ZipOutputStream(outBytes).use { zos ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val raw = zip.getInputStream(entry).readBytes()
                    val data = if (entry.name == targetPath) {
                        transform(raw.toString(StandardCharsets.UTF_8)).toByteArray(StandardCharsets.UTF_8)
                    } else {
                        raw
                    }
                    val copy = ZipEntry(entry.name)
                    if (entry.name == "mimetype") {
                        copy.method = ZipEntry.STORED
                        copy.size = data.size.toLong()
                        copy.compressedSize = data.size.toLong()
                        copy.crc = CRC32().apply { update(data) }.value
                    } else {
                        copy.method = ZipEntry.DEFLATED
                    }
                    zos.putNextEntry(copy)
                    zos.write(data)
                    zos.closeEntry()
                }
            }
        }
        zipFile.writeBytes(outBytes.toByteArray())
    }

    private fun compressMimetypeInZip(zipFile: File) {
        val outBytes = ByteArrayOutputStream()
        ZipFile(zipFile).use { zip ->
            ZipOutputStream(outBytes).use { zos ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val data = zip.getInputStream(entry).readBytes()
                    val copy = ZipEntry(entry.name).apply {
                        method = ZipEntry.DEFLATED
                    }
                    zos.putNextEntry(copy)
                    zos.write(data)
                    zos.closeEntry()
                }
            }
        }
        zipFile.writeBytes(outBytes.toByteArray())
    }

    private fun buildSingleChapterEpub(ch1Body: String): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            addStored(zos, "mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            addDeflated(
                zos,
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:s3-1</dc:identifier><dc:title>Stage Three Book</dc:title><dc:language>en</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="ch1"/></spine></package>""",
            )
            addDeflated(
                zos,
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="ch1.xhtml">Chapter One</a></li></ol></nav></body></html>""",
            )
            addDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:math="http://www.w3.org/1998/Math/MathML"><head><title>Ch1</title></head><body>$ch1Body</body></html>""",
            )
        }
        return baos.toByteArray()
    }

    private fun buildTwoChapterEpub(ch1Body: String, ch2Body: String): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            addStored(zos, "mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            addDeflated(
                zos,
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:s3-2</dc:identifier><dc:title>Stage Three Multi</dc:title><dc:language>en</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/><item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="ch1"/><itemref idref="ch2"/></spine></package>""",
            )
            addDeflated(
                zos,
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol><li><a href="ch1.xhtml">Chapter One</a></li><li><a href="ch2.xhtml">Chapter Two</a></li></ol></nav></body></html>""",
            )
            addDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch1</title></head><body>$ch1Body</body></html>""",
            )
            addDeflated(
                zos,
                "OEBPS/ch2.xhtml",
                """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch2</title></head><body>$ch2Body</body></html>""",
            )
        }
        return baos.toByteArray()
    }

    private fun addStored(zos: ZipOutputStream, name: String, data: ByteArray) {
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

    private fun addDeflated(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }
}
