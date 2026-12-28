package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.cloud.CloudSkillSpec
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BookImportReport
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.epub.EpubExportStats
import ai.voxnexus.mt.demo.glossary.GlossaryCandidate
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.qa.PreExportSummary
import ai.voxnexus.mt.demo.qa.QaFlagReason

enum class EpubPhase {
    EMPTY,
    IMPORTING,
    READY,
    TRANSLATING,
    PAUSED_USER,
    PAUSED_THERMAL,
    TRANSLATED,
    EXPORTING,
    EXPORTED,
}

enum class EpubReviewFilter {
    NEEDS_REVIEW,
    FLAGGED,
    FAILED,
    EDITED,
}

data class EpubReviewItem(
    val blockId: BlockId,
    val chapterPath: String,
    val chapterTitle: String,
    val blockOrder: Int,
    val sourceText: String,
    val translatedText: String?,
    val status: SegmentStatus,
    val qaFlags: List<QaFlagReason> = emptyList(),
    val failureDetail: String? = null,
)

data class EpubChapterUiItem(
    val path: String,
    val index: Int,
    val title: String,
    val blockCount: Int,
    val completedBlocks: Int = 0,
    val selected: Boolean = true,
    val preservedBlocks: Int = 0,
)

/** WP-06B Cloud pause surface (I2/I5); reason is CloudPauseReason name. */
data class CloudPauseUi(
    val reason: String,
    val requestId: String?,
)

data class EpubUiState(
    val phase: EpubPhase = EpubPhase.EMPTY,
    val importProgress: Float = 0f,
    val displayName: String? = null,
    val bookFormat: BookFormat = BookFormat.EPUB,
    val detectedEncoding: String? = null,
    val encodingFallbackUsed: Boolean = false,
    val bookTitle: String? = null,
    val author: String? = null,
    val declaredLanguage: String? = null,
    val outputMode: EpubOutputMode = EpubOutputMode.BILINGUAL,
    val chapters: List<EpubChapterUiItem> = emptyList(),
    val totalBlocks: Int = 0,
    val completedBlocks: Int = 0,
    val selectedTotalBlocks: Int = 0,
    val failedBlocks: Int = 0,
    val truncated: Boolean = false,
    val stopped: Boolean = false,
    val activePreview: String = "",
    val exportedFileName: String? = null,
    val exportStats: EpubExportStats? = null,
    val exportWarningCount: Int = 0,
    val thermalLevel: ThermalLevel = ThermalLevel.UNAVAILABLE,
    val thermalCooldownRemainingMs: Long? = null,
    val thermalPauseCount: Int = 0,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val batteryAdvisory: EpubBatteryAdvisory? = null,
    val estimatedRemainingMs: Long? = null,
    val averageBlockMs: Long? = null,
    val restoredBlocksCount: Int = 0,
    val cacheHitsCount: Int = 0,
    val activeChapterTitle: String? = null,
    val flaggedBlocks: Int = 0,
    val editedBlocks: Int = 0,
    val passedBlocks: Int = 0,
    val flaggedCountsByReason: Map<QaFlagReason, Int> = emptyMap(),
    val reviewItems: List<EpubReviewItem> = emptyList(),
    val glossaryEntries: List<GlossaryEntry> = emptyList(),
    val glossaryCandidates: List<GlossaryCandidate> = emptyList(),
    val glossaryStatus: UiText? = null,
    val suggestedExportFileName: String? = null,
    val importReport: BookImportReport = BookImportReport.EMPTY,
    val preExportSummary: PreExportSummary? = null,
    val retryingBlockId: BlockId? = null,
    val error: UiText? = null,
    val cloudPause: CloudPauseUi? = null,
    val selectedCloudSkillId: String? = null,
    val highTokenCloudSkillConfirmed: Boolean = false,
    val userCloudSkills: List<CloudSkillSpec> = emptyList(),
    val cloudSkillStatus: UiText? = null,
) {
    val isTranslatingActive: Boolean
        get() = phase == EpubPhase.TRANSLATING || phase == EpubPhase.PAUSED_USER || phase == EpubPhase.PAUSED_THERMAL

    val busy: Boolean
        get() = phase == EpubPhase.IMPORTING || isTranslatingActive || phase == EpubPhase.EXPORTING ||
            retryingBlockId != null

    val reviewIssueCount: Int
        get() = failedBlocks + flaggedBlocks

    val hasBook: Boolean
        get() = bookTitle != null && phase != EpubPhase.EMPTY && phase != EpubPhase.IMPORTING

    val canTranslate: Boolean
        get() = hasBook && !busy && chapters.any { it.selected && it.blockCount > 0 }

    val canExport: Boolean
        get() = hasBook && !busy && completedBlocks > 0

    val selectedChapterCount: Int
        get() = chapters.count { it.selected && it.blockCount > 0 }
}
