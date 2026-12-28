package ai.voxnexus.mt.demo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewPlaceholderDisplayTest {
    @Test
    fun formatsAtomicSentinelsInSourceAndBurmeseTranslation() {
        val source = "Run XCODE1X to inspect XMATH2X with XIMG3X, XNOTE4X, XHTML5X, XURL6X, and XNAME7X."
        val expected = "Run [code 1] to inspect [math 2] with [image 3], [note 4], [html 5], [url 6], and [term 7]."
        assertEquals(expected, ReviewPlaceholderDisplay.formatPlain(source))

        val myanmar = "XCODE1X\u1000\u102D\u102F \u1005\u1005\u103A\u1006\u1031\u1038\u1015\u102B\u104B"
        assertEquals("[code 1]\u1000\u102D\u102F \u1005\u1005\u103A\u1006\u1031\u1038\u1015\u102B\u104B", ReviewPlaceholderDisplay.formatPlain(myanmar))
    }

    @Test
    fun formatsPairedMarkdownAndEpubSentinelsIncludingMultiDigitIndices() {
        val text = "XBOLD1XStrongXBOLDEND1X, XSTRONG2XStrictXSTRONGEND2X, XB3XB4X, XITALIC4XEmXITALICEND4X, " +
            "XEM5XEpubEmXEMEND5X, XI6XItalicXIEND6X, XMARK7XNoteXMARKEND7X, XSTRIKE8XOldXSTRIKEEND8X, " +
            "XLINK9XDocsXLINKEND9X, XA10XRefXAEND10X, XSUP11X2XSUPEND11X, XSUB12X0XSUBEND12X."
        val expected = "[bold 1]Strong[/bold 1], [bold 2]Strict[/bold 2], [bold 3]B4X, [italic 4]Em[/italic 4], " +
            "[italic 5]EpubEm[/italic 5], [italic 6]Italic[/italic 6], [highlight 7]Note[/highlight 7], [strike 8]Old[/strike 8], " +
            "[link 9]Docs[/link 9], [link 10]Ref[/link 10], [sup 11]2[/sup 11], [sub 12]0[/sub 12]."
        assertEquals(expected, ReviewPlaceholderDisplay.formatPlain(text))

        val pairedB3 = "XB3XBoldXBEND3X"
        assertEquals("[bold 3]Bold[/bold 3]", ReviewPlaceholderDisplay.formatPlain(pairedB3))
    }

    @Test
    fun leavesUnknownOrMalformedTokensUntouchedAndPreservesRawTokenInSegments() {
        val text = "Keep XCUSTOM1X, XUNKNOWN2X, XCODE0X, XCODEEND1X, and raw XBOLD1X intact; show XCODE1X."
        val segments = ReviewPlaceholderDisplay.tokenize(text)
        assertEquals(
            listOf(
                ReviewDisplaySegment.Plain("Keep XCUSTOM1X, XUNKNOWN2X, XCODE0X, XCODEEND1X, and raw "),
                ReviewDisplaySegment.Sentinel("XBOLD1X", "[bold 1]"),
                ReviewDisplaySegment.Plain(" intact; show "),
                ReviewDisplaySegment.Sentinel("XCODE1X", "[code 1]"),
                ReviewDisplaySegment.Plain("."),
            ),
            segments,
        )
        assertEquals(
            "Keep XCUSTOM1X, XUNKNOWN2X, XCODE0X, XCODEEND1X, and raw [bold 1] intact; show [code 1].",
            ReviewPlaceholderDisplay.formatPlain(text),
        )
    }

    @Test
    fun containsSentinelTokensMatchesOnlyAllowlistedTokens() {
        assertFalse(ReviewPlaceholderDisplay.containsSentinelTokens(null))
        assertFalse(ReviewPlaceholderDisplay.containsSentinelTokens(""))
        assertFalse(ReviewPlaceholderDisplay.containsSentinelTokens("Plain prose with XCUSTOM1X and XCODE0X."))
        assertTrue(ReviewPlaceholderDisplay.containsSentinelTokens("Use XCODE1X here."))
        assertTrue(ReviewPlaceholderDisplay.containsSentinelTokens("See XLINKEND12X."))
    }
}
