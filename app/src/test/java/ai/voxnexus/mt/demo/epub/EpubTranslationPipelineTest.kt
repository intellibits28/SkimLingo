package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.engine.NativeResult
import ai.voxnexus.mt.demo.engine.PartialListener
import ai.voxnexus.mt.demo.engine.TranslationBackend
import ai.voxnexus.mt.demo.engine.Translator
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TokenBudgetEstimator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubTranslationPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun endToEndPipelineRunsStage1ThroughStage4ForSelectedChaptersAndReusesExistingRecords() = runTest {
        val sourceEpub = buildTwoChapterEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "workspaces"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream(sourceEpub::inputStream, "novel.epub") as EpubIntakeResult.Valid

        val calls = mutableListOf<String>()
        val backend = object : TranslationBackend {
            override val languages: List<String> = listOf("en", "my")
            override fun translate(
                text: String,
                source: String,
                target: String,
                listener: PartialListener?,
            ): NativeResult {
                calls += text
                val out = "[\u1018\u102c\u101e\u102c\u1015\u103c\u1014\u103a\u1001\u103b\u1000\u103a] $text"
                listener?.onPartial(out)
                return NativeResult(
                    text = out,
                    nInputTokens = 4,
                    nOutputTokens = 5,
                    truncated = false,
                    cancelled = false,
                    encodeMs = 10.0,
                    firstTokenMs = 15.0,
                    decodeMs = 20.0,
                    totalMs = 45.0,
                )
            }

            override fun cancel() {}
            override fun close() {}
        }

        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )
        val extracted = pipeline.extractLoadedBook(intake.workspace) as EpubExtractionResult.Success
        val book = LoadedEpubBook(intake.workspace, extracted.document, extracted.reconstruction)
        val pair = LanguagePair("en", "my")
        val docTranslator = SequentialDocumentTranslator(Translator(backend).asProvider())

        // Translate chapter 1 only first
        val firstRun = pipeline.translateBook(
            book = book,
            translator = docTranslator,
            pair = pair,
            selectedChapterPaths = setOf("OEBPS/text/ch1.xhtml"),
        )
        assertEquals(2, firstRun.records.size)
        assertEquals(2, calls.size)
        assertTrue(firstRun.records.all { it.status == BlockStatus.COMPLETED })

        // Translate whole book passing existingRecords from run 1 -> chapter 1 blocks must be reused without engine calls
        val existingMap = firstRun.records.associateBy { it.blockId }
        val secondRun = pipeline.translateBook(
            book = book,
            translator = docTranslator,
            pair = pair,
            selectedChapterPaths = setOf("OEBPS/text/ch1.xhtml", "OEBPS/text/ch2.xhtml"),
            existingRecords = existingMap,
        )
        assertEquals(3, secondRun.records.size)
        assertEquals(3, calls.size) // Only +1 backend call for chapter 2!

        val exportedBilingual = File(tempFolder.root, "out/novel.my.bilingual.epub")
        val bilingualOutcome = pipeline.exportBook(
            book = book,
            records = secondRun.records,
            outputFile = exportedBilingual,
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL, targetLanguageTag = "my"),
        ) as EpubExportResult.Success
        assertEquals(3, bilingualOutcome.stats.translatedBlocksApplied)
        assertEquals(2, bilingualOutcome.stats.chaptersModified)
        assertTrue((EpubArchiveValidator().validate(exportedBilingual) as EpubArchiveValidator.ValidationOutcome.Valid).warnings.isEmpty())

        val exportedOnly = File(tempFolder.root, "out/novel.my.translated.epub")
        val translationOnlyOutcome = pipeline.exportBook(
            book = book,
            records = secondRun.records,
            outputFile = exportedOnly,
            options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY, targetLanguageTag = "my"),
        ) as EpubExportResult.Success
        assertEquals(3, translationOnlyOutcome.stats.translatedBlocksApplied)
        val reExtracted = EpubInputAdapter().extract(
            exportedOnly,
            extracted.document.sourceRevision,
            extracted.document.id,
        ) as EpubExtractionResult.Success
        assertEquals(
            listOf(
                "[\u1018\u102c\u101e\u102c\u1015\u103c\u1014\u103a\u1001\u103b\u1000\u103a] Chapter One",
                "[\u1018\u102c\u101e\u102c\u1015\u103c\u1014\u103a\u1001\u103b\u1000\u103a] First XEM1X paragraph XEMEND1X .",
                "[\u1018\u102c\u101e\u102c\u1015\u103c\u1014\u103a\u1001\u103b\u1000\u103a] Second chapter.",
            ),
            reExtracted.document.blocks.map { it.sourceText },
        )
    }

    @Test
    fun suggestedExportFileNameFormatsModesCleanly() {
        val pipeline = EpubTranslationPipeline()
        assertEquals(
            "Story_Book_my_bilingual.epub",
            pipeline.suggestedExportFileName("folder/Story_Book.epub", EpubOutputMode.BILINGUAL, "my"),
        )
        assertEquals(
            "Story_Book_my.epub",
            pipeline.suggestedExportFileName("folder/Story_Book.epub", EpubOutputMode.TRANSLATION_ONLY, "my"),
        )
        assertEquals(
            "Story_Book_en_bilingual.epub",
            pipeline.suggestedExportFileName("Story_Book.EPUB", EpubOutputMode.BILINGUAL, "en"),
        )
        assertEquals(
            "Story_Book_en.epub",
            pipeline.suggestedExportFileName("Story_Book.EPUB", EpubOutputMode.TRANSLATION_ONLY, "en"),
        )
        assertEquals(
            "Story_Book_zh-Hans.epub",
            pipeline.suggestedExportFileName("Story_Book.EPUB", EpubOutputMode.TRANSLATION_ONLY, "zh-Hans"),
        )
        assertEquals(
            "book_bilingual.epub",
            pipeline.suggestedExportFileName("   ", EpubOutputMode.BILINGUAL, null),
        )
        assertEquals(
            "book_translated.epub",
            pipeline.suggestedExportFileName("   ", EpubOutputMode.TRANSLATION_ONLY, null),
        )
    }

    @Test
    fun epubPipelineChunksLongPlainBlocksSkipsInlineMarkupBlocksAndContinuesAfterOutputTruncation() = runTest {
        val longPlainP1 =
            "Sentence one opens the letter with calm resolve. " +
                "Sentence two describes the frost across the northern port! " +
                "Did sentence three ask about the ship crew waiting onboard? " +
                "Sentence four closes the passage neatly."
        val longInlineP2 =
            "See XEM1X the captain's log XEMEND1X and XA1X the chart archive XAEND1X " +
                "for additional details spanning well over two hundred forty characters in total prose."
        val sourceEpub = buildCustomTwoChapterEpub(
            ch1Body = """
                <h1>Letter 1</h1>
                <p>Sentence one opens the letter with calm resolve. Sentence two describes the frost across the northern port! Did sentence three ask about the ship crew waiting onboard? Sentence four closes the passage neatly.</p>
                <p>See <em>the captain's log</em> and <a href="notes.xhtml#n1">the chart archive</a> for additional details spanning well over two hundred forty characters in total prose.</p>
            """.trimIndent(),
            ch2Body = """
                <p>This block hits output limit right away.</p>
                <p>Final paragraph survives and finishes.</p>
            """.trimIndent(),
        )
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_chunking"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val intake = importer.importStream(sourceEpub::inputStream, "frankenstein_sample.epub") as EpubIntakeResult.Valid

        val calls = mutableListOf<String>()
        val backend = object : TranslationBackend {
            override val languages: List<String> = listOf("en", "my")
            override fun translate(
                text: String,
                source: String,
                target: String,
                listener: PartialListener?,
            ): NativeResult {
                calls += text
                val truncated = text == "This block hits output limit right away."
                val out = if (truncated) "[PART]" else "[MY]$text"
                return NativeResult(
                    text = out,
                    nInputTokens = text.length,
                    nOutputTokens = out.length,
                    truncated = truncated,
                    cancelled = false,
                    encodeMs = 5.0,
                    firstTokenMs = 8.0,
                    decodeMs = 12.0,
                    totalMs = 25.0,
                )
            }

            override fun cancel() {}
            override fun close() {}
        }

        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )
        val extracted = pipeline.extractLoadedBook(intake.workspace) as EpubExtractionResult.Success
        val book = LoadedEpubBook(intake.workspace, extracted.document, extracted.reconstruction)
        val docTranslator = SequentialDocumentTranslator(Translator(backend).asProvider())

        val result = pipeline.translateBook(
            book = book,
            translator = docTranslator,
            pair = LanguagePair("en", "my"),
            chunkTokenBudget = 30,
        )

        // Short heading kept single call
        assertTrue("Letter 1" in calls)
        // Long plain paragraph split into <= 30-token chunks (no single whole call)
        assertTrue(longPlainP1 !in calls)
        val plainChunks = calls.filter { it in longPlainP1 && it != "Letter 1" }
        assertTrue(plainChunks.size >= 2)
        assertTrue(plainChunks.all { TokenBudgetEstimator.estimateTokens(it) <= 30 })
        // Long inline markup paragraph stayed single whole call with placeholders intact
        assertTrue(longInlineP2 in calls)

        assertTrue(result.truncated)
        assertEquals(5, result.records.size)
        assertEquals(BlockStatus.COMPLETED, result.records[0].status)
        assertEquals(BlockStatus.COMPLETED, result.records[1].status)
        assertEquals(BlockStatus.COMPLETED, result.records[2].status)
        assertEquals(BlockStatus.FAILED, result.records[3].status)
        assertEquals(BlockStatus.COMPLETED, result.records[4].status)

        val outFile = File(tempFolder.root, "out/frankenstein.my.bilingual.epub")
        val exportOutcome = pipeline.exportBook(
            book = book,
            records = result.records,
            outputFile = outFile,
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL, targetLanguageTag = "my"),
        ) as EpubExportResult.Success
        assertEquals(4, exportOutcome.stats.translatedBlocksApplied)
        assertEquals(1, exportOutcome.stats.originalKeptBlocks)
        assertTrue((EpubArchiveValidator().validate(outFile) as EpubArchiveValidator.ValidationOutcome.Valid).warnings.isEmpty())
    }

    private fun buildTwoChapterEpub(): File = buildCustomTwoChapterEpub(
        ch1Body = """
            <h1>Chapter One</h1>
            <p>First <em>paragraph</em>.</p>
        """.trimIndent(),
        ch2Body = """
            <p>Second chapter.</p>
        """.trimIndent(),
    )

    private fun buildCustomTwoChapterEpub(ch1Body: String, ch2Body: String): File {
        val file = File(tempFolder.root, "pipeline_sample_${System.nanoTime()}.epub")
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
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Pipeline Novel</dc:title>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/text/ch1.xhtml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                    "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>\n$ch1Body\n</body></html>",
            )
            writeDeflated(
                zos,
                "OEBPS/text/ch2.xhtml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                    "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>\n$ch2Body\n</body></html>",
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
