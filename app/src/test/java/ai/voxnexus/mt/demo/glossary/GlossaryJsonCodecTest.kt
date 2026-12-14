package ai.voxnexus.mt.demo.glossary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryJsonCodecTest {
    @Test
    fun encodeDecodeRoundTripPreservesBurmeseTermsEscapesAndFlags() {
        val entries = listOf(
            GlossaryEntry(
                id = "1",
                sourceTerm = "Victor \"V\"\\F",
                targetTerm = "\u1017\u1005\u103A\u1010\u102C\n\u1016\u101B\u1014\u103A\u1000\u1004\u103A\u1005\u1010\u102D\u1014\u103A\u1038",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = true,
            ),
            GlossaryEntry(
                id = "2",
                sourceTerm = "Geneva",
                targetTerm = "\u1002\u103B\u1014\u102E\u1017\u102C",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = false,
            ),
        )

        val json = GlossaryJsonCodec.encode("en", "my", entries)
        val decoded = GlossaryJsonCodec.decode(json, "en", "my", nowMs = 500L) as GlossaryJsonDecodeResult.Success

        assertEquals(0, decoded.skippedCount)
        assertEquals(2, decoded.entries.size)
        assertEquals("Victor \"V\"\\F", decoded.entries[0].sourceTerm)
        assertEquals(
            "\u1017\u1005\u103A\u1010\u102C\n\u1016\u101B\u1014\u103A\u1000\u1004\u103A\u1005\u1010\u102D\u1014\u103A\u1038",
            decoded.entries[0].targetTerm,
        )
        assertTrue(decoded.entries[0].caseSensitive)
        assertEquals("Geneva", decoded.entries[1].sourceTerm)
        assertEquals("\u1002\u103B\u1014\u102E\u1017\u102C", decoded.entries[1].targetTerm)
        assertEquals(500L, decoded.entries[1].updatedAtMs)
    }

    @Test
    fun decodeSkipsBlankItemsAndRejectsMalformedOrOversizedJson() {
        val withBlank = """
            {
              "version": 1,
              "entries": [
                {"sourceTerm": "  ", "targetTerm": "ignored"},
                {"sourceTerm": "Clerval", "targetTerm": "\u1000\u101C\u102C\u1017\u101A\u103A"}
              ]
            }
        """.trimIndent()
        val partial = GlossaryJsonCodec.decode(withBlank, "en", "my") as GlossaryJsonDecodeResult.Success
        assertEquals(1, partial.skippedCount)
        assertEquals(1, partial.entries.size)
        assertEquals("Clerval", partial.entries[0].sourceTerm)

        assertTrue(GlossaryJsonCodec.decode("", "en", "my") is GlossaryJsonDecodeResult.Failure)
        assertTrue(GlossaryJsonCodec.decode("{bad json", "en", "my") is GlossaryJsonDecodeResult.Failure)
        assertTrue(GlossaryJsonCodec.decode("""{"entries": []}""", "en", "my") is GlossaryJsonDecodeResult.Failure)

        val oversized = "x".repeat(GlossaryJsonCodec.MAX_JSON_BYTES + 10)
        assertTrue(GlossaryJsonCodec.decode(oversized, "en", "my") is GlossaryJsonDecodeResult.Failure)
    }
}
