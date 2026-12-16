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
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExportWarningCode
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.qa.TranslationQaEvaluator
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import kotlinx.coroutines.runBlocking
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

    @Test
    fun protectsAndRestoresBoldItalicHighlightAndStrikethrough() {
        val raw = "Keep **bold**, __dunder__, *italic*, _under_, ==mark==, and ~~strike~~."
        val protected = MarkdownPlaceholderProtector.protect(raw)
        assertEquals(
            listOf(
                "XBOLD1X", "XBOLDEND1X",
                "XBOLD2X", "XBOLDEND2X",
                "XITALIC1X", "XITALICEND1X",
                "XITALIC2X", "XITALICEND2X",
                "XMARK1X", "XMARKEND1X",
                "XSTRIKE1X", "XSTRIKEEND1X",
            ),
            protected.expectedPlaceholders,
        )
        assertFalse("**" in protected.protectedText)
        assertFalse("__" in protected.protectedText)
        assertFalse("==" in protected.protectedText)
        assertFalse("~~" in protected.protectedText)

        val simulatedTranslation =
            "XBOLD1X \u1005\u102c\u101c\u102f\u1036\u1038\u1011\u1030 XBOLDEND1X\u104a " +
                "XBOLD2X \u1012\u102f\u1010\u102d\u101a XBOLDEND2X\u104a " +
                "XITALIC1X \u1005\u102c\u101c\u102f\u1036\u1038\u1005\u1031\u102c\u1004\u103a\u1038 XITALICEND1X\u104a " +
                "XITALIC2X \u1021\u1031\u102c\u1000\u103a\u1019\u103b\u1009\u103a\u1038 XITALICEND2X\u104a " +
                "XMARK1X \u1021\u101b\u1031\u102c\u1004\u103a\u1001\u103b\u101a\u103a XMARKEND1X\u104a " +
                "XSTRIKE1X \u1016\u103b\u1000\u103a\u1019\u103b\u1009\u103a\u1038 XSTRIKEEND1X\u104b"

        val restored = MarkdownPlaceholderProtector.restore(simulatedTranslation, protected)
        assertTrue(restored is MarkdownRestoreOutcome.Restored)
        val out = (restored as MarkdownRestoreOutcome.Restored).text
        assertTrue("**\u1005\u102c\u101c\u102f\u1036\u1038\u1011\u1030**" in out)
        assertTrue("__\u1012\u102f\u1010\u102d\u101a__" in out)
        assertTrue("*\u1005\u102c\u101c\u102f\u1036\u1038\u1005\u1031\u102c\u1004\u103a\u1038*" in out)
        assertTrue("_\u1021\u1031\u102c\u1000\u103a\u1019\u103b\u1009\u103a\u1038_" in out)
        assertTrue("==\u1021\u101b\u1031\u102c\u1004\u103a\u1001\u103b\u101a\u103a==" in out)
        assertTrue("~~\u1016\u103b\u1000\u103a\u1019\u103b\u1009\u103a\u1038~~" in out)
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(out))
    }

    @Test
    fun handlesNestedBoldItalicEmphasisInLinksAndCodeMathInsideEmphasis() {
        val nested = "**bold with *italic* inside**"
        val nestedProtected = MarkdownPlaceholderProtector.protect(nested)
        assertEquals(
            listOf("XBOLD1X", "XITALIC1X", "XITALICEND1X", "XBOLDEND1X"),
            nestedProtected.expectedPlaceholders,
        )
        val nestedTr = "XBOLD1X \u1011\u1030\u101e\u1031\u102c XITALIC1X \u1005\u1031\u102c\u1004\u103a\u1038 XITALICEND1X \u1021\u1011\u1032 XBOLDEND1X"
        val nestedRestored = MarkdownPlaceholderProtector.restore(nestedTr, nestedProtected) as MarkdownRestoreOutcome.Restored
        assertEquals("**\u1011\u1030\u101e\u1031\u102c *\u1005\u1031\u102c\u1004\u103a\u1038* \u1021\u1011\u1032**", nestedRestored.text)

        // Cross-overlapped placeholders fail closed
        val crossed = "XBOLD1X outer XITALIC1X inner XBOLDEND1X bad XITALICEND1X"
        assertTrue(MarkdownPlaceholderProtector.restore(crossed, nestedProtected) is MarkdownRestoreOutcome.Failed)

        val linkWithEmphasis = "[Read **bold** and *italic* guide](https://example.com/a_b_c)"
        val linkProtected = MarkdownPlaceholderProtector.protect(linkWithEmphasis)
        assertFalse("https://example.com" in linkProtected.protectedText)
        assertTrue("XLINK1X" in linkProtected.expectedPlaceholders)
        assertTrue("XBOLD1X" in linkProtected.expectedPlaceholders)
        assertTrue("XITALIC1X" in linkProtected.expectedPlaceholders)
        val linkTr = "XLINK1X \u1016\u1010\u103a\u101b\u1014\u103a XBOLD1X \u1011\u1030 XBOLDEND1X \u1014\u103e\u1004\u103a\u1037 XITALIC1X \u1005\u1031\u102c\u1004\u103a\u1038 XITALICEND1X \u101c\u1019\u103a\u1038\u100a\u103d\u103e\u1014\u103a XLINKEND1X"
        val linkRestored = MarkdownPlaceholderProtector.restore(linkTr, linkProtected) as MarkdownRestoreOutcome.Restored
        assertEquals(
            "[\u1016\u1010\u103a\u101b\u1014\u103a **\u1011\u1030** \u1014\u103e\u1004\u103a\u1037 *\u1005\u1031\u102c\u1004\u103a\u1038* \u101c\u1019\u103a\u1038\u100a\u103d\u103e\u1014\u103a](https://example.com/a_b_c)",
            linkRestored.text,
        )

        val codeMathInsideBold = "**Run `git_status` and ${'$'}a * b${'$'} now**"
        val cmProtected = MarkdownPlaceholderProtector.protect(codeMathInsideBold)
        assertEquals(
            listOf("XBOLD1X", "XCODE1X", "XMATH1X", "XBOLDEND1X"),
            cmProtected.expectedPlaceholders,
        )
        val cmTr = "XBOLD1X XCODE1X \u1014\u103e\u1004\u103a\u1037 XMATH1X \u1000\u102d\u102f\u101e\u102f\u1036\u1038\u1015\u102b XBOLDEND1X"
        val cmRestored = MarkdownPlaceholderProtector.restore(cmTr, cmProtected) as MarkdownRestoreOutcome.Restored
        assertEquals("**`git_status` \u1014\u103e\u1004\u103a\u1037 ${'$'}a * b${'$'} \u1000\u102d\u102f\u101e\u102f\u1036\u1038\u1015\u102b**", cmRestored.text)
    }

    @Test
    fun leavesSnakeCaseLoneAsteriskAndCodeMathMarkersUntouched() {
        val raw = "Keep snake_case_name, foo_bar_baz, my__var__name, 2 * 3 * 4, 2*3*4, and unclosed *note."
        val protected = MarkdownPlaceholderProtector.protect(raw)
        assertTrue("Expected no placeholders for snake_case/multiplication, got ${protected.expectedPlaceholders}", protected.expectedPlaceholders.isEmpty())
        assertEquals(raw, protected.protectedText)

        val codeAndMath = "Check `**code_bold**`, ${'$'}x * y * z${'$'}, and https://example.com/a_b_c plus ***triple***."
        val cmProtected = MarkdownPlaceholderProtector.protect(codeAndMath)
        assertEquals(listOf("XCODE1X", "XMATH1X", "XURL1X"), cmProtected.expectedPlaceholders)
        assertTrue("***triple***" in cmProtected.protectedText)
    }

    @Test
    fun droppedEmphasisEndPlaceholderFlagsQaFailsTranslatorAndLeaksZeroTokens() = runBlocking {
        val md = "# Plan\n\nComplete **Task 1.1: Audit schema** today.\n"
        val book = (MarkdownInputAdapter().extract(workspaceFor("plan.md"), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        val pair = LanguagePair("en", "my")
        val paraBlock = book.document.blocks[1]

        // 1. Direct protector restore fails closed
        val protected = MarkdownPlaceholderProtector.protect("Complete **Task 1.1: Audit schema** today.")
        val brokenOutput = "\u101a\u1014\u1031\u1037 XBOLD1X Task 1.1: Audit schema \u1015\u103c\u102e\u1038\u1006\u102f\u1036\u1038\u1015\u102b\u104b"
        assertTrue(MarkdownPlaceholderProtector.restore(brokenOutput, protected) is MarkdownRestoreOutcome.Failed)

        // 2. QA evaluator flags PLACEHOLDER_INTEGRITY
        val qaReport = TranslationQaEvaluator.evaluateText(
            sourceText = paraBlock.sourceText,
            translatedText = brokenOutput,
            pair = pair,
            expectedPlaceholders = paraBlock.expectedPlaceholders,
        )
        assertTrue(QaFlagReason.PLACEHOLDER_INTEGRITY in qaReport.reasons)

        // 3. Direct SequentialDocumentTranslator rejects invalid emphasis output if retry ALSO drops/fails, or recovers cleanly via Stage 2 emphasis-stripped retry
        val alwaysFailingProvider = object : TranslationProvider {
            override val providerId: String = "test-dropping"
            override val supportedLanguages: List<String> = listOf("en", "my")

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult = ProviderResult.Completed(
                text = if ("XBOLD1X" in request.text) brokenOutput else "",
                truncated = false,
                metrics = ProviderMetrics(wallMs = 5.0),
            )

            override fun cancel() {}
        }
        val result = SequentialDocumentTranslator(alwaysFailingProvider).translate(book.document, pair)
        val paraRecord = result.records.first { it.blockId == paraBlock.id }
        assertEquals(BlockStatus.FAILED, paraRecord.status)
        assertEquals(TranslationFailureKind.PLACEHOLDER_MISMATCH, paraRecord.failure?.kind)

        // 4. Export keeps original and leaks zero placeholder tokens
        val exported = MarkdownOutputAdapter().renderToString(book.document, model, result.records)
        assertTrue("Complete **Task 1.1: Audit schema** today." in exported.content)
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(exported.content))
    }

    @Test
    fun regressionTaskHeadingBoldSpansAllSurviveSimulatedTranslation() {
        val md = """
            # Action Plan

            First phase covers **Task 1.1: Audit database schema** and **Task 1.2: Add migration** before **Task 1.3: Verify backup**.

            - **Task 2.1: Protect emphasis** in markdown blocks.
            - **Task 2.2: Run device check** and verify **17 bold spans**.
        """.trimIndent() + "\n"

        val book = (MarkdownInputAdapter().extract(workspaceFor("action_plan.md"), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        val pair = LanguagePair("en", "my")

        val boldRegex = Regex("\\*\\*[^*\\n]+\\*\\*")
        val originalBoldCount = boldRegex.findAll(md).count()
        assertEquals(6, originalBoldCount)

        // Simulated translation replaces non-placeholder English text with Burmese while keeping placeholders intact
        val records = book.document.blocks.map { block ->
            val translated = if (block.expectedPlaceholders.isEmpty()) {
                "\u101c\u102f\u1015\u103a\u1004\u1014\u103a\u1038\u1021\u1005\u102e\u1021\u1005\u1009\u103a"
            } else {
                block.sourceText
                    .replace("First phase covers", "\u1015\u1011\u1019\u1021\u1006\u1004\u103a\u1037\u1010\u103d\u1004\u103a")
                    .replace("Audit database schema", "\u1012\u1031\u1010\u102c\u1018\u1031\u1037\u1005\u103a\u1005\u1005\u103a\u1006\u1031\u1038\u101b\u1014\u103a")
                    .replace("Add migration", "\u1015\u103c\u1031\u102c\u1004\u103a\u1038\u101b\u103d\u103e\u1031\u1037\u1019\u103e\u102f\u1011\u100a\u103a\u1037\u101b\u1014\u103a")
                    .replace("Verify backup", "\u1021\u101b\u1014\u103a\u101e\u102d\u1019\u103a\u1038\u1006\u100a\u103a\u1038\u1019\u103e\u102f\u1005\u1005\u103a\u101b\u1014\u103a")
                    .replace("Protect emphasis", "\u1005\u102c\u101c\u102f\u1036\u1038\u1011\u1030\u1000\u102c\u1000\u103d\u101a\u103a\u101b\u1014\u103a")
                    .replace("in markdown blocks.", "\u1000\u102d\u102f\u101c\u102f\u1015\u103a\u1006\u1031\u102c\u1004\u103a\u101e\u100a\u103a\u104b")
                    .replace("Run device check", "\u1005\u1000\u103a\u1015\u1031\u102b\u103a\u1005\u1019\u103a\u1038\u101e\u1015\u103a\u101b\u1014\u103a")
                    .replace("17 bold spans", "\u1005\u102c\u101c\u102f\u1036\u1038\u1011\u1030 \u1041\u1047 \u1001\u102f")
            }
            TranslationRecord(
                documentId = book.document.id,
                blockId = block.id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = translated,
            )
        }

        val trOnly = MarkdownOutputAdapter().renderToString(
            document = book.document,
            model = model,
            records = records,
            options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY),
        )
        assertEquals(0, trOnly.warnings.size)
        assertEquals(originalBoldCount, boldRegex.findAll(trOnly.content).count())
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(trOnly.content))

        val bilingual = MarkdownOutputAdapter().renderToString(
            document = book.document,
            model = model,
            records = records,
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL),
        )
        assertEquals(0, bilingual.warnings.size)
        assertEquals(originalBoldCount * 2, boldRegex.findAll(bilingual.content).count())
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(bilingual.content))
    }

    @Test
    fun autolinksProtectedAtStartMiddleEndMultipleAndNextToPunctuation() {
        val cases = listOf(
            "<https://example.com/start> begins the note." to
                Pair(listOf("XURL1X"), "https://example.com/start"),
            "See <https://example.com/mid?a=1&b=2> for details." to
                Pair(listOf("XURL1X"), "https://example.com/mid?a=1&b=2"),
            "Ends with <http://example.org/end>" to
                Pair(listOf("XURL1X"), "http://example.org/end"),
            "Check https://bare.example.com/path. Next." to
                Pair(listOf("XURL1X"), "https://bare.example.com/path"),
        )
        for ((raw, expected) in cases) {
            val (expectedTokens, forbiddenRaw) = expected
            val protected = MarkdownPlaceholderProtector.protect(raw)
            assertEquals("Unexpected placeholders for: $raw", expectedTokens, protected.expectedPlaceholders)
            assertFalse("Raw URL leaked for: $raw", forbiddenRaw in protected.protectedText)

            val restored = MarkdownPlaceholderProtector.restore(
                protected.protectedText.replace("begins", "\u1005\u1010\u1004\u103a")
                    .replace("See", "\u1000\u103c\u100a\u103a\u1037\u1015\u102b")
                    .replace("Ends with", "\u1021\u1006\u102f\u1036\u1038\u101e\u1010\u103a")
                    .replace("Check", "\u1005\u1005\u103a\u1006\u1031\u1038"),
                protected,
            ) as MarkdownRestoreOutcome.Restored
            assertTrue("Missing restored URL in ${restored.text}", forbiddenRaw in restored.text)
            assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(restored.text))
        }

        val multi = "Reach <mailto:help@example.com> or <user@example.com>, then visit (<https://docs.example.com/guide>)."
        val multiProtected = MarkdownPlaceholderProtector.protect(multi)
        assertEquals(listOf("XURL1X", "XURL2X", "XURL3X"), multiProtected.expectedPlaceholders)
        assertFalse("mailto:help@example.com" in multiProtected.protectedText)
        assertFalse("user@example.com" in multiProtected.protectedText)
        assertFalse("https://docs.example.com/guide" in multiProtected.protectedText)
        val multiTranslated = "XURL1X \u101e\u102d\u102f\u1037\u1019\u101f\u102f\u1010\u103a XURL2X, \u1011\u102d\u102f\u1037\u1014\u1031\u102c\u1000\u103a (XURL3X)."
        val multiRestored = MarkdownPlaceholderProtector.restore(multiTranslated, multiProtected) as MarkdownRestoreOutcome.Restored
        assertEquals(
            "<mailto:help@example.com> \u101e\u102d\u102f\u1037\u1019\u101f\u102f\u1010\u103a <user@example.com>, \u1011\u102d\u102f\u1037\u1014\u1031\u102c\u1000\u103a (<https://docs.example.com/guide>).",
            multiRestored.text,
        )
    }

    @Test
    fun htmlTagsStillProtectedAndBareLessThanUntouched() {
        val raw = "Highlight <mark>important</mark><br><sup>1</sup> at <https://example.com/x> when a < b and x < y."
        val protected = MarkdownPlaceholderProtector.protect(raw)
        assertEquals(
            listOf("XHTML1X", "XHTML2X", "XHTML3X", "XHTML4X", "XHTML5X", "XURL1X"),
            protected.expectedPlaceholders,
        )
        assertTrue("when a < b and x < y." in protected.protectedText)
        assertFalse("<mark>" in protected.protectedText)
        assertFalse("<https://example.com/x>" in protected.protectedText)

        val simulated = protected.protectedText.replace("Highlight", "\u1021\u101b\u1031\u102c\u1004\u103a\u1001\u103b\u101a\u103a")
        val restored = MarkdownPlaceholderProtector.restore(simulated, protected) as MarkdownRestoreOutcome.Restored
        assertEquals(
            "\u1021\u101b\u1031\u102c\u1004\u103a\u1001\u103b\u101a\u103a <mark>important</mark><br><sup>1</sup> at <https://example.com/x> when a < b and x < y.",
            restored.text,
        )
    }

    @Test
    fun droppedAutolinkPlaceholderFlagsQaFailsTranslatorAndLeaksZeroTokens() = runBlocking {
        val md = "# Links\n\nCheck <https://example.com/path> today.\n"
        val book = (MarkdownInputAdapter().extract(workspaceFor("links.md"), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        val pair = LanguagePair("en", "my")
        val paraBlock = book.document.blocks[1]

        val protected = MarkdownPlaceholderProtector.protect("Check <https://example.com/path> today.")
        assertEquals(listOf("XURL1X"), protected.expectedPlaceholders)
        val brokenOutput = "\u101a\u1014\u1031\u1037 \u1005\u1005\u103a\u1006\u1031\u1038\u1015\u102b\u104b"
        assertTrue(MarkdownPlaceholderProtector.restore(brokenOutput, protected) is MarkdownRestoreOutcome.Failed)

        val qaReport = TranslationQaEvaluator.evaluateText(
            sourceText = paraBlock.sourceText,
            translatedText = brokenOutput,
            pair = pair,
            expectedPlaceholders = paraBlock.expectedPlaceholders,
        )
        assertTrue(QaFlagReason.PLACEHOLDER_INTEGRITY in qaReport.reasons)

        val droppingProvider = object : TranslationProvider {
            override val providerId: String = "test-dropping-autolink"
            override val supportedLanguages: List<String> = listOf("en", "my")

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult = ProviderResult.Completed(
                text = if ("XURL1X" in request.text) brokenOutput else "\u101c\u1004\u103a\u1037\u1001\u103a\u1019\u103b\u102c\u1038",
                truncated = false,
                metrics = ProviderMetrics(wallMs = 5.0),
            )

            override fun cancel() {}
        }
        val result = SequentialDocumentTranslator(droppingProvider).translate(book.document, pair)
        val paraRecord = result.records.first { it.blockId == paraBlock.id }
        assertEquals(BlockStatus.FAILED, paraRecord.status)
        assertEquals(TranslationFailureKind.PLACEHOLDER_MISMATCH, paraRecord.failure?.kind)

        val exported = MarkdownOutputAdapter().renderToString(book.document, model, result.records)
        assertEquals(1, exported.originalKept)
        assertTrue("Check <https://example.com/path> today." in exported.content)
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(exported.content))

        val corruptedCompleted = result.records.map { rec ->
            if (rec.blockId == paraBlock.id) {
                rec.copy(
                    status = BlockStatus.COMPLETED,
                    translatedText = brokenOutput,
                    failure = null,
                )
            } else {
                rec
            }
        }
        val corruptedExport = MarkdownOutputAdapter().renderToString(book.document, model, corruptedCompleted)
        assertTrue("Check <https://example.com/path> today." in corruptedExport.content)
        assertTrue(corruptedExport.warnings.any { it.code == EpubExportWarningCode.PLACEHOLDER_MISMATCH_ORIGINAL_KEPT })
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(corruptedExport.content))
    }

    @Test
    fun yamlFrontMatterPreservedVerbatimAndNotSentToModel() {
        val md = """
            ---
            title: "Action Plan: Phase 1"
            date: 2026-04-01
            tags:
              - release
              - markdown
            # keep comment
            draft: false
            ---

            # Heading One

            See <https://example.com/spec> for details.

            ---

            Second paragraph after rule.
        """.trimIndent() + "\n"

        val book = (MarkdownInputAdapter().extract(workspaceFor("front_matter.md"), md) as BookExtractionResult.Success).book
        val model = (book.payload as BookReconstructionPayload.Markdown).model
        assertTrue(model.elements.first() is MarkdownElement.FrontMatter)
        assertTrue(model.elements.any { it is MarkdownElement.HorizontalRule })

        // YAML front matter keys/values must never be extracted into translatable blocks
        val allSourceText = book.document.blocks.joinToString("\n") { it.sourceText }
        assertFalse("Action Plan: Phase 1" in allSourceText)
        assertFalse("2026-04-01" in allSourceText)
        assertFalse("draft: false" in allSourceText)
        assertFalse("release" in allSourceText)
        assertEquals(listOf("XURL1X"), book.document.blocks[1].expectedPlaceholders)

        // Untranslated roundtrip is byte-identical
        val roundtrip = MarkdownOutputAdapter().renderToString(book.document, model, emptyList())
        assertEquals(md, roundtrip.content)

        val expectedFrontMatterPrefix = """
            ---
            title: "Action Plan: Phase 1"
            date: 2026-04-01
            tags:
              - release
              - markdown
            # keep comment
            draft: false
            ---
        """.trimIndent() + "\n\n"

        val pair = LanguagePair("en", "my")
        val records = book.document.blocks.map { block ->
            val translated = when (block.order) {
                0 -> "\u1001\u1031\u102b\u1004\u103a\u1038\u1005\u1009\u103a \u1041"
                1 -> "XURL1X \u1000\u102d\u102f\u1000\u103c\u100a\u103a\u1037\u1015\u102b\u104b"
                else -> "\u1012\u102f\u1010\u102d\u101a\u1005\u102c\u1015\u102d\u102f\u1012\u103a\u104b"
            }
            TranslationRecord(
                documentId = book.document.id,
                blockId = block.id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = translated,
            )
        }

        val bilingual = MarkdownOutputAdapter().renderToString(
            document = book.document,
            model = model,
            records = records,
            options = EpubExportOptions(mode = EpubOutputMode.BILINGUAL),
        )
        assertEquals(0, bilingual.warnings.size)
        assertTrue(bilingual.content.startsWith(expectedFrontMatterPrefix))
        assertTrue("\n\n---\n\nSecond paragraph after rule." in bilingual.content)
        assertTrue("<https://example.com/spec> \u1000\u102d\u102f\u1000\u103c\u100a\u103a\u1037\u1015\u102b\u104b" in bilingual.content)
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(bilingual.content))

        val trOnly = MarkdownOutputAdapter().renderToString(
            document = book.document,
            model = model,
            records = records,
            options = EpubExportOptions(mode = EpubOutputMode.TRANSLATION_ONLY),
        )
        assertEquals(0, trOnly.warnings.size)
        assertTrue(trOnly.content.startsWith(expectedFrontMatterPrefix))
        assertTrue("# \u1001\u1031\u102b\u1004\u103a\u1038\u1005\u1009\u103a \u1041" in trOnly.content)
        assertTrue("\n\n---\n\n\u1012\u102f\u1010\u102d\u101a\u1005\u102c\u1015\u102d\u102f\u1012\u103a\u104b" in trOnly.content)
        assertFalse("Second paragraph after rule." in trOnly.content)
        assertFalse(Regex("X[A-Z]+[1-9][0-9]*X").containsMatchIn(trOnly.content))
    }

    @Test
    fun markdownWithoutFrontMatterAndLeadingHorizontalRuleUnchanged() {
        val noFrontMatter = """
            # Title Only

            Paragraph before rule.

            ---

            Paragraph after rule.
        """.trimIndent() + "\n"
        val res1 = MarkdownInputAdapter().extract(workspaceFor("no_fm.md"), noFrontMatter) as BookExtractionResult.Success
        val model1 = (res1.book.payload as BookReconstructionPayload.Markdown).model
        assertFalse(model1.elements.any { it is MarkdownElement.FrontMatter })
        assertTrue(model1.elements.any { it is MarkdownElement.HorizontalRule })
        assertEquals(noFrontMatter, MarkdownOutputAdapter().renderToString(res1.book.document, model1, emptyList()).content)

        val leadingRuleWithProse = """
            ---

            Just normal prose without YAML keys.

            ---
        """.trimIndent() + "\n"
        val res2 = MarkdownInputAdapter().extract(workspaceFor("leading_hr.md"), leadingRuleWithProse) as BookExtractionResult.Success
        val model2 = (res2.book.payload as BookReconstructionPayload.Markdown).model
        assertFalse(model2.elements.any { it is MarkdownElement.FrontMatter })
        assertTrue(model2.elements.first() is MarkdownElement.HorizontalRule)
        assertEquals(1, res2.book.document.blocks.size)
        assertEquals("Just normal prose without YAML keys.", res2.book.document.blocks[0].sourceText)
        assertEquals(leadingRuleWithProse, MarkdownOutputAdapter().renderToString(res2.book.document, model2, emptyList()).content)
    }
}
