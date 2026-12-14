package ai.voxnexus.mt.demo.persistence

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        BookJobEntity::class,
        SegmentStateEntity::class,
        TranslationCacheEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class SkimLingoDatabase : RoomDatabase() {
    abstract fun bookJobDao(): BookJobDao
    abstract fun segmentStateDao(): SegmentStateDao
    abstract fun translationCacheDao(): TranslationCacheDao

    companion object {
        private const val DB_NAME = "skimlingo_epub.db"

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
                ).build().also { instance = it }
            }
        }
    }
}
