package com.seahorsedl.app.engine

import android.content.Context
import android.util.Log
import com.seahorsedl.app.data.datastore.EngineChannel
import com.seahorsedl.app.data.model.MediaSlide
import com.seahorsedl.app.data.model.PlaylistEntry
import com.seahorsedl.app.data.model.PostType
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.SizeEstimate
import com.seahorsedl.app.data.model.VideoInfo
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

sealed interface DownloadOutcome {
    data class Success(val file: File, val sizeBytes: Long) : DownloadOutcome
    data object Interrupted : DownloadOutcome
    data class Failure(
        val rawError: String?,
        val kind: FailureKind = FailureKind.UNKNOWN
    ) : DownloadOutcome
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
        const val INFO_CACHE_TTL_MILLIS = 6 * 60 * 60 * 1000L
        const val AUDIO_MEDIA_EXTENSIONS =
            "mp4,mkv,webm,mov,m4a,mp3,opus,ogg,aac,flac,wav,jpg,jpeg,png"
        val MEDIA_EXTENSIONS = AUDIO_MEDIA_EXTENSIONS.split(',').toSet()
        const val EJS_REMOTE_COMPONENTS = "ejs:github"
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

    private val activeDownloads = AtomicInteger(0)

    // ---------------------------------------------------------------- metadata

    suspend fun getVersion(): String = withContext(Dispatchers.IO) {
        runCatching {
            EngineBootstrap.awaitReadyBlocking()
            // The bundled engine has no update preference yet, so fall back to the
            // version that ships inside the APK.
            YoutubeDL.version(context)?.takeIf { it.isNotBlank() }
                ?: EngineBootstrap.BUNDLED_ENGINE_VERSION
        }.getOrDefault(EngineBootstrap.BUNDLED_ENGINE_VERSION)
    }

    suspend fun updateEngine(
        channel: EngineChannel = EngineChannel.NIGHTLY
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            EngineBootstrap.awaitReadyBlocking()
            val updateChannel = when (channel) {
                EngineChannel.NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
                EngineChannel.STABLE -> YoutubeDL.UpdateChannel.STABLE
            }
            YoutubeDL.updateYoutubeDL(context, updateChannel)
            YoutubeDL.version(context)?.takeIf { it.isNotBlank() }
                ?: EngineBootstrap.BUNDLED_ENGINE_VERSION
        }
    }

    fun isBusy(): Boolean = activeDownloads.get() > 0

    fun getCachedInfo(rawUrl: String): VideoInfo? {
        val url = UrlValidator.normalizeOrNull(rawUrl) ?: rawUrl
        cachedInfo(cacheKey(url, true))?.let { return it }
        return cachedInfo(cacheKey(url, false))
    }

    suspend fun fetchInfo(rawUrl: String, allowPlaylist: Boolean = true): Result<VideoInfo> =
        withContext(Dispatchers.IO) {
            val url = runCatching { UrlValidator.normalizeOrNull(rawUrl) }.getOrNull()
                ?: return@withContext Result.failure(
                    IllegalArgumentException(UrlValidator.UNSUPPORTED_MESSAGE)
                )
            val key = cacheKey(url, allowPlaylist)

            cachedInfo(key)?.let { return@withContext Result.success(it) }

            // The JSON on disk is the authoritative six-hour cache. Parsing it is
            // cheap and gives an instant sheet after a process restart.
            readCachedJson(url, allowPlaylist)?.let { text ->
                val info = runCatching { parseInfo(text, url) }.getOrNull()
                if (info != null) {
                    cacheInfo(key, info)
                    return@withContext Result.success(info)
                }
            }

            EngineBootstrap.awaitReadyBlocking()
            var output = runCatching { executeInfo(url, allowPlaylist) }
            if (output.isFailure) {
                val failure = ErrorMapper.classify(output.exceptionOrNull()?.message, isInstagram(url))
                if (failure.kind == FailureKind.EXTRACTION) {
                    // A stale extracted yt-dlp is the most common cause of extraction
                    // breakage. Refresh it once, then retry with a fresh dump.
                    runCatching { updateEngine(EngineChannel.NIGHTLY) }
                    output = runCatching { executeInfo(url, allowPlaylist) }
                }
            }

            output.mapCatching { text ->
                val info = parseInfo(text, url)
                writeCachedJson(url, allowPlaylist, text)
                cacheInfo(key, info)
                info
            }
        }

    private fun executeInfo(url: String, allowPlaylist: Boolean): String {
        val request = YoutubeDLRequest(url)
        request.addOption("--dump-single-json")
        request.addOption("--no-warnings")
        request.addOption("--no-cache-dir")
        request.addOption("--no-mtime")
        request.addOption("--ignore-config")
        addJsRuntime(request)
        if (isInstagram(url)) {
            // Instagram photo posts have no video formats. yt-dlp still exposes the
            // image candidates in the thumbnails array of each playlist entry.
            request.addOption("--ignore-no-formats-error")
        } else if (isYoutube(url)) {
            // EJS adds the challenge-solver components. Player clients are
            // intentionally not pinned.
            request.addOption("--remote-components", EJS_REMOTE_COMPONENTS)
        }
        // Instagram carousels are playlists. Never suppress their entries.
        if (!isInstagram(url) && (!allowPlaylist || !isPlaylistUrl(url))) {
            request.addOption("--no-playlist")
        }
        val output = YoutubeDL.execute(request).out
        if (output.isBlank()) {
            throw IllegalStateException("The link did not return any information.")
        }
        return output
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
        playlistIndex: Int? = null,
        directImageUrl: String? = null,
        fileStem: String? = null,
        onProgress: (progress: Float, etaSeconds: Long) -> Unit
    ): DownloadOutcome {
        activeDownloads.incrementAndGet()
        try {
            if (directImageUrl != null) {
                return downloadImage(taskId, directImageUrl, fileStem, onProgress)
            }
            EngineBootstrap.awaitReadyBlocking()
            val normalizedUrl = UrlValidator.normalizeOrNull(url) ?: url
            val platform = (UrlValidator.validate(normalizedUrl) as? UrlValidator.Result.Valid)
                ?.platform
                ?: UrlValidator.Platform.YOUTUBE

            val dir = fileExporter.tempDir(taskId)
            val suffix = if (preset == QualityPreset.PHOTO) "photo" else preset.key
            val outputTemplate = if (playlistIndex != null) {
                File(dir, "%(id)s_${suffix}_%(playlist_index)02d.%(ext)s").absolutePath
            } else {
                File(dir, "%(id)s_$suffix.%(ext)s").absolutePath
            }

            val usedCache = playlistIndex == null && hasFreshCache(normalizedUrl)
            var outcome = attemptDownload(
                taskId = taskId,
                url = normalizedUrl,
                platform = platform,
                preset = preset,
                outputTemplate = outputTemplate,
                playlistIndex = playlistIndex,
                useCachedInfo = usedCache,
                onProgress = onProgress
            )

            // Signed CDN URLs expire after roughly six hours. On a stale-link failure,
            // drop the cache and extract once more, then resume the .part file.
            if (outcome is DownloadOutcome.Failure && usedCache) {
                invalidateInfo(normalizedUrl)
                outcome = attemptDownload(
                    taskId = taskId,
                    url = normalizedUrl,
                    platform = platform,
                    preset = preset,
                    outputTemplate = outputTemplate,
                    playlistIndex = playlistIndex,
                    useCachedInfo = false,
                    onProgress = onProgress
                )
            }

            // A 403 in the middle of a download means the media link went stale.
            // Re-extract once and resume the existing .part file.
            if (outcome is DownloadOutcome.Failure &&
                outcome.kind == FailureKind.FORBIDDEN &&
                !usedCache
            ) {
                invalidateInfo(normalizedUrl)
                outcome = attemptDownload(
                    taskId = taskId,
                    url = normalizedUrl,
                    platform = platform,
                    preset = preset,
                    outputTemplate = outputTemplate,
                    playlistIndex = playlistIndex,
                    useCachedInfo = false,
                    onProgress = onProgress
                )
            }

            // Extraction failures indicate a stale engine. Force one engine update and
            // retry exactly once.
            if (outcome is DownloadOutcome.Failure && outcome.kind == FailureKind.EXTRACTION) {
                runBlocking { updateEngine(EngineChannel.NIGHTLY) }
                    .onFailure { Log.w(TAG, "Engine update before retry failed", it) }
                outcome = attemptDownload(
                    taskId = taskId,
                    url = normalizedUrl,
                    platform = platform,
                    preset = preset,
                    outputTemplate = outputTemplate,
                    playlistIndex = playlistIndex,
                    useCachedInfo = false,
                    onProgress = onProgress
                )
            }

            // Throttling on YouTube: retry once with the native downloader and a
            // fresh extraction, resuming the same .part file.
            if (outcome is DownloadOutcome.Failure &&
                outcome.kind == FailureKind.THROTTLED &&
                platform == UrlValidator.Platform.YOUTUBE
            ) {
                outcome = attemptDownload(
                    taskId = taskId,
                    url = normalizedUrl,
                    platform = platform,
                    preset = preset,
                    outputTemplate = outputTemplate,
                    playlistIndex = playlistIndex,
                    useCachedInfo = false,
                    onProgress = onProgress
                )
            }
            return outcome
        } catch (e: YoutubeDL.CanceledException) {
            return DownloadOutcome.Interrupted
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return DownloadOutcome.Interrupted
        } catch (t: Throwable) {
            return DownloadOutcome.Failure(t.message ?: t.toString(), FailureKind.UNKNOWN)
        } finally {
            activeDownloads.decrementAndGet()
        }
    }

    private fun attemptDownload(
        taskId: String,
        url: String,
        platform: UrlValidator.Platform,
        preset: QualityPreset,
        outputTemplate: String,
        playlistIndex: Int?,
        useCachedInfo: Boolean,
        onProgress: (Float, Long) -> Unit
    ): DownloadOutcome {
        return try {
            val request = YoutubeDLRequest(url)
            PresetMapper.applyBaseDownloadOptions(request, outputTemplate, platform)
            PresetMapper.applyPreset(request, preset, platform)
            addJsRuntime(request)
            if (platform == UrlValidator.Platform.YOUTUBE) {
                request.addOption("--remote-components", EJS_REMOTE_COMPONENTS)
            }
            if (playlistIndex != null) {
                request.addOption("--playlist-items", playlistIndex.toString())
            } else {
                request.addOption("--no-playlist")
            }
            if (useCachedInfo) {
                cacheFileFor(url, allowPlaylist = true)?.takeIf { it.exists() }?.let { file ->
                    request.addOption("--load-info-json", file.absolutePath)
                }
            }

            YoutubeDL.execute(request, taskId) { progress, etaSeconds, _ ->
                val fraction = if (progress > 1f) progress / 100f else progress
                onProgress(fraction.coerceIn(0f, 1f), etaSeconds.coerceAtLeast(0L))
            }

            val file = findMediaFile(fileExporter.tempDir(taskId))
            if (file == null) {
                DownloadOutcome.Failure(
                    "download finished but no output file was found",
                    FailureKind.UNKNOWN
                )
            } else {
                DownloadOutcome.Success(file, file.length())
            }
        } catch (e: YoutubeDL.CanceledException) {
            DownloadOutcome.Interrupted
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            DownloadOutcome.Interrupted
        } catch (t: Throwable) {
            val kind = ErrorMapper.classify(t.message, platform == UrlValidator.Platform.INSTAGRAM).kind
            DownloadOutcome.Failure(t.message ?: t.toString(), kind)
        }
    }

    /** Direct image fetch for Instagram photo/carousel slides. */
    private fun downloadImage(
        taskId: String,
        imageUrl: String,
        fileStem: String?,
        onProgress: (Float, Long) -> Unit
    ): DownloadOutcome {
        val dir = fileExporter.tempDir(taskId)
        val extension = imageUrl.substringBefore('?').substringAfterLast('.', "jpg")
            .lowercase()
            .takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        val stem = (fileStem ?: "photo").replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
        val target = File(dir, "$stem.$extension")
        val part = File(dir, "$stem.$extension.part")

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
                )
                setRequestProperty("Referer", "https://www.instagram.com/")
                setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                return DownloadOutcome.Failure("HTTP $code", FailureKind.FORBIDDEN)
            }
            val total = connection.contentLengthLong.takeIf { it > 0L }
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastEmit = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        val now = System.currentTimeMillis()
                        if (total != null && now - lastEmit >= 500L) {
                            lastEmit = now
                            onProgress((copied.toDouble() / total).toFloat(), 0L)
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            onProgress(1f, 0L)
            DownloadOutcome.Success(target, target.length())
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            DownloadOutcome.Interrupted
        } catch (t: Throwable) {
            DownloadOutcome.Failure(t.message ?: t.toString(), FailureKind.NETWORK)
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    /** Stops the running process for [processId]. .part files are kept. */
    fun cancel(processId: String) {
        runCatching { YoutubeDL.destroyProcessById(processId) }
    }

    fun invalidateInfo(rawUrl: String) {
        val url = UrlValidator.normalizeOrNull(rawUrl) ?: rawUrl
        synchronized(infoCacheLock) {
            infoCache.keys.removeAll {
                it.startsWith("${url.trim()}|")
            }
        }
        cacheFileFor(url, true)?.delete()
        cacheFileFor(url, false)?.delete()
    }

    private fun hasFreshCache(rawUrl: String): Boolean {
        val url = UrlValidator.normalizeOrNull(rawUrl) ?: rawUrl
        val file = cacheFileFor(url, true) ?: return false
        return file.exists() &&
            System.currentTimeMillis() - file.lastModified() <= INFO_CACHE_TTL_MILLIS
    }

    private fun readCachedJson(rawUrl: String, allowPlaylist: Boolean): String? {
        val url = UrlValidator.normalizeOrNull(rawUrl) ?: rawUrl
        val file = cacheFileFor(url, allowPlaylist) ?: return null
        if (!file.exists()) return null
        if (System.currentTimeMillis() - file.lastModified() > INFO_CACHE_TTL_MILLIS) {
            file.delete()
            return null
        }
        return runCatching { file.readText() }.getOrNull()
    }

    private fun writeCachedJson(rawUrl: String, allowPlaylist: Boolean, text: String) {
        val url = UrlValidator.normalizeOrNull(rawUrl) ?: rawUrl
        val file = cacheFileFor(url, allowPlaylist) ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(text)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        }.onFailure { Log.w(TAG, "Unable to cache extraction JSON", it) }
    }

    private fun cacheFileFor(rawUrl: String, allowPlaylist: Boolean): File? {
        val url = UrlValidator.normalizeOrNull(rawUrl) ?: rawUrl
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("${url.trim()}|$allowPlaylist".toByteArray())
                .joinToString("") { "%02x".format(it) }
            val dir = File(context.cacheDir, "info")
            if (!dir.exists()) dir.mkdirs()
            File(dir, "$digest.json")
        }.getOrNull()
    }

    private fun findMediaFile(dir: File): File? {
        if (!dir.exists()) return null
        val files = dir.walkTopDown()
            .filter { it.isFile }
            .filter { it.extension.lowercase() in MEDIA_EXTENSIONS }
            .toList()
        return files.maxByOrNull { it.lastModified() }
            ?: dir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                ?.maxByOrNull { it.length() }
    }

    // -------------------------------------------------------------------- parsing

    private fun parseInfo(jsonText: String, fallbackUrl: String): VideoInfo {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val type = root.string("_type")

        if (isInstagram(fallbackUrl)) {
            return parseInstagram(root, fallbackUrl, type)
        }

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
                sizes = emptyMap(),
                postType = PostType.PLAYLIST
            )
        }

        val id = root.string("id") ?: ""
        return VideoInfo(
            url = root.string("webpage_url") ?: fallbackUrl,
            id = id,
            title = root.string("title") ?: root.string("fulltitle") ?: "Untitled video",
            channel = root.string("channel") ?: root.string("uploader") ?: root.string("uploader_id"),
            thumbnailUrl = root.string("thumbnail") ?: bestImage(root) ?: youtubeThumb(id),
            durationSeconds = root.long("duration"),
            isPlaylist = false,
            entries = emptyList(),
            sizes = parseSizes(root),
            postType = PostType.VIDEO
        )
    }

    private fun parseInstagram(root: JsonObject, fallbackUrl: String, type: String?): VideoInfo {
        val rootTitle = root.string("title") ?: "Instagram post"
        val channel = root.string("channel") ?: root.string("uploader")
        val rootThumb = bestImage(root) ?: root.string("thumbnail")

        if (type == "playlist") {
            val entries = root["entries"]?.jsonArray.orEmpty()
            val slides = entries.mapIndexedNotNull { index, element ->
                val obj = element as? JsonObject ?: return@mapIndexedNotNull null
                parseSlide(obj, index + 1)
            }.filter { it.isVideo || !it.imageUrl.isNullOrBlank() }

            val postType = when {
                slides.isEmpty() -> PostType.PHOTO
                slides.any { it.isVideo } -> PostType.CAROUSEL
                else -> PostType.PHOTO
            }
            return VideoInfo(
                url = root.string("webpage_url") ?: fallbackUrl,
                id = root.string("id") ?: "",
                title = rootTitle,
                channel = channel,
                thumbnailUrl = slides.firstOrNull()?.thumbnailUrl ?: rootThumb,
                durationSeconds = slides.firstOrNull { it.isVideo }?.durationSeconds,
                isPlaylist = false,
                entries = emptyList(),
                sizes = emptyMap(),
                postType = postType,
                slides = slides
            )
        }

        val slide = parseSlide(root, 1)
        val hasVideo = hasVideoFormats(root)
        return VideoInfo(
            url = root.string("webpage_url") ?: fallbackUrl,
            id = root.string("id") ?: "",
            title = rootTitle,
            channel = channel,
            thumbnailUrl = slide?.thumbnailUrl ?: rootThumb,
            durationSeconds = root.long("duration"),
            isPlaylist = false,
            entries = emptyList(),
            sizes = if (hasVideo) parseSizes(root) else emptyMap(),
            postType = if (hasVideo) PostType.VIDEO else PostType.PHOTO,
            slides = listOfNotNull(slide)
        )
    }

    private fun parseSlide(obj: JsonObject, index: Int): MediaSlide? {
        val id = obj.string("id") ?: ""
        val image = bestImage(obj) ?: obj.string("thumbnail")
        val isVideo = hasVideoFormats(obj)
        if (!isVideo && image.isNullOrBlank()) return null
        val best = bestThumbnail(obj)
        return MediaSlide(
            index = index,
            id = id.ifBlank { "slide$index" },
            title = obj.string("title"),
            thumbnailUrl = image,
            imageUrl = image,
            isVideo = isVideo,
            durationSeconds = obj.long("duration"),
            width = best?.first,
            height = best?.second
        )
    }

    private fun hasVideoFormats(obj: JsonObject): Boolean {
        val formats = obj["formats"] as? JsonArray ?: return false
        return formats.any { element ->
            val format = element as? JsonObject ?: return@any false
            val vcodec = format.string("vcodec")
            val url = format.string("url")
            (url != null) && (vcodec == null || vcodec != "none")
        }
    }

    private fun bestThumbnail(obj: JsonObject): Pair<Int, Int>? {
        val thumbnails = obj["thumbnails"] as? JsonArray ?: return null
        return thumbnails
            .mapNotNull { it as? JsonObject }
            .mapNotNull { thumb ->
                val url = thumb.string("url") ?: return@mapNotNull null
                val width = thumb.int("width") ?: 0
                val height = thumb.int("height") ?: 0
                Triple(url, width, height)
            }
            .maxByOrNull { (_, width, height) -> width.toLong() * height }
            ?.let { (_, width, height) -> width to height }
    }

    private fun bestImage(obj: JsonObject): String? {
        val thumbnails = obj["thumbnails"] as? JsonArray ?: return null
        return thumbnails
            .mapNotNull { it as? JsonObject }
            .mapNotNull { thumb ->
                val url = thumb.string("url") ?: return@mapNotNull null
                val width = thumb.int("width") ?: 0
                val height = thumb.int("height") ?: 0
                Triple(url, width, height)
            }
            .maxByOrNull { (_, width, height) -> width.toLong() * height }
            ?.first
            ?: thumbnails.mapNotNull { (it as? JsonObject)?.string("url") }.lastOrNull()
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

    /**
     * QuickJS-ng is bundled as libqjs.so. youtubedl-android also adds this option,
     * but passing it explicitly keeps the runtime available for every request.
     */
    private fun addJsRuntime(request: YoutubeDLRequest) {
        val quickJs = File(context.applicationInfo.nativeLibraryDir, "libqjs.so")
        request.addOption("--js-runtimes", "quickjs:${quickJs.absolutePath}")
    }

    private fun isYoutube(url: String): Boolean =
        url.contains("youtube.com") || url.contains("youtu.be")

    private fun isInstagram(url: String): Boolean =
        url.contains("instagram.com") || url.contains("instagr.am")

    private fun isPlaylistUrl(url: String): Boolean =
        url.contains("/playlist?") || url.contains("list=")

    private fun cacheKey(url: String, allowPlaylist: Boolean): String =
        "${url.trim()}|$allowPlaylist"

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
