package com.seahorsedl.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.seahorsedl.app.MainActivity
import com.seahorsedl.app.R
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.model.DownloadProgress
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.progressSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadNotifications @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val notificationManager = NotificationManagerCompat.from(context)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val system = context.getSystemService(NotificationManager::class.java) ?: return

        val progressChannel = NotificationChannel(
            CHANNEL_PROGRESS,
            "Downloads in progress",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Live progress of active downloads"
            setShowBadge(false)
            enableVibration(false)
        }

        val completeChannel = NotificationChannel(
            CHANNEL_COMPLETE,
            "Completed downloads",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Shown when a download finishes"
        }

        system.createNotificationChannel(progressChannel)
        system.createNotificationChannel(completeChannel)
    }

    fun canPostNotifications(): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        return granted && notificationManager.areNotificationsEnabled()
    }

    fun buildPreparing(): Notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
        .setSmallIcon(R.drawable.ic_stat_download)
        .setContentTitle("Preparing download")
        .setContentText("SeahorseDL is getting things ready…")
        .setProgress(0, 0, true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(openAppIntent())
        .build()

    fun buildProgress(task: DownloadTaskEntity, progress: DownloadProgress?): Notification {
        val state = progress ?: DownloadProgress(
            totalBytes = if (task.isPhoto) null else task.sizeBytes,
            totalApproximate = !task.isPhoto && task.sizeApproximate
        )
        val percent = (state.percent * 100f).toInt().coerceIn(0, 100)
        val preset = QualityPreset.fromKey(task.presetKey)
        val details = progressSummary(state)

        return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(task.title)
            .setContentText("$details · ${preset.title}")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$details · ${preset.title}"))
            .setSubText("SeahorseDL")
            .setProgress(100, percent, state.indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openAppIntent())
            .addAction(
                0,
                "Pause",
                serviceAction(DownloadService.ACTION_PAUSE, task.id, task.id.hashCode())
            )
            .addAction(
                0,
                "Cancel",
                serviceAction(
                    DownloadService.ACTION_CANCEL,
                    task.id,
                    task.id.hashCode() + 1
                )
            )
            .build()
    }

    @SuppressLint("MissingPermission") // Guarded by canPostNotifications().
    fun updateProgress(task: DownloadTaskEntity, progress: DownloadProgress?) {
        if (!canPostNotifications()) return
        runCatching {
            notificationManager.notify(DownloadService.NOTIFICATION_ID, buildProgress(task, progress))
        }
    }

    @SuppressLint("MissingPermission") // Guarded by canPostNotifications().
    fun showCompleted(title: String, taskId: String, qualityLabel: String? = null) {
        if (!canPostNotifications()) return
        ensureChannels()
        val text = if (qualityLabel.isNullOrBlank()) title else "$title · $qualityLabel"
        val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle("Download complete")
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        runCatching {
            notificationManager.notify(completedNotificationId(taskId), notification)
        }
    }

    fun cancelProgress() {
        runCatching { notificationManager.cancel(DownloadService.NOTIFICATION_ID) }
    }

    private fun completedNotificationId(taskId: String): Int =
        2000 + (taskId.hashCode() and 0x7fffffff) % 10000

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TASKS, true)
        }
        return PendingIntent.getActivity(
            context,
            100,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun serviceAction(action: String, taskId: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, DownloadService::class.java)
            .setAction(action)
            .putExtra(DownloadService.EXTRA_TASK_ID, taskId)
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val CHANNEL_PROGRESS = "downloads_progress"
        const val CHANNEL_COMPLETE = "downloads_complete"
        const val EXTRA_OPEN_TASKS = "extra_open_tasks"
    }
}
