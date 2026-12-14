package ai.voxnexus.mt.demo.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Android runtime [BookTranslationServiceHost] publishing live translation state via
 * [BookTranslationBridge] and starting/stopping [BookTranslationService].
 */
class AndroidBookTranslationServiceHost(
    context: Context,
    private val bridge: BookTranslationBridge = BookTranslationBridge.shared,
) : BookTranslationServiceHost {
    private val appContext = context.applicationContext

    override fun onTranslationStarted(snapshot: BookTranslationNotificationState) {
        bridge.updateState(snapshot)
        runCatching {
            ContextCompat.startForegroundService(appContext, BookTranslationService.startIntent(appContext))
        }
    }

    override fun onTranslationUpdated(snapshot: BookTranslationNotificationState) {
        bridge.updateState(snapshot)
    }

    override fun onTranslationFinished() {
        bridge.updateState(null)
        runCatching {
            appContext.stopService(Intent(appContext, BookTranslationService::class.java))
        }
    }
}
