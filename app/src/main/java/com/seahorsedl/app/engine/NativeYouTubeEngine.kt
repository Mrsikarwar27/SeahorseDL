package com.seahorsedl.app.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.seahorsedl.app.data.model.QualityPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpeRequest
import org.schabi.newpipe.extractor.downloader.Response as NpeResponse
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-process YouTube stream extraction and download using NewPipeExtractor.
 *
 * YouTube serves HD video and audio as separate DASH streams. This engine selects the
 * best video-only stream at or below the requested height plus the best audio stream,
 * downloads both with ranged OkHttp chunks, and stream-copies them into one file
 * with the bundled FFmpeg binary. No Python process is used for YouTube when this
 * path succeeds; any failure returns [Outcome.Fallback] so the existing yt-dlp path
 * takes over.
 */
@Singleton
class NativeYouTubeEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fileExporter: FileExporter
) {

    sealed interface Outcome {
        data class Success(val outcome: DownloadOutcome.Success) : Outcome
        data object Interrupted : Outcome
        data object Fallback : Outcome
    }

    private data class VideoChoice(
        val url: String,
        val height: Int,
        val width: Int,
        val fps: Int,
        val codec: String,
        val formatSuffix: String,
        val bitrate: Int,
        val knownSize: Long
    )

    private data class AudioChoice(
        val url: String,
        val codec: String,
        val formatSuffix: String,
        val bitrate: Int,
        val knownSize: Long,
        val originalTrack: Boolean
    )

    private data class ProgressiveChoice(
        val url: String,
        val height: Int,
        val width: Int,
        val codec: String,
        val formatSuffix: String,
        val bitrate: Int,
        val knownSize: Long
    )

    private data class Extraction(
        val id: String,
        val title: String,
        val uploader: String?,
        val durationSeconds: Long?,
        val thumbnailUrl: String?,
        val videoOnly: List<VideoChoice>,
        val progressive: List<ProgressiveChoice>,
        val audio: List<AudioChoice>
    )

    private sealed interface VideoSelection {
        data class TwoStreams(
            val video: VideoChoice,
            val audio: AudioChoice,
            val container: String
        ) : VideoSelection

        data class SingleStream(
            val stream: ProgressiveChoice,
            val container: String
        ) : VideoSelection
    }

    private data class RemoteInfo(
        val url: String,
        val totalBytes: Long,
        val supportsRange: Boolean
    )

    private class CancelledException : Exception()

    private class TaskState(val taskId: String) {
        val cancelled = AtomicBoolean(false)
        val calls = CopyOnWriteArrayList<Call>()
        val processes = CopyOnWriteArrayList<Process>()

        fun track(call: Call) {
            calls.add(call)
            if (cancelled.get()) runCatching { call.cancel() }
        }

        fun untrack(call: Call) {
            calls.remove(call)
        }

        fun trackProcess(process: Process) {
            processes.add(process)
            if (cancelled.get()) runCatching { process.destroy() }
        }

        fun untrackProcess(process: Process) {
            processes.remove(process)
        }

        fun cancel() {
            cancelled.set(true)
            calls.forEach { runCatching { it.cancel() } }
            processes.forEach { runCatching { it.destroy() } }
        }
    }

    private data class CachedExtraction(val extraction: Extraction, val fetchedAt: Long)

    private val cacheLock = Any()
    private val extractionCache = object : LinkedHashMap<String, CachedExtraction>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CachedExtraction>?
        ): Boolean = size > CACHE_MAX_ENTRIES
    }
    private val inflight = HashMap<String, CompletableFuture<Extraction?>>()

    private val activeTasks = ConcurrentHashMap<String, TaskState>()

    private val prefetchExecutor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "npe-prefetch").apply { isDaemon = true }
    }

    private val downloadExecutor = Executors.newFixedThreadPool(PARALLEL_CONNECTIONS) { runnable ->
        Thread(runnable, "npe-chunk").apply { isDaemon = true }
    }

    private val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(EXTRACTION_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = PARALLEL_CONNECTIONS * 2
            maxRequestsPerHost = PARALLEL_CONNECTIONS * 2
        }
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(PARALLEL_CONNECTIONS * 2, 5, TimeUnit.MINUTES))
            .dispatcher(dispatcher)
            .build()
    }

    @Volatile
    private var newPipeReady = false

    /** Starts native extraction in the background so tapping Download does not wait. */
    fun prefetch(rawUrl: String) {
        val url = normalized(rawUrl) ?: return
        ensureExtractionFuture(url)
    }

    /** Cancels an active native download. Chunk parts stay on disk for resume. */
    fun cancel(taskId: String) {
        activeTasks[taskId]?.cancel()
    }

    fun isYoutubeSingleVideo(rawUrl: String): Boolean {
        val valid = UrlValidator.validate(rawUrl) as? UrlValidator.Result.Valid ?: return false
        if (valid.platform != UrlValidator.Platform.YOUTUBE) return false
        val url = valid.normalizedUrl
        return !isPlaylistUrl(url)
    }

    /**
     * Blocking native download. Call from a background thread. Returns
     * [Outcome.Fallback] whenever yt-dlp should handle the request instead.
     */
    fun download(
        taskId: String,
        rawUrl: String,
        preset: QualityPreset,
        onProgress: (Float, Long, String) -> Unit
    ): Outcome {
        if (!preset.isVideo && !preset.isAudio) return Outcome.Fallback
        val url = normalized(rawUrl) ?: return Outcome.Fallback
        if (!isYoutubeSingleVideo(url)) return Outcome.Fallback

        val task = TaskState(taskId)
        activeTasks[taskId] = task
        try {
            val extraction = obtainExtraction(url, task) ?: return Outcome.Fallback
            SeahorseTrace.mark("native_extracted")
            return when {
                preset.isVideo -> downloadVideo(task, extraction, preset, onProgress)
                preset == QualityPreset.AUDIO_M4A -> downloadAudioM4a(task, extraction, onProgress)
                preset == QualityPreset.AUDIO_MP3 -> downloadAudioMp3(task, extraction, onProgress)
                else -> Outcome.Fallback
            }
        } catch (e: CancelledException) {
            return Outcome.Interrupted
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return Outcome.Interrupted
        } catch (t: Throwable) {
            if (task.cancelled.get()) return Outcome.Interrupted
            Log.w(TAG, "Native YouTube download failed; falling back to yt-dlp", t)
            return Outcome.Fallback
        } finally {
            activeTasks.remove(taskId, task)
        }
    }

    // ------------------------------------------------------------- extraction

    private fun ensureNewPipe() {
        if (newPipeReady) return
        synchronized(cacheLock) {
            if (!newPipeReady) {
                NewPipe.init(NewPipeOkHttpDownloader(apiClient), Localization.DEFAULT)
                newPipeReady = true
            }
        }
    }

    private fun ensureExtractionFuture(url: String): CompletableFuture<Extraction?> {
        synchronized(cacheLock) {
            val cached = extractionCache[url]
            if (cached != null &&
                System.currentTimeMillis() - cached.fetchedAt <= CACHE_TTL_MILLIS
            ) {
                return CompletableFuture.completedFuture(cached.extraction)
            }
            inflight[url]?.let { return it }

            val future = CompletableFuture<Extraction?>()
            inflight[url] = future
            prefetchExecutor.execute {
                val result = runCatching { extractBlocking(url) }.getOrNull()
                synchronized(cacheLock) {
                    if (result != null) {
                        extractionCache[url] = CachedExtraction(result, System.currentTimeMillis())
                    }
                    if (inflight[url] === future) inflight.remove(url)
                }
                future.complete(result)
            }
            return future
        }
    }

    private fun obtainExtraction(url: String, task: TaskState): Extraction? {
        val future = ensureExtractionFuture(url)
        return try {
            future.get(EXTRACTION_TOTAL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (t: Throwable) {
            if (task.cancelled.get()) throw CancelledException()
            Log.w(TAG, "Native extraction timed out or failed; using yt-dlp", t)
            null
        }
    }

    private fun extractBlocking(url: String): Extraction? {
        return try {
            ensureNewPipe()
            val info = StreamInfo.getInfo(ServiceList.YouTube, url)
            val privacy = info.privacy
            if (privacy == StreamExtractor.Privacy.PRIVATE ||
                privacy == StreamExtractor.Privacy.INTERNAL
            ) {
                // Private or login-walled content stays with the shared error mapping.
                return null
            }
            buildExtraction(info)
        } catch (t: Throwable) {
            Log.w(TAG, "NewPipeExtractor extraction failed for $url", t)
            null
        }
    }

    private fun buildExtraction(info: StreamInfo): Extraction? {
        val videoOnly = info.videoOnlyStreams.orEmpty()
            .mapNotNull { toVideoChoice(it) }
            .filter { it.height > 0 }
            .distinctBy { "${it.height}|${it.codec}|${it.url}" }

        val progressive = info.videoStreams.orEmpty()
            .mapNotNull { toProgressiveChoice(it) }
            .filter { it.height > 0 }
            .distinctBy { "${it.height}|${it.codec}|${it.url}" }

        val audio = info.audioStreams.orEmpty()
            .mapNotNull { toAudioChoice(it) }
            .distinctBy { "${it.codec}|${it.bitrate}|${it.url}" }

        if (videoOnly.isEmpty() && progressive.isEmpty()) return null

        val thumbnail = info.thumbnails.orEmpty()
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?.url
        val duration = info.duration.takeIf { it > 0L }

        return Extraction(
            id = info.id.orEmpty(),
            title = info.name ?: "Untitled video",
            uploader = info.uploaderName?.takeIf { it.isNotBlank() },
            durationSeconds = duration,
            thumbnailUrl = thumbnail,
            videoOnly = videoOnly,
            progressive = progressive,
            audio = audio
        )
    }

    private fun toVideoChoice(stream: VideoStream): VideoChoice? {
        val url = stream.content?.takeIf { it.startsWith("http") } ?: return null
        val suffix = stream.format?.suffix?.lowercase().orEmpty()
        val codec = normalizeVideoCodec(stream.codec ?: stream.itagItem?.codec, suffix)
        val height = stream.height.takeIf { it > 0 }
            ?: parseHeight(stream.resolution)
            ?: return null
        val width = stream.width.takeIf { it > 0 } ?: 0
        val bitrate = stream.bitrate.takeIf { it > 0 }
            ?: stream.itagItem?.bitrate?.takeIf { it > 0 }
            ?: 0
        val knownSize = stream.itagItem?.contentLength?.takeIf { it > 0L } ?: 0L
        return VideoChoice(
            url = url,
            height = height,
            width = width,
            fps = stream.fps.takeIf { it > 0 } ?: 0,
            codec = codec,
            formatSuffix = suffix.ifBlank { if (codec == "avc") "mp4" else "webm" },
            bitrate = bitrate,
            knownSize = knownSize
        )
    }

    private fun toProgressiveChoice(stream: VideoStream): ProgressiveChoice? {
        val url = stream.content?.takeIf { it.startsWith("http") } ?: return null
        val suffix = stream.format?.suffix?.lowercase().orEmpty()
        val codec = normalizeVideoCodec(stream.codec ?: stream.itagItem?.codec, suffix)
        val height = stream.height.takeIf { it > 0 }
            ?: parseHeight(stream.resolution)
            ?: return null
        return ProgressiveChoice(
            url = url,
            height = height,
            width = stream.width.takeIf { it > 0 } ?: 0,
            codec = codec,
            formatSuffix = suffix.ifBlank { if (codec == "avc") "mp4" else "webm" },
            bitrate = stream.bitrate.takeIf { it > 0 }
                ?: stream.itagItem?.bitrate?.takeIf { it > 0 }
                ?: 0,
            knownSize = stream.itagItem?.contentLength?.takeIf { it > 0L } ?: 0L
        )
    }

    private fun toAudioChoice(stream: AudioStream): AudioChoice? {
        val url = stream.content?.takeIf { it.startsWith("http") } ?: return null
        val suffix = stream.format?.suffix?.lowercase().orEmpty()
        val codec = normalizeAudioCodec(stream.codec ?: stream.itagItem?.codec, suffix)
        val bitrate = stream.averageBitrate.takeIf { it > 0 }
            ?: stream.bitrate.takeIf { it > 0 }
            ?: stream.itagItem?.getBitrate()?.takeIf { it > 0 }
            ?: 0
        val track = stream.audioTrackType
        val original = track == null || track == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL
        return AudioChoice(
            url = url,
            codec = codec,
            formatSuffix = suffix.ifBlank { if (codec == "aac") "m4a" else "webm" },
            bitrate = bitrate,
            knownSize = stream.itagItem?.contentLength?.takeIf { it > 0L } ?: 0L,
            originalTrack = original
        )
    }

    private fun normalizeVideoCodec(raw: String?, suffix: String): String {
        val codec = raw?.lowercase(Locale.US).orEmpty()
        return when {
            codec.contains("avc") || codec.contains("h264") -> "avc"
            codec.contains("vp9") || codec.contains("vp09") -> "vp9"
            codec.contains("av01") || codec.contains("av1") -> "av1"
            codec.contains("vp8") || codec.contains("vp08") -> "vp8"
            suffix == "mp4" -> "avc"
            suffix == "webm" -> "vp9"
            else -> "unknown"
        }
    }

    private fun normalizeAudioCodec(raw: String?, suffix: String): String {
        val codec = raw?.lowercase(Locale.US).orEmpty()
        return when {
            codec.contains("mp4a") || codec.contains("aac") -> "aac"
            codec.contains("opus") -> "opus"
            codec.contains("vorbis") -> "vorbis"
            codec.contains("mp3") -> "mp3"
            suffix == "m4a" || suffix == "mp4" -> "aac"
            suffix == "webm" || suffix == "opus" -> "opus"
            else -> "unknown"
        }
    }

    private fun parseHeight(resolution: String?): Int? =
        resolution?.let { Regex("""(\d{3,4})""").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }

    // -------------------------------------------------------------- selection

    private fun selectVideo(extraction: Extraction, preset: QualityPreset): VideoSelection? {
        val limit = preset.height
        val videoCandidates = extraction.videoOnly.filter {
            it.height > 0 && (limit == null || it.height <= limit)
        }
        if (videoCandidates.isNotEmpty() && extraction.audio.isNotEmpty()) {
            val bestHeight = videoCandidates.maxOf { it.height }
            val atHeight = videoCandidates.filter { it.height == bestHeight }
            // Never drop height for a codec: pick the height first, then prefer AVC.
            val video = atHeight.sortedWith(
                compareByDescending<VideoChoice> { it.codec == "avc" }
                    .thenByDescending { it.fps }
                    .thenByDescending { it.bitrate }
                    .thenByDescending { it.knownSize }
            ).first()
            val audio = selectAudio(extraction.audio, preferAac = true)
            val container = if (video.codec == "avc" && audio.codec == "aac") "mp4" else "mkv"
            return VideoSelection.TwoStreams(video, audio, container)
        }

        val progressiveCandidates = extraction.progressive.filter {
            it.height > 0 && (limit == null || it.height <= limit)
        }
        if (progressiveCandidates.isNotEmpty()) {
            val bestHeight = progressiveCandidates.maxOf { it.height }
            val atHeight = progressiveCandidates.filter { it.height == bestHeight }
            val stream = atHeight.sortedWith(
                compareByDescending<ProgressiveChoice> { it.codec == "avc" }
                    .thenByDescending { it.bitrate }
                    .thenByDescending { it.knownSize }
            ).first()
            val container = if (stream.codec == "avc" && stream.formatSuffix == "mp4") "mp4" else "mkv"
            return VideoSelection.SingleStream(stream, container)
        }
        return null
    }

    private fun selectAudio(
        streams: List<AudioChoice>,
        preferAac: Boolean
    ): AudioChoice {
        return streams.sortedWith(
            compareByDescending<AudioChoice> { it.originalTrack }
                .thenByDescending { preferAac && it.codec == "aac" }
                .thenByDescending { it.bitrate }
                .thenByDescending { it.knownSize }
        ).first()
    }

    private fun selectAacAudio(streams: List<AudioChoice>): AudioChoice? {
        val aac = streams.filter { it.codec == "aac" }
        if (aac.isEmpty()) return null
        return aac.sortedWith(
            compareByDescending<AudioChoice> { it.originalTrack }
                .thenByDescending { it.bitrate }
                .thenByDescending { it.knownSize }
        ).first()
    }

    // --------------------------------------------------------------- download

    private fun downloadVideo(
        task: TaskState,
        extraction: Extraction,
        preset: QualityPreset,
        onProgress: (Float, Long, String) -> Unit
    ): Outcome {
        val selection = selectVideo(extraction, preset) ?: return Outcome.Fallback
        val actualWorkDir = workDirFor(task, preset)
        if (!actualWorkDir.exists()) actualWorkDir.mkdirs()

        return when (selection) {
            is VideoSelection.TwoStreams -> {
                val (videoRemote, audioRemote) = probePair(
                    task,
                    selection.video.url,
                    selection.video.knownSize,
                    selection.audio.url,
                    selection.audio.knownSize
                ) ?: return fallbackCleanup(actualWorkDir)
                val total = videoRemote.totalBytes + audioRemote.totalBytes
                if (total <= 0L) return fallbackCleanup(actualWorkDir)
                val reporter = ProgressReporter(total, onProgress)
                reporter.begin()

                val videoFile = File(actualWorkDir, "video.${selection.video.formatSuffix}")
                val audioFile = File(actualWorkDir, "audio.${selection.audio.formatSuffix}")
                if (!downloadToFile(task, videoRemote, videoFile, reporter)) {
                    return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(actualWorkDir)
                }
                if (!downloadToFile(task, audioRemote, audioFile, reporter)) {
                    return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(actualWorkDir)
                }
                checkCancelled(task)
                reporter.finalizing()

                val stem = safeStem(extraction.id)
                val output = File(actualWorkDir, "${stem}_${preset.key}.${selection.container}")
                if (!mergeStreams(task, videoFile, audioFile, output)) {
                    return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(actualWorkDir)
                }
                runCatching { videoFile.delete() }
                runCatching { audioFile.delete() }
                verifyVideo(task, output, selection.video.height, actualWorkDir)
            }

            is VideoSelection.SingleStream -> {
                val remote = probe(task, selection.stream.url, selection.stream.knownSize)
                    ?: return fallbackCleanup(actualWorkDir)
                if (remote.totalBytes <= 0L) return fallbackCleanup(actualWorkDir)
                val reporter = ProgressReporter(remote.totalBytes, onProgress)
                reporter.begin()
                val input = File(actualWorkDir, "source.${selection.stream.formatSuffix}")
                if (!downloadToFile(task, remote, input, reporter)) {
                    return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(actualWorkDir)
                }
                checkCancelled(task)
                reporter.finalizing()

                val stem = safeStem(extraction.id)
                val output = File(actualWorkDir, "${stem}_${preset.key}.${selection.container}")
                if (selection.container == "mp4" && selection.stream.formatSuffix == "mp4") {
                    if (!moveFile(input, output)) return fallbackCleanup(actualWorkDir)
                } else {
                    val remuxed = runFfmpeg(
                        task,
                        listOf("-i", input.absolutePath, "-c", "copy", output.absolutePath)
                    )
                    runCatching { input.delete() }
                    if (!remuxed) {
                        return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(actualWorkDir)
                    }
                }
                verifyVideo(task, output, selection.stream.height, actualWorkDir)
            }
        }
    }

    private fun verifyVideo(
        task: TaskState,
        file: File,
        expectedHeight: Int,
        workDir: File
    ): Outcome {
        val info = MediaInspector.inspect(file)
        val valid = info != null &&
            info.hasVideo &&
            info.hasAudio &&
            info.height != null &&
            info.height == expectedHeight
        if (!valid) {
            Log.w(
                TAG,
                "Native video verification failed for ${file.name}: " +
                    "video=${info?.hasVideo} audio=${info?.hasAudio} " +
                    "height=${info?.height} expected=$expectedHeight"
            )
            runCatching { file.delete() }
            runCatching { workDir.deleteRecursively() }
            return if (task.cancelled.get()) Outcome.Interrupted else Outcome.Fallback
        }
        return Outcome.Success(
            DownloadOutcome.Success(
                file = file,
                sizeBytes = file.length(),
                width = info!!.width,
                height = info.height,
                qualityLabel = QualityPreset.labelForHeight(info.height)
            )
        )
    }

    private fun downloadAudioM4a(
        task: TaskState,
        extraction: Extraction,
        onProgress: (Float, Long, String) -> Unit
    ): Outcome {
        if (extraction.audio.isEmpty()) return Outcome.Fallback
        val audio = selectAacAudio(extraction.audio) ?: return Outcome.Fallback
        val workDir = workDirFor(task, QualityPreset.AUDIO_M4A)
        if (!workDir.exists()) workDir.mkdirs()
        val remote = probe(task, audio.url, audio.knownSize) ?: return fallbackCleanup(workDir)
        if (remote.totalBytes <= 0L) return fallbackCleanup(workDir)
        val reporter = ProgressReporter(remote.totalBytes, onProgress)
        reporter.begin()
        val source = File(workDir, "audio.${audio.formatSuffix}")
        if (!downloadToFile(task, remote, source, reporter)) {
            return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(workDir)
        }
        checkCancelled(task)
        reporter.finalizing()
        val output = File(workDir, "${safeStem(extraction.id)}_${QualityPreset.AUDIO_M4A.key}.m4a")
        val direct = audio.codec == "aac" && (audio.formatSuffix == "m4a" || audio.formatSuffix == "mp4")
        if (direct) {
            if (!moveFile(source, output)) return fallbackCleanup(workDir)
        } else {
            val converted = runFfmpeg(
                task,
                listOf(
                    "-i", source.absolutePath,
                    "-vn", "-c:a", "aac", "-b:a", "192k",
                    output.absolutePath
                )
            )
            runCatching { source.delete() }
            if (!converted) {
                return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(workDir)
            }
        }
        return verifyAudio(task, output, workDir)
    }

    private fun downloadAudioMp3(
        task: TaskState,
        extraction: Extraction,
        onProgress: (Float, Long, String) -> Unit
    ): Outcome {
        if (extraction.audio.isEmpty()) return Outcome.Fallback
        val audio = selectAudio(extraction.audio, preferAac = true)
        val workDir = workDirFor(task, QualityPreset.AUDIO_MP3)
        if (!workDir.exists()) workDir.mkdirs()
        val remote = probe(task, audio.url, audio.knownSize) ?: return fallbackCleanup(workDir)
        if (remote.totalBytes <= 0L) return fallbackCleanup(workDir)
        val reporter = ProgressReporter(remote.totalBytes, onProgress)
        reporter.begin()
        val source = File(workDir, "audio.${audio.formatSuffix}")
        if (!downloadToFile(task, remote, source, reporter)) {
            return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(workDir)
        }
        checkCancelled(task)
        reporter.finalizing()
        val output = File(workDir, "${safeStem(extraction.id)}_${QualityPreset.AUDIO_MP3.key}.mp3")
        val converted = runFfmpeg(
            task,
            listOf(
                "-i", source.absolutePath,
                "-vn", "-c:a", "libmp3lame", "-q:a", "0",
                output.absolutePath
            )
        )
        runCatching { source.delete() }
        if (!converted) {
            return if (task.cancelled.get()) Outcome.Interrupted else fallbackCleanup(workDir)
        }
        return verifyAudio(task, output, workDir)
    }

    private fun verifyAudio(task: TaskState, file: File, workDir: File): Outcome {
        val info = MediaInspector.inspect(file)
        val valid = info != null && info.hasAudio
        if (!valid) {
            Log.w(TAG, "Native audio verification failed for ${file.name}")
            runCatching { file.delete() }
            runCatching { workDir.deleteRecursively() }
            return if (task.cancelled.get()) Outcome.Interrupted else Outcome.Fallback
        }
        return Outcome.Success(
            DownloadOutcome.Success(
                file = file,
                sizeBytes = file.length(),
                width = info?.width,
                height = info?.height
            )
        )
    }

    private fun workDirFor(task: TaskState, preset: QualityPreset): File =
        File(fileExporter.tempDir(task.taskId), "native-${preset.key}")

    private fun fallbackCleanup(workDir: File): Outcome {
        runCatching { workDir.deleteRecursively() }
        return Outcome.Fallback
    }

    private fun checkCancelled(task: TaskState) {
        if (task.cancelled.get()) throw CancelledException()
    }

    private fun safeStem(id: String): String {
        val cleaned = id.replace(Regex("""[^A-Za-z0-9_-]"""), "_").take(60)
        return cleaned.ifBlank { "video" }
    }

    // --------------------------------------------------------- ranged chunks

    private fun probePair(
        task: TaskState,
        videoUrl: String,
        videoKnownSize: Long,
        audioUrl: String,
        audioKnownSize: Long
    ): Pair<RemoteInfo, RemoteInfo>? {
        val videoFuture = CompletableFuture.supplyAsync(
            { probe(task, videoUrl, videoKnownSize) },
            downloadExecutor
        )
        val audioFuture = CompletableFuture.supplyAsync(
            { probe(task, audioUrl, audioKnownSize) },
            downloadExecutor
        )
        return try {
            val video = videoFuture.get()
            val audio = audioFuture.get()
            if (task.cancelled.get()) throw CancelledException()
            if (video == null || audio == null) null else video to audio
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is CancelledException) throw cause
            if (task.cancelled.get()) throw CancelledException()
            Log.w(TAG, "Parallel probe failed", cause ?: e)
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        }
    }

    private fun probe(task: TaskState, url: String, knownSize: Long): RemoteInfo? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-0")
            .build()
        val call = downloadClient.newCall(request)
        task.track(call)
        return try {
            call.execute().use { response ->
                val finalUrl = response.request.url.toString()
                when (response.code) {
                    206 -> {
                        val contentRange = response.header("Content-Range")
                        val total = contentRange?.substringAfterLast('/')?.toLongOrNull()
                            ?: knownSize.takeIf { it > 0L }
                            ?: return null
                        if (total <= 0L) null else RemoteInfo(finalUrl, total, supportsRange = true)
                    }

                    200 -> {
                        val total = response.header("Content-Length")?.toLongOrNull()
                            ?: knownSize.takeIf { it > 0L }
                            ?: return null
                        if (total <= 0L) null else RemoteInfo(finalUrl, total, supportsRange = false)
                    }

                    else -> null
                }
            }
        } catch (t: Throwable) {
            if (task.cancelled.get()) throw CancelledException()
            Log.w(TAG, "Probe failed for native stream", t)
            null
        } finally {
            task.untrack(call)
        }
    }

    private fun downloadToFile(
        task: TaskState,
        remote: RemoteInfo,
        target: File,
        reporter: ProgressReporter
    ): Boolean {
        target.parentFile?.mkdirs()
        if (target.exists() && target.length() == remote.totalBytes) {
            // Already completed in an earlier run before pause.
            reporter.add(remote.totalBytes)
            return true
        }
        return if (remote.supportsRange) {
            downloadRanged(task, remote, target, reporter)
        } else {
            downloadSingle(task, remote, target, reporter)
        }
    }

    private fun downloadRanged(
        task: TaskState,
        remote: RemoteInfo,
        target: File,
        reporter: ProgressReporter
    ): Boolean {
        val partsDir = File(target.parentFile, "${target.name}.parts")
        if (!partsDir.exists()) partsDir.mkdirs()

        val total = remote.totalBytes
        val chunkCount = ((total + CHUNK_SIZE - 1L) / CHUNK_SIZE).toInt().coerceAtLeast(1)
        val lengths = LongArray(chunkCount) { index ->
            val start = index.toLong() * CHUNK_SIZE
            minOf(CHUNK_SIZE, total - start)
        }

        var resumedBytes = 0L
        for (index in 0 until chunkCount) {
            val part = File(partsDir, "%05d.part".format(index))
            if (part.exists()) {
                val expected = lengths[index]
                if (part.length() > expected) {
                    part.delete()
                } else {
                    resumedBytes += part.length()
                }
            }
        }
        if (resumedBytes > 0L) reporter.add(resumedBytes)

        val futures = ArrayList<Future<Boolean>>(chunkCount)
        for (index in 0 until chunkCount) {
            val start = index.toLong() * CHUNK_SIZE
            val length = lengths[index]
            val part = File(partsDir, "%05d.part".format(index))
            futures += downloadExecutor.submit<Boolean> {
                downloadChunk(task, remote.url, start, start + length - 1L, part, reporter)
            }
        }

        for (future in futures) {
            val ok = try {
                future.get()
            } catch (t: Throwable) {
                if (task.cancelled.get() || t.cause is CancelledException) {
                    throw CancelledException()
                }
                false
            }
            if (!ok) return false
        }
        checkCancelled(task)

        val mergeFile = File(target.parentFile, "${target.name}.merge")
        try {
            FileOutputStream(mergeFile).use { output ->
                val buffer = ByteArray(256 * 1024)
                for (index in 0 until chunkCount) {
                    checkCancelled(task)
                    val part = File(partsDir, "%05d.part".format(index))
                    part.inputStream().use { input ->
                        while (true) {
                            checkCancelled(task)
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
            if (mergeFile.length() != total) {
                runCatching { mergeFile.delete() }
                return false
            }
            if (target.exists()) target.delete()
            if (!mergeFile.renameTo(target)) {
                mergeFile.copyTo(target, overwrite = true)
                mergeFile.delete()
            }
            runCatching { partsDir.deleteRecursively() }
            return target.exists() && target.length() == total
        } catch (e: CancelledException) {
            runCatching { mergeFile.delete() }
            throw e
        } catch (t: Throwable) {
            runCatching { mergeFile.delete() }
            if (task.cancelled.get()) throw CancelledException()
            return false
        }
    }

    private fun downloadChunk(
        task: TaskState,
        url: String,
        start: Long,
        end: Long,
        part: File,
        reporter: ProgressReporter
    ): Boolean {
        val length = end - start + 1L
        part.parentFile?.mkdirs()
        var attempts = 0
        while (attempts < CHUNK_RETRIES) {
            checkCancelled(task)
            attempts++
            try {
                if (part.exists() && part.length() > length) part.delete()
                val existing = if (part.exists()) part.length() else 0L
                if (existing >= length) return true

                val rangeStart = start + existing
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Range", "bytes=$rangeStart-$end")
                    .build()
                val call = downloadClient.newCall(request)
                task.track(call)
                try {
                    call.execute().use { response ->
                        if (response.code == 416) {
                            part.delete()
                            return@use
                        }
                        if (response.code == 206) {
                            val contentRange = response.header("Content-Range")
                            val responseStart = contentRange
                                ?.removePrefix("bytes ")
                                ?.substringBefore('-')
                                ?.toLongOrNull()
                            if (responseStart != null && responseStart != rangeStart) {
                                throw IOException("Unexpected Content-Range: $contentRange")
                            }
                        } else if (response.code != 200 || start != 0L || existing != 0L || end != length - 1L) {
                            throw IOException("Unexpected HTTP ${response.code} for range chunk")
                        }
                        val body = response.body ?: throw IOException("Empty response body")
                        body.byteStream().use { input ->
                            FileOutputStream(part, true).use { output ->
                                val buffer = ByteArray(128 * 1024)
                                while (true) {
                                    checkCancelled(task)
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                    reporter.add(read.toLong())
                                }
                            }
                        }
                    }
                } finally {
                    task.untrack(call)
                }

                if (part.exists() && part.length() == length) return true
                if (part.exists() && part.length() > length) part.delete()
            } catch (e: CancelledException) {
                throw e
            } catch (t: Throwable) {
                if (task.cancelled.get()) throw CancelledException()
                Log.w(TAG, "Chunk retry $attempts/$CHUNK_RETRIES at $start", t)
                try {
                    Thread.sleep(250L * attempts)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
        return false
    }

    private fun downloadSingle(
        task: TaskState,
        remote: RemoteInfo,
        target: File,
        reporter: ProgressReporter
    ): Boolean {
        val part = File(target.parentFile, "${target.name}.single.part")
        var attempts = 0
        while (attempts < CHUNK_RETRIES) {
            checkCancelled(task)
            attempts++
            part.delete()
            try {
                val request = Request.Builder()
                    .url(remote.url)
                    .header("User-Agent", USER_AGENT)
                    .build()
                val call = downloadClient.newCall(request)
                task.track(call)
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val body = response.body ?: throw IOException("Empty response body")
                        body.byteStream().use { input ->
                            FileOutputStream(part).use { output ->
                                val buffer = ByteArray(128 * 1024)
                                while (true) {
                                    checkCancelled(task)
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    output.write(buffer, 0, read)
                                    reporter.add(read.toLong())
                                }
                            }
                        }
                    }
                } finally {
                    task.untrack(call)
                }
                if (part.length() != remote.totalBytes) throw IOException("Size mismatch")
                if (!moveFile(part, target)) throw IOException("Unable to move file")
                return true
            } catch (e: CancelledException) {
                runCatching { part.delete() }
                throw e
            } catch (t: Throwable) {
                runCatching { part.delete() }
                if (task.cancelled.get()) throw CancelledException()
                Log.w(TAG, "Single stream retry $attempts/$CHUNK_RETRIES", t)
            }
        }
        return false
    }

    private class ProgressReporter(
        private val totalBytes: Long,
        private val onProgress: (Float, Long, String) -> Unit
    ) {
        private val downloaded = AtomicLong(0L)
        private var startedAt = 0L
        private var lastEmitAt = 0L
        private var lastEmitBytes = 0L
        private var speedBps = 0.0

        private var firstProgressMarked = false

        @Synchronized
        fun begin() {
            startedAt = SystemClock.elapsedRealtime()
            lastEmitAt = startedAt
            lastEmitBytes = downloaded.get()
        }

        @Synchronized
        fun add(bytes: Long) {
            if (bytes <= 0L) return
            val nowBytes = downloaded.addAndGet(bytes)
            maybeEmit(nowBytes, force = false)
        }

        @Synchronized
        fun finalizing() {
            onProgress(0.99f, 0L, "[Merger] Merging formats into output file")
        }

        private fun maybeEmit(bytes: Long, force: Boolean) {
            if (totalBytes <= 0L) return
            val now = SystemClock.elapsedRealtime()
            val dt = now - lastEmitAt
            if (!force && dt < PROGRESS_INTERVAL_MS) return
            if (dt <= 0L) return
            val instant = ((bytes - lastEmitBytes).coerceAtLeast(0L) * 1000.0) / dt
            speedBps = if (speedBps <= 0.0) instant else speedBps * 0.7 + instant * 0.3
            lastEmitAt = now
            lastEmitBytes = bytes

            val percent = (bytes * 100.0 / totalBytes).coerceIn(0.0, 100.0)
            if (percent <= 0.0 && !force) return
            val remaining = (totalBytes - bytes).coerceAtLeast(0L)
            val eta = if (speedBps > 0.0) (remaining / speedBps).toLong() else 0L
            val totalMib = totalBytes / 1048576.0
            val speedMib = speedBps / 1048576.0
            val etaText = String.format(
                Locale.US,
                "%02d:%02d",
                (eta / 60L).coerceAtMost(99L),
                eta % 60L
            )
            val line = String.format(
                Locale.US,
                "[download] %.1f%% of %.2fMiB at %.2fMiB/s ETA %s",
                percent,
                totalMib,
                speedMib,
                etaText
            )
            if (!firstProgressMarked) {
                firstProgressMarked = true
                SeahorseTrace.mark("native_first_progress")
            }
            onProgress((percent / 100.0).toFloat(), eta, line)
        }
    }

    // ---------------------------------------------------------------- ffmpeg

    private fun mergeStreams(
        task: TaskState,
        video: File,
        audio: File,
        output: File
    ): Boolean {
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()
        return runFfmpeg(
            task,
            listOf(
                "-i", video.absolutePath,
                "-i", audio.absolutePath,
                "-map", "0:v:0",
                "-map", "1:a:0",
                "-c", "copy",
                output.absolutePath
            )
        )
    }

    private fun runFfmpeg(task: TaskState, args: List<String>): Boolean {
        checkCancelled(task)
        try {
            EngineBootstrap.awaitReadyBlocking()
        } catch (t: Throwable) {
            if (task.cancelled.get()) throw CancelledException()
            Log.w(TAG, "FFmpeg engine not ready", t)
            return false
        }
        val ffmpeg = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!ffmpeg.exists()) {
            Log.w(TAG, "Bundled FFmpeg binary not found at ${ffmpeg.absolutePath}")
            return false
        }
        try {
            val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
            val libraryPath = listOf(
                File(packages, "python/usr/lib"),
                File(packages, "ffmpeg/usr/lib"),
                File(packages, "aria2c/usr/lib")
            ).joinToString(":") { it.absolutePath }

            val command = ArrayList<String>(args.size + 5)
            command += ffmpeg.absolutePath
            command += listOf("-y", "-hide_banner", "-loglevel", "error")
            command += args
            val processBuilder = ProcessBuilder(command).redirectErrorStream(true)
            processBuilder.environment()["LD_LIBRARY_PATH"] = libraryPath
            val process = processBuilder.start()
            task.trackProcess(process)
            val output = StringBuilder()
            try {
                process.inputStream.bufferedReader().use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        if (output.length < 4000) output.appendLine(line)
                        line = reader.readLine()
                    }
                }
                val finished = process.waitFor(FFMPEG_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroy()
                    Log.w(TAG, "FFmpeg timed out")
                }
                if (task.cancelled.get()) throw CancelledException()
                val exit = if (finished) process.exitValue() else -1
                if (exit != 0) {
                    Log.w(TAG, "FFmpeg failed ($exit): ${output.toString().take(1500)}")
                }
                return exit == 0
            } finally {
                task.untrackProcess(process)
                runCatching { if (process.isAlive) process.destroy() }
            }
        } catch (e: CancelledException) {
            throw e
        } catch (t: Throwable) {
            if (task.cancelled.get()) throw CancelledException()
            Log.w(TAG, "FFmpeg invocation failed", t)
            return false
        }
    }

    private fun moveFile(source: File, target: File): Boolean {
        if (source == target) return source.exists()
        if (target.exists()) target.delete()
        if (source.renameTo(target)) return target.exists()
        return runCatching {
            source.copyTo(target, overwrite = true)
            source.delete()
            target.exists()
        }.getOrDefault(false)
    }

    private fun normalized(rawUrl: String): String? =
        UrlValidator.normalizeOrNull(rawUrl)

    private fun isPlaylistUrl(url: String): Boolean =
        url.contains("/playlist") || url.contains("list=")

    // -------------------------------------------------------- NewPipe downloader

    private class NewPipeOkHttpDownloader(
        private val client: OkHttpClient
    ) : Downloader() {
        override fun execute(request: NpeRequest): NpeResponse {
            val method = request.httpMethod().uppercase(Locale.US)
            val data = request.dataToSend()
            val contentType = request.headers().entries
                .firstOrNull { it.key.equals("Content-Type", true) }
                ?.value
                ?.firstOrNull()
            val requestBody: RequestBody? = when {
                data != null -> data.toRequestBody(contentType?.toMediaTypeOrNull())
                method == "POST" || method == "PUT" || method == "PATCH" ->
                    ByteArray(0).toRequestBody(contentType?.toMediaTypeOrNull())
                else -> null
            }
            val builder = Request.Builder().url(request.url())
            var hasUserAgent = false
            for ((name, values) in request.headers()) {
                when {
                    name.equals("Accept-Encoding", true) ||
                        name.equals("Content-Length", true) ||
                        name.equals("Host", true) ||
                        name.equals("Connection", true) ||
                        name.equals("Content-Type", true) -> Unit

                    values.isEmpty() -> Unit
                    else -> {
                        if (name.equals("User-Agent", true)) hasUserAgent = true
                        builder.header(name, values.joinToString(", "))
                    }
                }
            }
            if (!hasUserAgent) builder.header("User-Agent", USER_AGENT)
            builder.method(method, requestBody)
            client.newCall(builder.build()).execute().use { response ->
                val headers = response.headers.toMultimap()
                val body = if (method == "HEAD") "" else response.body?.string().orEmpty()
                return NpeResponse(
                    response.code,
                    response.message,
                    headers,
                    body,
                    response.request.url.toString()
                )
            }
        }
    }

    private companion object {
        const val TAG = "NativeYouTubeEngine"
        const val CACHE_MAX_ENTRIES = 12
        const val CACHE_TTL_MILLIS = 45L * 60L * 1000L
        const val EXTRACTION_CALL_TIMEOUT_SECONDS = 10L
        const val EXTRACTION_TOTAL_TIMEOUT_SECONDS = 15L
        const val CHUNK_SIZE = 8L * 1024L * 1024L
        const val PARALLEL_CONNECTIONS = 6
        const val CHUNK_RETRIES = 4
        const val PROGRESS_INTERVAL_MS = 300L
        const val FFMPEG_TIMEOUT_SECONDS = 180L
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
