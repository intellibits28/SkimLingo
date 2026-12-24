package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryKeys
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RoomDbMigrationRobolectricTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roomMigration1To2PreservesV1DataAndSupportsPairScopedGlossaryCrud() = runTest {
        val dbFile = tempFolder.newFile("skimlingo_v1_migrate.db")
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `book_jobs` (`jobId` TEXT NOT NULL, `bookSha256` TEXT NOT NULL, " +
                    "`displayName` TEXT NOT NULL, `bookTitle` TEXT, `sourceLang` TEXT NOT NULL, " +
                    "`targetLang` TEXT NOT NULL, `outputMode` TEXT NOT NULL, `selectedChaptersSerialized` TEXT NOT NULL, " +
                    "`totalBlocks` INTEGER NOT NULL, `completedBlocks` INTEGER NOT NULL, `failedBlocks` INTEGER NOT NULL, " +
                    "`flaggedBlocks` INTEGER NOT NULL, `status` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, " +
                    "`updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`jobId`))",
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `segment_states` (`segmentId` TEXT NOT NULL, `jobId` TEXT NOT NULL, " +
                    "`blockId` TEXT NOT NULL, `spineIndex` INTEGER NOT NULL, `blockOrder` INTEGER NOT NULL, " +
                    "`chapterPath` TEXT NOT NULL, `blockSourceHash` TEXT NOT NULL, `sourceHash` TEXT NOT NULL, " +
                    "`sourceText` TEXT NOT NULL, `translation` TEXT, `status` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`qaFlags` TEXT, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`segmentId`))",
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_segment_states_jobId_blockOrder` " +
                    "ON `segment_states` (`jobId`, `blockOrder`)",
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_segment_states_jobId_status` " +
                    "ON `segment_states` (`jobId`, `status`)",
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `translation_cache` (`sourceHash` TEXT NOT NULL, `sourceLang` TEXT NOT NULL, " +
                    "`targetLang` TEXT NOT NULL, `translation` TEXT NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`sourceHash`, `sourceLang`, `targetLang`))",
            )
            sqlite.execSQL(
                "INSERT INTO `book_jobs` VALUES ('job-1', 'sha', 'book.epub', 'Book', 'en', 'my', 'BILINGUAL', " +
                    "'OEBPS/ch1.xhtml', 2, 1, 0, 0, 'COMPLETED', 100, 200)",
            )
            sqlite.execSQL(
                "INSERT INTO `segment_states` VALUES ('job-1::b1', 'job-1', 'b1', 0, 1, 'OEBPS/ch1.xhtml', " +
                    "'bh1', 'ch1', 'Hello Geneva', 'cached-my', 'done', 1, NULL, 200)",
            )
            sqlite.execSQL(
                "INSERT INTO `translation_cache` VALUES ('ch1', 'en', 'my', 'cached-my', 200)",
            )
            sqlite.version = 1
        } finally {
            sqlite.close()
        }

        val db = Room.databaseBuilder(
            RuntimeEnvironment.getApplication(),
            SkimLingoDatabase::class.java,
            dbFile.absolutePath,
        )
            .allowMainThreadQueries()
            .addMigrations(SkimLingoDatabase.MIGRATION_1_2, SkimLingoDatabase.MIGRATION_2_3)
            .build()
        try {
            val store = RoomEpubPersistenceStore(db)
            val migratedJob = store.loadJob("job-1")
            assertNotNull(migratedJob)
            assertEquals("Book", migratedJob?.bookTitle)
            assertEquals(1, store.loadSegments("job-1").size)
            assertEquals("cached-my", store.getCachedTranslation("ch1", "en", "my")?.translation)

            val firstId = GlossaryKeys.entryId("en", "my", "Geneva")
            store.upsertGlossaryEntry(
                GlossaryEntry(
                    id = firstId,
                    sourceTerm = "Geneva",
                    targetTerm = "\u1002\u103B\u1014\u102E\u1017\u102C",
                    sourceLang = "en",
                    targetLang = "my",
                    caseSensitive = false,
                    updatedAtMs = 300L,
                ),
            )
            store.upsertGlossaryEntry(
                GlossaryEntry(
                    id = "custom-id",
                    sourceTerm = "geneva",
                    targetTerm = "\u1002\u103B\u102E\u1014\u102E\u1017\u102C",
                    sourceLang = "en",
                    targetLang = "my",
                    caseSensitive = true,
                    updatedAtMs = 400L,
                ),
            )
            store.upsertGlossaryEntry(
                GlossaryEntry(
                    id = GlossaryKeys.entryId("en", "zh", "Geneva"),
                    sourceTerm = "Geneva",
                    targetTerm = "Rineiwa",
                    sourceLang = "en",
                    targetLang = "zh",
                    updatedAtMs = 500L,
                ),
            )

            val enMy = store.loadGlossaryEntries("en", "my")
            assertEquals(1, enMy.size)
            assertEquals("custom-id", enMy.first().id)
            assertEquals("\u1002\u103B\u102E\u1014\u102E\u1017\u102C", enMy.first().targetTerm)
            assertTrue(enMy.first().caseSensitive)

            val enZh = store.loadGlossaryEntries("en", "zh")
            assertEquals(1, enZh.size)
            assertNull(store.loadGlossaryEntries("my", "en").firstOrNull())

            store.deleteGlossaryEntry("custom-id")
            assertTrue(store.loadGlossaryEntries("en", "my").isEmpty())
            assertEquals(1, store.loadGlossaryEntries("en", "zh").size)
        } finally {
            db.close()
        }
    }

    @Test
    fun roomMigration2To3PreservesLegacyGlossaryAndAddsBookGlossary() = runTest {
        val dbFile = tempFolder.newFile("skimlingo_v2_migrate.db")
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            // v2 schema: v1 tables plus glossary_entries (MIGRATION_1_2).
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `book_jobs` (`jobId` TEXT NOT NULL, `bookSha256` TEXT NOT NULL, " +
                    "`displayName` TEXT NOT NULL, `bookTitle` TEXT, `sourceLang` TEXT NOT NULL, " +
                    "`targetLang` TEXT NOT NULL, `outputMode` TEXT NOT NULL, `selectedChaptersSerialized` TEXT NOT NULL, " +
                    "`totalBlocks` INTEGER NOT NULL, `completedBlocks` INTEGER NOT NULL, `failedBlocks` INTEGER NOT NULL, " +
                    "`flaggedBlocks` INTEGER NOT NULL, `status` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, " +
                    "`updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`jobId`))",
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `segment_states` (`segmentId` TEXT NOT NULL, `jobId` TEXT NOT NULL, " +
                    "`blockId` TEXT NOT NULL, `spineIndex` INTEGER NOT NULL, `blockOrder` INTEGER NOT NULL, " +
                    "`chapterPath` TEXT NOT NULL, `blockSourceHash` TEXT NOT NULL, `sourceHash` TEXT NOT NULL, " +
                    "`sourceText` TEXT NOT NULL, `translation` TEXT, `status` TEXT NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`qaFlags` TEXT, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`segmentId`))",
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_segment_states_jobId_blockOrder` " +
                    "ON `segment_states` (`jobId`, `blockOrder`)",
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_segment_states_jobId_status` " +
                    "ON `segment_states` (`jobId`, `status`)",
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `translation_cache` (`sourceHash` TEXT NOT NULL, `sourceLang` TEXT NOT NULL, " +
                    "`targetLang` TEXT NOT NULL, `translation` TEXT NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`sourceHash`, `sourceLang`, `targetLang`))",
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `glossary_entries` (`id` TEXT NOT NULL, `sourceLang` TEXT NOT NULL, " +
                    "`targetLang` TEXT NOT NULL, `sourceTerm` TEXT NOT NULL, `normalizedSourceTerm` TEXT NOT NULL, " +
                    "`targetTerm` TEXT NOT NULL, `caseSensitive` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`id`))",
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_glossary_entries_sourceLang_targetLang` " +
                    "ON `glossary_entries` (`sourceLang`, `targetLang`)",
            )
            sqlite.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_glossary_entries_sourceLang_targetLang_normalizedSourceTerm` " +
                    "ON `glossary_entries` (`sourceLang`, `targetLang`, `normalizedSourceTerm`)",
            )
            sqlite.execSQL(
                "INSERT INTO `glossary_entries` VALUES ('legacy-1', 'en', 'my', 'Geneva', 'geneva', " +
                    "'legacy-target', 0, 300)",
            )
            sqlite.version = 2
        } finally {
            sqlite.close()
        }

        val db = Room.databaseBuilder(
            RuntimeEnvironment.getApplication(),
            SkimLingoDatabase::class.java,
            dbFile.absolutePath,
        )
            .allowMainThreadQueries()
            .addMigrations(SkimLingoDatabase.MIGRATION_1_2, SkimLingoDatabase.MIGRATION_2_3)
            .build()
        try {
            val store = RoomEpubPersistenceStore(db)
            // Legacy global glossary preserved, never auto-assigned.
            val legacy = store.loadGlossaryEntries("en", "my")
            assertEquals(1, legacy.size)
            assertEquals("legacy-target", legacy.single().targetTerm)
            assertTrue(store.loadBookGlossaryEntries("book-a", "en", "my").isEmpty())

            fun bookEntry(book: String, target: String) = BookGlossaryEntry(
                bookSha256 = book,
                id = "same-id",
                sourceTerm = "Geneva",
                targetTerm = target,
                sourceLang = "en",
                targetLang = "my",
                updatedAtMs = 400L,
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
            // Book entries never write into the legacy table.
            assertEquals(1, store.loadGlossaryEntries("en", "my").size)
        } finally {
            db.close()
        }
    }
}
