package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudOutputSanitizerTest {

    @Test
    fun plainTranslationsReturnUntouched() {
        val en = "Hello world."
        val my = "\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b"
        val withPlaceholders = "XBOLD1XHelloXBOLDEND1X XCODE1X"
        assertEquals(en, CloudOutputSanitizer.sanitize(en))
        assertEquals(my, CloudOutputSanitizer.sanitize(my))
        assertEquals(withPlaceholders, CloudOutputSanitizer.sanitize(withPlaceholders))
    }

    @Test
    fun stripsMatchedThoughtAndThinkBlocks() {
        val raw = "<thought>Analyze syntax carefully.</thought>\n\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b <THINK>check tone</think> XEM1X"
        assertEquals("\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b  XEM1X", CloudOutputSanitizer.sanitize(raw))
    }

    @Test
    fun stripsUnopenedLeadingReasoningBeforeClosingThoughtTag() {
        val raw = "Thinking Process:\n1. Identify greeting\n2. Choose natural Burmese\n</thought>\n\n\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b"
        assertEquals("\u1019\u1004\u103a\u1039\u1002\u101c\u102c\u1015\u102b", CloudOutputSanitizer.sanitize(raw))
    }

    @Test
    fun unclosedLeadingThoughtReturnsBlank() {
        val raw = "<thought>\nThinking process without final answer"
        assertEquals("", CloudOutputSanitizer.sanitize(raw))
    }

    @Test
    fun preservesThoughtTagsInsideFencedCodeBlocksAndInlineCode() {
        val fencedAndInline = "<thought>Internal check</thought>\n```xml\n</thought>\n```\nUse `</thought>` literally."
        assertEquals(
            "```xml\n</thought>\n```\nUse `</thought>` literally.",
            CloudOutputSanitizer.sanitize(fencedAndInline),
        )
    }

    @Test
    fun preservesProtectedBookPlaceholdersAndMarkdownFormatting() {
        val raw = "Reasoning step 1\nReasoning step 2\n</thought>\nXBOLD1X\u1021\u1001\u1014\u103a\u1038 \u1041XBOLDEND1X XLINK1XXNAME1XXLINKEND1X"
        assertEquals(
            "XBOLD1X\u1021\u1001\u1014\u103a\u1038 \u1041XBOLDEND1X XLINK1XXNAME1XXLINKEND1X",
            CloudOutputSanitizer.sanitize(raw),
        )
    }

    @Test
    fun normalizesReorderedMyanmarMarksOnBothFastPathAndThoughtStrippedOutput() {
        val fastPathRaw = "\u1019\u102C\u103E\u1038\u101A\u103D\u1004\u1038\u103A XCODE1X"
        val expected = "\u1019\u103E\u102C\u1038\u101A\u103D\u1004\u103A\u1038 XCODE1X"
        assertEquals(expected, CloudOutputSanitizer.sanitize(fastPathRaw))

        val strippedRaw = "<thought>internal check</thought>\n$fastPathRaw"
        assertEquals(expected, CloudOutputSanitizer.sanitize(strippedRaw))
    }
}
