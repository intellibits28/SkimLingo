package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import java.io.File
import java.util.Locale

/**
 * Font payload embedded into exported EPUBs when target rendering requires script support
 * (e.g., SIL OFL Noto Sans Myanmar for `targetLanguageTag == "my"`).
 */
data class EmbeddedEpubFont(
    val fileName: String = DEFAULT_BURMESE_FONT_FILE_NAME,
    val fontFamily: String = DEFAULT_BURMESE_FONT_FAMILY,
    val mediaType: String = DEFAULT_BURMESE_FONT_MEDIA_TYPE,
    val cssFormat: String = DEFAULT_BURMESE_FONT_CSS_FORMAT,
    val bytes: ByteArray,
) {
    init {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(fontFamily.isNotBlank()) { "fontFamily must not be blank" }
        require(mediaType.isNotBlank()) { "mediaType must not be blank" }
        require(cssFormat.isNotBlank()) { "cssFormat must not be blank" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddedEpubFont) return false
        return fileName == other.fileName &&
            fontFamily == other.fontFamily &&
            mediaType == other.mediaType &&
            cssFormat == other.cssFormat &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + fontFamily.hashCode()
        result = 31 * result + mediaType.hashCode()
        result = 31 * result + cssFormat.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }

    companion object {
        const val BURMESE_ASSET_PATH = "fonts/epub/NotoSansMyanmar-Regular.otf"
        const val DEFAULT_BURMESE_FONT_FILE_NAME = "NotoSansMyanmar-Regular.otf"
        const val DEFAULT_BURMESE_FONT_FAMILY = "Noto Sans Myanmar"
        const val DEFAULT_BURMESE_FONT_MEDIA_TYPE = "font/otf"
        const val DEFAULT_BURMESE_FONT_CSS_FORMAT = "opentype"
    }
}

internal fun isBurmeseLanguageTag(tag: String?): Boolean {
    val normalized = tag?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (normalized.isEmpty()) return false
    return normalized == "my" ||
        normalized.startsWith("my-") ||
        normalized.startsWith("my_") ||
        normalized == "mya"
}

/**
 * Configuration options for Stage 4 / M4 EPUB reconstruction and export.
 */
data class EpubExportOptions(
    val mode: EpubOutputMode = EpubOutputMode.BILINGUAL,
    val targetLanguageTag: String? = null,
    val updateOpfLanguage: Boolean = true,
    val injectBilingualCss: Boolean = true,
    val bilingualTranslationClass: String = DEFAULT_TRANSLATION_CLASS,
    val chapterTitleTranslations: Map<String, String> = emptyMap(),
    val updateOpfTitle: Boolean = true,
    val updateChapterHeadTitles: Boolean = true,
    val embedBurmeseFont: Boolean = true,
    val embeddedFont: EmbeddedEpubFont? = null,
    val flaggedBlockIds: Set<BlockId> = emptySet(),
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
    CHAPTER_FALLBACK_ORIGINAL_KEPT,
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
    val embeddedFontPath: String? = null,
    val flaggedBlocksIncluded: Int = 0,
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
