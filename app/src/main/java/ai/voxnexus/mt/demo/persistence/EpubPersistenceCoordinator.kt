package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.book.LoadedBook
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryProcessor
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.qa.QaFlagsCodec
import ai.voxnexus.mt.demo.translation.CopyThroughDetector

data class RehydratedBookState(
    val jobId: String,
    val job: BookJobRecord?,
    val reusableRecords: Map<BlockId, TranslationRecord>,
    val failedCount: Int,
    val flaggedCount: Int,
    val cacheHitCount: Int,
    val segmentAttempts: Map<BlockId, Int>,
    val segmentsByBlock: Map<BlockId, SegmentStateRecord> = emptyMap(),
    val flaggedRecords: Map<BlockId, TranslationRecord> = emptyMap(),
)

/**
 * Pure-JVM coordinator bridging [LoadedEpubBook] / [TranslationRecord] workflows with
 * [EpubPersistenceStore] (job/segment resume + `(sourceHash, sourceLang, targetLang)` cache).
 */
class EpubPersistenceCoordinator(
    private val store: EpubPersistenceStore,
    private val chunkingVersion: Int = TranslationCacheKeys.CHUNKING_VERSION,
    private val processingVersion: Int = TranslationCacheKeys.PROCESSING_VERSION,
    /**
     * WP-06A (I8): Cloud jobs construct this with false so they
     * neither read nor write the provider-blind translation_cache;
     * resume is job-scoped segment state only. Local default true
     * preserves existing behavior exactly.
     */
    private val cacheEnabled: Boolean = true,
) {
    fun expectedCacheSourceHash(
        block: ContentBlock,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): String = cacheSourceHashFor(block, glossaryEntries)

    private fun cacheSourceHashFor(
        block: ContentBlock,
        glossaryEntries: List<GlossaryEntry>,
    ): String = TranslationCacheKeys.cacheSourceHash(
        sourceText = block.sourceText,
        expectedPlaceholders = block.expectedPlaceholders,
        glossaryFingerprint = GlossaryProcessor.blockFingerprint(block.sourceText, glossaryEntries),
        chunkingVersion = chunkingVersion,
        processingVersion = processingVersion,
    )
    suspend fun loadGlossaryEntries(pair: LanguagePair): List<GlossaryEntry> =
        store.loadGlossaryEntries(pair.source, pair.target)

    suspend fun upsertGlossaryEntry(entry: GlossaryEntry) {
        store.upsertGlossaryEntry(entry)
    }

    suspend fun deleteGlossaryEntry(id: String) {
        store.deleteGlossaryEntry(id)
    }

    suspend fun loadBookGlossaryEntries(
        bookSha256: String,
        pair: LanguagePair,
    ): List<BookGlossaryEntry> =
        store.loadBookGlossaryEntries(bookSha256, pair.source, pair.target)

    suspend fun upsertBookGlossaryEntry(entry: BookGlossaryEntry) {
        store.upsertBookGlossaryEntry(entry)
    }

    suspend fun deleteBookGlossaryEntry(bookSha256: String, id: String) {
        store.deleteBookGlossaryEntry(bookSha256, id)
    }

    suspend fun rehydrateBook(
        book: LoadedEpubBook,
        pair: LanguagePair,
        mode: EpubOutputMode,
        selectedChapterPaths: Set<String>?,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
        jobIdOverride: String? = null,
    ): RehydratedBookState = rehydrateLoadedBook(
        book = LoadedBook.fromEpub(book),
        pair = pair,
        mode = mode,
        selectedChapterPaths = selectedChapterPaths,
        nowMs = nowMs,
        glossaryEntries = glossaryEntries,
        jobIdOverride = jobIdOverride,
    )

    suspend fun rehydrateLoadedBook(
        book: LoadedBook,
        pair: LanguagePair,
        mode: EpubOutputMode,
        selectedChapterPaths: Set<String>?,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
        jobIdOverride: String? = null,
    ): RehydratedBookState {
        // WP-06A: Cloud jobs pass TranslationCacheKeys.cloudJobId(...)
        // so they never share the Local job or its segment states.
        val jobId = jobIdOverride ?: TranslationCacheKeys.jobId(
            bookSha256 = book.workspace.sourceSha256,
            sourceLang = pair.source,
            targetLang = pair.target,
        )
        val existingJob = store.loadJob(jobId)
        val existingSegmentsByBlock = store.loadSegments(jobId).associateBy { it.blockId }
        val chapterIndexByPath = book.chapters.associate { it.key to it.index }

        val reusableRecords = LinkedHashMap<BlockId, TranslationRecord>()
        val flaggedRecords = LinkedHashMap<BlockId, TranslationRecord>()
        val segmentAttempts = HashMap<BlockId, Int>(book.document.blocks.size)
        val segmentsByBlock = LinkedHashMap<BlockId, SegmentStateRecord>(book.document.blocks.size)
        val segmentsToUpsert = mutableListOf<SegmentStateRecord>()
        val cacheLookupBlocks = mutableListOf<Pair<ContentBlock, SegmentStateRecord>>()
        var failedCount = 0
        var flaggedCount = 0

        for (block in book.document.blocks) {
            val chapterPath = book.chapterPathFor(block)
            val spineIndex = chapterIndexByPath[chapterPath] ?: -1
            val cacheHash = cacheSourceHashFor(block, glossaryEntries)
            val existing = existingSegmentsByBlock[block.id]

            if (existing != null && existing.blockSourceHash == block.sourceHash) {
                val tr = existing.translation
                val staleCopyThrough = existing.status != SegmentStatus.EDITED &&
                    QaFlagReason.COPY_THROUGH_AFTER_RETRY !in QaFlagsCodec.decode(existing.qaFlags) &&
                    tr != null &&
                    block.expectedPlaceholders.any(InlineMarkupPolicy::isEmphasisPlaceholder) &&
                    CopyThroughDetector.isCopyThrough(block.sourceText, tr, block.expectedPlaceholders, pair)
                if (existing.status != SegmentStatus.EDITED &&
                    (existing.sourceHash != cacheHash || staleCopyThrough)
                ) {
                    val invalidated = existing.copy(
                        sourceHash = cacheHash,
                        translation = null,
                        status = SegmentStatus.PENDING,
                        qaFlags = null,
                        updatedAtMs = nowMs,
                    )
                    segmentsByBlock[block.id] = invalidated
                    segmentAttempts[block.id] = existing.attempts
                    segmentsToUpsert += invalidated
                    cacheLookupBlocks += block to invalidated
                } else {
                    segmentsByBlock[block.id] = existing
                    segmentAttempts[block.id] = existing.attempts
                    if (existing.status.isReusableForResume &&
                        tr != null &&
                        isPlaceholderValid(
                            block = block,
                            translation = tr,
                            allowStylisticPlainFallback = existing.status == SegmentStatus.EDITED,
                        )
                    ) {
                        reusableRecords[block.id] = TranslationRecord(
                            documentId = book.document.id,
                            blockId = block.id,
                            sourceRevision = book.document.sourceRevision,
                            sourceHash = block.sourceHash,
                            pair = pair,
                            status = BlockStatus.COMPLETED,
                            translatedText = tr,
                            warnings = warningsFromQaFlags(existing.qaFlags),
                        )
                    } else {
                        when (existing.status) {
                            SegmentStatus.FAILED -> {
                                failedCount++
                                cacheLookupBlocks += block to existing
                            }
                            SegmentStatus.FLAGGED -> {
                                flaggedCount++
                                if (!tr.isNullOrBlank() &&
                                    isPlaceholderValid(
                                        block = block,
                                        translation = tr,
                                        allowStylisticPlainFallback = true,
                                    )
                                ) {
                                    flaggedRecords[block.id] = TranslationRecord(
                                        documentId = book.document.id,
                                        blockId = block.id,
                                        sourceRevision = book.document.sourceRevision,
                                        sourceHash = block.sourceHash,
                                        pair = pair,
                                        status = BlockStatus.COMPLETED,
                                        translatedText = tr,
                                        warnings = warningsFromQaFlags(existing.qaFlags),
                                    )
                                }
                            }
                            SegmentStatus.PENDING -> cacheLookupBlocks += block to existing
                            SegmentStatus.DONE, SegmentStatus.EDITED -> cacheLookupBlocks += block to existing
                        }
                    }
                }
            } else {
                val created = SegmentStateRecord(
                    segmentId = TranslationCacheKeys.segmentId(jobId, block.id),
                    jobId = jobId,
                    blockId = block.id,
                    spineIndex = spineIndex,
                    blockOrder = block.order,
                    chapterPath = chapterPath,
                    blockSourceHash = block.sourceHash,
                    sourceHash = cacheHash,
                    sourceText = block.sourceText,
                    translation = null,
                    status = SegmentStatus.PENDING,
                    attempts = 0,
                    qaFlags = null,
                    updatedAtMs = nowMs,
                )
                segmentsByBlock[block.id] = created
                segmentAttempts[block.id] = 0
                segmentsToUpsert += created
                cacheLookupBlocks += block to created
            }
        }

        var cacheHitCount = 0
        if (cacheEnabled && cacheLookupBlocks.isNotEmpty()) {
            val hashes = cacheLookupBlocks.map { it.second.sourceHash }.distinct()
            val cachedByHash = store.getCachedTranslations(hashes, pair.source, pair.target)
            for ((block, segment) in cacheLookupBlocks) {
                val entry = cachedByHash[segment.sourceHash] ?: continue
                if (!isPlaceholderValid(block, entry.translation)) continue
                if (block.expectedPlaceholders.any(InlineMarkupPolicy::isEmphasisPlaceholder) &&
                    CopyThroughDetector.isCopyThrough(block.sourceText, entry.translation, block.expectedPlaceholders, pair)
                ) {
                    continue
                }

                reusableRecords[block.id] = TranslationRecord(
                    documentId = book.document.id,
                    blockId = block.id,
                    sourceRevision = book.document.sourceRevision,
                    sourceHash = block.sourceHash,
                    pair = pair,
                    status = BlockStatus.COMPLETED,
                    translatedText = entry.translation,
                )
                if (segment.status == SegmentStatus.FAILED && failedCount > 0) {
                    failedCount--
                }
                val promoted = segment.copy(
                    translation = entry.translation,
                    status = SegmentStatus.DONE,
                    qaFlags = null,
                    updatedAtMs = nowMs,
                )
                segmentsByBlock[block.id] = promoted
                segmentsToUpsert.removeAll { it.segmentId == promoted.segmentId }
                segmentsToUpsert += promoted
                cacheHitCount++
            }
        }

        if (segmentsToUpsert.isNotEmpty()) {
            store.upsertSegments(segmentsToUpsert)
        }

        val translatedCount = reusableRecords.size + flaggedRecords.size
        val resolvedJob = if (existingJob == null) {
            val initialJob = BookJobRecord(
                jobId = jobId,
                bookSha256 = book.workspace.sourceSha256,
                displayName = book.workspace.displayName,
                bookTitle = book.document.metadata?.title,
                sourceLang = pair.source,
                targetLang = pair.target,
                outputMode = mode,
                selectedChapters = selectedChapterPaths?.sorted().orEmpty(),
                totalBlocks = book.document.blocks.size,
                completedBlocks = translatedCount,
                failedBlocks = failedCount,
                flaggedBlocks = flaggedCount,
                status = BookJobStatus.READY,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
            )
            store.upsertJob(initialJob)
            initialJob
        } else if (cacheHitCount > 0 ||
            existingJob.totalBlocks != book.document.blocks.size ||
            existingJob.completedBlocks != translatedCount ||
            existingJob.failedBlocks != failedCount ||
            existingJob.flaggedBlocks != flaggedCount
        ) {
            val refreshedJob = existingJob.copy(
                totalBlocks = book.document.blocks.size,
                completedBlocks = translatedCount,
                failedBlocks = failedCount,
                flaggedBlocks = flaggedCount,
                updatedAtMs = nowMs,
            )
            store.upsertJob(refreshedJob)
            refreshedJob
        } else {
            existingJob
        }

        return RehydratedBookState(
            jobId = jobId,
            job = resolvedJob,
            reusableRecords = reusableRecords,
            failedCount = failedCount,
            flaggedCount = flaggedCount,
            cacheHitCount = cacheHitCount,
            segmentAttempts = segmentAttempts,
            segmentsByBlock = segmentsByBlock.toMap(),
            flaggedRecords = flaggedRecords,
        )
    }

    suspend fun persistBlockOutcome(
        jobId: String,
        book: LoadedEpubBook,
        record: TranslationRecord,
        previousAttempts: Int,
        qaFlags: String? = null,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? = persistLoadedBlockOutcome(
        jobId = jobId,
        book = LoadedBook.fromEpub(book),
        record = record,
        previousAttempts = previousAttempts,
        qaFlags = qaFlags,
        nowMs = nowMs,
        glossaryEntries = glossaryEntries,
    )

    suspend fun persistLoadedBlockOutcome(
        jobId: String,
        book: LoadedBook,
        record: TranslationRecord,
        previousAttempts: Int,
        qaFlags: String? = null,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? {
        val block = book.document.blocks.firstOrNull { it.id == record.blockId } ?: return null
        val chapterPath = book.chapterPathFor(block)
        val spineIndex = book.chapters.firstOrNull { it.key == chapterPath }?.index ?: -1
        val cleanQaFlags = qaFlags?.trim()?.takeIf { it.isNotEmpty() }
        val nextStatus = when (record.status) {
            BlockStatus.COMPLETED -> if (cleanQaFlags != null) SegmentStatus.FLAGGED else SegmentStatus.DONE
            BlockStatus.FAILED -> SegmentStatus.FAILED
            BlockStatus.CANCELLED, BlockStatus.PENDING, BlockStatus.RUNNING, BlockStatus.STALE -> SegmentStatus.PENDING
        }
        val nextAttempts = if (
            nextStatus == SegmentStatus.DONE ||
            nextStatus == SegmentStatus.FLAGGED ||
            nextStatus == SegmentStatus.FAILED
        ) {
            previousAttempts + 1
        } else {
            previousAttempts
        }
        val cacheHash = cacheSourceHashFor(block, glossaryEntries)
        val segment = SegmentStateRecord(
            segmentId = TranslationCacheKeys.segmentId(jobId, block.id),
            jobId = jobId,
            blockId = block.id,
            spineIndex = spineIndex,
            blockOrder = block.order,
            chapterPath = chapterPath,
            blockSourceHash = block.sourceHash,
            sourceHash = cacheHash,
            sourceText = block.sourceText,
            translation = record.translatedText,
            status = nextStatus,
            attempts = nextAttempts,
            qaFlags = cleanQaFlags ?: record.failure?.kind?.name,
            updatedAtMs = nowMs,
        )
        store.upsertSegment(segment)

        val translatedText = record.translatedText
        if (cacheEnabled && nextStatus == SegmentStatus.DONE && translatedText != null) {
            store.putCachedTranslation(
                TranslationCacheEntry(
                    sourceHash = cacheHash,
                    sourceLang = record.pair.source,
                    targetLang = record.pair.target,
                    translation = translatedText,
                    updatedAtMs = nowMs,
                ),
            )
        }
        return segment
    }

    suspend fun markSegmentEdited(
        jobId: String,
        book: LoadedEpubBook,
        blockId: BlockId,
        pair: LanguagePair,
        editedTranslation: String,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? = markLoadedSegmentEdited(
        jobId = jobId,
        book = LoadedBook.fromEpub(book),
        blockId = blockId,
        pair = pair,
        editedTranslation = editedTranslation,
        nowMs = nowMs,
        glossaryEntries = glossaryEntries,
    )

    suspend fun markLoadedSegmentEdited(
        jobId: String,
        book: LoadedBook,
        blockId: BlockId,
        pair: LanguagePair,
        editedTranslation: String,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? {
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return null
        val chapterPath = book.chapterPathFor(block)
        val spineIndex = book.chapters.firstOrNull { it.key == chapterPath }?.index ?: -1
        val cacheHash = cacheSourceHashFor(block, glossaryEntries)
        val segmentId = TranslationCacheKeys.segmentId(jobId, blockId)
        val existingAttempts = store.loadSegments(jobId).firstOrNull { it.blockId == blockId }?.attempts ?: 0
        val updated = SegmentStateRecord(
            segmentId = segmentId,
            jobId = jobId,
            blockId = blockId,
            spineIndex = spineIndex,
            blockOrder = block.order,
            chapterPath = chapterPath,
            blockSourceHash = block.sourceHash,
            sourceHash = cacheHash,
            sourceText = block.sourceText,
            translation = editedTranslation,
            status = SegmentStatus.EDITED,
            attempts = existingAttempts,
            qaFlags = null,
            updatedAtMs = nowMs,
        )
        store.upsertSegment(updated)
        if (cacheEnabled) store.putCachedTranslation(
            TranslationCacheEntry(
                sourceHash = cacheHash,
                sourceLang = pair.source,
                targetLang = pair.target,
                translation = editedTranslation,
                updatedAtMs = nowMs,
            ),
        )
        return updated
    }

    suspend fun markSegmentFlagged(
        jobId: String,
        blockId: BlockId,
        translation: String?,
        qaFlags: String,
        nowMs: Long,
    ) {
        store.updateSegmentStatus(
            segmentId = TranslationCacheKeys.segmentId(jobId, blockId),
            status = SegmentStatus.FLAGGED,
            translation = translation,
            qaFlags = qaFlags,
            updatedAtMs = nowMs,
        )
    }

    suspend fun markSegmentAccepted(
        jobId: String,
        book: LoadedEpubBook,
        blockId: BlockId,
        pair: LanguagePair,
        acceptedTranslation: String,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? = markLoadedSegmentAccepted(
        jobId = jobId,
        book = LoadedBook.fromEpub(book),
        blockId = blockId,
        pair = pair,
        acceptedTranslation = acceptedTranslation,
        nowMs = nowMs,
        glossaryEntries = glossaryEntries,
    )

    suspend fun markLoadedSegmentAccepted(
        jobId: String,
        book: LoadedBook,
        blockId: BlockId,
        pair: LanguagePair,
        acceptedTranslation: String,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? {
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return null
        val chapterPath = book.chapterPathFor(block)
        val spineIndex = book.chapters.firstOrNull { it.key == chapterPath }?.index ?: -1
        val cacheHash = cacheSourceHashFor(block, glossaryEntries)
        val segmentId = TranslationCacheKeys.segmentId(jobId, blockId)
        val existingAttempts = store.loadSegments(jobId).firstOrNull { it.blockId == blockId }?.attempts ?: 0
        val updated = SegmentStateRecord(
            segmentId = segmentId,
            jobId = jobId,
            blockId = blockId,
            spineIndex = spineIndex,
            blockOrder = block.order,
            chapterPath = chapterPath,
            blockSourceHash = block.sourceHash,
            sourceHash = cacheHash,
            sourceText = block.sourceText,
            translation = acceptedTranslation,
            status = SegmentStatus.DONE,
            attempts = existingAttempts,
            qaFlags = null,
            updatedAtMs = nowMs,
        )
        store.upsertSegment(updated)
        if (cacheEnabled) store.putCachedTranslation(
            TranslationCacheEntry(
                sourceHash = cacheHash,
                sourceLang = pair.source,
                targetLang = pair.target,
                translation = acceptedTranslation,
                updatedAtMs = nowMs,
            ),
        )
        return updated
    }

    suspend fun acceptAllFlaggedByReason(
        jobId: String,
        pair: LanguagePair,
        reasonWireName: String,
        nowMs: Long,
    ): List<SegmentStateRecord> {
        val cleanReason = reasonWireName.trim()
        if (cleanReason.isEmpty()) return emptyList()
        val segments = store.loadSegments(jobId)
        val updatedSegments = mutableListOf<SegmentStateRecord>()
        val cacheEntries = mutableListOf<TranslationCacheEntry>()

        for (seg in segments) {
            if (seg.status != SegmentStatus.FLAGGED) continue
            val tokens = seg.qaFlags
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            if (cleanReason !in tokens) continue

            val remaining = tokens.filter { it != cleanReason }
            if (remaining.isEmpty()) {
                val tr = seg.translation?.takeIf { it.isNotBlank() } ?: continue
                val promoted = seg.copy(
                    status = SegmentStatus.DONE,
                    qaFlags = null,
                    updatedAtMs = nowMs,
                )
                updatedSegments += promoted
                cacheEntries += TranslationCacheEntry(
                    sourceHash = seg.sourceHash,
                    sourceLang = pair.source,
                    targetLang = pair.target,
                    translation = tr,
                    updatedAtMs = nowMs,
                )
            } else {
                updatedSegments += seg.copy(
                    status = SegmentStatus.FLAGGED,
                    qaFlags = remaining.joinToString(","),
                    updatedAtMs = nowMs,
                )
            }
        }

        if (updatedSegments.isNotEmpty()) {
            store.upsertSegments(updatedSegments)
        }
        if (cacheEnabled) {
            for (entry in cacheEntries) {
                store.putCachedTranslation(entry)
            }
        }
        return updatedSegments
    }

    suspend fun markSegmentKeepOriginal(
        jobId: String,
        book: LoadedEpubBook,
        blockId: BlockId,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? = markLoadedSegmentKeepOriginal(
        jobId = jobId,
        book = LoadedBook.fromEpub(book),
        blockId = blockId,
        nowMs = nowMs,
        glossaryEntries = glossaryEntries,
    )

    suspend fun markLoadedSegmentKeepOriginal(
        jobId: String,
        book: LoadedBook,
        blockId: BlockId,
        nowMs: Long,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
    ): SegmentStateRecord? {
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return null
        val chapterPath = book.chapterPathFor(block)
        val spineIndex = book.chapters.firstOrNull { it.key == chapterPath }?.index ?: -1
        val cacheHash = cacheSourceHashFor(block, glossaryEntries)
        val segmentId = TranslationCacheKeys.segmentId(jobId, blockId)
        val existingAttempts = store.loadSegments(jobId).firstOrNull { it.blockId == blockId }?.attempts ?: 0
        val updated = SegmentStateRecord(
            segmentId = segmentId,
            jobId = jobId,
            blockId = blockId,
            spineIndex = spineIndex,
            blockOrder = block.order,
            chapterPath = chapterPath,
            blockSourceHash = block.sourceHash,
            sourceHash = cacheHash,
            sourceText = block.sourceText,
            translation = null,
            status = SegmentStatus.PENDING,
            attempts = existingAttempts,
            qaFlags = null,
            updatedAtMs = nowMs,
        )
        store.upsertSegment(updated)
        return updated
    }

    suspend fun saveJobProgress(
        jobId: String,
        book: LoadedEpubBook,
        pair: LanguagePair,
        mode: EpubOutputMode,
        selectedChapters: Collection<String>,
        completedBlocks: Int,
        failedBlocks: Int,
        flaggedBlocks: Int,
        status: BookJobStatus,
        nowMs: Long,
    ) {
        saveLoadedJobProgress(
            jobId = jobId,
            book = LoadedBook.fromEpub(book),
            pair = pair,
            mode = mode,
            selectedChapters = selectedChapters,
            completedBlocks = completedBlocks,
            failedBlocks = failedBlocks,
            flaggedBlocks = flaggedBlocks,
            status = status,
            nowMs = nowMs,
        )
    }

    suspend fun saveLoadedJobProgress(
        jobId: String,
        book: LoadedBook,
        pair: LanguagePair,
        mode: EpubOutputMode,
        selectedChapters: Collection<String>,
        completedBlocks: Int,
        failedBlocks: Int,
        flaggedBlocks: Int,
        status: BookJobStatus,
        nowMs: Long,
    ) {
        val existing = store.loadJob(jobId)
        val record = BookJobRecord(
            jobId = jobId,
            bookSha256 = book.workspace.sourceSha256,
            displayName = book.workspace.displayName,
            bookTitle = book.document.metadata?.title,
            sourceLang = pair.source,
            targetLang = pair.target,
            outputMode = mode,
            selectedChapters = selectedChapters.sorted(),
            totalBlocks = book.document.blocks.size,
            completedBlocks = completedBlocks,
            failedBlocks = failedBlocks,
            flaggedBlocks = flaggedBlocks,
            status = status,
            createdAtMs = existing?.createdAtMs ?: nowMs,
            updatedAtMs = nowMs,
        )
        store.upsertJob(record)
    }

    private fun warningsFromQaFlags(qaFlags: String?): List<TranslationWarning> {
        val reasons = QaFlagsCodec.decode(qaFlags)
        if (reasons.isEmpty()) return emptyList()
        val out = mutableListOf<TranslationWarning>()
        if (QaFlagReason.INLINE_MARKUP_DROPPED in reasons) {
            out += TranslationWarning.INLINE_MARKUP_DROPPED
        }
        if (QaFlagReason.MARKER_REPAIRED in reasons) {
            out += TranslationWarning.MARKER_REPAIRED
        }
        if (QaFlagReason.COPY_THROUGH_AFTER_RETRY in reasons) {
            out += TranslationWarning.COPY_THROUGH_RETAINED
        }
        return out
    }

    private fun isPlaceholderValid(
        block: ContentBlock,
        translation: String,
        allowStylisticPlainFallback: Boolean = false,
    ): Boolean {
        if (block.expectedPlaceholders.isEmpty()) return true
        if (InlineMarkupPolicy.verifyExactOncePlaceholders(translation, block.expectedPlaceholders)) {
            return true
        }
        if (InlineMarkupPolicy.findDroppedRepairableAtoms(translation, block.expectedPlaceholders) != null) {
            return true
        }
        if (!allowStylisticPlainFallback) return false
        val (emphasisTokens, nonEmphasisTokens) =
            InlineMarkupPolicy.partitionEmphasisPlaceholders(block.expectedPlaceholders)
        if (emphasisTokens.isNotEmpty()) {
            if (InlineMarkupPolicy.verifyExactOncePlaceholders(translation, nonEmphasisTokens) ||
                InlineMarkupPolicy.findDroppedRepairableAtoms(translation, nonEmphasisTokens) != null
            ) {
                return true
            }
        }
        val tags = InlineMarkupPolicy.tagsFromPlaceholders(block.expectedPlaceholders)
        return InlineMarkupPolicy.mismatchActionFor(tags) ==
            InlineMarkupPolicy.MismatchAction.RETRY_PLAIN_TEXT_ONCE_WITH_WARNING
    }
}
