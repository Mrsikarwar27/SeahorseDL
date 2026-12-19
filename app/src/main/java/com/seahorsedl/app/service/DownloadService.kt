package com.seahorsedl.app.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.repository.DownloadProgressRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground (dataSync) service that keeps downloads alive while the app is in the
 * background and mirrors progress into a notification with Pause/Cancel actions.
 */
@AndroidEntryPoint
class DownloadService : Service() {

    @Inject
    lateinit var manager: DownloadManager

    @Inject
    lateinit var notifications: DownloadNotifications

    @Inject
    lateinit var taskDao: DownloadTaskDao

    @Inject
    lateinit var progressRepository: DownloadProgressRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var sawActiveTask = false
    private var lastNotificationAt = 0L
    private var lastNotifiedTaskId: String? = null

    override fun onCreate() {
        super.onCreate()
        notifications.ensureChannels()
        startForegroundInternal(notifications.buildPreparing())

        scope.launch {
            combine(taskDao.observeAll(), progressRepository.progress) { tasks, progress ->
                val active = tasks.filter { it.status == DownloadStatus.DOWNLOADING }
                active to progress
            }.collect { (active, progress) ->
                if (active.isEmpty()) {
                    if (sawActiveTask) stopSafely()
                } else {
                    sawActiveTask = true
                    val task = active.first()
                    val now = SystemClock.elapsedRealtime()
                    val shouldNotify = task.id != lastNotifiedTaskId ||
                        now - lastNotificationAt >= NOTIFICATION_THROTTLE_MILLIS
                    if (shouldNotify) {
                        lastNotificationAt = now
                        lastNotifiedTaskId = task.id
                        notifications.updateProgress(task, progress[task.id])
                    }
                }
            }
        }

        // A download can fail between startForegroundService() and the first DB read.
        // Never leave an orphaned "Preparing download" notification in that case.
        scope.launch {
            delay(ORPHAN_GRACE_MILLIS)
            if (!sawActiveTask) stopSafely()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> intent.getStringExtra(EXTRA_TASK_ID)?.let(manager::pause)
            ACTION_CANCEL -> intent.getStringExtra(EXTRA_TASK_ID)?.let(manager::cancel)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android 15 enforces a six-hour dataSync budget. Pause the active work cleanly
     * (.part files are kept) instead of letting the system kill the process.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int) {
        handleTimeout()
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout()
    }

    private fun handleTimeout() {
        progressRepository.progress.value.keys.forEach { manager.pause(it) }
        stopSafely()
    }

    override fun onDestroy() {
        scope.cancel()
        notifications.cancelProgress()
        super.onDestroy()
    }

    private fun startForegroundInternal(notification: android.app.Notification) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun stopSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        notifications.cancelProgress()
        stopSelf()
    }

    companion object {
        const val ACTION_PAUSE = "com.seahorsedl.app.action.PAUSE_DOWNLOAD"
        const val ACTION_CANCEL = "com.seahorsedl.app.action.CANCEL_DOWNLOAD"
        const val EXTRA_TASK_ID = "com.seahorsedl.app.extra.TASK_ID"
        const val NOTIFICATION_ID = 1001
        private const val ORPHAN_GRACE_MILLIS = 3_000L
        private const val NOTIFICATION_THROTTLE_MILLIS = 1_000L
    }
}
