package ai.voxnexus.mt.demo.persistence

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BookJobEntity::class,
        SegmentStateEntity::class,
        TranslationCacheEntity::class,
        GlossaryEntryEntity::class,
        BookGlossaryEntryEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class SkimLingoDatabase : RoomDatabase() {
    abstract fun bookJobDao(): BookJobDao
    abstract fun segmentStateDao(): SegmentStateDao
    abstract fun translationCacheDao(): TranslationCacheDao
    abstract fun glossaryDao(): GlossaryDao
    abstract fun bookGlossaryDao(): BookGlossaryDao

    companion object {
        private const val DB_NAME = "skimlingo_epub.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `glossary_entries` (" +
                        "`id` TEXT NOT NULL, " +
                        "`sourceLang` TEXT NOT NULL, " +
                        "`targetLang` TEXT NOT NULL, " +
                        "`sourceTerm` TEXT NOT NULL, " +
                        "`normalizedSourceTerm` TEXT NOT NULL, " +
                        "`targetTerm` TEXT NOT NULL, " +
                        "`caseSensitive` INTEGER NOT NULL, " +
                        "`updatedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_glossary_entries_sourceLang_targetLang` " +
                        "ON `glossary_entries` (`sourceLang`, `targetLang`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "`index_glossary_entries_sourceLang_targetLang_normalizedSourceTerm` " +
                        "ON `glossary_entries` (`sourceLang`, `targetLang`, `normalizedSourceTerm`)",
                )
            }
        }

        /**
         * WP-06A additive migration: creates the book-scoped glossary
         * table only. Legacy glossary_entries and all job/cache data
         * are preserved untouched; nothing is auto-assigned to a book.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_glossary_entries` (" +
                        "`bookSha256` TEXT NOT NULL, " +
                        "`id` TEXT NOT NULL, " +
                        "`sourceLang` TEXT NOT NULL, " +
                        "`targetLang` TEXT NOT NULL, " +
                        "`sourceTerm` TEXT NOT NULL, " +
                        "`normalizedSourceTerm` TEXT NOT NULL, " +
                        "`targetTerm` TEXT NOT NULL, " +
                        "`caseSensitive` INTEGER NOT NULL, " +
                        "`updatedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`bookSha256`, `id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_book_glossary_entries_bookSha256_sourceLang_targetLang` " +
                        "ON `book_glossary_entries` (`bookSha256`, `sourceLang`, `targetLang`)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS " +
                        "`index_book_glossary_entries_bookSha256_sourceLang_targetLang_normalizedSourceTerm` " +
                        "ON `book_glossary_entries` " +
                        "(`bookSha256`, `sourceLang`, `targetLang`, `normalizedSourceTerm`)",
                )
            }
        }

        @Volatile
        private var instance: SkimLingoDatabase? = null

        fun getInstance(context: Context): SkimLingoDatabase {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SkimLingoDatabase::class.java,
                    DB_NAME,
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
