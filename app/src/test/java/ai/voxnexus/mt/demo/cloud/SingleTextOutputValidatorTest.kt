package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleTextOutputValidatorTest {

    @Test
    fun normalOutputWithoutPlaceholdersPasses() {
        val source = "Give me the brutal honest truth: based on everything you know " +
            "about me what do I need to START doing in 2027, and what do I need to STOP doing?"
        val output = "\u101B\u102D\u102F\u1038\u101B\u102D\u102F\u1038\u101E\u102C\u1038\u101E\u102C\u1038"
        val result = SingleTextOutputValidator.validate(source, output, "source_text")
        assertEquals(SingleTextValidationResult.Valid(output), result)
    }

    @Test
    fun inventedXem1xAndNonXemSentinelsFailClosed() {
        val reproducer = "Give me the brutal honest truth: based on everything you know about me."
        val leaked = "XEM1X \u1021\u1000\u103C\u1031\u102C\u1004\u103A\u1038 " +
            "\u1000\u103B\u103D\u1014\u103A\u102F\u1015\u103A\u101E\u102D\u101E\u1019\u103B\u103E"
        val r1 = SingleTextOutputValidator.validate(reproducer, leaked, "source_text")
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = emptyMap(),
                duplicated = emptyMap(),
                unexpected = mapOf("XEM1X" to 1),
            ),
            r1,
        )

        val r2 = SingleTextOutputValidator.validate(
            "Hello world.",
            "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B XBOLD1X",
            "source_text",
        )
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = emptyMap(),
                duplicated = emptyMap(),
                unexpected = mapOf("XBOLD1X" to 1),
            ),
            r2,
        )
    }

    @Test
    fun inventedMyanmarAdjacentPlaceholdersFailClosed() {
        val particleAttached = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B " +
            "XEM1X\u1000\u102D\u102F \u1000\u103C\u102D\u102F\u1006\u102D\u102F\u1015\u102B\u1010\u101A\u103A\u104B"
        val prefixedMyanmar = "\u101E\u1004\u103A\u1037XEM1X\u104B"
        val r1 = SingleTextOutputValidator.validate("Hello world.", particleAttached, "source_text")
        val r2 = SingleTextOutputValidator.validate("Hello world.", prefixedMyanmar, "source_text")
        assertTrue(r1 is SingleTextValidationResult.PlaceholderMismatch)
        assertEquals(mapOf("XEM1X" to 1), (r1 as SingleTextValidationResult.PlaceholderMismatch).unexpected)
        assertTrue(r2 is SingleTextValidationResult.PlaceholderMismatch)
        assertEquals(mapOf("XEM1X" to 1), (r2 as SingleTextValidationResult.PlaceholderMismatch).unexpected)
    }

    @Test
    fun identifierEmbeddedSubstringsDoNotFalseMatch() {
        val source = "Model AXEM1X, XEM1XB, XEM1X2, _XEM1X_."
        val outputSame = "\u1019\u1031\u102C\u103A\u1012\u101A\u103A AXEM1X, XEM1XB, XEM1X2, _XEM1X_."
        val outputRenamed = "\u1019\u1031\u102C\u103A\u1012\u101A\u103A AXEM1X."
        assertEquals(
            SingleTextValidationResult.Valid(outputSame),
            SingleTextOutputValidator.validate(source, outputSame, "source_text"),
        )
        assertEquals(
            SingleTextValidationResult.Valid(outputRenamed),
            SingleTextOutputValidator.validate(source, outputRenamed, "source_text"),
        )
    }

    @Test
    fun adjacentUnspacedTokensDecisionMatchesPlainTextContract() {
        // Decision documented in Rev 3 + report: unspaced XBOLD1XXEM1X and XEM1XXBOLD1X
        // are outside the Single-Text placeholder boundary (consistent with AXEM1X / XEM1XB),
        // while space- or punctuation-separated tokens match as distinct placeholders.
        val concatSource = "Keep XBOLD1XXEM1X and XEM1XXBOLD1X intact."
        assertEquals(
            SingleTextValidationResult.Valid(concatSource),
            SingleTextOutputValidator.validate(concatSource, concatSource, "source_text"),
        )
        // If output accidentally inserts a space splitting them into XBOLD1X XEM1X, validator fails closed.
        val splitMistake = SingleTextOutputValidator.validate(
            concatSource,
            "Keep XBOLD1X XEM1X and XEM1XXBOLD1X intact.",
            "source_text",
        )
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = emptyMap(),
                duplicated = emptyMap(),
                unexpected = mapOf("XBOLD1X" to 1, "XEM1X" to 1),
            ),
            splitMistake,
        )

        val separatedSource = "Keep XBOLD1X XEM1X and XEM1X\u104A XBOLD1X intact."
        val separatedOutput = "XBOLD1X XEM1X \u1014\u103E\u1004\u103A\u1037 XEM1X\u104A XBOLD1X\u104B"
        assertEquals(
            SingleTextValidationResult.Valid(separatedOutput),
            SingleTextOutputValidator.validate(separatedSource, separatedOutput, "source_text"),
        )
    }

    @Test
    fun standalonePunctuationAndMyanmarAttachedCountsMustMatchExactly() {
        val source = "Keep (XEM1X) and XEM1X."
        val valid = "((XEM1X)) \u1014\u103E\u1004\u103A\u1037 XEM1X\u104B"
        assertEquals(
            SingleTextValidationResult.Valid(valid),
            SingleTextOutputValidator.validate(source, valid, "source_text"),
        )

        val myanmarSource = "Read XEM1X carefully."
        val myanmarOutput = "XEM1X\u1000\u102D\u102F \u1016\u1010\u103A\u1015\u102B\u104B"
        assertEquals(
            SingleTextValidationResult.Valid(myanmarOutput),
            SingleTextOutputValidator.validate(myanmarSource, myanmarOutput, "source_text"),
        )
    }

    @Test
    fun missingDuplicatedModifiedAndNoNormalizationFailClosed() {
        // Missing 1 -> 0
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = mapOf("XCODE1X" to 1),
                duplicated = emptyMap(),
                unexpected = emptyMap(),
            ),
            SingleTextOutputValidator.validate(
                "Keep XCODE1X intact.",
                "\u1011\u102C\u1038\u1015\u102B\u104B",
                "source_text",
            ),
        )

        // Missing duplicate 2 -> 1
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = mapOf("XCODE1X" to 1),
                duplicated = emptyMap(),
                unexpected = emptyMap(),
            ),
            SingleTextOutputValidator.validate(
                "Compare XCODE1X with XCODE1X.",
                "XCODE1X \u1014\u103E\u1004\u103A\u1037 \u1014\u103E\u102D\u102F\u1004\u103A\u1038\u101A\u103E\u1009\u103A\u1015\u102B\u104B",
                "source_text",
            ),
        )

        // Duplicated 1 -> 2
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = emptyMap(),
                duplicated = mapOf("XCODE1X" to 1),
                unexpected = emptyMap(),
            ),
            SingleTextOutputValidator.validate(
                "Keep XCODE1X intact.",
                "XCODE1X \u1000\u102D\u102F XCODE1X \u1011\u102C\u1038\u1015\u102B\u104B",
                "source_text",
            ),
        )

        // Modified / renamed XEM1X -> XEM2X
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = mapOf("XEM1X" to 1),
                duplicated = emptyMap(),
                unexpected = mapOf("XEM2X" to 1),
            ),
            SingleTextOutputValidator.validate(
                "Keep XEM1X intact.",
                "XEM2X \u1000\u102D\u102F \u1011\u102C\u1038\u1015\u102B\u104B",
                "source_text",
            ),
        )

        // No case-folding normalization (XEM1X -> xem1x)
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = mapOf("XEM1X" to 1),
                duplicated = emptyMap(),
                unexpected = emptyMap(),
            ),
            SingleTextOutputValidator.validate(
                "Keep XEM1X intact.",
                "xem1x \u1000\u102D\u102F \u1011\u102C\u1038\u1015\u102B\u104B",
                "source_text",
            ),
        )

        // No whitespace normalization inside tokens (XEM1X -> XEM 1X)
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = mapOf("XEM1X" to 1),
                duplicated = emptyMap(),
                unexpected = emptyMap(),
            ),
            SingleTextOutputValidator.validate(
                "Keep XEM1X intact.",
                "XEM 1X \u1000\u102D\u102F \u1011\u102C\u1038\u1015\u102B\u104B",
                "source_text",
            ),
        )

        // Exact repeated multiset match preserved
        val multiSource = "Use XCODE1X, XEM1X, and XCODE1X."
        val multiOut = "XCODE1X\u104A XEM1X \u1014\u103E\u1004\u103A\u1037 XCODE1X \u1000\u102D\u102F \u101E\u102F\u1036\u1038\u1015\u102B\u104B"
        assertEquals(
            SingleTextValidationResult.Valid(multiOut),
            SingleTextOutputValidator.validate(multiSource, multiOut, "source_text"),
        )
    }

    @Test
    fun option2aNarrowUnwrapAndGuards() {
        // Single matching outer wrapper strips only wrapper + envelope newlines, leaving inner whitespace untouched.
        val validWrapped = SingleTextOutputValidator.validate(
            "  Hello  ",
            "<source_text>\n  \u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B  \n</source_text>",
            "source_text",
        )
        assertEquals(SingleTextValidationResult.Valid("  \u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B  "), validWrapped)

        // Extra text outside wrapper is NOT stripped.
        val extraOutside = "Translation: <source_text>\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B</source_text>"
        assertEquals(
            SingleTextValidationResult.Valid(extraOutside),
            SingleTextOutputValidator.validate("Hello.", extraOutside, "source_text"),
        )

        // Nested, repeated, and malformed wrappers are NOT stripped.
        val nested = "<source_text><source_text>A</source_text></source_text>"
        val repeated = "<source_text>A</source_text>\n<source_text>B</source_text>"
        val malformed = "<source_text>A</source_text_1>"
        val unclosed = "<source_text>A"
        for (raw in listOf(nested, repeated, malformed, unclosed)) {
            assertEquals(
                SingleTextValidationResult.Valid(raw),
                SingleTextOutputValidator.validate("Hello.", raw, "source_text"),
            )
        }

        // Prefix safety: source containing <source_text> and <source_text_10> uses source_text_1,
        // strips only source_text_1 while preserving literal source tags, AND still runs validation afterward!
        val escalatedSource = "Keep <source_text> and <source_text_10>."
        val escalatedCleanOut = "<source_text_1>\n<source_text> \u1014\u103E\u1004\u103A\u1037 <source_text_10>\n</source_text_1>"
        assertEquals(
            SingleTextValidationResult.Valid("<source_text> \u1014\u103E\u1004\u103A\u1037 <source_text_10>"),
            SingleTextOutputValidator.validate(escalatedSource, escalatedCleanOut, "source_text_1"),
        )

        val escalatedLeakedOut = "<source_text_1>\nXEM1X\u1000\u102D\u102F \u1011\u102C\u1038\u1015\u102B\u104B\n</source_text_1>"
        assertEquals(
            SingleTextValidationResult.PlaceholderMismatch(
                missing = emptyMap(),
                duplicated = emptyMap(),
                unexpected = mapOf("XEM1X" to 1),
            ),
            SingleTextOutputValidator.validate(escalatedSource, escalatedLeakedOut, "source_text_1"),
        )
    }
}
