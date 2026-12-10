package com.seahorsedl.app.engine

import android.content.Context
import android.util.Log
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.PlaylistEntry
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.SizeEstimate
import com.seahorsedl.app.data.model.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

sealed interface DownloadOutcome {
    data class Success(val file: File, val sizeBytes: Long) : DownloadOutcome
    data object Interrupted : DownloadOutcome
    data class Failure(val rawError: String?) : DownloadOutcome
}

/**
 * Thin, testable wrapper around youtubedl-android. All blocking work happens on
 * [Dispatchers.IO]; callers receive typed metadata and plain [DownloadOutcome]s.
 */
@Singleton
class YtDlpEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fileExporter: FileExporter
) {

    private companion object {
        const val TAG = "YtDlpEngine"
        const val INFO_CACHE_MAX_ENTRIES = 20
        const val INFO_CACHE_TTL_MILLIS = 10 * 60 * 1000L
        val MEDIA_EXTENSIONS = setOf(
            "mp4", "mkv", "webm", "mov", "m4a", "mp3", "opus", "ogg", "aac", "flac", "wav"
        )
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        allowSpecialFloatingPointValues = true
    }

    private data class CachedInfo(val info: VideoInfo, val fetchedAt: Long)

    private val infoCacheLock = Any()
    private val infoCache = object : LinkedHashMap<String, CachedInfo>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedInfo>?): Boolean =
            size > INFO_CACHE_MAX_ENTRIES
    }

    // ---------------------------------------------------------------- metadata

    suspend fun getVersion(): String = withContext(Dispatchers.IO) {
        runCatching {
            EngineBootstrap.awaitReadyBlocking()
            YoutubeDL.version(context) ?: "unknown"
        }.getOrDefault("unknown")
    }

    suspend fun updateEngine(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            EngineBootstrap.awaitReadyBlocking()
            YoutubeDL.updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
            YoutubeDL.version(context) ?: "unknown"
        }
    }

    suspend fun fetchInfo(rawUrl: String, allowPlaylist: Boolean = true): Result<VideoInfo> {
        val cacheKey = "${rawUrl.trim()}|$allowPlaylist"
        cachedInfo(cacheKey)?.let { return Result.success(it) }

        return withContext(Dispatchers.IO) {
            runCatching {
                val url = UrlValidator.normalizeOrNull(rawUrl)
                    ?: throw IllegalArgumentException(UrlValidator.UNSUPPORTED_MESSAGE)
                EngineBootstrap.awaitReadyBlocking()

                val request = YoutubeDLRequest(url)
                request.addOption("--dump-single-json")
                request.addOption("--no-warnings")
                request.addOption("--no-cache-dir")
                request.addOption("--no-mtime")
                request.addOption("--ignore-config")
                if (!allowPlaylist) request.addOption("--no-playlist")

                val output = try {
                    YoutubeDL.execute(request).out
                } catch (t: Throwable) {
                    // A playlist with deleted/private entries can make yt-dlp exit non-zero
                    // even though the playlist itself is readable. Retry flat, without
                    // per-item formats, so the user still sees the public entries.
                    if (!url.contains("/playlist?")) throw t
                    val flatRequest = YoutubeDLRequest(url)
                    flatRequest.addOption("--dump-single-json")
                    flatRequest.addOption("--flat-playlist")
                    flatRequest.addOption("--ignore-errors")
                    flatRequest.addOption("--no-warnings")
                    flatRequest.addOption("--no-cache-dir")
                    flatRequest.addOption("--no-mtime")
                    YoutubeDL.execute(flatRequest).out
                }
                if (output.isBlank()) {
                    throw IllegalStateException("The link did not return any information.")
                }
                parseInfo(output, url)
            }.onSuccess { info -> cacheInfo(cacheKey, info) }
        }
    }

    private fun cachedInfo(key: String): VideoInfo? = synchronized(infoCacheLock) {
        val cached = infoCache[key] ?: return@synchronized null
        if (System.currentTimeMillis() - cached.fetchedAt <= INFO_CACHE_TTL_MILLIS) {
            cached.info
        } else {
            infoCache.remove(key)
            null
        }
    }

    private fun cacheInfo(key: String, info: VideoInfo) {
        synchronized(infoCacheLock) {
            infoCache[key] = CachedInfo(info, System.currentTimeMillis())
        }
    }

    // ------------------------------------------------------------------ download

    /**
     * Blocking download; call from a background dispatcher. Emits 0..1 progress and
     * ETA seconds from yt-dlp. Returns [DownloadOutcome.Interrupted] when the process
     * was paused or cancelled.
     */
    fun download(
        taskId: String,
        url: String,
        preset: QualityPreset,
        switches: DownloadSwitches,
        onProgress: (progress: Float, etaSeconds: Long) -> Unit
    ): DownloadOutcome {
        EngineBootstrap.awaitReadyBlocking()
        val normalizedUrl = UrlValidator.normalizeOrNull(url) ?: url
        val platform = (UrlValidator.validate(normalizedUrl) as? UrlValidator.Result.Valid)
            ?.platform
            ?: UrlValidator.Platform.YOUTUBE
        val dir = fileExporter.tempDir(taskId)
        val template = File(dir, "%(title).120B [%(id)s].%(ext)s").absolutePath

        val first = attemptDownload(
            taskId = taskId,
            url = normalizedUrl,
            platform = platform,
            preset = preset,
            switches = switches,
            outputTemplate = template,
            dir = dir,
            useAria2 = switches.fastConnections,
            onProgress = onProgress
        )

        if (first is DownloadOutcome.Failure && switches.fastConnections && shouldFallbackFromAria(first.rawError)) {
            Log.w(TAG, "aria2c download failed, retrying with -N 8: ${first.rawError}")
            dir.listFiles()?.filter { it.name.endsWith(".aria2") }?.forEach { runCatching { it.delete() } }
            val fallback = attemptDownload(
                taskId = taskId,
                url = normalizedUrl,
                platform = platform,
                preset = preset,
                switches = switches,
                outputTemplate = template,
                dir = dir,
                useAria2 = false,
                onProgress = onProgress
            )
            if (fallback !is DownloadOutcome.Failure) return fallback
            return retryAfterEngineUpdate(
                taskId, normalizedUrl, platform, preset, switches, template, dir, onProgress
            )
        }

        if (first is DownloadOutcome.Failure) {
            return retryAfterEngineUpdate(
                taskId, normalizedUrl, platform, preset, switches, template, dir, onProgress
            )
        }
        return first
    }

    /**
     * A failed download can be caused by an outdated extracted engine (common after an
     * app update). Refresh yt-dlp, then try the same link once more before surfacing the
     * error to the user.
     */
    private fun retryAfterEngineUpdate(
        taskId: String,
        url: String,
        platform: UrlValidator.Platform,
        preset: QualityPreset,
        switches: DownloadSwitches,
        outputTemplate: String,
        dir: File,
        onProgress: (Float, Long) -> Unit
    ): DownloadOutcome {
        runCatching {
            YoutubeDL.updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
        }.onFailure { Log.w(TAG, "Engine update before retry failed", it) }

        dir.listFiles()?.filter { it.name.endsWith(".aria2") }?.forEach { runCatching { it.delete() } }
        return attemptDownload(
            taskId = taskId,
            url = url,
            platform = platform,
            preset = preset,
            switches = switches,
            outputTemplate = outputTemplate,
            dir = dir,
            useAria2 = false,
            onProgress = onProgress
        )
    }

    private fun attemptDownload(
        taskId: String,
        url: String,
        platform: UrlValidator.Platform,
        preset: QualityPreset,
        switches: DownloadSwitches,
        outputTemplate: String,
        dir: File,
        useAria2: Boolean,
        onProgress: (Float, Long) -> Unit
    ): DownloadOutcome {
        return try {
            val request = YoutubeDLRequest(url)
            PresetMapper.applyBaseDownloadOptions(request, outputTemplate, singleVideo = true)
            PresetMapper.applyPreset(request, preset, platform)
            PresetMapper.applySwitches(request, switches, useAria2)

            YoutubeDL.execute(request, taskId) { progress, etaSeconds, _ ->
                val fraction = if (progress > 1f) progress / 100f else progress
                onProgress(fraction.coerceIn(0f, 1f), etaSeconds.coerceAtLeast(0L))
            }

            val file = findMediaFile(dir)
            if (file == null) {
                DownloadOutcome.Failure("download finished but no output file was found")
            } else {
                DownloadOutcome.Success(file, file.length())
            }
        } catch (e: YoutubeDL.CanceledException) {
            DownloadOutcome.Interrupted
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            DownloadOutcome.Interrupted
        } catch (t: Throwable) {
            DownloadOutcome.Failure(t.message ?: t.toString())
        }
    }

    /** Stops the running process for [processId]. .part files are kept. */
    fun cancel(processId: String) {
        runCatching { YoutubeDL.destroyProcessById(processId) }
    }

    private fun shouldFallbackFromAria(rawError: String?): Boolean {
        val message = rawError?.lowercase().orEmpty()
        return message.contains("aria2") ||
            message.contains("external downloader") ||
            message.contains("downloader")
    }

    private fun findMediaFile(dir: File): File? {
        if (!dir.exists()) return null
        val files = dir.walkTopDown()
            .filter { it.isFile }
            .filter { it.extension.lowercase() in MEDIA_EXTENSIONS }
            .toList()
        return files.maxByOrNull { it.lastModified() }
            ?: dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") }?.maxByOrNull { it.length() }
    }

    // -------------------------------------------------------------------- parsing

    private fun parseInfo(jsonText: String, fallbackUrl: String): VideoInfo {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val type = root.string("_type")

        if (type == "playlist") {
            val entries = root["entries"]?.jsonArray
                ?.mapNotNull { element -> parseEntry(element) }
                .orEmpty()
            val title = root.string("title") ?: "Playlist"
            return VideoInfo(
                url = root.string("webpage_url") ?: fallbackUrl,
                id = root.string("id") ?: "",
                title = title,
                channel = root.string("channel") ?: root.string("uploader"),
                thumbnailUrl = entries.firstOrNull()?.thumbnailUrl,
                durationSeconds = null,
                isPlaylist = true,
                entries = entries,
                sizes = emptyMap()
            )
        }

        val id = root.string("id") ?: ""
        return VideoInfo(
            url = root.string("webpage_url") ?: fallbackUrl,
            id = id,
            title = root.string("title") ?: root.string("fulltitle") ?: "Untitled video",
            channel = root.string("channel") ?: root.string("uploader") ?: root.string("uploader_id"),
            thumbnailUrl = root.string("thumbnail") ?: lastThumbnail(root) ?: youtubeThumb(id),
            durationSeconds = root.long("duration"),
            isPlaylist = false,
            entries = emptyList(),
            sizes = parseSizes(root)
        )
    }

    private fun parseEntry(element: JsonElement): PlaylistEntry? {
        val obj = element as? JsonObject ?: return null
        val id = obj.string("id").orEmpty()
        val webpage = obj.string("webpage_url")
        val rawUrl = obj.string("url")
        val url = when {
            webpage != null && webpage.startsWith("http") -> webpage
            id.length == 11 -> "https://www.youtube.com/watch?v=$id"
            rawUrl != null && rawUrl.startsWith("http") -> rawUrl
            else -> return null
        }
        val title = obj.string("title") ?: obj.string("fulltitle") ?: "Untitled video"
        return PlaylistEntry(
            url = url,
            id = id,
            title = title,
            thumbnailUrl = obj.string("thumbnail") ?: lastThumbnail(obj) ?: youtubeThumb(id),
            durationSeconds = obj.long("duration"),
            sizes = parseSizes(obj)
        )
    }

    private data class FormatInfo(
        val height: Int,
        val vcodec: String?,
        val acodec: String?,
        val ext: String?,
        val sizeBytes: Long?,
        val sizeExact: Boolean,
        val tbr: Double,
        val abr: Double
    ) {
        val isVideoOnly: Boolean
            get() = vcodec != null && vcodec != "none" && (acodec == null || acodec == "none")

        val isAudioOnly: Boolean
            get() = acodec != null && acodec != "none" && (vcodec == null || vcodec == "none")

        val isProgressive: Boolean
            get() = vcodec != null && vcodec != "none" && acodec != null && acodec != "none"
    }

    private fun parseSizes(root: JsonObject): Map<QualityPreset, SizeEstimate> {
        val formats = (root["formats"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.map { format ->
                val exact = format.long("filesize")?.takeIf { it > 0L }
                val approx = format.long("filesize_approx")?.takeIf { it > 0L }
                FormatInfo(
                    height = format.int("height") ?: 0,
                    vcodec = format.string("vcodec"),
                    acodec = format.string("acodec"),
                    ext = format.string("ext"),
                    sizeBytes = exact ?: approx,
                    sizeExact = exact != null,
                    tbr = format.double("tbr") ?: 0.0,
                    abr = format.double("abr") ?: 0.0
                )
            }
            .orEmpty()

        if (formats.isEmpty()) return emptyMap()

        fun bestVideo(limit: Int?): FormatInfo? {
            val candidates = formats.filter { it.isVideoOnly && (limit == null || (it.height in 1..limit)) }
            return candidates.maxWithOrNull(
                compareBy<FormatInfo> { it.height }
                    .thenBy { it.tbr }
                    .thenBy { it.sizeBytes ?: 0L }
            )
        }

        fun bestProgressive(limit: Int?): FormatInfo? {
            val candidates = formats.filter { it.isProgressive && (limit == null || (it.height in 1..limit)) }
            return candidates.maxWithOrNull(
                compareBy<FormatInfo> { it.height }
                    .thenBy { it.tbr }
                    .thenBy { it.sizeBytes ?: 0L }
            )
        }

        fun bestAudio(): FormatInfo? = formats
            .filter { it.isAudioOnly }
            .maxWithOrNull(compareBy<FormatInfo> { it.abr }.thenBy { it.tbr }.thenBy { it.sizeBytes ?: 0L })

        fun videoEstimate(limit: Int?): SizeEstimate {
            val video = bestVideo(limit)
            val audio = bestAudio()
            if (video != null) {
                val videoSize = video.sizeBytes
                val audioSize = audio?.sizeBytes
                return when {
                    videoSize != null && audioSize != null -> SizeEstimate(
                        bytes = videoSize + audioSize,
                        approximate = !video.sizeExact || !audio!!.sizeExact
                    )

                    videoSize != null -> SizeEstimate(videoSize, approximate = true)
                    else -> SizeEstimate.Unknown
                }
            }
            val progressive = bestProgressive(limit) ?: return SizeEstimate.Unknown
            val size = progressive.sizeBytes ?: return SizeEstimate.Unknown
            return SizeEstimate(size, approximate = !progressive.sizeExact)
        }

        val bestAudioFormat = bestAudio()
        val audioEstimate = if (bestAudioFormat?.sizeBytes != null) {
            SizeEstimate(bestAudioFormat.sizeBytes, approximate = true)
        } else {
            val progressive = bestProgressive(null)
            if (progressive?.sizeBytes != null) {
                SizeEstimate(progressive.sizeBytes, approximate = true)
            } else {
                SizeEstimate.Unknown
            }
        }

        return mapOf(
            QualityPreset.VIDEO_MAX to videoEstimate(null),
            QualityPreset.VIDEO_720 to videoEstimate(720),
            QualityPreset.VIDEO_480 to videoEstimate(480),
            QualityPreset.AUDIO_M4A to audioEstimate,
            QualityPreset.AUDIO_MP3 to audioEstimate
        )
    }

    private fun lastThumbnail(obj: JsonObject): String? =
        (obj["thumbnails"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.mapNotNull { it.string("url") }
            ?.lastOrNull()

    private fun youtubeThumb(id: String): String? =
        if (id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else null

    // ----------------------------------------------------------- json utilities

    private fun JsonObject.string(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun JsonObject.long(key: String): Long? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.toLongOrNull()
            ?: primitive.contentOrNull?.toDoubleOrNull()?.toLong()
    }

    private fun JsonObject.int(key: String): Int? = long(key)?.toInt()

    private fun JsonObject.double(key: String): Double? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.toDoubleOrNull()
    }
}
