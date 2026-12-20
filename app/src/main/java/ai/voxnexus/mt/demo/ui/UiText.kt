package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.engine.Status
import ai.voxnexus.mt.demo.engine.VoxNexusMtException
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.model.ModelException
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** A localized message decided in the ViewModel and resolved in the UI. */
data class UiText(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    @Composable
    fun resolve(): String = stringResource(id, *args.toTypedArray())
}

object Messages {
    /** The message for a failed model load or import. */
    fun model(e: Throwable): UiText = when {
        e is ModelException -> when (e.kind) {
            ModelException.Kind.NO_MODEL -> UiText(R.string.error_no_model)
            ModelException.Kind.NOT_ENOUGH_SPACE -> UiText(R.string.error_space, listOf(mb(e.bytes)))
            ModelException.Kind.NOT_GGUF -> UiText(R.string.error_not_gguf)
            ModelException.Kind.DAMAGED -> UiText(R.string.error_damaged)
            ModelException.Kind.IO -> UiText(R.string.error_io)
        }
        e is VoxNexusMtException && e.status == Status.MODEL_UNSUPPORTED -> UiText(R.string.error_unsupported, listOf(detail(e)))
        else -> UiText(R.string.error_load, listOf(detail(e)))
    }

    /** The message for a failed translation. */
    fun translation(e: Throwable): UiText = when {
        e is VoxNexusMtException && e.status == Status.LANGUAGE -> UiText(R.string.error_language)
        e is VoxNexusMtException && e.status == Status.INPUT_TOO_LONG -> UiText(R.string.error_too_long)
        e is VoxNexusMtException && e.status == Status.INVALID_ARGUMENT -> UiText(R.string.error_invalid_text)
        else -> UiText(R.string.error_inference, listOf(detail(e)))
    }

    /** Provider-neutral mapping for Stage 0/3 [TranslationFailure] (Decision 5 / Option 5A). */
    fun translationFailure(failure: TranslationFailure): UiText = when (failure.kind) {
        TranslationFailureKind.INPUT_TOO_LONG -> UiText(R.string.error_too_long)
        TranslationFailureKind.UNSUPPORTED_LANGUAGE -> UiText(R.string.error_language)
        TranslationFailureKind.INVALID_INPUT -> UiText(R.string.error_invalid_text)
        TranslationFailureKind.OUTPUT_TRUNCATED -> UiText(R.string.error_output_truncated)
        TranslationFailureKind.PLACEHOLDER_MISMATCH -> UiText(R.string.error_placeholder_mismatch)
        TranslationFailureKind.MODEL_UNAVAILABLE -> UiText(R.string.error_no_model)
        TranslationFailureKind.INFERENCE_ERROR -> {
            val safeDetail = failure.detail?.trim()?.take(160)?.ifEmpty { null }
            if (safeDetail != null) {
                UiText(R.string.error_inference, listOf(safeDetail))
            } else {
                UiText(R.string.error_internal)
            }
        }
        TranslationFailureKind.CANCELLED -> UiText(R.string.error_cancelled)
        TranslationFailureKind.INTERNAL_ERROR -> UiText(R.string.error_internal)
    }

    /** Safe user-facing mapping for Stage 1-4 [EpubValidationIssue] without leaking internal paths or traces. */
    fun epub(issue: EpubValidationIssue): UiText = when (issue.code) {
        EpubValidationErrorCode.NOT_A_ZIP -> UiText(R.string.epub_error_not_zip)
        EpubValidationErrorCode.CORRUPT_ARCHIVE -> UiText(R.string.epub_error_corrupt)
        EpubValidationErrorCode.ARCHIVE_TOO_LARGE -> UiText(R.string.epub_error_too_large)
        EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED -> UiText(R.string.epub_error_uncompressed_limit)
        EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED -> UiText(R.string.epub_error_entry_size)
        EpubValidationErrorCode.ENTRY_COUNT_EXCEEDED -> UiText(R.string.epub_error_entry_count)
        EpubValidationErrorCode.SUSPICIOUS_COMPRESSION_RATIO -> UiText(R.string.epub_error_ratio)
        EpubValidationErrorCode.INSUFFICIENT_STORAGE -> UiText(R.string.epub_error_storage)
        EpubValidationErrorCode.PATH_TRAVERSAL -> UiText(R.string.epub_error_unsafe_path)
        EpubValidationErrorCode.DUPLICATE_ENTRY_PATH -> UiText(R.string.epub_error_duplicate_path)
        EpubValidationErrorCode.DRM_OR_ENCRYPTION_DETECTED -> UiText(R.string.epub_error_drm)
        EpubValidationErrorCode.MISSING_CONTAINER -> UiText(R.string.epub_error_missing_container)
        EpubValidationErrorCode.MISSING_OPF -> UiText(R.string.epub_error_missing_opf)
        EpubValidationErrorCode.UNSAFE_XML -> UiText(R.string.epub_error_unsafe_xml)
        EpubValidationErrorCode.MALFORMED_XML -> UiText(R.string.epub_error_malformed_xml)
        EpubValidationErrorCode.FIXED_LAYOUT_UNSUPPORTED -> UiText(R.string.epub_error_fixed_layout)
        EpubValidationErrorCode.EMPTY_SPINE -> UiText(R.string.epub_error_empty_spine)
        EpubValidationErrorCode.EMPTY_FILE -> UiText(R.string.book_error_empty_file)
        EpubValidationErrorCode.UNREADABLE_ENCODING -> UiText(R.string.book_error_unreadable_encoding)
        EpubValidationErrorCode.UNSUPPORTED_FORMAT -> UiText(R.string.book_error_unsupported_format)
        EpubValidationErrorCode.EXPORT_VALIDATION_FAILED -> {
            val reason = issue.message.trim().take(140).ifEmpty { "invalid export output" }
            UiText(R.string.book_error_export_validation, listOf(reason))
        }
        EpubValidationErrorCode.CANCELLED -> UiText(R.string.epub_error_cancelled)
        EpubValidationErrorCode.IO_ERROR -> UiText(R.string.epub_error_io)
    }

    private fun mb(bytes: Long) = ((bytes + (1L shl 20) - 1) shr 20).toInt()

    private fun detail(e: Throwable) = e.message?.take(160) ?: e.javaClass.simpleName
}
