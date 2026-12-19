package com.seahorsedl.app.data.repository

import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.db.DownloadTaskDao
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.MediaKind
import com.seahorsedl.app.data.model.MediaSlide
import com.seahorsedl.app.data.model.PlaylistEntry
import com.seahorsedl.app.data.model.DownloadProgress
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.SizeEstimate
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.engine.UrlValidator
import com.seahorsedl.app.engine.YtDlpEngine
import com.seahorsedl.app.service.DownloadManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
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
    private val progressRepository: DownloadProgressRepository,
    private val taskDao: DownloadTaskDao,
    private val settingsRepository: SettingsRepository
) {

    val tasks: Flow<List<DownloadTaskEntity>> = taskDao.observeAll()

    /** Shared progress store; it publishes at most once per 500 ms. */
    val progress: StateFlow<Map<String, DownloadProgress>> = progressRepository.progress

    fun getCachedInfo(url: String): VideoInfo? = engine.getCachedInfo(url)

    /** Warm the native YouTube extractor in the background as soon as a link arrives. */
    fun prefetchNative(url: String) = engine.prefetchNative(url)

    suspend fun fetchInfo(url: String): Result<VideoInfo> = engine.fetchInfo(url)

    suspend fun defaultPreset(): QualityPreset = settingsRepository.current().defaultPreset

    /** The preset used by the previous download, shown pre-selected in the sheet. */
    suspend fun lastPreset(): QualityPreset = settingsRepository.current().lastPreset

    suspend fun setLastPreset(preset: QualityPreset) {
        settingsRepository.setLastPreset(preset)
    }

    suspend fun setDefaultPreset(preset: QualityPreset) {
        settingsRepository.setDefaultPreset(preset)
    }

    suspend fun enqueueSingle(
        info: VideoInfo,
        preset: QualityPreset
    ): Int {
        if (info.isPhotoPost && info.slides.isNotEmpty()) {
            return enqueueSlides(info, info.slides, preset)
        }
        val size = info.sizes[preset] ?: SizeEstimate.Unknown
        val task = buildTask(
            url = info.url,
            title = info.title,
            thumbnailUrl = info.thumbnailUrl,
            channel = info.channel,
            preset = preset,
            size = size
        )
        manager.enqueue(listOf(task))
        return 1
    }

    suspend fun enqueuePlaylist(
        entries: List<PlaylistEntry>,
        preset: QualityPreset
    ): Int {
        if (entries.isEmpty()) return 0
        val tasks = entries.map { entry ->
            buildTask(
                url = entry.url,
                title = entry.title,
                thumbnailUrl = entry.thumbnailUrl,
                channel = null,
                preset = preset,
                size = entry.sizeFor(preset)
            )
        }
        manager.enqueue(tasks)
        return tasks.size
    }

    /**
     * Queues the selected Instagram carousel slides. Photo slides download the
     * highest-resolution image URL directly; video slides use the carousel index so
     * yt-dlp downloads that exact entry as video.
     */
    suspend fun enqueueSlides(
        info: VideoInfo,
        slides: List<MediaSlide>,
        preset: QualityPreset
    ): Int {
        if (slides.isEmpty()) return 0
        // A photo carousel may contain video slides. They always download as video,
        // even when the last remembered preset was audio-only.
        val videoPreset = if (preset.isVideo) preset else QualityPreset.VIDEO_MAX
        val tasks = slides.map { slide ->
            if (slide.isVideo) {
                buildTask(
                    url = info.url,
                    title = "${info.title} · ${slide.index}",
                    thumbnailUrl = slide.thumbnailUrl ?: info.thumbnailUrl,
                    channel = info.channel,
                    preset = videoPreset,
                    size = info.sizes[videoPreset] ?: SizeEstimate.Unknown,
                    playlistIndex = slide.index,
                    isPhoto = false
                )
            } else {
                val imageUrl = slide.imageUrl
                if (imageUrl.isNullOrBlank()) return@map null
                buildTask(
                    url = info.url,
                    title = "${info.title} · ${slide.index}",
                    thumbnailUrl = slide.thumbnailUrl ?: imageUrl,
                    channel = info.channel,
                    preset = QualityPreset.PHOTO,
                    size = SizeEstimate.Unknown,
                    playlistIndex = slide.index,
                    isPhoto = true
                )
            }
        }.filterNotNull()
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
        size: SizeEstimate,
        playlistIndex: Int? = null,
        isPhoto: Boolean = false
    ): DownloadTaskEntity {
        val now = System.currentTimeMillis()
        return DownloadTaskEntity(
            id = UUID.randomUUID().toString(),
            url = url,
            title = title,
            thumbnailUrl = thumbnailUrl,
            channel = channel,
            presetKey = preset.key,
            mediaKind = when {
                preset.isImage -> MediaKind.IMAGE
                preset.isVideo -> MediaKind.VIDEO
                else -> MediaKind.AUDIO
            },
            sizeBytes = size.bytes,
            sizeApproximate = size.approximate,
            status = DownloadStatus.QUEUED,
            progress = 0f,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            errorMessage = null,
            playlistIndex = playlistIndex,
            isPhoto = isPhoto,
            createdAt = now,
            updatedAt = now
        )
    }
}
