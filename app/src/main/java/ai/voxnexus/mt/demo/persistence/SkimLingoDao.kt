package ai.voxnexus.mt.demo.persistence

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface BookJobDao {
    @Query("SELECT * FROM book_jobs WHERE jobId = :jobId LIMIT 1")
    suspend fun getById(jobId: String): BookJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BookJobEntity)

    @Query("DELETE FROM book_jobs WHERE jobId = :jobId")
    suspend fun deleteById(jobId: String)
}

@Dao
interface SegmentStateDao {
    @Query("SELECT * FROM segment_states WHERE jobId = :jobId ORDER BY blockOrder ASC")
    suspend fun getByJobId(jobId: String): List<SegmentStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<SegmentStateEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SegmentStateEntity)

    @Query(
        "UPDATE segment_states SET status = :status, translation = :translation, " +
            "qaFlags = :qaFlags, updatedAtMs = :updatedAtMs WHERE segmentId = :segmentId",
    )
    suspend fun updateStatus(
        segmentId: String,
        status: String,
        translation: String?,
        qaFlags: String?,
        updatedAtMs: Long,
    )

    @Query("DELETE FROM segment_states WHERE jobId = :jobId")
    suspend fun deleteByJobId(jobId: String)
}

@Dao
interface TranslationCacheDao {
    @Query(
        "SELECT * FROM translation_cache WHERE sourceHash = :sourceHash " +
            "AND sourceLang = :sourceLang AND targetLang = :targetLang LIMIT 1",
    )
    suspend fun get(
        sourceHash: String,
        sourceLang: String,
        targetLang: String,
    ): TranslationCacheEntity?

    @Query(
        "SELECT * FROM translation_cache WHERE sourceLang = :sourceLang " +
            "AND targetLang = :targetLang AND sourceHash IN (:sourceHashes)",
    )
    suspend fun getBatch(
        sourceHashes: List<String>,
        sourceLang: String,
        targetLang: String,
    ): List<TranslationCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TranslationCacheEntity)
}

@Dao
interface GlossaryDao {
    @Query(
        "SELECT * FROM glossary_entries WHERE sourceLang = :sourceLang " +
            "AND targetLang = :targetLang ORDER BY updatedAtMs DESC, sourceTerm ASC",
    )
    suspend fun getByLanguagePair(sourceLang: String, targetLang: String): List<GlossaryEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: GlossaryEntryEntity)

    @Query("DELETE FROM glossary_entries WHERE id = :id")
    suspend fun deleteById(id: String)
}

/** WP-06A book-scoped glossary; never touches legacy glossary_entries. */
@Dao
interface BookGlossaryDao {
    @Query(
        "SELECT * FROM book_glossary_entries WHERE bookSha256 = :bookSha256 " +
            "AND sourceLang = :sourceLang AND targetLang = :targetLang " +
            "ORDER BY updatedAtMs DESC, sourceTerm ASC",
    )
    suspend fun getByBookAndPair(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
    ): List<BookGlossaryEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BookGlossaryEntryEntity)

    @Query("DELETE FROM book_glossary_entries WHERE bookSha256 = :bookSha256 AND id = :id")
    suspend fun deleteByBookAndId(bookSha256: String, id: String)
}
