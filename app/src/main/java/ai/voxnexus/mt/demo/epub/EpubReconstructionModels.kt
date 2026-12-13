package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import java.io.File

/**
 * Configuration options for Stage 4 EPUB reconstruction and export.
 */
data class EpubExportOptions(
    val mode: EpubOutputMode = EpubOutputMode.BILINGUAL,
    val targetLanguageTag: String? = null,
    val updateOpfLanguage: Boolean = true,
    val injectBilingualCss: Boolean = true,
    val bilingualTranslationClass: String = DEFAULT_TRANSLATION_CLASS,
    val chapterTitleTranslations: Map<String, String> = emptyMap(),
) {
    init {
        require(bilingualTranslationClass.isNotBlank()) { "bilingualTranslationClass must not be blank" }
    }

    companion object {
        const val DEFAULT_TRANSLATION_CLASS = "skimlingo-tr"
    }
}

enum class EpubExportWarningCode {
    PLACEHOLDER_MISMATCH_ORIGINAL_KEPT,
    INLINE_MARKUP_DROPPED_PLAIN_FALLBACK,
    BLOCK_UNTRANSLATED_ORIGINAL_KEPT,
    BLOCK_TARGET_NOT_FOUND,
}

data class EpubExportWarning(
    val code: EpubExportWarningCode,
    val message: String,
    val chapterPath: String? = null,
    val blockId: BlockId? = null,
)

data class EpubExportStats(
    val totalBlocks: Int,
    val translatedBlocksApplied: Int,
    val plainFallbackBlocks: Int,
    val originalKeptBlocks: Int,
    val chaptersModified: Int,
    val entriesWritten: Int,
    val outputCompressedBytes: Long,
    val outputUncompressedBytes: Long,
)

sealed interface EpubExportResult {
    data class Success(
        val outputFile: File,
        val mode: EpubOutputMode,
        val stats: EpubExportStats,
        val warnings: List<EpubExportWarning> = emptyList(),
    ) : EpubExportResult

    data class Failure(
        val issue: EpubValidationIssue,
        val warnings: List<EpubExportWarning> = emptyList(),
    ) : EpubExportResult
}
