package com.seahorsedl.app.data.repository

import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.MediaKind
import com.seahorsedl.app.data.model.PlaylistEntry
import com.seahorsedl.app.data.model.ProgressSnapshot
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.SizeEstimate
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.engine.YtDlpEngine
import com.seahorsedl.app.service.DownloadManager
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.sample
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single entry point for the UI layer: metadata lookups, queue mutations and
 * observable state. Nothing above this class touches Room, DataStore or yt-dlp.
 */
@Singleton
class DownloadRepository @Inject constructor(
    private val engine: YtDlpEngine,
    private val manager: DownloadManager,
    private val taskDao: DownloadTaskDao,
    private val settingsRepository: SettingsRepository
) {

    val tasks: Flow<List<DownloadTaskEntity>> = taskDao.observeAll()

    /** UI progress is sampled so fast yt-dlp callbacks update the UI once per 500 ms. */
    @OptIn(FlowPreview::class)
    val progress: Flow<Map<String, ProgressSnapshot>> = manager.progress.sample(500L)

    suspend fun fetchInfo(url: String): Result<VideoInfo> = engine.fetchInfo(url)

    suspend fun defaultPreset(): QualityPreset = settingsRepository.current().defaultPreset

    suspend fun setDefaultPreset(preset: QualityPreset) {
        settingsRepository.setDefaultPreset(preset)
    }

    suspend fun enqueueSingle(
        info: VideoInfo,
        preset: QualityPreset,
        switches: DownloadSwitches
    ): Int {
        val size = info.sizes[preset] ?: SizeEstimate.Unknown
        val task = buildTask(
            url = info.url,
            title = info.title,
            thumbnailUrl = info.thumbnailUrl,
            channel = info.channel,
            preset = preset,
            switches = switches,
            size = size
        )
        manager.enqueue(listOf(task))
        return 1
    }

    suspend fun enqueuePlaylist(
        entries: List<PlaylistEntry>,
        preset: QualityPreset,
        switches: DownloadSwitches
    ): Int {
        if (entries.isEmpty()) return 0
        val tasks = entries.map { entry ->
            buildTask(
                url = entry.url,
                title = entry.title,
                thumbnailUrl = entry.thumbnailUrl,
                channel = null,
                preset = preset,
                switches = switches,
                size = entry.sizeFor(preset)
            )
        }
        manager.enqueue(tasks)
        return tasks.size
    }

    fun pause(taskId: String) = manager.pause(taskId)

    fun resume(taskId: String) = manager.resume(taskId)

    fun cancel(taskId: String) = manager.cancel(taskId)

    fun retry(taskId: String) = manager.retry(taskId)

    fun retryAllFailed() = manager.retryAllFailed()

    fun removeFailed(taskId: String) = manager.removeFailed(taskId)

    private fun buildTask(
        url: String,
        title: String,
        thumbnailUrl: String?,
        channel: String?,
        preset: QualityPreset,
        switches: DownloadSwitches,
        size: SizeEstimate
    ): DownloadTaskEntity {
        val now = System.currentTimeMillis()
        return DownloadTaskEntity(
            id = UUID.randomUUID().toString(),
            url = url,
            title = title,
            thumbnailUrl = thumbnailUrl,
            channel = channel,
            presetKey = preset.key,
            mediaKind = if (preset.isVideo) MediaKind.VIDEO else MediaKind.AUDIO,
            sizeBytes = size.bytes,
            sizeApproximate = size.approximate,
            status = DownloadStatus.QUEUED,
            progress = 0f,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            errorMessage = null,
            removeSponsorSegments = switches.removeSponsorSegments,
            embedSubtitles = switches.embedSubtitles,
            saveAudioInfo = switches.saveAudioInfo,
            fastConnections = switches.fastConnections,
            createdAt = now,
            updatedAt = now
        )
    }
}
