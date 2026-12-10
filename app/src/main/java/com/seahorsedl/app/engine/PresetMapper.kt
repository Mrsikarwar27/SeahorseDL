package com.seahorsedl.app.engine

import com.seahorsedl.app.data.model.QualityPreset
import com.yausername.youtubedl_android.YoutubeDLRequest

/**
 * Maps the five quality presets onto yt-dlp arguments. Connection tuning is fixed
 * internally: no user-facing switches, no external downloader, no sponsor, subtitle
 * or metadata work.
 */
object PresetMapper {

    private const val MAX_VIDEO =
        "bv*[ext=mp4]+ba[ext=m4a]/bv*+ba/b"
    private const val VIDEO_720 =
        "bv*[height<=720][ext=mp4]+ba[ext=m4a]/bv*[height<=720]+ba/b[height<=720]"
    private const val VIDEO_480 =
        "bv*[height<=480][ext=mp4]+ba[ext=m4a]/bv*[height<=480]+ba/b[height<=480]"

    fun applyPreset(
        request: YoutubeDLRequest,
        preset: QualityPreset
    ) {
        when (preset) {
            QualityPreset.VIDEO_MAX -> {
                request.addOption("-f", MAX_VIDEO)
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.VIDEO_720 -> {
                request.addOption("-f", VIDEO_720)
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.VIDEO_480 -> {
                request.addOption("-f", VIDEO_480)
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
        }
    }

    /**
     * Always-on flags shared by every download. YouTube gets the fast multi-fragment
     * path; Instagram deliberately gets no concurrency flags.
     */
    fun applyBaseDownloadOptions(
        request: YoutubeDLRequest,
        outputTemplate: String,
        platform: UrlValidator.Platform
    ) {
        request.addOption("-o", outputTemplate)
        request.addOption("--no-playlist")
        request.addOption("--continue")
        request.addOption("--no-mtime")
        request.addOption("--newline")
        request.addOption("--retries", "10")
        request.addOption("--fragment-retries", "10")
        request.addOption("--socket-timeout", "15")
        request.addOption("--no-warnings")
        request.addOption("--no-cache-dir")

        if (platform == UrlValidator.Platform.YOUTUBE) {
            request.addOption("--concurrent-fragments", "8")
            request.addOption("--http-chunk-size", "10M")
        }
    }

    fun mimeTypeFor(preset: QualityPreset): String = when (preset) {
        QualityPreset.VIDEO_MAX, QualityPreset.VIDEO_720, QualityPreset.VIDEO_480 -> "video/mp4"
        QualityPreset.AUDIO_M4A -> "audio/mp4"
        QualityPreset.AUDIO_MP3 -> "audio/mpeg"
    }

    fun extensionFor(preset: QualityPreset): String = when (preset) {
        QualityPreset.VIDEO_MAX, QualityPreset.VIDEO_720, QualityPreset.VIDEO_480 -> "mp4"
        QualityPreset.AUDIO_M4A -> "m4a"
        QualityPreset.AUDIO_MP3 -> "mp3"
    }
}
