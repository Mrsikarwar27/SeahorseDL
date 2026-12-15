package com.seahorsedl.app.engine

import com.seahorsedl.app.data.model.QualityPreset
import com.yausername.youtubedl_android.YoutubeDLRequest

/**
 * Maps quality presets onto yt-dlp arguments.
 *
 * YouTube keeps yt-dlp's own client selection (no player_client pinning) and uses an
 * H.264/AAC-first selector so the merge is a stream copy. Instagram always uses the
 * native downloader with a plain progressive selector; aria2c is never used there.
 */
object PresetMapper {

    private const val YOUTUBE_MAX =
        "bv*[vcodec^=avc1][height<=1080]+ba[acodec^=mp4a]/b[ext=mp4]/bv*+ba/b"
    private const val YOUTUBE_720 =
        "bv*[vcodec^=avc1][height<=720]+ba[acodec^=mp4a]/b[height<=720][ext=mp4]/bv*[height<=720]+ba/b[height<=720]"
    private const val YOUTUBE_480 =
        "bv*[vcodec^=avc1][height<=480]+ba[acodec^=mp4a]/b[height<=480][ext=mp4]/bv*[height<=480]+ba/b[height<=480]"
    private const val INSTAGRAM_VIDEO = "best[ext=mp4]/best"

    fun applyPreset(
        request: YoutubeDLRequest,
        preset: QualityPreset,
        platform: UrlValidator.Platform
    ) {
        if (preset == QualityPreset.PHOTO) return

        if (platform == UrlValidator.Platform.INSTAGRAM) {
            // Instagram does not post-process well with fragmented downloads. Native
            // downloader + progressive MP4 is the reliable path.
            request.addOption("-f", INSTAGRAM_VIDEO)
            request.addOption("--merge-output-format", "mp4")
            return
        }

        when (preset) {
            QualityPreset.VIDEO_MAX -> {
                request.addOption("-f", YOUTUBE_MAX)
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.VIDEO_720 -> {
                request.addOption("-f", YOUTUBE_720)
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.VIDEO_480 -> {
                request.addOption("-f", YOUTUBE_480)
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.AUDIO_M4A -> {
                // No conversion when the source already has an m4a audio stream.
                request.addOption("-f", "ba[ext=m4a]/ba")
            }

            QualityPreset.AUDIO_MP3 -> {
                request.addOption("-x")
                request.addOption("--audio-format", "mp3")
                request.addOption("--audio-quality", "0")
            }

            QualityPreset.PHOTO -> Unit
        }
    }

    /**
     * Connection tuning shared by every download. Values are deliberately finite;
     * `--retries infinite` is never used.
     */
    fun applyBaseDownloadOptions(
        request: YoutubeDLRequest,
        outputTemplate: String,
        platform: UrlValidator.Platform
    ) {
        request.addOption("-o", outputTemplate)
        request.addOption("--no-mtime")
        request.addOption("--newline")
        request.addOption("--no-warnings")
        request.addOption("--no-cache-dir")
        request.addOption("--buffer-size", "64K")
        request.addOption("--continue")
        request.addOption("--part")
        request.addOption("--retries", "20")
        request.addOption("--fragment-retries", "20")
        request.addOption("--extractor-retries", "3")
        request.addOption("--socket-timeout", "20")
        request.addOption("--throttled-rate", "100K")
        request.addOption("--retry-sleep", "http:exp=1:30")

        request.addOption("-N", "4")
    }

    /**
     * aria2c is only used for YouTube after throttling is detected. The bundled
     * binary is libaria2c.so in the native library directory.
     */
    fun applyAria2c(request: YoutubeDLRequest, connections: Int, aria2cPath: String) {
        request.addOption("--downloader", aria2cPath)
        request.addOption("--downloader-args", "aria2c:-x $connections -s $connections -k 1M")
    }

    fun mimeTypeFor(preset: QualityPreset): String = when (preset) {
        QualityPreset.VIDEO_MAX, QualityPreset.VIDEO_720, QualityPreset.VIDEO_480 -> "video/mp4"
        QualityPreset.AUDIO_M4A -> "audio/mp4"
        QualityPreset.AUDIO_MP3 -> "audio/mpeg"
        QualityPreset.PHOTO -> "image/jpeg"
    }

    fun extensionFor(preset: QualityPreset): String = when (preset) {
        QualityPreset.VIDEO_MAX, QualityPreset.VIDEO_720, QualityPreset.VIDEO_480 -> "mp4"
        QualityPreset.AUDIO_M4A -> "m4a"
        QualityPreset.AUDIO_MP3 -> "mp3"
        QualityPreset.PHOTO -> "jpg"
    }
}
