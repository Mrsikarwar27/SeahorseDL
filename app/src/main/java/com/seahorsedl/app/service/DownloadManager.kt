package com.seahorsedl.app.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.db.HistoryDao
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.MediaKind
import com.seahorsedl.app.data.model.ProgressSnapshot
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.di.ApplicationScope
import com.seahorsedl.app.di.IoDispatcher
import com.seahorsedl.app.engine.DownloadOutcome
import com.seahorsedl.app.engine.ErrorMapper
import com.seahorsedl.app.engine.FileExporter
import com.seahorsedl.app.engine.YtDlpEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the download queue: at most two concurrent yt-dlp processes, everything else
 * stays Queued in Room. Pause keeps .part files, cancel deletes them, retry re-runs.
 */
@Singleton
class DownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: YtDlpEngine,
    private val taskDao: DownloadTaskDao,
    private val historyDao: HistoryDao,
    private val fileExporter: FileExporter,
    private val notifications: DownloadNotifications,
    @ApplicationScope private val scope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher
) {

    private data class RunningDownload(val job: Job)

    private val running = ConcurrentHashMap<String, RunningDownload>()
    private val queueLock = Mutex()

    private val _progress = MutableStateFlow<Map<String, ProgressSnapshot>>(emptyMap())
    val progress: StateFlow<Map<String, ProgressSnapshot>> = _progress.asStateFlow()

    init {
        scope.launch {
            // A process never survives an app restart: anything that was mid-flight is
            // preserved as a resumable Paused task (.part files are kept).
            runCatching { taskDao.replaceStatus(DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED) }
            taskDao.observeAll().collect {
                pump()
            }
        }
    }

    suspend fun enqueue(tasks: List<DownloadTaskEntity>) {
        if (tasks.isEmpty()) return
        taskDao.upsertAll(tasks)
        pump()
    }

    fun pause(taskId: String) {
        scope.launch {
            val snapshot = _progress.value[taskId]
            val task = taskDao.getById(taskId) ?: return@launch
            if (task.status != DownloadStatus.DOWNLOADING && task.status != DownloadStatus.QUEUED) return@launch
            taskDao.updateProgress(
                id = taskId,
                status = DownloadStatus.PAUSED,
                progress = snapshot?.progress ?: task.progress,
                speed = 0L,
                eta = 0L,
                updatedAt = System.currentTimeMillis()
            )
            engine.cancel(taskId)
            _progress.update { it - taskId }
        }
    }

    fun resume(taskId: String) {
        scope.launch {
            val task = taskDao.getById(taskId) ?: return@launch
            if (task.status != DownloadStatus.PAUSED && task.status != DownloadStatus.FAILED) return@launch
            taskDao.updateStatus(taskId, DownloadStatus.QUEUED, null, System.currentTimeMillis())
            pump()
        }
    }

    fun cancel(taskId: String) {
        scope.launch {
            taskDao.deleteById(taskId)
            engine.cancel(taskId)
            _progress.update { it - taskId }
            fileExporter.clearTemp(taskId)
        }
    }

    fun retry(taskId: String) {
        scope.launch {
            val task = taskDao.getById(taskId) ?: return@launch
            if (task.status != DownloadStatus.FAILED) return@launch
            taskDao.updateStatus(taskId, DownloadStatus.QUEUED, null, System.currentTimeMillis())
            pump()
        }
    }

    fun retryAllFailed() {
        scope.launch {
            val failed = taskDao.byStatus(DownloadStatus.FAILED)
            failed.forEach { task ->
                taskDao.updateStatus(task.id, DownloadStatus.QUEUED, null, System.currentTimeMillis())
            }
            pump()
        }
    }

    fun removeFailed(taskId: String) {
        scope.launch {
            taskDao.deleteById(taskId)
            fileExporter.clearTemp(taskId)
        }
    }

    private suspend fun pump() {
        queueLock.withLock {
            if (running.size >= MAX_PARALLEL) return
            val queued = taskDao.byStatus(DownloadStatus.QUEUED)
            for (task in queued) {
                if (running.size >= MAX_PARALLEL) break
                if (running.containsKey(task.id)) continue
                start(task)
            }
        }
    }

    private fun start(task: DownloadTaskEntity) {
        val job = scope.launch(io, start = CoroutineStart.LAZY) { runTask(task) }
        running[task.id] = RunningDownload(job)
        job.start()
    }

    private suspend fun runTask(task: DownloadTaskEntity) {
        try {
            taskDao.updateStatus(task.id, DownloadStatus.DOWNLOADING, null, System.currentTimeMillis())
            _progress.update { it + (task.id to ProgressSnapshot.queued(task.sizeBytes)) }
            ensureService()

            val preset = QualityPreset.fromKey(task.presetKey)
            val switches = DownloadSwitches(
                removeSponsorSegments = task.removeSponsorSegments,
                embedSubtitles = task.embedSubtitles,
                saveAudioInfo = task.saveAudioInfo,
                fastConnections = task.fastConnections
            )
            val totalBytes = task.sizeBytes

            var lastTick = 0L
            var lastBytes = 0L
            var smoothedSpeed = 0.0

            val outcome = engine.download(
                taskId = task.id,
                url = task.url,
                preset = preset,
                switches = switches
            ) { fraction, etaSeconds ->
                val now = SystemClock.elapsedRealtime()
                val downloaded = totalBytes?.let { (fraction * it).toLong() }
                if (lastTick > 0L && downloaded != null) {
                    val deltaTime = (now - lastTick).coerceAtLeast(1L)
                    val deltaBytes = (downloaded - lastBytes).coerceAtLeast(0L)
                    val instant = deltaBytes * 1000.0 / deltaTime
                    smoothedSpeed = if (smoothedSpeed <= 0.0) instant else (smoothedSpeed * 0.7 + instant * 0.3)
                }
                lastTick = now
                lastBytes = downloaded ?: 0L
                _progress.update {
                    it + (task.id to ProgressSnapshot(
                        progress = fraction,
                        downloadedBytes = downloaded,
                        totalBytes = totalBytes,
                        speedBytesPerSec = smoothedSpeed.toLong(),
                        etaSeconds = etaSeconds
                    ))
                }
            }

            when (outcome) {
                is DownloadOutcome.Success -> complete(task, outcome, preset)
                is DownloadOutcome.Failure -> markFailed(task.id, outcome.rawError)
                DownloadOutcome.Interrupted -> {
                    val current = taskDao.getById(task.id) ?: return
                    if (current.status == DownloadStatus.DOWNLOADING) {
                        taskDao.updateStatus(task.id, DownloadStatus.PAUSED, null, System.currentTimeMillis())
                    }
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.e(TAG, "Unexpected download failure", t)
            markFailed(task.id, t.message)
        } finally {
            running.remove(task.id)
            _progress.update { it - task.id }
            pump()
        }
    }

    private suspend fun complete(
        task: DownloadTaskEntity,
        outcome: DownloadOutcome.Success,
        preset: QualityPreset
    ) {
        // Cancelled while the final merge was running: do not resurrect the task.
        val current = taskDao.getById(task.id) ?: return

        val exported = fileExporter.export(outcome.file, preset, current.title)
        historyDao.insert(
            HistoryEntity(
                id = current.id,
                url = current.url,
                title = current.title,
                thumbnailUrl = current.thumbnailUrl,
                channel = current.channel,
                presetKey = current.presetKey,
                mediaKind = if (preset.isVideo) MediaKind.VIDEO else MediaKind.AUDIO,
                sizeBytes = exported.sizeBytes,
                filePath = exported.filePath,
                contentUri = exported.contentUri,
                mimeType = exported.mimeType,
                completedAt = System.currentTimeMillis()
            )
        )
        taskDao.deleteById(current.id)
        // Keep the scratch copy only when the fallback export could not move it.
        val tempPath = fileExporter.tempDir(current.id).absolutePath
        val exportedPath = exported.filePath
        if (exportedPath == null || !exportedPath.startsWith(tempPath)) {
            fileExporter.clearTemp(current.id)
        }
        notifications.showCompleted(current.title, current.id)
    }

    private suspend fun markFailed(taskId: String, rawError: String?) {
        val current = taskDao.getById(taskId) ?: return
        if (current.status == DownloadStatus.PAUSED || current.status == DownloadStatus.CANCELLED) return
        taskDao.updateStatus(
            taskId,
            DownloadStatus.FAILED,
            ErrorMapper.toUserMessage(rawError),
            System.currentTimeMillis()
        )
        taskDao.updateProgress(
            id = taskId,
            status = DownloadStatus.FAILED,
            progress = _progress.value[taskId]?.progress ?: current.progress,
            speed = 0L,
            eta = 0L,
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun ensureService() {
        val intent = Intent(context, DownloadService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { Log.w(TAG, "Unable to start foreground service", it) }
    }

    companion object {
        const val MAX_PARALLEL = 2
        private const val TAG = "DownloadManager"
    }
}
