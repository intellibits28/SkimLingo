package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryKeys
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
    /**
     * Version of the plain-block chunking strategy included in [cacheSourceHash].
     *
     * - v1: legacy 180-char plain-block chunk budget (pre-versioned hashes without a chunk suffix).
     * - v2: 640-char plain-block chunk budget with bounded multi-level adaptive sub-chunk recovery.
     * - v3: script-aware 180-token budget, placeholder-safe depth-0 sentence splitting, and unified
     *       halving retry on both `INPUT_TOO_LONG` and `OUTPUT_TRUNCATED`.
     *
     * Any future change to chunking behavior, sentence/clause splitting rules, adaptive sub-chunk
     * depth/floor, or token/character budget MUST bump this constant so stale translations
     * produced under previous chunking are not silently reused from cache.
     */
    const val CHUNKING_VERSION: Int = 3

    /**
     * Version of Stage 2+ processing/post-processing semantics included in [cacheSourceHash].
     *
     * - v1: pre-Stage-2 behavior (no `proc:v` suffix in cache hash).
     * - v2: Stage 2 emphasis copy-through fallback retry, marker repair (`img` / note refs),
     *       EPUB `<mark>` support, and deterministic per-segment formatting-loss tracking.
     *
     * Keeping this separate from [CHUNKING_VERSION] invalidates pre-Stage-2 non-edited cache
     * entries so stale copy-through outputs cannot be silently reused, while leaving chunking
     * budget/semantics (`CHUNKING_VERSION = 3`) unchanged and preserving [SegmentStatus.EDITED].
     */
    const val PROCESSING_VERSION: Int = 2

    fun jobId(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
    ): String = "epub-job-v1:${bookSha256.trim()}:${sourceLang.trim()}:${targetLang.trim()}"

    fun segmentId(jobId: String, blockId: BlockId): String = "$jobId::${blockId.value}"

    /**
     * WP-06A Cloud book job identity. The Local [jobId] has no
     * mode/provider dimension, so Cloud jobs use this separate form
     * composing the Cloud engine identity digest (provider/model/
     * endpoint/prompt identity from WP-01/WP-05). A Cloud config
     * change therefore yields a different job; Local identity and
     * GV-01..GV-10 are unchanged. The credential marker is excluded
     * (W3-E: consent invalidation only).
     */
    fun cloudJobId(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
        engineIdentityDigest: String,
    ): String {
        require(engineIdentityDigest.isNotBlank()) {
            "engineIdentityDigest must not be blank"
        }
        return "cloud-book-job-v1:${bookSha256.trim()}:${sourceLang.trim()}:" +
            "${targetLang.trim()}:${engineIdentityDigest.trim()}"
    }

    fun cacheSourceHash(
        sourceText: String,
        expectedPlaceholders: List<String> = emptyList(),
        glossaryFingerprint: String = "",
        chunkingVersion: Int = CHUNKING_VERSION,
        processingVersion: Int = PROCESSING_VERSION,
    ): String {
        require(chunkingVersion > 0) { "chunkingVersion must be positive" }
        require(processingVersion > 0) { "processingVersion must be positive" }
        val descriptor = buildString {
            append("cache-v1\u0000")
            append(sourceText.trim())
            if (expectedPlaceholders.isNotEmpty()) {
                append('\u0000')
                append(expectedPlaceholders.joinToString(","))
            }
            if (glossaryFingerprint.isNotEmpty()) {
                append("\u0000glossary:")
                append(glossaryFingerprint)
            }
            if (chunkingVersion > 1) {
                append("\u0000chunk:v")
                append(chunkingVersion)
            }
            if (processingVersion > 1) {
                append("\u0000proc:v")
                append(processingVersion)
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

/**
 * WP-06A book-scoped glossary entry (I6). Separate from the legacy
 * global glossary; entries apply only to [bookSha256].
 */
data class BookGlossaryEntry(
    val bookSha256: String,
    val id: String,
    val sourceTerm: String,
    val targetTerm: String,
    val sourceLang: String,
    val targetLang: String,
    val caseSensitive: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    fun toGlossaryEntry(): GlossaryEntry = GlossaryEntry(
        id = id,
        sourceTerm = sourceTerm,
        targetTerm = targetTerm,
        sourceLang = sourceLang,
        targetLang = targetLang,
        caseSensitive = caseSensitive,
        updatedAtMs = updatedAtMs,
    )
}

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
    suspend fun loadGlossaryEntries(sourceLang: String, targetLang: String): List<GlossaryEntry> = emptyList()
    suspend fun upsertGlossaryEntry(entry: GlossaryEntry) {}
    suspend fun deleteGlossaryEntry(id: String) {}
    suspend fun loadBookGlossaryEntries(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
    ): List<BookGlossaryEntry> = emptyList()
    suspend fun upsertBookGlossaryEntry(entry: BookGlossaryEntry) {}
    suspend fun deleteBookGlossaryEntry(bookSha256: String, id: String) {}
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
    override suspend fun loadGlossaryEntries(sourceLang: String, targetLang: String): List<GlossaryEntry> = emptyList()
    override suspend fun upsertGlossaryEntry(entry: GlossaryEntry) {}
    override suspend fun deleteGlossaryEntry(id: String) {}
    override suspend fun loadBookGlossaryEntries(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
    ): List<BookGlossaryEntry> = emptyList()
    override suspend fun upsertBookGlossaryEntry(entry: BookGlossaryEntry) {}
    override suspend fun deleteBookGlossaryEntry(bookSha256: String, id: String) {}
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
    private val glossary = LinkedHashMap<String, GlossaryEntry>()
    private val bookGlossary = LinkedHashMap<String, BookGlossaryEntry>()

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

    override suspend fun loadGlossaryEntries(sourceLang: String, targetLang: String): List<GlossaryEntry> {
        val cleanSource = sourceLang.trim()
        val cleanTarget = targetLang.trim()
        return synchronized(lock) {
            glossary.values
                .filter {
                    it.sourceLang.equals(cleanSource, ignoreCase = true) &&
                        it.targetLang.equals(cleanTarget, ignoreCase = true)
                }
                .sortedWith(compareByDescending<GlossaryEntry> { it.updatedAtMs }.thenBy { it.sourceTerm })
        }
    }

    override suspend fun upsertGlossaryEntry(entry: GlossaryEntry) {
        val normalizedKey = GlossaryKeys.canonicalKey(entry.sourceLang, entry.targetLang, entry.sourceTerm)
        val cleaned = entry.copy(
            sourceLang = entry.sourceLang.trim(),
            targetLang = entry.targetLang.trim(),
            sourceTerm = entry.sourceTerm.trim(),
            targetTerm = entry.targetTerm.trim(),
        )
        synchronized(lock) {
            val iterator = glossary.entries.iterator()
            while (iterator.hasNext()) {
                val current = iterator.next().value
                val currentKey = GlossaryKeys.canonicalKey(
                    current.sourceLang,
                    current.targetLang,
                    current.sourceTerm,
                )
                if (currentKey == normalizedKey && current.id != cleaned.id) {
                    iterator.remove()
                }
            }
            glossary[cleaned.id] = cleaned
        }
    }

    override suspend fun deleteGlossaryEntry(id: String) {
        synchronized(lock) {
            glossary.remove(id)
        }
    }

    override suspend fun loadBookGlossaryEntries(
        bookSha256: String,
        sourceLang: String,
        targetLang: String,
    ): List<BookGlossaryEntry> {
        val cleanBook = bookSha256.trim()
        return synchronized(lock) {
            bookGlossary.values
                .filter {
                    it.bookSha256 == cleanBook &&
                        it.sourceLang.equals(sourceLang.trim(), ignoreCase = true) &&
                        it.targetLang.equals(targetLang.trim(), ignoreCase = true)
                }
                .sortedWith(
                    compareByDescending<BookGlossaryEntry> { it.updatedAtMs }
                        .thenBy { it.sourceTerm },
                )
        }
    }

    override suspend fun upsertBookGlossaryEntry(entry: BookGlossaryEntry) {
        val cleaned = entry.copy(
            bookSha256 = entry.bookSha256.trim(),
            sourceLang = entry.sourceLang.trim(),
            targetLang = entry.targetLang.trim(),
            sourceTerm = entry.sourceTerm.trim(),
            targetTerm = entry.targetTerm.trim(),
        )
        val normalizedKey = GlossaryKeys.canonicalKey(
            cleaned.sourceLang,
            cleaned.targetLang,
            cleaned.sourceTerm,
        )
        synchronized(lock) {
            val iterator = bookGlossary.entries.iterator()
            while (iterator.hasNext()) {
                val current = iterator.next().value
                val currentKey = GlossaryKeys.canonicalKey(
                    current.sourceLang,
                    current.targetLang,
                    current.sourceTerm,
                )
                if (current.bookSha256 == cleaned.bookSha256 &&
                    currentKey == normalizedKey &&
                    current.id != cleaned.id
                ) {
                    iterator.remove()
                }
            }
            bookGlossary["${cleaned.bookSha256}\u0000${cleaned.id}"] = cleaned
        }
    }

    override suspend fun deleteBookGlossaryEntry(bookSha256: String, id: String) {
        synchronized(lock) {
            bookGlossary.remove("${bookSha256.trim()}\u0000$id")
        }
    }
}
