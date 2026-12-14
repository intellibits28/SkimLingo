package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.EpubOutputMode
import java.nio.charset.StandardCharsets

enum class BookJobStatus {
    READY,
    RUNNING,
    PAUSED_USER,
    PAUSED_THERMAL,
    STOPPED,
    COMPLETED,
    FAILED,
}

enum class SegmentStatus(val wireValue: String) {
    PENDING("pending"),
    DONE("done"),
    FAILED("failed"),
    FLAGGED("flagged"),
    EDITED("edited"),
    ;

    val isReusableForResume: Boolean
        get() = this == DONE || this == EDITED

    companion object {
        fun fromWireValue(value: String): SegmentStatus =
            entries.firstOrNull { it.wireValue == value } ?: PENDING
    }
}

/**
 * Deterministic identifiers and `(sourceHash, sourceLang, targetLang)` cache key helpers.
 * Pure Kotlin/JVM with zero Android or Room dependencies.
 */
object TranslationCacheKeys {
    fun jobId(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
    ): String = "epub-job-v1:${bookSha256.trim()}:${sourceLang.trim()}:${targetLang.trim()}"

    fun segmentId(jobId: String, blockId: BlockId): String = "$jobId::${blockId.value}"

    fun cacheSourceHash(
        sourceText: String,
        expectedPlaceholders: List<String> = emptyList(),
    ): String {
        val descriptor = buildString {
            append("cache-v1\u0000")
            append(sourceText.trim())
            if (expectedPlaceholders.isNotEmpty()) {
                append('\u0000')
                append(expectedPlaceholders.joinToString(","))
            }
        }
        return ContentHashes.sha256Hex(descriptor.toByteArray(StandardCharsets.UTF_8))
    }
}

data class BookJobRecord(
    val jobId: String,
    val bookSha256: String,
    val displayName: String,
    val bookTitle: String?,
    val sourceLang: String,
    val targetLang: String,
    val outputMode: EpubOutputMode,
    val selectedChapters: List<String>,
    val totalBlocks: Int,
    val completedBlocks: Int,
    val failedBlocks: Int,
    val flaggedBlocks: Int,
    val status: BookJobStatus,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

data class SegmentStateRecord(
    val segmentId: String,
    val jobId: String,
    val blockId: BlockId,
    val spineIndex: Int,
    val blockOrder: Int,
    val chapterPath: String,
    val blockSourceHash: String,
    val sourceHash: String,
    val sourceText: String,
    val translation: String?,
    val status: SegmentStatus,
    val attempts: Int,
    val qaFlags: String?,
    val updatedAtMs: Long,
)

data class TranslationCacheEntry(
    val sourceHash: String,
    val sourceLang: String,
    val targetLang: String,
    val translation: String,
    val updatedAtMs: Long,
)

interface EpubPersistenceStore {
    suspend fun loadJob(jobId: String): BookJobRecord?
    suspend fun upsertJob(job: BookJobRecord)
    suspend fun loadSegments(jobId: String): List<SegmentStateRecord>
    suspend fun upsertSegments(segments: List<SegmentStateRecord>)
    suspend fun upsertSegment(segment: SegmentStateRecord)
    suspend fun updateSegmentStatus(
        segmentId: String,
        status: SegmentStatus,
        translation: String?,
        qaFlags: String?,
        updatedAtMs: Long,
    )
    suspend fun getCachedTranslation(
        sourceHash: String,
        sourceLang: String,
        targetLang: String,
    ): TranslationCacheEntry?
    suspend fun getCachedTranslations(
        sourceHashes: Collection<String>,
        sourceLang: String,
        targetLang: String,
    ): Map<String, TranslationCacheEntry>
    suspend fun putCachedTranslation(entry: TranslationCacheEntry)
    suspend fun deleteJob(jobId: String)
}

object NoOpEpubPersistenceStore : EpubPersistenceStore {
    override suspend fun loadJob(jobId: String): BookJobRecord? = null
    override suspend fun upsertJob(job: BookJobRecord) {}
    override suspend fun loadSegments(jobId: String): List<SegmentStateRecord> = emptyList()
    override suspend fun upsertSegments(segments: List<SegmentStateRecord>) {}
    override suspend fun upsertSegment(segment: SegmentStateRecord) {}
    override suspend fun updateSegmentStatus(
        segmentId: String,
        status: SegmentStatus,
        translation: String?,
        qaFlags: String?,
        updatedAtMs: Long,
    ) {}
    override suspend fun getCachedTranslation(
        sourceHash: String,
        sourceLang: String,
        targetLang: String,
    ): TranslationCacheEntry? = null
    override suspend fun getCachedTranslations(
        sourceHashes: Collection<String>,
        sourceLang: String,
        targetLang: String,
    ): Map<String, TranslationCacheEntry> = emptyMap()
    override suspend fun putCachedTranslation(entry: TranslationCacheEntry) {}
    override suspend fun deleteJob(jobId: String) {}
}

/**
 * Thread-safe pure-JVM implementation of [EpubPersistenceStore] for tests.
 */
class InMemoryEpubPersistenceStore : EpubPersistenceStore {
    private data class CacheKey(
        val sourceHash: String,
        val sourceLang: String,
        val targetLang: String,
    )

    private val lock = Any()
    private val jobs = LinkedHashMap<String, BookJobRecord>()
    private val segments = LinkedHashMap<String, SegmentStateRecord>()
    private val cache = LinkedHashMap<CacheKey, TranslationCacheEntry>()

    override suspend fun loadJob(jobId: String): BookJobRecord? =
        synchronized(lock) { jobs[jobId] }

    override suspend fun upsertJob(job: BookJobRecord) {
        synchronized(lock) { jobs[job.jobId] = job }
    }

    override suspend fun loadSegments(jobId: String): List<SegmentStateRecord> = synchronized(lock) {
        segments.values
            .filter { it.jobId == jobId }
            .sortedBy { it.blockOrder }
    }

    override suspend fun upsertSegments(segments: List<SegmentStateRecord>) {
        if (segments.isEmpty()) return
        synchronized(lock) {
            for (seg in segments) {
                this.segments[seg.segmentId] = seg
            }
        }
    }

    override suspend fun upsertSegment(segment: SegmentStateRecord) {
        synchronized(lock) { segments[segment.segmentId] = segment }
    }

    override suspend fun updateSegmentStatus(
        segmentId: String,
        status: SegmentStatus,
        translation: String?,
        qaFlags: String?,
        updatedAtMs: Long,
    ) {
        synchronized(lock) {
            val current = segments[segmentId] ?: return
            segments[segmentId] = current.copy(
                status = status,
                translation = translation,
                qaFlags = qaFlags,
                updatedAtMs = updatedAtMs,
            )
        }
    }

    override suspend fun getCachedTranslation(
        sourceHash: String,
        sourceLang: String,
        targetLang: String,
    ): TranslationCacheEntry? = synchronized(lock) {
        cache[CacheKey(sourceHash, sourceLang, targetLang)]
    }

    override suspend fun getCachedTranslations(
        sourceHashes: Collection<String>,
        sourceLang: String,
        targetLang: String,
    ): Map<String, TranslationCacheEntry> {
        if (sourceHashes.isEmpty()) return emptyMap()
        return synchronized(lock) {
            val result = LinkedHashMap<String, TranslationCacheEntry>()
            for (hash in sourceHashes) {
                cache[CacheKey(hash, sourceLang, targetLang)]?.let { entry ->
                    result[hash] = entry
                }
            }
            result
        }
    }

    override suspend fun putCachedTranslation(entry: TranslationCacheEntry) {
        synchronized(lock) {
            cache[CacheKey(entry.sourceHash, entry.sourceLang, entry.targetLang)] = entry
        }
    }

    override suspend fun deleteJob(jobId: String) {
        synchronized(lock) {
            jobs.remove(jobId)
            val iterator = segments.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.jobId == jobId) {
                    iterator.remove()
                }
            }
        }
    }
}
