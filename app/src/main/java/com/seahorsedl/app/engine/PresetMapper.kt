package com.seahorsedl.app.engine

import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.QualityPreset
import com.yausername.youtubedl_android.YoutubeDLRequest

/**
 * Maps the five quality presets and the four switches onto yt-dlp arguments.
 */
object PresetMapper {

    fun applyPreset(request: YoutubeDLRequest, preset: QualityPreset) {
        when (preset) {
            QualityPreset.VIDEO_MAX -> {
                request.addOption("-f", "bv*+ba/b")
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.VIDEO_720 -> {
                request.addOption("-f", "bv*[height<=720]+ba/b[height<=720]/b[height<=720]")
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.VIDEO_480 -> {
                request.addOption("-f", "bv*[height<=480]+ba/b[height<=480]/b[height<=480]")
                request.addOption("--merge-output-format", "mp4")
            }

            QualityPreset.AUDIO_M4A -> {
                request.addOption("-x")
                request.addOption("--audio-format", "m4a")
                request.addOption("--audio-quality", "0")
            }

            QualityPreset.AUDIO_MP3 -> {
                request.addOption("-x")
                request.addOption("--audio-format", "mp3")
                request.addOption("--audio-quality", "0")
            }
        }
    }

    fun applySwitches(
        request: YoutubeDLRequest,
        switches: DownloadSwitches,
        useAria2: Boolean
    ) {
        if (switches.removeSponsorSegments) {
            request.addOption("--sponsorblock-remove", "sponsor,selfpromo,interaction")
        }
        if (switches.embedSubtitles) {
            request.addOption("--write-subs")
            request.addOption("--write-auto-subs")
            request.addOption("--sub-langs", "en.*,hi")
            request.addOption("--embed-subs")
        }
        if (switches.saveAudioInfo) {
            request.addOption("--embed-metadata")
            request.addOption("--embed-thumbnail")
        }
        if (switches.fastConnections) {
            if (useAria2) {
                request.addOption("--downloader", "aria2c")
                request.addOption("--downloader-args", "aria2c:-x 8 -s 8 -k 1M")
            } else {
                request.addOption("-N", "8")
            }
        }
    }

    /** Always-on flags shared by every download. */
    fun applyBaseDownloadOptions(
        request: YoutubeDLRequest,
        outputTemplate: String,
        singleVideo: Boolean
    ) {
        request.addOption("-o", outputTemplate)
        if (singleVideo) {
            request.addOption("--no-playlist")
        }
        request.addOption("--continue")
        request.addOption("--no-mtime")
        request.addOption("--newline")
        request.addOption("--no-warnings")
        request.addOption("--no-cache-dir")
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
