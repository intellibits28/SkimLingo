package ai.voxnexus.mt.demo.markdown

import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.book.BookReconstructionPayload
import ai.voxnexus.mt.demo.book.BookTranslationPipeline
import ai.voxnexus.mt.demo.book.BookWorkspace
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExportWarningCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MarkdownAdapterAndRoundtripTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun workspaceFor(name: String): BookWorkspace = BookWorkspace(
        workspaceId = "ws-md-1",
        workspaceDir = tempFolder.root,
        sourceCopyFile = File(tempFolder.root, "source.md"),
        displayName = name,
        sourceRevision = SourceRevision("markdown-v1:100:abc"),
        sourceSha256 = "abc123",
        format = BookFormat.MARKDOWN,
    )

    @Test
    fun roundtripUntranslatedPreservesStructureByteForByte() {
        val sample = """
            # Main Title

            Intro paragraph with `inlineCode()`, [a guide](https://example.com/a_(b)), ![logo](img/logo.png), and math ${'$'}E = mc^2${'$'}.

            ## Section One

            - First bullet item
            - [ ] Task item with **bold** and <em>html</em>
              1. Ordered sub-item

            > Quoted sentence across
            > two lines.

            ```kotlin
            fun neverTranslate() = "https://secret.example/path"
            ```

            $$
            a^2 + b^2 = c^2
            $$

            | Name | Link |
            | --- | --- |
            | Alpha | [Docs](https://docs.example.com) |

            ---
        """.trimIndent() + "\n"

        val inputAdapter = MarkdownInputAdapter()
        val extraction = inputAdapter.extract(workspaceFor("notes.md"), sample)
        assertTrue(extraction is BookExtractionResult.Success)
        val book = (extraction as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model

        val outputAdapter = MarkdownOutputAdapter()
        val rendered = outputAdapter.renderToString(
            document = book.document,
            model = model,
            records = emptyList(),
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL),
        )
        assertEquals(sample, rendered.content)

        // CRLF normalization documented: CRLF -> LF produces identical content
        val crlfSample = sample.replace("\n", "\r\n")
        val crlfExtraction = inputAdapter.extract(workspaceFor("notes.md"), crlfSample) as BookExtractionResult.Success
        val crlfModel = (crlfExtraction.book.payload as BookReconstructionPayload.Markdown).model
        val crlfRendered = outputAdapter.renderToString(
            document = crlfExtraction.book.document,
            model = crlfModel,
            records = emptyList(),
        )
        assertEquals(sample, crlfRendered.content)
    }

    @Test
    fun protectsInlineCodeLinksMathImagesHtmlAndExcludesCodeBlocksAndUrls() {
        val md = """
            # Chapter Heading

            Use `git status` and see [User Guide](https://example.com/docs?q=1&v=(2)) or https://bare.example.org/test.
            Inline math ${'$'}x + y = z${'$'} and ${'$'}${'$'}a^2${'$'}${'$'} must stay intact, while ${'$'}5 and ${'$'}10 are currency.
            Keep <kbd>Ctrl+C</kbd> and ![diagram](assets/fig1.png) safe.

            ```python
            url = "https://never-sent.example/api"
            print("code block content")
            ```
        """.trimIndent() + "\n"

        val extraction = MarkdownInputAdapter().extract(workspaceFor("guide.md"), md) as BookExtractionResult.Success
        val blocks = extraction.book.document.blocks

        // Code block and URLs must NEVER appear in any sourceText sent to the model
        for (block in blocks) {
            assertFalse("URL leaked into sourceText: ${block.sourceText}", "https://example.com" in block.sourceText)
            assertFalse("Bare URL leaked into sourceText", "https://bare.example.org" in block.sourceText)
            assertFalse("Code block leaked into sourceText", "never-sent.example" in block.sourceText)
            assertFalse("Inline code leaked into sourceText", "git status" in block.sourceText)
            assertFalse("Math leaked into sourceText", "x + y = z" in block.sourceText)
            assertFalse("Image syntax leaked into sourceText", "assets/fig1.png" in block.sourceText)
            assertFalse("HTML tag leaked into sourceText", "<kbd>" in block.sourceText)
        }

        // Currency $5 and $10 should remain plain text (not treated as math)
        val mathPara = blocks.first { "currency" in it.sourceText }
        assertTrue("\$5 and \$10" in mathPara.sourceText)
        assertTrue(mathPara.expectedPlaceholders.count { it.startsWith("XMATH") } == 2)

        // Link label text stays translatable inside paired placeholders
        val linkPara = blocks.first { "User Guide" in it.sourceText }
        assertTrue(linkPara.expectedPlaceholders.any { it.startsWith("XLINK") && !it.contains("END") })
        assertTrue(linkPara.expectedPlaceholders.any { it.contains("LINKEND") })
    }

    @Test
    fun placeholderRestoreRestoresLinkTranslationAndFailsClosedOnCorruptedPlaceholders() {
        val raw = "Read [the manual](https://example.com/manual) and run `cmd`."
        val protected = MarkdownPlaceholderProtector.protect(raw)
        assertEquals(listOf("XLINK1X", "XLINKEND1X", "XCODE1X"), protected.expectedPlaceholders)

        val validTranslation = "XLINK1X \u101c\u1000\u103a\u1005\u103d\u1032\u1005\u102c\u1021\u102f\u1015\u103a XLINKEND1X \u1000\u102d\u102f\u1016\u1010\u103a\u1015\u103c\u102e\u1038 XCODE1X \u1000\u102d\u102f\u101e\u102f\u1036\u1038\u1015\u102b\u104b"
        val ok = MarkdownPlaceholderProtector.restore(validTranslation, protected)
        assertTrue(ok is MarkdownRestoreOutcome.Restored)
        val restoredText = (ok as MarkdownRestoreOutcome.Restored).text
        assertTrue("[\u101c\u1000\u103a\u1005\u103d\u1032\u1005\u102c\u1021\u102f\u1015\u103a](https://example.com/manual)" in restoredText)
        assertTrue("`cmd`" in restoredText)
        assertFalse("XLINK" in restoredText)
        assertFalse("XCODE" in restoredText)

        // Missing XCODE1X -> fails closed
        val missingCode = "XLINK1X manual XLINKEND1X only."
        assertTrue(MarkdownPlaceholderProtector.restore(missingCode, protected) is MarkdownRestoreOutcome.Failed)

        // Swapped open/close -> fails closed
        val swapped = "XLINKEND1X manual XLINK1X and XCODE1X."
        assertTrue(MarkdownPlaceholderProtector.restore(swapped, protected) is MarkdownRestoreOutcome.Failed)
    }

    @Test
    fun chaptersSplitOnH1AndH2AndSingleChapterWhenNoHeadings() {
        val withHeadings = """
            Preface text.

            # Part One

            Para A.

            ## Chapter One

            Para B.

            ### Subsection

            Para C.
        """.trimIndent()
        val ext1 = MarkdownInputAdapter().extract(workspaceFor("book.md"), withHeadings) as BookExtractionResult.Success
        assertEquals(3, ext1.book.chapters.size)
        assertEquals("Part One", ext1.book.chapters[1].label)
        assertEquals("Chapter One", ext1.book.chapters[2].label)

        val noHeadings = """
            First paragraph without headings.

            Second paragraph without headings.
        """.trimIndent()
        val ext2 = MarkdownInputAdapter().extract(workspaceFor("plain_notes.md"), noHeadings) as BookExtractionResult.Success
        assertEquals(1, ext2.book.chapters.size)
        assertEquals("plain_notes", ext2.book.chapters[0].label)
    }

    @Test
    fun exportsBilingualAndTranslationOnlyMarkdownWithExpectedFilenamesAndFallback() {
        val md = """
            # Title

            Hello [world](https://example.com).

            - Item one

            | Col | Val |
            | --- | --- |
            | One | Two |
        """.trimIndent() + "\n"

        val book = (MarkdownInputAdapter().extract(workspaceFor("notes.md"), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        val pair = LanguagePair("en", "my")

        val records = book.document.blocks.map { b ->
            val trText = when {
                b.kind == ContentKind.HEADING -> "TR Title"
                "XLINK1X" in b.sourceText -> "TR XLINK1X world XLINKEND1X."
                b.kind == ContentKind.LIST_ITEM -> "TR Item"
                else -> "TR ${b.sourceText}"
            }
            TranslationRecord(
                documentId = book.document.id,
                blockId = b.id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = b.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = trText,
            )
        }

        val pipeline = BookTranslationPipeline()
        assertEquals(
            "notes_my_bilingual.md",
            pipeline.suggestedExportFileName("notes.md", EpubOutputMode.BILINGUAL, "my", BookFormat.MARKDOWN),
        )
        assertEquals(
            "notes_my.md",
            pipeline.suggestedExportFileName("notes.md", EpubOutputMode.TRANSLATION_ONLY, "my", BookFormat.MARKDOWN),
        )

        val bilingualOut = File(tempFolder.root, "notes_my_bilingual.md")
        val bilingualRes = pipeline.exportBook(book, records, bilingualOut, EpubExportOptions(mode = EpubOutputMode.BILINGUAL))
        assertTrue(bilingualRes is EpubExportResult.Success)
        val bilingualText = bilingualOut.readText()
        assertTrue("# Title\n\n# TR Title" in bilingualText)
        assertTrue("Hello [world](https://example.com).\n\nTR [world](https://example.com)." in bilingualText)
        assertTrue("- Item one\n\n  TR Item" in bilingualText)
        assertTrue("| TR Col | TR Val |" in bilingualText)

        val trOnlyOut = File(tempFolder.root, "notes_my.md")
        val trOnlyRes = pipeline.exportBook(book, records, trOnlyOut, EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY))
        assertTrue(trOnlyRes is EpubExportResult.Success)
        val trOnlyText = trOnlyOut.readText()
        assertTrue("# TR Title" in trOnlyText)
        assertFalse("# Title" in trOnlyText)
        assertTrue("- TR Item" in trOnlyText)

        // Corrupt placeholder in one record -> keeps original & emits warning, zero leaked tokens
        val brokenRecords = records.map { rec ->
            if ("XLINK1X" in rec.translatedText.orEmpty()) {
                rec.copy(translatedText = "Corrupted without link placeholder")
            } else {
                rec
            }
        }
        val safeRender = MarkdownOutputAdapter().renderToString(book.document, model, brokenRecords)
        assertTrue("Hello [world](https://example.com)." in safeRender.content)
        assertFalse("Corrupted without link placeholder" in safeRender.content)
        assertTrue(safeRender.warnings.any { it.code == EpubExportWarningCode.PLACEHOLDER_MISMATCH_ORIGINAL_KEPT })
    }
}
