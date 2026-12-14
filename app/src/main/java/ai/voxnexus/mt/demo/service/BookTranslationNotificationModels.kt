package ai.voxnexus.mt.demo.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BookTranslationRunStatus {
    TRANSLATING,
    PAUSED_USER,
    PAUSED_THERMAL,
}

data class BookTranslationNotificationState(
    val bookTitle: String,
    val chapterTitle: String? = null,
    val completedBlocks: Int,
    val totalBlocks: Int,
    val status: BookTranslationRunStatus,
    val estimatedRemainingMs: Long? = null,
    val thermalCooldownRemainingMs: Long? = null,
    val thermalCooledDown: Boolean = false,
) {
    val progressPercent: Int
        get() = if (totalBlocks <= 0) {
            0
        } else {
            ((completedBlocks.coerceIn(0, totalBlocks) * 100) / totalBlocks).coerceIn(0, 100)
        }
}

data class BookTranslationNotificationContent(
    val title: String,
    val body: String,
    val progressMax: Int,
    val progressCurrent: Int,
    val indeterminate: Boolean,
    val showPauseAction: Boolean,
    val showResumeAction: Boolean,
    val showStopAction: Boolean = true,
)

/**
 * Pure-JVM formatter producing concise notification title, body, progress bar state, and actions.
 */
object BookTranslationNotificationFormatter {
    fun format(state: BookTranslationNotificationState?): BookTranslationNotificationContent {
        if (state == null) {
            return BookTranslationNotificationContent(
                title = "Translating EPUB",
                body = "Preparing translation...",
                progressMax = 0,
                progressCurrent = 0,
                indeterminate = true,
                showPauseAction = false,
                showResumeAction = false,
                showStopAction = true,
            )
        }

        val title = state.bookTitle.ifBlank { "Translating EPUB" }
        val max = state.totalBlocks.coerceAtLeast(0)
        val current = state.completedBlocks.coerceIn(0, max)
        val percent = state.progressPercent
        val counts = if (max > 0) "$current/$max blocks ($percent%)" else "Preparing..."
        val chapterPrefix = state.chapterTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it - " } ?: ""

        return when (state.status) {
            BookTranslationRunStatus.TRANSLATING -> {
                val eta = state.estimatedRemainingMs?.takeIf { it > 0L }?.let { " - ~${formatCompactEta(it)}" } ?: ""
                BookTranslationNotificationContent(
                    title = title,
                    body = "$chapterPrefix$counts$eta",
                    progressMax = max,
                    progressCurrent = current,
                    indeterminate = max == 0,
                    showPauseAction = true,
                    showResumeAction = false,
                    showStopAction = true,
                )
            }
            BookTranslationRunStatus.PAUSED_USER -> {
                BookTranslationNotificationContent(
                    title = title,
                    body = "Paused - $counts",
                    progressMax = max,
                    progressCurrent = current,
                    indeterminate = max == 0,
                    showPauseAction = false,
                    showResumeAction = true,
                    showStopAction = true,
                )
            }
            BookTranslationRunStatus.PAUSED_THERMAL -> {
                val cooldownMs = state.thermalCooldownRemainingMs
                val thermalText = if (state.thermalCooledDown && cooldownMs != null && cooldownMs > 0L) {
                    val secs = ((cooldownMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                    "Cooled down, resuming in ${secs}s - $counts"
                } else {
                    "Paused to cool down - $counts"
                }
                BookTranslationNotificationContent(
                    title = title,
                    body = thermalText,
                    progressMax = max,
                    progressCurrent = current,
                    indeterminate = max == 0,
                    showPauseAction = false,
                    showResumeAction = false,
                    showStopAction = true,
                )
            }
        }
    }

    fun formatCompactEta(remainingMs: Long): String {
        if (remainingMs < 60_000L) return "<1 min"
        val totalMinutes = ((remainingMs + 30_000L) / 60_000L).toInt().coerceAtLeast(1)
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (hours > 0) "${hours}h ${minutes}m" else "$totalMinutes min"
    }
}

interface BookTranslationServiceHost {
    fun onTranslationStarted(snapshot: BookTranslationNotificationState)
    fun onTranslationUpdated(snapshot: BookTranslationNotificationState)
    fun onTranslationFinished()
}

object NoOpBookTranslationServiceHost : BookTranslationServiceHost {
    override fun onTranslationStarted(snapshot: BookTranslationNotificationState) {}
    override fun onTranslationUpdated(snapshot: BookTranslationNotificationState) {}
    override fun onTranslationFinished() {}
}

interface BookTranslationControlCallbacks {
    fun onPauseRequested()
    fun onResumeRequested()
    fun onStopRequested()
}

/**
 * Process-scoped state and action bridge between the foreground translation controller
 * and [BookTranslationService]. Pure Kotlin so notification logic is JVM-testable.
 */
class BookTranslationBridge {
    private val _state = MutableStateFlow<BookTranslationNotificationState?>(null)
    val state: StateFlow<BookTranslationNotificationState?> = _state.asStateFlow()

    @Volatile
    private var callbacks: BookTranslationControlCallbacks? = null

    fun attachCallbacks(callbacks: BookTranslationControlCallbacks) {
        this.callbacks = callbacks
    }

    fun detachCallbacks(callbacks: BookTranslationControlCallbacks) {
        if (this.callbacks === callbacks) {
            this.callbacks = null
        }
    }

    fun updateState(snapshot: BookTranslationNotificationState?) {
        _state.value = snapshot
    }

    fun dispatchPause() {
        callbacks?.onPauseRequested()
    }

    fun dispatchResume() {
        callbacks?.onResumeRequested()
    }

    fun dispatchStop() {
        callbacks?.onStopRequested()
    }

    companion object {
        val shared: BookTranslationBridge = BookTranslationBridge()
    }
}
