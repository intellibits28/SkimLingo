package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryKeys
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "book_jobs")
data class BookJobEntity(
    @PrimaryKey
    val jobId: String,
    val bookSha256: String,
    val displayName: String,
    val bookTitle: String?,
    val sourceLang: String,
    val targetLang: String,
    val outputMode: String,
    val selectedChaptersSerialized: String,
    val totalBlocks: Int,
    val completedBlocks: Int,
    val failedBlocks: Int,
    val flaggedBlocks: Int,
    val status: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    fun toRecord(): BookJobRecord = BookJobRecord(
        jobId = jobId,
        bookSha256 = bookSha256,
        displayName = displayName,
        bookTitle = bookTitle,
        sourceLang = sourceLang,
        targetLang = targetLang,
        outputMode = EpubOutputMode.entries.firstOrNull { it.name == outputMode } ?: EpubOutputMode.BILINGUAL,
        selectedChapters = decodeChapters(selectedChaptersSerialized),
        totalBlocks = totalBlocks,
        completedBlocks = completedBlocks,
        failedBlocks = failedBlocks,
        flaggedBlocks = flaggedBlocks,
        status = BookJobStatus.entries.firstOrNull { it.name == status } ?: BookJobStatus.READY,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun fromRecord(record: BookJobRecord): BookJobEntity = BookJobEntity(
            jobId = record.jobId,
            bookSha256 = record.bookSha256,
            displayName = record.displayName,
            bookTitle = record.bookTitle,
            sourceLang = record.sourceLang,
            targetLang = record.targetLang,
            outputMode = record.outputMode.name,
            selectedChaptersSerialized = encodeChapters(record.selectedChapters),
            totalBlocks = record.totalBlocks,
            completedBlocks = record.completedBlocks,
            failedBlocks = record.failedBlocks,
            flaggedBlocks = record.flaggedBlocks,
            status = record.status.name,
            createdAtMs = record.createdAtMs,
            updatedAtMs = record.updatedAtMs,
        )

        private fun encodeChapters(chapters: List<String>): String {
            if (chapters.isEmpty()) return ""
            return chapters.joinToString("\n") { path ->
                path.replace("%", "%25").replace("\n", "%0A")
            }
        }

        private fun decodeChapters(serialized: String): List<String> {
            if (serialized.isEmpty()) return emptyList()
            return serialized.split('\n')
                .filter { it.isNotEmpty() }
                .map { token ->
                    token.replace("%0A", "\n").replace("%25", "%")
                }
        }
    }
}

@Entity(
    tableName = "segment_states",
    indices = [
        Index(value = ["jobId", "blockOrder"]),
        Index(value = ["jobId", "status"]),
    ],
)
data class SegmentStateEntity(
    @PrimaryKey
    val segmentId: String,
    val jobId: String,
    val blockId: String,
    val spineIndex: Int,
    val blockOrder: Int,
    val chapterPath: String,
    val blockSourceHash: String,
    val sourceHash: String,
    val sourceText: String,
    val translation: String?,
    val status: String,
    val attempts: Int,
    val qaFlags: String?,
    val updatedAtMs: Long,
) {
    fun toRecord(): SegmentStateRecord = SegmentStateRecord(
        segmentId = segmentId,
        jobId = jobId,
        blockId = BlockId(blockId),
        spineIndex = spineIndex,
        blockOrder = blockOrder,
        chapterPath = chapterPath,
        blockSourceHash = blockSourceHash,
        sourceHash = sourceHash,
        sourceText = sourceText,
        translation = translation,
        status = SegmentStatus.fromWireValue(status),
        attempts = attempts,
        qaFlags = qaFlags,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun fromRecord(record: SegmentStateRecord): SegmentStateEntity = SegmentStateEntity(
            segmentId = record.segmentId,
            jobId = record.jobId,
            blockId = record.blockId.value,
            spineIndex = record.spineIndex,
            blockOrder = record.blockOrder,
            chapterPath = record.chapterPath,
            blockSourceHash = record.blockSourceHash,
            sourceHash = record.sourceHash,
            sourceText = record.sourceText,
            translation = record.translation,
            status = record.status.wireValue,
            attempts = record.attempts,
            qaFlags = record.qaFlags,
            updatedAtMs = record.updatedAtMs,
        )
    }
}

@Entity(
    tableName = "translation_cache",
    primaryKeys = ["sourceHash", "sourceLang", "targetLang"],
)
data class TranslationCacheEntity(
    val sourceHash: String,
    val sourceLang: String,
    val targetLang: String,
    val translation: String,
    val updatedAtMs: Long,
) {
    fun toEntry(): TranslationCacheEntry = TranslationCacheEntry(
        sourceHash = sourceHash,
        sourceLang = sourceLang,
        targetLang = targetLang,
        translation = translation,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun fromEntry(entry: TranslationCacheEntry): TranslationCacheEntity = TranslationCacheEntity(
            sourceHash = entry.sourceHash,
            sourceLang = entry.sourceLang,
            targetLang = entry.targetLang,
            translation = entry.translation,
            updatedAtMs = entry.updatedAtMs,
        )
    }
}

@Entity(
    tableName = "glossary_entries",
    indices = [
        Index(
            name = "index_glossary_entries_sourceLang_targetLang",
            value = ["sourceLang", "targetLang"],
        ),
        Index(
            name = "index_glossary_entries_sourceLang_targetLang_normalizedSourceTerm",
            value = ["sourceLang", "targetLang", "normalizedSourceTerm"],
            unique = true,
        ),
    ],
)
data class GlossaryEntryEntity(
    @PrimaryKey
    val id: String,
    val sourceLang: String,
    val targetLang: String,
    val sourceTerm: String,
    val normalizedSourceTerm: String,
    val targetTerm: String,
    val caseSensitive: Boolean,
    val updatedAtMs: Long,
) {
    fun toEntry(): GlossaryEntry = GlossaryEntry(
        id = id,
        sourceTerm = sourceTerm,
        targetTerm = targetTerm,
        sourceLang = sourceLang,
        targetLang = targetLang,
        caseSensitive = caseSensitive,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun fromEntry(entry: GlossaryEntry): GlossaryEntryEntity {
            val cleanSourceLang = entry.sourceLang.trim()
            val cleanTargetLang = entry.targetLang.trim()
            val cleanSourceTerm = entry.sourceTerm.trim()
            val cleanTargetTerm = entry.targetTerm.trim()
            return GlossaryEntryEntity(
                id = entry.id,
                sourceLang = cleanSourceLang,
                targetLang = cleanTargetLang,
                sourceTerm = cleanSourceTerm,
                normalizedSourceTerm = GlossaryKeys.normalizeTerm(cleanSourceTerm, caseSensitive = false),
                targetTerm = cleanTargetTerm,
                caseSensitive = entry.caseSensitive,
                updatedAtMs = entry.updatedAtMs,
            )
        }
    }
}

/**
 * WP-06A book-scoped glossary (I6): separate from the legacy global
 * [GlossaryEntryEntity], which is preserved untouched and never
 * auto-assigned to a book. Composite primary key because the same
 * deterministic entry id may exist for different books.
 */
@Entity(
    tableName = "book_glossary_entries",
    primaryKeys = ["bookSha256", "id"],
    indices = [
        Index(
            name = "index_book_glossary_entries_bookSha256_sourceLang_targetLang",
            value = ["bookSha256", "sourceLang", "targetLang"],
        ),
        Index(
            name = "index_book_glossary_entries_bookSha256_sourceLang_targetLang_normalizedSourceTerm",
            value = ["bookSha256", "sourceLang", "targetLang", "normalizedSourceTerm"],
            unique = true,
        ),
    ],
)
data class BookGlossaryEntryEntity(
    val bookSha256: String,
    val id: String,
    val sourceLang: String,
    val targetLang: String,
    val sourceTerm: String,
    val normalizedSourceTerm: String,
    val targetTerm: String,
    val caseSensitive: Boolean,
    val updatedAtMs: Long,
) {
    fun toEntry(): BookGlossaryEntry = BookGlossaryEntry(
        bookSha256 = bookSha256,
        id = id,
        sourceTerm = sourceTerm,
        targetTerm = targetTerm,
        sourceLang = sourceLang,
        targetLang = targetLang,
        caseSensitive = caseSensitive,
        updatedAtMs = updatedAtMs,
    )

    companion object {
        fun fromEntry(entry: BookGlossaryEntry): BookGlossaryEntryEntity {
            val cleanSourceTerm = entry.sourceTerm.trim()
            return BookGlossaryEntryEntity(
                bookSha256 = entry.bookSha256.trim(),
                id = entry.id,
                sourceLang = entry.sourceLang.trim(),
                targetLang = entry.targetLang.trim(),
                sourceTerm = cleanSourceTerm,
                normalizedSourceTerm = GlossaryKeys.normalizeTerm(cleanSourceTerm, caseSensitive = false),
                targetTerm = entry.targetTerm.trim(),
                caseSensitive = entry.caseSensitive,
                updatedAtMs = entry.updatedAtMs,
            )
        }
    }
}
