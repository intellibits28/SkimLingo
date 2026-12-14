package ai.voxnexus.mt.demo.glossary

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryProcessorAndProviderTest {
    @Test
    fun applyRespectsLongestMatchWordBoundariesCaseAndExistingPlaceholders() {
        val entries = listOf(
            GlossaryEntry(
                id = "1",
                sourceTerm = "Art",
                targetTerm = "\u1021\u1014\u102F\u1015\u100A\u102C",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = true,
            ),
            GlossaryEntry(
                id = "2",
                sourceTerm = "Victor",
                targetTerm = "\u1017\u1005\u103A\u1010\u102C",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = false,
            ),
            GlossaryEntry(
                id = "3",
                sourceTerm = "Victor Frankenstein",
                targetTerm = "\u1017\u1005\u103A\u1010\u102C \u1016\u101B\u1014\u103A\u1000\u1004\u103A\u1005\u1010\u102D\u1014\u103A\u1038",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = false,
            ),
        )
        val source = "XB1Xvictor frankensteinXB1X visited Earth for Art, art, and XNAME1X."
        val applied = GlossaryProcessor.apply(source, entries)

        assertTrue(applied.maskedText.startsWith("XB1XXNAME"))
        assertTrue(applied.maskedText.contains("Earth"))
        assertTrue(applied.maskedText.contains(" art,"))
        assertTrue(applied.maskedText.contains("XNAME1X"))
        assertEquals(listOf("Victor Frankenstein", "Art"), applied.mappings.map { it.sourceTerm })
        assertTrue(applied.mappings.none { it.token == "XNAME1X" })
        assertEquals(
            "XB1XXNAME2XXB1X visited Earth for XNAME3X, art, and XNAME1X.",
            applied.maskedText,
        )
    }

    @Test
    fun providerSubstitutesRestoresStreamAndReportsDroppedGlossaryTokens() = runTest {
        val seenRequests = mutableListOf<String>()
        val partialOutputs = mutableListOf<String>()
        val droppedCallbacks = mutableListOf<List<String>>()

        val delegate = object : TranslationProvider {
            override val providerId: String = "fake-mt"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                seenRequests += request.text
                onPartial(PartialTranslation("PARTIAL:${request.text}"))
                val out = if (request.text.contains("DROP_TOKEN")) {
                    "tr:missing-token"
                } else {
                    "tr:${request.text}"
                }
                return ProviderResult.Completed(out, truncated = false, metrics = ProviderMetrics(wallMs = 10.0))
            }

            override fun cancel() {}
        }

        val entries = listOf(
            GlossaryEntry(
                id = GlossaryKeys.entryId("en", "my", "Geneva"),
                sourceTerm = "Geneva",
                targetTerm = "\u1002\u103B\u1014\u102E\u1017\u102C",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = false,
            ),
        )
        val wrapped = GlossaryTranslationProvider(
            delegate = delegate,
            entries = entries,
            onGlossaryDropped = { droppedCallbacks += it },
        )

        val ok = wrapped.translate(
            TranslationRequest("Travel to Geneva today.", LanguagePair("en", "my")),
            onPartial = { partialOutputs += it.text },
        ) as ProviderResult.Completed

        assertEquals(listOf("Travel to XNAME1X today."), seenRequests)
        assertEquals(listOf("PARTIAL:Travel to \u1002\u103B\u1014\u102E\u1017\u102C today."), partialOutputs)
        assertEquals("tr:Travel to \u1002\u103B\u1014\u102E\u1017\u102C today.", ok.text)
        assertTrue(droppedCallbacks.isEmpty())

        val dropped = wrapped.translate(
            TranslationRequest("Geneva DROP_TOKEN", LanguagePair("en", "my")),
        ) as ProviderResult.Completed
        assertEquals("tr:missing-token", dropped.text)
        assertEquals(listOf(listOf("Geneva")), droppedCallbacks)
    }

    @Test
    fun restoreHandlesMixedCaseSpacedDollarAndStripsHallucinatedTokens() = runTest {
        val dollarEntry = GlossaryEntry("d1", "USD", "\$US\\1", "en", "my")
        val applied = GlossaryProcessor.apply("Pay USD now while XNAME9X stays literal.", listOf(dollarEntry))
        assertEquals("Pay XNAME1X now while XNAME9X stays literal.", applied.maskedText)

        // Mixed exact, lowercase, spaced variant, preserved pre-existing XNAME9X, and stray hallucinated XNAME4X.
        val noisyOutput = "Pay XNAME1X and xname1x and XNAME 1 X with XNAME9X plus stray XNAME4X done."
        val restored = GlossaryProcessor.restore(noisyOutput, applied)
        assertEquals("Pay \$US\\1 and \$US\\1 and \$US\\1 with XNAME9X plus stray done.", restored.text)
        assertTrue(restored.droppedTerms.isEmpty())
        assertEquals(listOf("XNAME4X"), restored.leakedTokensRemoved)
        assertFalse(restored.text.contains("XNAME1X", ignoreCase = true))
        assertFalse(restored.text.contains("XNAME4X", ignoreCase = true))

        val partial = GlossaryProcessor.restorePartial("Pay xname1x and XNAME 1 X", applied)
        assertEquals("Pay \$US\\1 and \$US\\1", partial)
    }

    @Test
    fun blockFingerprintIsEmptyWhenUnmatchedAndChangesWhenMatchingTermChanges() {
        val genevaV1 = GlossaryEntry("1", "Geneva", "\u1002\u103B\u1014\u102E\u1017\u102C", "en", "my")
        val genevaV2 = GlossaryEntry("1", "Geneva", "\u1002\u103B\u102E\u1014\u102E\u1017\u102C", "en", "my")

        assertEquals("", GlossaryProcessor.blockFingerprint("Hello London.", listOf(genevaV1)))
        val fp1 = GlossaryProcessor.blockFingerprint("Hello Geneva.", listOf(genevaV1))
        val fp2 = GlossaryProcessor.blockFingerprint("Hello Geneva.", listOf(genevaV2))
        assertTrue(fp1.isNotEmpty())
        assertNotEquals(fp1, fp2)
    }

    @Test
    fun properNounScannerFindsRepeatedNamesWhileSkippingStopwordsAndExistingTerms() {
        val candidates = ProperNounScanner.scan(
            texts = sequenceOf(
                "The Victor met Elizabeth in Geneva.",
                "When Victor wrote to Elizabeth, Geneva was quiet.",
                "Only Robert saw Geneva once more.",
            ),
            existingSourceTerms = setOf("Geneva"),
            minOccurrences = 2,
            limit = 10,
        )
        assertEquals(
            listOf(
                GlossaryCandidate("Elizabeth", 2),
                GlossaryCandidate("Victor", 2),
            ),
            candidates,
        )
    }
}
