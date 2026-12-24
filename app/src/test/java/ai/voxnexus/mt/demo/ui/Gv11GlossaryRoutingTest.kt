package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryTranslationProvider
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GV-11 (WP-06A, I7): EPUB glossary wrap/no-wrap routing in
 * resolveTranslator, via the extracted wrapProviderWithGlossary
 * seam. Deferred in WP-00B, implemented here before WP-06B touches
 * provider selection.
 */
class Gv11GlossaryRoutingTest {

    private class FakeProvider : TranslationProvider {
        override val providerId: String = "fake"
        override val supportedLanguages: List<String> = listOf("en", "my")

        override suspend fun translate(
            request: TranslationRequest,
            onPartial: (PartialTranslation) -> Unit,
        ): ProviderResult = throw UnsupportedOperationException("routing only")

        override fun cancel() {}
    }

    private fun entry() = GlossaryEntry(
        id = "g1",
        sourceTerm = "Geneva",
        targetTerm = "Geneva-my",
        sourceLang = "en",
        targetLang = "my",
    )

    @Test
    fun emptyGlossaryDoesNotWrapProvider() {
        val provider = FakeProvider()
        val routed = wrapProviderWithGlossary(provider, emptyList()) {}
        assertSame(provider, routed)
    }

    @Test
    fun nonEmptyGlossaryWrapsProvider() {
        val provider = FakeProvider()
        val routed = wrapProviderWithGlossary(provider, listOf(entry())) {}
        assertTrue(routed is GlossaryTranslationProvider)
        // The decorator delegates identity to the wrapped provider.
        assertEquals("fake", routed.providerId)
        assertEquals(listOf("en", "my"), routed.supportedLanguages)
    }
}
