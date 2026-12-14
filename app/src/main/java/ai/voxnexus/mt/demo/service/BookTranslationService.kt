package ai.voxnexus.mt.demo.service

import ai.voxnexus.mt.demo.MainActivity
import ai.voxnexus.mt.demo.R
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground Service (`dataSync`) keeping long-running EPUB translations alive while
 * displaying progress, ETA, thermal cooldown state, and Pause / Resume / Stop actions.
 */
class BookTranslationService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                BookTranslationBridge.shared.dispatchPause()
                refreshForegroundNotification(BookTranslationBridge.shared.state.value)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                BookTranslationBridge.shared.dispatchResume()
                refreshForegroundNotification(BookTranslationBridge.shared.state.value)
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                BookTranslationBridge.shared.dispatchStop()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            else -> {
                val notification = buildNotification(BookTranslationBridge.shared.state.value)
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    foregroundServiceTypeCompat(),
                )
                startObservingBridgeState()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        BookTranslationBridge.shared.dispatchStop()
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        observerJob?.cancel()
        observerJob = null
        if (BookTranslationBridge.shared.state.value != null) {
            BookTranslationBridge.shared.dispatchStop()
        }
        serviceScope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun startObservingBridgeState() {
        if (observerJob?.isActive == true) return
        observerJob = serviceScope.launch {
            var sawActiveState = BookTranslationBridge.shared.state.value != null
            BookTranslationBridge.shared.state.collect { snapshot ->
                if (snapshot != null) {
                    sawActiveState = true
                    refreshForegroundNotification(snapshot)
                } else if (sawActiveState) {
                    stopForegroundAndSelf()
                }
            }
        }
    }

    private fun refreshForegroundNotification(snapshot: BookTranslationNotificationState?) {
        if (snapshot == null) return
        if (!canPostNotifications()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun stopForegroundAndSelf() {
        observerJob?.cancel()
        observerJob = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.epub_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.epub_notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(snapshot: BookTranslationNotificationState?): Notification {
        val content = BookTranslationNotificationFormatter.format(snapshot)
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_EPUB, true)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(content.progressMax, content.progressCurrent, content.indeterminate)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (content.showPauseAction) {
            builder.addAction(
                0,
                getString(R.string.epub_pause),
                serviceActionPendingIntent(ACTION_PAUSE, REQUEST_PAUSE),
            )
        }
        if (content.showResumeAction) {
            builder.addAction(
                0,
                getString(R.string.epub_resume),
                serviceActionPendingIntent(ACTION_RESUME, REQUEST_RESUME),
            )
        }
        if (content.showStopAction) {
            builder.addAction(
                0,
                getString(R.string.epub_stop_action),
                serviceActionPendingIntent(ACTION_STOP, REQUEST_STOP),
            )
        }
        return builder.build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, BookTranslationService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun foregroundServiceTypeCompat(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }

    companion object {
        const val CHANNEL_ID = "skimlingo_epub_translation"
        const val NOTIFICATION_ID = 3101
        const val ACTION_START = "ai.voxnexus.mt.demo.action.START_BOOK_TRANSLATION"
        const val ACTION_PAUSE = "ai.voxnexus.mt.demo.action.PAUSE_BOOK_TRANSLATION"
        const val ACTION_RESUME = "ai.voxnexus.mt.demo.action.RESUME_BOOK_TRANSLATION"
        const val ACTION_STOP = "ai.voxnexus.mt.demo.action.STOP_BOOK_TRANSLATION"
        const val EXTRA_OPEN_EPUB = "ai.voxnexus.mt.demo.extra.OPEN_EPUB"

        private const val REQUEST_OPEN_APP = 100
        private const val REQUEST_PAUSE = 101
        private const val REQUEST_RESUME = 102
        private const val REQUEST_STOP = 103

        fun startIntent(context: Context): Intent =
            Intent(context, BookTranslationService::class.java).setAction(ACTION_START)

        fun stopIntent(context: Context): Intent =
            Intent(context, BookTranslationService::class.java).setAction(ACTION_STOP)
    }
}
