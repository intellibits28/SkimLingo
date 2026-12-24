package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-06A identity separation: Cloud book jobs never share the Local
 * job or the provider-blind translation_cache (I8), and book-scoped
 * glossary entries never leak across books or into the legacy
 * global glossary (I6).
 */
class CloudJobIdentityTest {

    @Test
    fun cloudJobIdIsSeparateFromLocalAndConfigSensitive() {
        val local = TranslationCacheKeys.jobId("booksha", "en", "my")
        assertEquals("epub-job-v1:booksha:en:my", local)

        val cloudA = TranslationCacheKeys.cloudJobId("booksha", "en", "my", "digest-a")
        val cloudB = TranslationCacheKeys.cloudJobId("booksha", "en", "my", "digest-b")
        assertEquals("cloud-book-job-v1:booksha:en:my:digest-a", cloudA)
        assertNotEquals(local, cloudA)
        assertNotEquals(cloudA, cloudB)
        assertTrue(runCatching {
            TranslationCacheKeys.cloudJobId("booksha", "en", "my", " ")
        }.isFailure)
    }

    @Test
    fun bookGlossaryIsIsolatedPerBookAndFromLegacyGlobal() = runTest {
        val store = InMemoryEpubPersistenceStore()
        fun bookEntry(book: String, target: String) = BookGlossaryEntry(
            bookSha256 = book,
            id = "same-id",
            sourceTerm = "Geneva",
            targetTerm = target,
            sourceLang = "en",
            targetLang = "my",
            updatedAtMs = 100L,
        )
        store.upsertBookGlossaryEntry(bookEntry("book-a", "target-a"))
        store.upsertBookGlossaryEntry(bookEntry("book-b", "target-b"))

        assertEquals(
            "target-a",
            store.loadBookGlossaryEntries("book-a", "en", "my").single().targetTerm,
        )
        assertEquals(
            "target-b",
            store.loadBookGlossaryEntries("book-b", "en", "my").single().targetTerm,
        )
        // Legacy global glossary is untouched by book entries.
        assertTrue(store.loadGlossaryEntries("en", "my").isEmpty())

        // Legacy entries are never auto-assigned to a book.
        store.upsertGlossaryEntry(
            GlossaryEntry(
                id = "legacy-1",
                sourceTerm = "Zurich",
                targetTerm = "target-z",
                sourceLang = "en",
                targetLang = "my",
            ),
        )
        assertEquals(1, store.loadBookGlossaryEntries("book-a", "en", "my").size)

        store.deleteBookGlossaryEntry("book-a", "same-id")
        assertTrue(store.loadBookGlossaryEntries("book-a", "en", "my").isEmpty())
        assertEquals(1, store.loadBookGlossaryEntries("book-b", "en", "my").size)
    }

    @Test
    fun cacheDisabledCoordinatorDoesNotWriteTranslationCache() = runTest {
        suspend fun runAccept(cacheEnabled: Boolean): InMemoryEpubPersistenceStore {
            val store = InMemoryEpubPersistenceStore()
            store.upsertSegment(
                SegmentStateRecord(
                    segmentId = "job::b1",
                    jobId = "job",
                    blockId = BlockId("b1"),
                    spineIndex = 0,
                    blockOrder = 0,
                    chapterPath = "ch1",
                    blockSourceHash = "bh1",
                    sourceHash = "ch1",
                    sourceText = "Hello",
                    translation = "translated",
                    status = SegmentStatus.FLAGGED,
                    attempts = 1,
                    qaFlags = "REVIEW",
                    updatedAtMs = 100L,
                ),
            )
            val coordinator = EpubPersistenceCoordinator(
                store = store,
                cacheEnabled = cacheEnabled,
            )
            val updated = coordinator.acceptAllFlaggedByReason(
                jobId = "job",
                pair = LanguagePair("en", "my"),
                reasonWireName = "REVIEW",
                nowMs = 200L,
            )
            assertEquals(1, updated.size)
            assertEquals(SegmentStatus.DONE, updated.single().status)
            return store
        }

        // Cloud mode (I8): segment state updates, cache untouched.
        val cloudStore = runAccept(cacheEnabled = false)
        assertNull(cloudStore.getCachedTranslation("ch1", "en", "my"))

        // Local default: existing cache write behavior preserved.
        val localStore = runAccept(cacheEnabled = true)
        assertEquals(
            "translated",
            localStore.getCachedTranslation("ch1", "en", "my")?.translation,
        )
    }
}
