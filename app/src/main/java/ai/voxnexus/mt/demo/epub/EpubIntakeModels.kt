package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.EpubArchiveSafetyLimits
import ai.voxnexus.mt.demo.document.SourceRevision
import java.io.File

/** Structured Stage 1 EPUB intake and validation failure codes. */
enum class EpubValidationErrorCode {
    NOT_A_ZIP,
    CORRUPT_ARCHIVE,
    ARCHIVE_TOO_LARGE,
    UNCOMPRESSED_SIZE_EXCEEDED,
    ENTRY_SIZE_EXCEEDED,
    ENTRY_COUNT_EXCEEDED,
    SUSPICIOUS_COMPRESSION_RATIO,
    INSUFFICIENT_STORAGE,
    PATH_TRAVERSAL,
    DUPLICATE_ENTRY_PATH,
    DRM_OR_ENCRYPTION_DETECTED,
    MISSING_CONTAINER,
    MISSING_OPF,
    UNSAFE_XML,
    MALFORMED_XML,
    FIXED_LAYOUT_UNSUPPORTED,
    EMPTY_SPINE,
    EMPTY_FILE,
    UNREADABLE_ENCODING,
    UNSUPPORTED_FORMAT,
    EXPORT_VALIDATION_FAILED,
    CANCELLED,
    IO_ERROR,
}

data class EpubValidationIssue(
    val code: EpubValidationErrorCode,
    val message: String,
    val entryPath: String? = null,
)

data class EpubValidationWarning(
    val code: String,
    val message: String,
    val entryPath: String? = null,
)

/** Read-only Stage 1 summary of a validated reflowable EPUB package (no block extraction yet). */
data class EpubPackageSummary(
    val opfPath: String,
    val epubVersion: String?,
    val title: String?,
    val author: String?,
    val declaredLanguage: String?,
    val spineItemCount: Int,
    val entryCount: Int,
    val compressedBytes: Long,
    val totalUncompressedBytes: Long,
)

/** Validated app-private working copy produced by Stage 1 intake; original user file is never modified. */
data class ValidatedEpubWorkspace(
    val workspaceId: String,
    val workspaceDir: File,
    val sourceCopyFile: File,
    val displayName: String,
    val sourceRevision: SourceRevision,
    val sourceSha256: String,
    val summary: EpubPackageSummary,
    val warnings: List<EpubValidationWarning> = emptyList(),
)

sealed interface EpubIntakeResult {
    data class Valid(val workspace: ValidatedEpubWorkspace) : EpubIntakeResult
    data class Rejected(
        val issue: EpubValidationIssue,
        val warnings: List<EpubValidationWarning> = emptyList(),
    ) : EpubIntakeResult
}

/**
 * Runtime safety thresholds defaulting to the frozen Stage 0 [EpubArchiveSafetyLimits] profile.
 * Configurable only for deterministic unit tests without allocating >150 MiB fixtures.
 */
data class EpubSafetyConfig(
    val maxCompressedArchiveBytes: Long = EpubArchiveSafetyLimits.MAX_COMPRESSED_ARCHIVE_BYTES,
    val maxTotalUncompressedBytes: Long = EpubArchiveSafetyLimits.MAX_TOTAL_UNCOMPRESSED_BYTES,
    val maxSingleBinaryEntryBytes: Long = EpubArchiveSafetyLimits.MAX_SINGLE_BINARY_ENTRY_BYTES,
    val maxSingleTextEntryBytes: Long = EpubArchiveSafetyLimits.MAX_SINGLE_TEXT_ENTRY_BYTES,
    val maxEntryCount: Int = EpubArchiveSafetyLimits.MAX_ENTRY_COUNT,
    val ratioGuardMinUncompressedBytes: Long = EpubArchiveSafetyLimits.RATIO_GUARD_MIN_UNCOMPRESSED_BYTES,
    val maxCompressionRatio: Int = EpubArchiveSafetyLimits.MAX_COMPRESSION_RATIO,
    val freeSpaceMarginBytes: Long = EpubArchiveSafetyLimits.FREE_SPACE_MARGIN_BYTES,
) {
    init {
        require(maxCompressedArchiveBytes > 0) { "maxCompressedArchiveBytes must be positive" }
        require(maxTotalUncompressedBytes > 0) { "maxTotalUncompressedBytes must be positive" }
        require(maxSingleBinaryEntryBytes > 0) { "maxSingleBinaryEntryBytes must be positive" }
        require(maxSingleTextEntryBytes > 0) { "maxSingleTextEntryBytes must be positive" }
        require(maxEntryCount > 0) { "maxEntryCount must be positive" }
        require(ratioGuardMinUncompressedBytes > 0) { "ratioGuardMinUncompressedBytes must be positive" }
        require(maxCompressionRatio > 0) { "maxCompressionRatio must be positive" }
        require(freeSpaceMarginBytes >= 0) { "freeSpaceMarginBytes must be non-negative" }
    }
}

internal class EpubValidationException(
    val issue: EpubValidationIssue,
    cause: Throwable? = null,
) : RuntimeException(issue.message, cause)
