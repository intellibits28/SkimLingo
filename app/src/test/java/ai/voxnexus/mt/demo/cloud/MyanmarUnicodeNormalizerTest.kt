package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

class MyanmarUnicodeNormalizerTest {

    @Test
    fun reordersMalformedMarksInHmarYwinAndWinYoSun() {
        // hmar-ywin (wrong): MA + AA + VISARGA + MEDIAL_HA + YA + MEDIAL_WA + NGA + VISARGA + ASAT
        val brokenHmarYwin = "\u1019\u102C\u1038\u103E\u101A\u103D\u1004\u1038\u103A"
        val canonicalHmarYwin = "\u1019\u103E\u102C\u1038\u101A\u103D\u1004\u103A\u1038"
        assertEquals(canonicalHmarYwin, MyanmarUnicodeNormalizer.normalize(brokenHmarYwin))

        // win-yo-sun (wrong): WA + NGA + ASAT + RA + U + I + VISARGA + CA + MEDIAL_WA + NA + VISARGA + ASAT
        val brokenWinYoSun = "\u101D\u1004\u103A\u101B\u102F\u102D\u1038\u1005\u103D\u1014\u1038\u103A"
        val canonicalWinYoSun = "\u101D\u1004\u103A\u101B\u102D\u102F\u1038\u1005\u103D\u1014\u103A\u1038"
        assertEquals(canonicalWinYoSun, MyanmarUnicodeNormalizer.normalize(brokenWinYoSun))
    }

    @Test
    fun reordersAsatDotBelowVowelsAndMedialsStably() {
        // Swapped dot-below + asat, vowel-u + vowel-i, and medial-ha + medial-wa
        assertEquals("\u1010\u103A\u1037", MyanmarUnicodeNormalizer.normalize("\u1010\u1037\u103A"))
        assertEquals("\u1000\u102D\u102F", MyanmarUnicodeNormalizer.normalize("\u1000\u102F\u102D"))
        assertEquals("\u101C\u103D\u103E\u102C", MyanmarUnicodeNormalizer.normalize("\u101C\u102C\u103E\u103D"))
    }

    @Test
    fun stripsZwspBeforeCombiningMarkAndDeduplicatesRepeatedMarks() {
        val withZwspAndDup = "\u1019\u200B\u103E\u102C\u1038\u1038\u101A\u103D\u1004\u103A\u103A\u1038"
        assertEquals(
            "\u1019\u103E\u102C\u1038\u101A\u103D\u1004\u103A\u1038",
            MyanmarUnicodeNormalizer.normalize(withZwspAndDup),
        )
        // Legitimate ZWSP between complete syllables stays intact
        val syllableBreak = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u200B\u1015\u102B"
        assertEquals(syllableBreak, MyanmarUnicodeNormalizer.normalize(syllableBreak))
    }

    @Test
    fun preservesKinziStackedConsonantsAndPlaceholders() {
        val kinziAndStack = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B XCODE1X \u1000\u1039\u1001\u102C\u1038 XEM1X"
        assertEquals(kinziAndStack, MyanmarUnicodeNormalizer.normalize(kinziAndStack))
        // Idempotent
        val messy = "\u1019\u102C\u1038\u103E \u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B XNAME2X"
        val once = MyanmarUnicodeNormalizer.normalize(messy)
        assertEquals(once, MyanmarUnicodeNormalizer.normalize(once))
    }

    @Test
    fun skipsNonMyanmarTextUnchanged() {
        val ascii = "Pure ASCII XCODE1X English string."
        assertEquals(ascii, MyanmarUnicodeNormalizer.normalize(ascii))
    }

    @Test
    fun preservesKywanNupContractionAsatBeforeVowelU() {
        val kywanNup = "\u1000\u103B\u103D\u1014\u103A\u102F\u1015\u103A"
        val sentence = "$kywanNup \u101E\u103D\u102C\u1038\u1019\u100A\u103A\u104B \u1021$kywanNup\u1010\u102D\u102F\u1037"
        assertEquals(kywanNup, MyanmarUnicodeNormalizer.normalize(kywanNup))
        assertEquals(sentence, MyanmarUnicodeNormalizer.normalize(sentence))
        assertEquals(sentence, MyanmarUnicodeNormalizer.normalize(MyanmarUnicodeNormalizer.normalize(sentence)))
    }
}
