package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.epub.EpubExportStats

enum class EpubPhase {
    EMPTY,
    IMPORTING,
    READY,
    TRANSLATING,
    TRANSLATED,
    EXPORTING,
    EXPORTED,
}

data class EpubChapterUiItem(
    val path: String,
    val index: Int,
    val title: String,
    val blockCount: Int,
    val completedBlocks: Int = 0,
    val selected: Boolean = true,
)

data class EpubUiState(
    val phase: EpubPhase = EpubPhase.EMPTY,
    val importProgress: Float = 0f,
    val displayName: String? = null,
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
    val error: UiText? = null,
) {
    val busy: Boolean
        get() = phase == EpubPhase.IMPORTING || phase == EpubPhase.TRANSLATING || phase == EpubPhase.EXPORTING

    val hasBook: Boolean
        get() = bookTitle != null && phase != EpubPhase.EMPTY && phase != EpubPhase.IMPORTING

    val canTranslate: Boolean
        get() = hasBook && !busy && chapters.any { it.selected && it.blockCount > 0 }

    val canExport: Boolean
        get() = hasBook && !busy && completedBlocks > 0

    val selectedChapterCount: Int
        get() = chapters.count { it.selected && it.blockCount > 0 }
}
