package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class XhtmlBlockExtractorTest {
    @Test
    fun extractsEligibleSemanticBlocksInDocumentOrderAndNormalizesWhitespace() {
        val xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE html>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head><title>Ignored Title</title></head>
              <body>
                <h1>  Chapter   Title </h1>
                <p>
                  Line one
                  wrapped onto line two.
                </p>
                <ul><li>First   item</li></ul>
                <figure><figcaption>Figure   one</figcaption></figure>
                <dl><dt>Term</dt><dd>Meaning</dd></dl>
                <table><tr><th>Header</th><td>Cell</td></tr></table>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val outcome = XhtmlBlockExtractor.extractChapterWithReport(xhtml, "OEBPS/ch1.xhtml")
        val blocks = outcome.blocks
        assertEquals(
            listOf(
                ContentKind.HEADING,
                ContentKind.PARAGRAPH,
                ContentKind.LIST_ITEM,
                ContentKind.CAPTION,
                ContentKind.DEFINITION,
                ContentKind.DEFINITION,
            ),
            blocks.map { it.kind },
        )
        assertEquals(
            listOf(
                "Chapter Title",
                "Line one wrapped onto line two.",
                "First item",
                "Figure one",
                "Term",
                "Meaning",
            ),
            blocks.map { it.sourceText },
        )
        val tableNote = outcome.preservedNotes.single()
        assertEquals(PreservedBlockKind.TABLE, tableNote.kind)
        assertEquals("OEBPS/ch1.xhtml#body/table[0]", tableNote.location)
        assertEquals("<table>", tableNote.tagOrSyntax)
    }

    @Test
    fun skipsScriptStyleSvgHeadAndEmptyBlocks() {
        val xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <head>
                <title>Head Title</title>
                <style>body { color: black; }</style>
                <script>console.log('ignored');</script>
              </head>
              <body>
                <script>alert('skip me')</script>
                <style>.x { display: none; }</style>
                <svg xmlns="http://www.w3.org/2000/svg"><text>Cover SVG</text></svg>
                <p>   </p>
                <p>Visible paragraph.<script>bad()</script><svg><text>ignored</text></svg></p>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val blocks = XhtmlBlockExtractor.extractChapter(xhtml, "OEBPS/ch1.xhtml")
        assertEquals(1, blocks.size)
        assertEquals("Visible paragraph.", blocks.single().sourceText)
    }

    @Test
    fun avoidsDuplicateExtractionForNestedEligibleContainers() {
        val xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <body>
                <blockquote>
                  <p>First quoted paragraph.</p>
                  <p>Second quoted paragraph.</p>
                </blockquote>
                <ul>
                  <li>
                    <p>List item inner paragraph.</p>
                  </li>
                </ul>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val blocks = XhtmlBlockExtractor.extractChapter(xhtml, "OEBPS/ch1.xhtml")
        assertEquals(
            listOf(
                "First quoted paragraph.",
                "Second quoted paragraph.",
                "List item inner paragraph.",
            ),
            blocks.map { it.sourceText },
        )
    }

    @Test
    fun extractsInlinePlaceholdersMatchingInlineMarkupPolicyAndVerifiesExactOnce() {
        val xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <body>
                <p>Read <em>this</em> and <strong>bold</strong> and <a href="notes.xhtml#n1">note<sup>1</sup></a><sub>a</sub><a id="marker"/>.</p>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val block = XhtmlBlockExtractor.extractChapter(xhtml, "OEBPS/ch1.xhtml").single()
        assertEquals(
            "Read XEM1X this XEMEND1X and XSTRONG1X bold XSTRONGEND1X and XA1X note XSUP1X 1 XSUPEND1X XAEND1X XSUB1X a XSUBEND1X XA2X .",
            block.sourceText,
        )
        assertEquals(
            listOf(
                "XEM1X", "XEMEND1X",
                "XSTRONG1X", "XSTRONGEND1X",
                "XA1X", "XSUP1X", "XSUPEND1X", "XAEND1X",
                "XSUB1X", "XSUBEND1X",
                "XA2X",
            ),
            block.expectedPlaceholders,
        )
        assertTrue(InlineMarkupPolicy.verifyExactOncePlaceholders(block.sourceText, block.expectedPlaceholders))
        assertEquals(
            InlineMarkupPolicy.MismatchAction.FAIL_PRESERVE_ORIGINAL,
            InlineMarkupPolicy.mismatchActionFor(block.inlineTagsUsed),
        )
        assertEquals(setOf("em", "strong", "a", "sup", "sub"), block.inlineTagsUsed)
        assertEquals("notes.xhtml#n1", block.placeholders.first { it.openToken == "XA1X" }.attributes["href"])
        assertEquals("marker", block.placeholders.first { it.openToken == "XA2X" }.attributes["id"])
    }

    @Test
    fun avoidsPlaceholderTokenCollisionsWithLiteralSourceText() {
        val xhtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml">
              <body>
                <p>Literal XEM1X token before <em>italic</em>.</p>
              </body>
            </html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val block = XhtmlBlockExtractor.extractChapter(xhtml, "OEBPS/ch1.xhtml").single()
        assertEquals(listOf("XEM2X", "XEMEND2X"), block.expectedPlaceholders)
        assertEquals("Literal XEM1X token before XEM2X italic XEMEND2X .", block.sourceText)
        assertTrue(InlineMarkupPolicy.verifyExactOncePlaceholders(block.sourceText, block.expectedPlaceholders))
    }

    @Test
    fun rejectsXxeAndMalformedXhtmlWhileAllowingBenignEpub2AndEpub3Doctypes() {
        val epub2Doctype = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
            <html xmlns="http://www.w3.org/1999/xhtml"><body><p>Hello&nbsp;world&mdash;ok.</p></body></html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val blocks = XhtmlBlockExtractor.extractChapter(epub2Doctype, "ch1.xhtml")
        assertEquals("Hello\u00a0world\u2014ok.", blocks.single().sourceText)

        val xxe = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE html [ <!ENTITY secret SYSTEM "file:///etc/passwd"> ]>
            <html xmlns="http://www.w3.org/1999/xhtml"><body><p>&secret;</p></body></html>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val xxeEx = assertThrows(EpubValidationException::class.java) {
            XhtmlBlockExtractor.extractChapter(xxe, "xxe.xhtml")
        }
        assertEquals(EpubValidationErrorCode.UNSAFE_XML, xxeEx.issue.code)

        val malformed = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Broken".toByteArray(StandardCharsets.UTF_8)
        val malformedEx = assertThrows(EpubValidationException::class.java) {
            XhtmlBlockExtractor.extractChapter(malformed, "broken.xhtml")
        }
        assertEquals(EpubValidationErrorCode.MALFORMED_XML, malformedEx.issue.code)
    }
}
