package ai.voxnexus.mt.demo.persistence

import androidx.room.withTransaction

/**
 * Room-backed [EpubPersistenceStore] implementation persisting jobs, segment checkpoints,
 * and `(sourceHash, sourceLang, targetLang)` translations.
 */
class RoomEpubPersistenceStore(
    private val database: SkimLingoDatabase,
) : EpubPersistenceStore {
    private val bookJobDao = database.bookJobDao()
    private val segmentStateDao = database.segmentStateDao()
    private val translationCacheDao = database.translationCacheDao()

    override suspend fun loadJob(jobId: String): BookJobRecord? =
        bookJobDao.getById(jobId)?.toRecord()

    override suspend fun upsertJob(job: BookJobRecord) {
        bookJobDao.upsert(BookJobEntity.fromRecord(job))
    }

    override suspend fun loadSegments(jobId: String): List<SegmentStateRecord> =
        segmentStateDao.getByJobId(jobId).map { it.toRecord() }

    override suspend fun upsertSegments(segments: List<SegmentStateRecord>) {
        if (segments.isEmpty()) return
        val entities = segments.map(SegmentStateEntity.Companion::fromRecord)
        database.withTransaction {
            segmentStateDao.upsertAll(entities)
        }
    }

    override suspend fun upsertSegment(segment: SegmentStateRecord) {
        segmentStateDao.upsert(SegmentStateEntity.fromRecord(segment))
    }

    override suspend fun updateSegmentStatus(
        segmentId: String,
        status: SegmentStatus,
        translation: String?,
        qaFlags: String?,
        updatedAtMs: Long,
    ) {
        segmentStateDao.updateStatus(
            segmentId = segmentId,
            status = status.wireValue,
            translation = translation,
            qaFlags = qaFlags,
            updatedAtMs = updatedAtMs,
        )
    }

    override suspend fun getCachedTranslation(
        sourceHash: String,
        sourceLang: String,
        targetLang: String,
    ): TranslationCacheEntry? =
        translationCacheDao.get(sourceHash, sourceLang, targetLang)?.toEntry()

    override suspend fun getCachedTranslations(
        sourceHashes: Collection<String>,
        sourceLang: String,
        targetLang: String,
    ): Map<String, TranslationCacheEntry> {
        val uniqueHashes = sourceHashes.distinct()
        if (uniqueHashes.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, TranslationCacheEntry>(uniqueHashes.size)
        for (chunk in uniqueHashes.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            for (entity in translationCacheDao.getBatch(chunk, sourceLang, targetLang)) {
                result[entity.sourceHash] = entity.toEntry()
            }
        }
        return result
    }

    override suspend fun putCachedTranslation(entry: TranslationCacheEntry) {
        translationCacheDao.upsert(TranslationCacheEntity.fromEntry(entry))
    }

    override suspend fun deleteJob(jobId: String) {
        database.withTransaction {
            segmentStateDao.deleteByJobId(jobId)
            bookJobDao.deleteById(jobId)
        }
    }

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}
