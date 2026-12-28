package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.engine.Translation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LanguagePairTest {
    private val pair = LanguagePair("zh-Hans", "en")

    @Test
    fun picksASide() {
        assertEquals(LanguagePair("ja", "en"), pair.pick(LanguagePair.Side.SOURCE, "ja"))
        assertEquals(LanguagePair("zh-Hans", "my"), pair.pick(LanguagePair.Side.TARGET, "my"))
    }

    @Test
    fun pickingTheOtherSidesLanguageSwaps() {
        val bilingual = LanguagePair("en", "my")
        assertEquals(LanguagePair("my", "en"), bilingual.pick(LanguagePair.Side.SOURCE, "my"))
        assertEquals(LanguagePair("my", "en"), bilingual.pick(LanguagePair.Side.TARGET, "en"))
    }

    @Test
    fun defaultPairIsEnglishToMyanmarAndSwappable() {
        assertEquals(LanguagePair("en", "my"), LanguagePair.DEFAULT)
        assertTrue(LanguagePair.DEFAULT.canSwap)
        assertEquals(LanguagePair("my", "en"), LanguagePair.DEFAULT.swapped())
    }

    @Test
    fun fallsBackToASupportedPair() {
        assertEquals(pair, pair.supportedBy(listOf("en", "zh-Hans", "ja")))
        assertEquals(LanguagePair.DEFAULT, LanguagePair("xx", "yy").supportedBy(listOf("en", "my", "zh-Hans")))
        assertEquals(LanguagePair("zh-Hans", "en"), LanguagePair("xx", "en").supportedBy(listOf("en", "zh-Hans")))
        assertEquals(LanguagePair("de", "en"), LanguagePair("xx", "yy").supportedBy(listOf("de", "fr", "en")))
        assertEquals(LanguagePair("ja", "my"), LanguagePair("xx", "yy").supportedBy(listOf("ja", "my")))
        assertEquals(LanguagePair("xx", "yy"), LanguagePair("xx", "yy").supportedBy(emptyList()))
    }

    @Test
    fun targetsAreOnlySupportedMyanmarOrEnglish() {
        val modelLanguages = listOf("ru", "my", "en", "ja")
        assertEquals(listOf("my", "en"), LanguagePair.choices(LanguagePair.Side.TARGET, modelLanguages))
        assertEquals(modelLanguages, LanguagePair.choices(LanguagePair.Side.SOURCE, modelLanguages))
        assertTrue(LanguagePair.choices(LanguagePair.Side.TARGET, listOf("ru", "ja")).isEmpty())
    }

    @Test
    fun pickingTargetCannotSetAnUnsupportedTarget() {
        assertEquals(pair, pair.pick(LanguagePair.Side.TARGET, "ja"))
        assertEquals(LanguagePair("ja", "en"), LanguagePair("ru", "en").pick(LanguagePair.Side.SOURCE, "ja"))
        assertEquals(LanguagePair("ru", "en"), LanguagePair("ru", "en").pick(LanguagePair.Side.SOURCE, "en"))
        assertFalse(LanguagePair("ru", "en").canSwap)
        assertEquals(LanguagePair("ru", "en"), LanguagePair("ru", "en").swapped())
        assertTrue(LanguagePair("my", "en").canSwap)
    }
}

class TestCasesTest {
    @Test
    fun parsesCases() {
        val cases = TestCases.parse(
            listOf(
                "# id\tsource\ttarget\ttext",
                "",
                "a\ten\tzh-Hans\tHello",
                "b\ten\tja\tOne\\nTwo\t300",
                "broken\ten",
            )
        )
        assertEquals(2, cases.size)
        assertEquals(TestCase("a", "en", "zh-Hans", "Hello"), cases[0])
        assertEquals("One\nTwo", cases[1].text)
        assertEquals(300L, cases[1].cancelAfterMs)
        assertNull(cases[0].cancelAfterMs)
    }
}

class StatsTest {
    private val strings = StatsStrings("Stopped", "Limit", "encode %d ms", "first %d ms", "%s tok/s", "%s s", " | ")
    private val r = Translation("x", false, false, 10, 20, 26.4, 32.9, 100.0, 123.0)

    @Test
    fun formatsTheStatsLine() {
        assertEquals("encode 26 ms | first 32 ms | 200 tok/s | 0.12 s", Stats.format(r, strings))
    }

    @Test
    fun aStoppedTranslationOnlyShowsItsTime() {
        assertEquals("Stopped | 0.12 s", Stats.format(r.copy(cancelled = true), strings))
    }

    @Test
    fun markesTruncation() {
        assertTrue(Stats.format(r.copy(truncated = true), strings).startsWith("Limit | "))
    }
}

class LanguagesTest {
    @Test
    fun shortChineseNamesInEnglishAndChinese() {
        assertEquals("Chinese (Simplified)", Languages.localName("zh-Hans", Locale.ENGLISH))
        assertEquals("\u7e41\u4f53\u4e2d\u6587", Languages.localName("zh-Hant", Locale.SIMPLIFIED_CHINESE))
        assertEquals("\u7b80\u4f53\u4e2d\u6587", Languages.nativeName("zh-Hans"))
        assertEquals("\u7e41\u9ad4\u4e2d\u6587", Languages.nativeName("zh-Hant"))
    }

    @Test
    fun traditionalChineseUi() {
        for (ui in listOf(Locale.TRADITIONAL_CHINESE, Locale.forLanguageTag("zh-HK"), Locale.forLanguageTag("zh-Hant-CN"))) {
            assertTrue(Languages.isTraditional(ui))
            assertEquals("\u7c21\u9ad4\u4e2d\u6587", Languages.localName("zh-Hans", ui))
            assertEquals("\u7e41\u9ad4\u4e2d\u6587", Languages.localName("zh-Hant", ui))
        }
        assertFalse(Languages.isTraditional(Locale.SIMPLIFIED_CHINESE))
        assertFalse(Languages.isTraditional(Locale.forLanguageTag("zh-Hans-TW")))
        assertFalse(Languages.isTraditional(Locale.CHINESE))
    }

    @Test
    fun icuNamesForOtherUiLanguages() {
        assertFalse(Languages.localName("zh-Hans", Locale.FRENCH) == "Chinese (Simplified)")
    }

    @Test
    fun searchMatchesCodesAndNames() {
        assertTrue(Languages.matches("ja", "japan", Locale.ENGLISH))
        assertTrue(Languages.matches("ja", "ja", Locale.ENGLISH))
        assertFalse(Languages.matches("ja", "korean", Locale.ENGLISH))
    }

    @Test
    fun sortsByLocalName() {
        assertEquals(listOf("en", "de", "ja"), Languages.sorted(listOf("ja", "de", "en"), Locale.ENGLISH))  // English, German, Japanese
    }
}

class LinksTest {
    @Test
    fun defaultModelDownloadUrlPointsToVoxNexusHuggingFaceRepo() {
        assertEquals("huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF", Links.MODEL)
        assertEquals("https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF", Links.MODEL_URL)
        assertEquals("huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF/blob/main/LICENSE", Links.MODEL_LICENSE)
    }
}
