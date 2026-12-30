package ai.voxnexus.mt.demo.qa

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.BookImportReport
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.InlineMarkupPolicy
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.TranslationWarning
import ai.voxnexus.mt.demo.persistence.SegmentStateRecord
import ai.voxnexus.mt.demo.persistence.SegmentStatus

enum class ProtectedMarkerKind {
    IMAGE,
    NOTE_REF,
    LINK,
    EMPHASIS,
    MATH,
    CODE,
    HTML,
}

enum class FormattingStatus {
    INTACT,
    REPAIRED,
    LOST,
    COPY_THROUGH,
    FAILED,
    UNTRACKED,
}

data class SegmentFormattingReport(
    val blockId: BlockId,
    val chapterPath: String,
    val chapterTitle: String,
    val blockOrder: Int,
    val sourcePreview: String,
    val presentMarkers: Set<ProtectedMarkerKind>,
    val repairedMarkers: Set<ProtectedMarkerKind>,
    val lostMarkers: Set<ProtectedMarkerKind>,
    val status: FormattingStatus,
    val detail: String? = null,
)

data class AffectedChapterSummary(
    val chapterPath: String,
    val chapterTitle: String,
    val lostCount: Int,
    val repairedCount: Int,
    val failedCount: Int,
    val untrackedCount: Int = 0,
    val copyThroughCount: Int = 0,
    val affectedSegments: List<SegmentFormattingReport>,
)

data class PreExportSummary(
    val totalSegments: Int,
    val translatedCount: Int,
    val passedCount: Int,
    val editedCount: Int,
    val flaggedCount: Int,
    val failedCount: Int,
    val keptOriginalCount: Int,
    val totalSections: Int,
    val formattingLostSectionsCount: Int,
    val formattingLostSegmentsCount: Int,
    val repairedSegmentsCount: Int,
    val untrackedSegmentsCount: Int = 0,
    val untrackedSectionsCount: Int = 0,
    val preservedUnsupportedCount: Int = 0,
    val preservedChaptersCount: Int = 0,
    val copyThroughAfterRetryCount: Int = 0,
    val isDraft: Boolean,
    val affectedChapters: List<AffectedChapterSummary>,
    val segmentReports: List<SegmentFormattingReport>,
    val failedCountsByError: Map<String, Int> = emptyMap(),
)

/**
 * Pure-JVM per-segment formatting tracker and single-source-of-truth pre-export summary builder.
 *
 * Counts and formatting statuses are derived strictly from the exact same [SegmentStateRecord] and
 * [TranslationRecord] snapshots rendered on the review screen so review counts and summary counts
 * never disagree.
 */
object FormattingTracker {
    private const val PREVIEW_CHARS = 72
    private val WHITESPACE_RUN = Regex("\\s+")

    fun summarizeFailedErrors(details: Iterable<String?>): Map<String, Int> {
        val raw = LinkedHashMap<String, Int>()
        for (detail in details) {
            val key = detail?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
            raw[key] = (raw[key] ?: 0) + 1
        }
        val ordered = LinkedHashMap<String, Int>()
        raw.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .forEach { (key, count) -> ordered[key] = count }
        return ordered
    }

    fun markerKindsOf(expectedPlaceholders: List<String>): Set<ProtectedMarkerKind> {
        if (expectedPlaceholders.isEmpty()) return emptySet()
        val kinds = LinkedHashSet<ProtectedMarkerKind>()
        for (token in expectedPlaceholders) {
            markerKindForToken(token)?.let { kinds += it }
        }
        return kinds
    }

    fun markerKindForToken(token: String): ProtectedMarkerKind? = when (InlineMarkupPolicy.tagOfPlaceholder(token)) {
        "img" -> ProtectedMarkerKind.IMAGE
        "note" -> ProtectedMarkerKind.NOTE_REF
        "a", "link", "url" -> ProtectedMarkerKind.LINK
        "em", "strong", "i", "b", "mark", "sup", "sub", "bold", "italic", "strike" -> ProtectedMarkerKind.EMPHASIS
        "math", "imath" -> ProtectedMarkerKind.MATH
        "code" -> ProtectedMarkerKind.CODE
        "html" -> ProtectedMarkerKind.HTML
        else -> null
    }

    fun summarize(
        blocks: List<ContentBlock>,
        chapterKeyForBlock: (ContentBlock) -> String,
        chapterTitlesByKey: Map<String, String>,
        totalSections: Int,
        segmentStates: Map<BlockId, SegmentStateRecord>,
        records: Map<BlockId, TranslationRecord>,
        expectedTrackedSourceHashes: Map<BlockId, String> = emptyMap(),
        importReport: BookImportReport = BookImportReport.EMPTY,
    ): PreExportSummary {
        var passedCount = 0
        var editedCount = 0
        var flaggedCount = 0
        var failedCount = 0
        var translatedCount = 0
        var keptOriginalCount = 0
        var formattingLostSegmentsCount = 0
        var repairedSegmentsCount = 0
        var untrackedSegmentsCount = 0
        var copyThroughAfterRetryCount = 0

        val lostSectionKeys = LinkedHashSet<String>()
        val untrackedSectionKeys = LinkedHashSet<String>()
        val segmentReports = ArrayList<SegmentFormattingReport>(blocks.size)
        val affectedByChapter = LinkedHashMap<String, MutableList<SegmentFormattingReport>>()

        val hasSegmentStates = segmentStates.isNotEmpty()
        for (block in blocks) {
            val chapterPath = chapterKeyForBlock(block)
            val chapterTitle = chapterTitlesByKey[chapterPath].orEmpty().ifBlank {
                chapterPath.ifBlank { "Document" }
            }
            val seg = segmentStates[block.id]
            val rec = records[block.id]
            val presentMarkers = markerKindsOf(block.expectedPlaceholders)
            val expectedHash = expectedTrackedSourceHashes[block.id]
            val isUntrackedLegacy = seg != null &&
                expectedHash != null &&
                seg.status != SegmentStatus.PENDING &&
                seg.status != SegmentStatus.FAILED &&
                seg.sourceHash != expectedHash

            val status = seg?.status ?: when (rec?.status) {
                BlockStatus.COMPLETED -> SegmentStatus.DONE
                BlockStatus.FAILED -> SegmentStatus.FAILED
                else -> SegmentStatus.PENDING
            }
            val translationText = seg?.translation ?: rec?.translatedText
            val qaReasons = if (seg != null) QaFlagsCodec.decode(seg.qaFlags) else emptyList()
            val warnings = rec?.warnings.orEmpty()
            val copyThroughAfterRetry = QaFlagReason.COPY_THROUGH_AFTER_RETRY in qaReasons ||
                TranslationWarning.COPY_THROUGH_RETAINED in warnings

            when (status) {
                SegmentStatus.DONE -> {
                    passedCount++
                    if (!translationText.isNullOrBlank()) translatedCount++ else keptOriginalCount++
                }
                SegmentStatus.EDITED -> {
                    passedCount++
                    editedCount++
                    if (!translationText.isNullOrBlank()) translatedCount++ else keptOriginalCount++
                }
                SegmentStatus.FLAGGED -> {
                    flaggedCount++
                    if (copyThroughAfterRetry) {
                        copyThroughAfterRetryCount++
                        keptOriginalCount++
                    } else if (!translationText.isNullOrBlank()) {
                        translatedCount++
                    } else {
                        keptOriginalCount++
                    }
                }
                SegmentStatus.FAILED -> {
                    failedCount++
                    keptOriginalCount++
                }
                SegmentStatus.PENDING -> {
                    if (hasSegmentStates || rec == null) {
                        keptOriginalCount++
                    }
                }
            }

            val inlineLost = QaFlagReason.INLINE_MARKUP_DROPPED in qaReasons ||
                TranslationWarning.INLINE_MARKUP_DROPPED in warnings ||
                QaFlagReason.PLACEHOLDER_INTEGRITY in qaReasons
            val markerRepaired = QaFlagReason.MARKER_REPAIRED in qaReasons ||
                TranslationWarning.MARKER_REPAIRED in warnings

            val lostMarkers = LinkedHashSet<ProtectedMarkerKind>()
            val repairedMarkers = LinkedHashSet<ProtectedMarkerKind>()
            if (inlineLost) {
                if (QaFlagReason.INLINE_MARKUP_DROPPED in qaReasons ||
                    TranslationWarning.INLINE_MARKUP_DROPPED in warnings
                ) {
                    if (ProtectedMarkerKind.EMPHASIS in presentMarkers) {
                        lostMarkers += ProtectedMarkerKind.EMPHASIS
                    }
                }
                if (QaFlagReason.PLACEHOLDER_INTEGRITY in qaReasons && !translationText.isNullOrBlank()) {
                    for (token in block.expectedPlaceholders) {
                        if (token !in translationText) {
                            markerKindForToken(token)?.let { lostMarkers += it }
                        }
                    }
                }
            }
            if (markerRepaired && !translationText.isNullOrBlank()) {
                val droppedAtoms = InlineMarkupPolicy.findDroppedRepairableAtoms(
                    translatedText = translationText,
                    expectedPlaceholders = block.expectedPlaceholders,
                ) ?: block.expectedPlaceholders.filter {
                    InlineMarkupPolicy.isRepairableAtomPlaceholder(it) && it !in translationText
                }
                for (token in droppedAtoms) {
                    markerKindForToken(token)?.let { repairedMarkers += it }
                }
            }

            val baseDetail = rec?.failure?.detail ?: rec?.failure?.kind?.name ?: seg?.qaFlags
            val failureDetail = if (copyThroughAfterRetry && baseDetail.isNullOrBlank()) {
                "Untranslated source text after emphasis fallback retry"
            } else {
                baseDetail
            }
            val fmtStatus = when {
                status == SegmentStatus.FAILED -> {
                    val isTruncationOrMismatch = failureDetail?.contains("TRUNCATED", ignoreCase = true) == true ||
                        failureDetail?.contains("truncated", ignoreCase = true) == true ||
                        failureDetail?.contains("PLACEHOLDER_MISMATCH", ignoreCase = true) == true ||
                        presentMarkers.isNotEmpty()
                    if (isTruncationOrMismatch) {
                        lostMarkers.addAll(presentMarkers)
                    }
                    FormattingStatus.FAILED
                }
                isUntrackedLegacy -> FormattingStatus.UNTRACKED
                lostMarkers.isNotEmpty() || inlineLost -> FormattingStatus.LOST
                copyThroughAfterRetry -> FormattingStatus.COPY_THROUGH
                repairedMarkers.isNotEmpty() || markerRepaired -> FormattingStatus.REPAIRED
                else -> FormattingStatus.INTACT
            }

            when (fmtStatus) {
                FormattingStatus.LOST -> {
                    formattingLostSegmentsCount++
                    lostSectionKeys += chapterPath
                }
                FormattingStatus.REPAIRED -> {
                    repairedSegmentsCount++
                }
                FormattingStatus.COPY_THROUGH -> Unit
                FormattingStatus.FAILED -> {
                    if (lostMarkers.isNotEmpty() ||
                        failureDetail?.contains("TRUNCATED", ignoreCase = true) == true ||
                        failureDetail?.contains("truncated", ignoreCase = true) == true ||
                        failureDetail?.contains("PLACEHOLDER_MISMATCH", ignoreCase = true) == true
                    ) {
                        formattingLostSegmentsCount++
                        lostSectionKeys += chapterPath
                    }
                }
                FormattingStatus.UNTRACKED -> {
                    untrackedSegmentsCount++
                    untrackedSectionKeys += chapterPath
                }
                FormattingStatus.INTACT -> Unit
            }

            val report = SegmentFormattingReport(
                blockId = block.id,
                chapterPath = chapterPath,
                chapterTitle = chapterTitle,
                blockOrder = block.order,
                sourcePreview = block.sourceText.replace(WHITESPACE_RUN, " ").trim().take(PREVIEW_CHARS),
                presentMarkers = presentMarkers,
                repairedMarkers = repairedMarkers,
                lostMarkers = lostMarkers,
                status = fmtStatus,
                detail = failureDetail,
            )
            segmentReports += report
            if (fmtStatus != FormattingStatus.INTACT) {
                affectedByChapter.getOrPut(chapterPath) { mutableListOf() } += report
            }
        }

        val affectedChapters = affectedByChapter.entries.map { (path, segs) ->
            val firstTitle = segs.firstOrNull()?.chapterTitle ?: chapterTitlesByKey[path].orEmpty().ifBlank { path }
            AffectedChapterSummary(
                chapterPath = path,
                chapterTitle = firstTitle,
                lostCount = segs.count { it.status == FormattingStatus.LOST },
                repairedCount = segs.count { it.status == FormattingStatus.REPAIRED },
                failedCount = segs.count { it.status == FormattingStatus.FAILED },
                untrackedCount = segs.count { it.status == FormattingStatus.UNTRACKED },
                copyThroughCount = segs.count { it.status == FormattingStatus.COPY_THROUGH },
                affectedSegments = segs.toList(),
            )
        }

        val failedCountByError = summarizeFailedErrors(
            segmentReports.filter { it.status == FormattingStatus.FAILED }.map { it.detail },
        )

        val normalizedSections = totalSections.coerceAtLeast(1)
        val isDraft = keptOriginalCount > 0 || failedCount > 0 || flaggedCount > 0
        return PreExportSummary(
            totalSegments = blocks.size,
            translatedCount = translatedCount,
            passedCount = passedCount,
            editedCount = editedCount,
            flaggedCount = flaggedCount,
            failedCount = failedCount,
            keptOriginalCount = keptOriginalCount,
            totalSections = normalizedSections,
            formattingLostSectionsCount = lostSectionKeys.size.coerceAtMost(normalizedSections),
            formattingLostSegmentsCount = formattingLostSegmentsCount,
            repairedSegmentsCount = repairedSegmentsCount,
            untrackedSegmentsCount = untrackedSegmentsCount,
            untrackedSectionsCount = untrackedSectionKeys.size.coerceAtMost(normalizedSections),
            preservedUnsupportedCount = importReport.totalPreservedCount,
            preservedChaptersCount = importReport.chaptersWithNotes.size,
            copyThroughAfterRetryCount = copyThroughAfterRetryCount,
            isDraft = isDraft,
            affectedChapters = affectedChapters,
            segmentReports = segmentReports,
            failedCountsByError = failedCountByError,
        )
    }
}
