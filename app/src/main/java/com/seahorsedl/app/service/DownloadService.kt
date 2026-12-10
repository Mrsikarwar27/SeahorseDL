package com.seahorsedl.app.service

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.model.DownloadStatus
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var sawActiveTask = false

    override fun onCreate() {
        super.onCreate()
        notifications.ensureChannels()
        startForegroundInternal(notifications.buildPreparing())

        scope.launch {
            combine(taskDao.observeAll(), manager.progress) { tasks, progress ->
                val active = tasks.filter { it.status == DownloadStatus.DOWNLOADING }
                active to progress
            }.collect { (active, progress) ->
                if (active.isEmpty()) {
                    if (sawActiveTask) stopSafely()
                } else {
                    sawActiveTask = true
                    val task = active.first()
                    notifications.updateProgress(task, progress[task.id])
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
    }
}
