package com.seahorsedl.app.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.db.HistoryDao
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.MediaKind
import com.seahorsedl.app.data.model.ProgressSnapshot
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.di.ApplicationScope
import com.seahorsedl.app.di.IoDispatcher
import com.seahorsedl.app.engine.DownloadOutcome
import com.seahorsedl.app.engine.ErrorMapper
import com.seahorsedl.app.engine.FailureKind
import com.seahorsedl.app.engine.FileExporter
import com.seahorsedl.app.engine.UrlValidator
import com.seahorsedl.app.engine.YtDlpEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
 *
 * Interrupted processes are restored as Queued (not Paused) so a killed app resumes
 * exactly where it stopped, while explicit user pauses stay paused.
 */
@Singleton
class DownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: YtDlpEngine,
    private val taskDao: DownloadTaskDao,
    private val historyDao: HistoryDao,
    private val fileExporter: FileExporter,
    private val notifications: DownloadNotifications,
    private val settingsRepository: SettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher
) {

    private data class RunningDownload(val job: Job, val platform: UrlValidator.Platform?)

    private val running = ConcurrentHashMap<String, RunningDownload>()
    private val queueLock = Mutex()
    private val cooldownUntil = ConcurrentHashMap<UrlValidator.Platform, Long>()
    private val rateLimitCounts = ConcurrentHashMap<UrlValidator.Platform, Int>()
    private val autoRetried = ConcurrentHashMap<String, Boolean>()

    private val _progress = MutableStateFlow<Map<String, ProgressSnapshot>>(emptyMap())
    val progress: StateFlow<Map<String, ProgressSnapshot>> = _progress.asStateFlow()

    init {
        scope.launch {
            // A process never survives an app restart. Mark interrupted downloads as
            // Queued so they resume automatically (deterministic names + --continue
            // reuse the existing .part/.ytdl files).
            runCatching { taskDao.replaceStatus(DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED) }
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
            autoRetried.remove(taskId)
            taskDao.updateStatus(taskId, DownloadStatus.QUEUED, null, System.currentTimeMillis())
            pump()
        }
    }

    fun retryAllFailed() {
        scope.launch {
            val failed = taskDao.byStatus(DownloadStatus.FAILED)
            failed.forEach { task ->
                autoRetried.remove(task.id)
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
            val now = System.currentTimeMillis()
            val queued = taskDao.byStatus(DownloadStatus.QUEUED)
            for (task in queued) {
                if (running.size >= MAX_PARALLEL) break
                if (running.containsKey(task.id)) continue
                val platform = platformOf(task.url)
                if (platform != null && (cooldownUntil[platform] ?: 0L) > now) continue
                // Instagram has its own single-file queue: parallel requests trigger
                // aggressive rate limiting.
                if (platform == UrlValidator.Platform.INSTAGRAM &&
                    running.values.any { it.platform == UrlValidator.Platform.INSTAGRAM }
                ) {
                    continue
                }
                start(task, platform)
            }
        }
    }

    private fun start(task: DownloadTaskEntity, platform: UrlValidator.Platform?) {
        val job = scope.launch(io, start = CoroutineStart.LAZY) { runTask(task, platform) }
        running[task.id] = RunningDownload(job, platform)
        job.start()
    }

    private suspend fun runTask(task: DownloadTaskEntity, platform: UrlValidator.Platform?) {
        val startedAt = SystemClock.elapsedRealtime()
        try {
            // Free-space pre-check: file size x 1.2, never start a doomed download.
            val size = task.sizeBytes
            if (size != null && size > 0L && freeBytes() < (size * 1.2).toLong()) {
                markFailed(task.id, ErrorMapper.NO_STORAGE)
                return
            }

            taskDao.updateStatus(task.id, DownloadStatus.DOWNLOADING, null, System.currentTimeMillis())
            _progress.update { it + (task.id to ProgressSnapshot.queued(task.sizeBytes)) }
            ensureService()

            val preset = if (task.isPhoto) QualityPreset.PHOTO else QualityPreset.fromKey(task.presetKey)
            val totalBytes = task.sizeBytes
            val fileStem = if (task.isPhoto) photoFileStem(task) else null
            val directImageUrl = if (task.isPhoto) {
                resolvePhotoUrl(task, forceRefresh = false)
            } else {
                task.directMediaUrl
            }
            if (task.isPhoto && directImageUrl.isNullOrBlank()) {
                markFailed(task.id, "Couldn't prepare this photo. Please try again.")
                return
            }

            var lastTick = 0L
            var lastBytes = 0L
            var smoothedSpeed = 0.0

            var outcome = engine.download(
                taskId = task.id,
                url = task.url,
                preset = preset,
                playlistIndex = task.playlistIndex,
                directImageUrl = directImageUrl,
                fileStem = fileStem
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

            // Instagram image links expire. Re-extract once with a fresh URL.
            if (task.isPhoto && outcome is DownloadOutcome.Failure &&
                outcome.kind == FailureKind.FORBIDDEN
            ) {
                val refreshed = resolvePhotoUrl(task, forceRefresh = true)
                if (!refreshed.isNullOrBlank() && refreshed != directImageUrl) {
                    outcome = engine.download(
                        taskId = task.id,
                        url = task.url,
                        preset = preset,
                        playlistIndex = task.playlistIndex,
                        directImageUrl = refreshed,
                        fileStem = fileStem
                    ) { fraction, etaSeconds ->
                        _progress.update {
                            it + (task.id to ProgressSnapshot(
                                progress = fraction,
                                downloadedBytes = totalBytes?.let { total -> (fraction * total).toLong() },
                                totalBytes = totalBytes,
                                speedBytesPerSec = 0L,
                                etaSeconds = etaSeconds
                            ))
                        }
                    }
                }
            }

            when (outcome) {
                is DownloadOutcome.Success -> {
                    complete(task, outcome, preset)
                    if (SystemClock.elapsedRealtime() - startedAt >= LONG_DOWNLOAD_MILLIS) {
                        maybeAskBatteryOptimization()
                    }
                }

                is DownloadOutcome.Failure -> handleFailure(task, outcome, platform)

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
            markFailed(task.id, ErrorMapper.toUserMessage(t.message))
        } finally {
            running.remove(task.id)
            _progress.update { it - task.id }
            pump()
        }
    }

    private suspend fun handleFailure(
        task: DownloadTaskEntity,
        failure: DownloadOutcome.Failure,
        platform: UrlValidator.Platform?
    ) {
        val classified = ErrorMapper.classify(
            failure.rawError,
            isInstagram = platform == UrlValidator.Platform.INSTAGRAM
        )
        val actualKind = when {
            failure.kind != FailureKind.UNKNOWN -> failure.kind
            else -> classified.kind
        }

        when (actualKind) {
            FailureKind.RATE_LIMIT -> {
                val cooldown = nextCooldown(platform)
                if (platform != null) {
                    cooldownUntil[platform] = System.currentTimeMillis() + cooldown
                }
                if (platform == UrlValidator.Platform.INSTAGRAM &&
                    autoRetried.putIfAbsent(task.id, true) == null
                ) {
                    // Exactly one automatic retry for Instagram rate limits.
                    markFailed(
                        task.id,
                        "Instagram is temporarily limiting requests. Retrying automatically in " +
                            "${formatCooldown(cooldown)}."
                    )
                    scope.launch {
                        delay(cooldown)
                        val current = taskDao.getById(task.id) ?: return@launch
                        if (current.status == DownloadStatus.FAILED) {
                            taskDao.updateStatus(task.id, DownloadStatus.QUEUED, null, System.currentTimeMillis())
                            pump()
                        }
                    }
                } else {
                    markFailed(
                        task.id,
                        if (platform == UrlValidator.Platform.INSTAGRAM) {
                            "Instagram is still limiting requests. Try again in ${formatCooldown(cooldown)}."
                        } else {
                            "The site is temporarily limiting requests. Try again in ${formatCooldown(cooldown)}."
                        }
                    )
                    if (platform != null) {
                        scope.launch {
                            delay(cooldown)
                            pump()
                        }
                    }
                }
            }

            FailureKind.PRIVATE -> markFailed(task.id, ErrorMapper.NOT_PUBLIC)
            FailureKind.STORAGE -> markFailed(task.id, ErrorMapper.NO_STORAGE)
            FailureKind.THROTTLED -> markFailed(task.id, ErrorMapper.THROTTLED)
            FailureKind.EXTRACTION -> markFailed(task.id, ErrorMapper.EXTRACTION)
            FailureKind.FORBIDDEN -> markFailed(task.id, ErrorMapper.FORBIDDEN)
            FailureKind.NETWORK -> markFailed(task.id, ErrorMapper.NETWORK)
            FailureKind.UNKNOWN -> markFailed(task.id, classified.message)
        }
    }

    private suspend fun complete(
        task: DownloadTaskEntity,
        outcome: DownloadOutcome.Success,
        preset: QualityPreset
    ) {
        // Cancelled while the final merge was running: do not resurrect the task.
        val current = taskDao.getById(task.id) ?: return

        val exported = fileExporter.export(
            tempFile = outcome.file,
            preset = preset,
            title = current.title,
            deterministicName = outcome.file.name
        )
        historyDao.insert(
            HistoryEntity(
                id = current.id,
                url = current.url,
                title = current.title,
                thumbnailUrl = current.thumbnailUrl,
                channel = current.channel,
                presetKey = current.presetKey,
                mediaKind = if (preset.isImage) MediaKind.IMAGE else if (preset.isVideo) {
                    MediaKind.VIDEO
                } else {
                    MediaKind.AUDIO
                },
                sizeBytes = exported.sizeBytes,
                filePath = exported.filePath,
                contentUri = exported.contentUri,
                mimeType = exported.mimeType,
                completedAt = System.currentTimeMillis()
            )
        )
        taskDao.deleteById(current.id)
        autoRetried.remove(current.id)
        rateLimitCounts.clear()
        // Keep the scratch copy only when the fallback export could not move it.
        val tempPath = fileExporter.tempDir(current.id).absolutePath
        val exportedPath = exported.filePath
        if (exportedPath == null || !exportedPath.startsWith(tempPath)) {
            fileExporter.clearTemp(current.id)
        }
        notifications.showCompleted(current.title, current.id)
    }

    private suspend fun markFailed(taskId: String, message: String) {
        val current = taskDao.getById(taskId) ?: return
        if (current.status == DownloadStatus.PAUSED || current.status == DownloadStatus.CANCELLED) return
        taskDao.updateStatus(taskId, DownloadStatus.FAILED, message, System.currentTimeMillis())
        taskDao.updateProgress(
            id = taskId,
            status = DownloadStatus.FAILED,
            progress = _progress.value[taskId]?.progress ?: current.progress,
            speed = 0L,
            eta = 0L,
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun nextCooldown(platform: UrlValidator.Platform?): Long {
        if (platform == null) return FIVE_MINUTES
        val count = (rateLimitCounts[platform] ?: 0) + 1
        rateLimitCounts[platform] = count
        return when {
            count <= 1 -> FIVE_MINUTES
            count == 2 -> FIFTEEN_MINUTES
            else -> SIXTY_MINUTES
        }
    }

    private fun formatCooldown(millis: Long): String {
        val minutes = (millis / 60_000L).coerceAtLeast(1L)
        return if (minutes == 1L) "1 minute" else "$minutes minutes"
    }

    private fun platformOf(url: String): UrlValidator.Platform? =
        (UrlValidator.validate(url) as? UrlValidator.Result.Valid)?.platform

    private fun freeBytes(): Long = runCatching {
        StatFs(fileExporter.localRoot().path).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    /**
     * Instagram image URLs are signed and expire, so they are never persisted. The
     * URL is resolved from the cached `-J` dump (or a fresh extraction) at download
     * time and refreshed once if the CDN rejects it.
     */
    private suspend fun resolvePhotoUrl(
        task: DownloadTaskEntity,
        forceRefresh: Boolean
    ): String? {
        if (!forceRefresh && !task.directMediaUrl.isNullOrBlank()) {
            return task.directMediaUrl
        }
        val index = task.playlistIndex ?: 1
        if (forceRefresh) engine.invalidateInfo(task.url)
        val info = engine.fetchInfo(task.url).getOrNull()
        return info?.slides?.firstOrNull { it.index == index }?.imageUrl
            ?: info?.slides?.firstOrNull()?.imageUrl
            ?: task.directMediaUrl
    }

    private fun photoFileStem(task: DownloadTaskEntity): String {
        val shortcode = Regex("""/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
            .find(task.url)
            ?.groupValues
            ?.getOrNull(1)
        val base = shortcode?.takeIf { it.isNotBlank() }
            ?: task.id.replace(Regex("""[^A-Za-z0-9_-]"""), "_").take(24)
        val index = task.playlistIndex ?: 1
        return "${base}_photo_$index"
    }

    private fun maybeAskBatteryOptimization() {
        scope.launch {
            val settings = runCatching { settingsRepository.current() }.getOrNull() ?: return@launch
            if (settings.batteryPromptShown || settings.batteryPromptPending) return@launch
            settingsRepository.setBatteryPromptPending(true)
        }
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
        private const val LONG_DOWNLOAD_MILLIS = 10 * 60 * 1000L
        private const val FIVE_MINUTES = 5 * 60 * 1000L
        private const val FIFTEEN_MINUTES = 15 * 60 * 1000L
        private const val SIXTY_MINUTES = 60 * 60 * 1000L
    }
}
