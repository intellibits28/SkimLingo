package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryKeys
import ai.voxnexus.mt.demo.glossary.GlossaryProcessor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * WP-00B Local regression golden vectors (GV-01..GV-10).
 *
 * These tests pin the existing Local identity contract with literal expected
 * values derived from the source formulas at HEAD 4a1cf19. They deliberately
 * do not compute expected values with the function under test.
 *
 * Mismatch rule: if a literal differs from the actual Kotlin result, stop and
 * investigate the descriptor/encoding/normalization. Do not update the literal
 * merely to make CI green, and do not modify production identity code.
 */
class LocalIdentityGoldenVectorTest {

    @Test
    fun gv01_defaultCacheHashLiteral() {
        assertEquals(
            "991218271f7a642989963b74b13c900b75bc6a03b7ad91afceec9b77eb094a25",
            TranslationCacheKeys.cacheSourceHash("Hello world"),
        )
    }

    @Test
    fun gv02_sourceTextTrimNormalization() {
        assertEquals(
            "991218271f7a642989963b74b13c900b75bc6a03b7ad91afceec9b77eb094a25",
            TranslationCacheKeys.cacheSourceHash("  Hello world  "),
        )
    }

    @Test
    fun gv03_contentSensitivity() {
        val changed = TranslationCacheKeys.cacheSourceHash("Hello world!")
        assertEquals(
            "dee810a548e71b5dd0004a79f55b817706f00422ded371c3884c1d76f897bcb0",
            changed,
        )
        assertNotEquals(
            "991218271f7a642989963b74b13c900b75bc6a03b7ad91afceec9b77eb094a25",
            changed,
        )
    }

    @Test
    fun gv04_placeholderDimension() {
        assertEquals(
            "e4322562c6432d0c42caa39afbb91b50551b0b7e06f1312c399f87cd339d1799",
            TranslationCacheKeys.cacheSourceHash("Hello world", listOf("XB1X")),
        )
    }

    @Test
    fun gv05_chunkingAndProcessingVersionSuffixes() {
        assertEquals(3, TranslationCacheKeys.CHUNKING_VERSION)
        assertEquals(2, TranslationCacheKeys.PROCESSING_VERSION)
        assertEquals(
            "b3db8d72dee86b8578a9bcc963467c14eb1223b320d5ef7f9eaeaea7bff6d51b",
            TranslationCacheKeys.cacheSourceHash(
                "Hello world",
                chunkingVersion = 1,
                processingVersion = 1,
            ),
        )
        assertEquals(
            "ae7172e0761146f83808ac83bc8fb5fa371a1cf30a88217000bda4626030efbd",
            TranslationCacheKeys.cacheSourceHash("Hello world", chunkingVersion = 2),
        )
    }

    @Test
    fun gv06_glossaryFingerprintAndCacheHash() {
        val matching = GlossaryEntry(
            id = "gv06-matching",
            sourceTerm = "Geneva",
            targetTerm = "Genewa",
            sourceLang = "en",
            targetLang = "my",
            caseSensitive = false,
        )
        val fingerprint = GlossaryProcessor.blockFingerprint(
            "Geneva is quiet.",
            listOf(matching),
        )
        assertEquals(
            "1dc26c45254a52915c49e1f0020d53483f05a120f17651a67d25bdfa4bfc2ea9",
            fingerprint,
        )
        assertEquals(
            "b1b4bbc43e86a885ef8181723b35cea0fc74e6fe5c152df032a7b67e47f54441",
            TranslationCacheKeys.cacheSourceHash(
                "Geneva is quiet.",
                glossaryFingerprint = fingerprint,
            ),
        )
        assertEquals(
            "04d2f77826f6ca7fa131ab461ad63db82df39102d0f8070e0b45d5e8a45aebbf",
            TranslationCacheKeys.cacheSourceHash("Geneva is quiet."),
        )

        val nonMatching = matching.copy(
            id = "gv06-non-matching",
            sourceTerm = "Zurich",
            targetTerm = "Zurich",
        )
        assertEquals(
            "",
            GlossaryProcessor.blockFingerprint("Geneva is quiet.", listOf(nonMatching)),
        )
    }

    @Test
    fun gv07_jobIdAndSegmentIdLiterals() {
        val jobId = TranslationCacheKeys.jobId("abc123", "en", "my")
        assertEquals("epub-job-v1:abc123:en:my", jobId)
        assertEquals(
            "epub-job-v1:abc123:en:my::blk-1",
            TranslationCacheKeys.segmentId(jobId, BlockId("blk-1")),
        )
        assertEquals(
            "epub-job-v1:abc123:en:my",
            TranslationCacheKeys.jobId(" abc123 ", " en ", " my "),
        )
    }

    @Test
    fun gv08_languagePairCacheScoping() = runBlocking {
        val store = InMemoryEpubPersistenceStore()
        val hash = "991218271f7a642989963b74b13c900b75bc6a03b7ad91afceec9b77eb094a25"
        store.putCachedTranslation(
            TranslationCacheEntry(
                sourceHash = hash,
                sourceLang = "en",
                targetLang = "my",
                translation = "cached",
                updatedAtMs = 1L,
            ),
        )
        assertEquals("cached", store.getCachedTranslation(hash, "en", "my")?.translation)
        assertNull(store.getCachedTranslation(hash, "en", "fr"))
        assertNull(store.getCachedTranslation(hash, "zh", "my"))
    }

    @Test
    fun gv09_canonicalBlockHashLiterals() {
        assertEquals(
            "4a791a8d8b38bde0c41269f9fd309042704e5c2d55303cab210f68760ed7fbf4",
            ContentHashes.canonicalBlockHash("ch1.xhtml#blk-1", "Hello world"),
        )
        assertEquals(
            "1c0817bbf223b16c2598d8b21adcc7350bc653721c94f6d287d93b5c7b54e861",
            ContentHashes.canonicalBlockHash(
                "ch1.xhtml#blk-1",
                "Hello XB1X world",
                listOf("XB1X"),
            ),
        )
    }

    @Test
    fun gv10_glossaryEntryIdLiteralAndNormalization() {
        assertEquals(
            "gloss-v1:3db7c06743a986ece6d4cbd3",
            GlossaryKeys.entryId("en", "my", "Geneva"),
        )
        assertEquals(
            "gloss-v1:3db7c06743a986ece6d4cbd3",
            GlossaryKeys.entryId("en", "my", " geneva "),
        )
    }
}
