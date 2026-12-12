package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.engine.Status
import ai.voxnexus.mt.demo.engine.VoxNexusMtException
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

    private fun mb(bytes: Long) = ((bytes + (1L shl 20) - 1) shr 20).toInt()

    private fun detail(e: Throwable) = e.message?.take(160) ?: e.javaClass.simpleName
}
