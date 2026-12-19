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

    // Highest resolution first, then prefer avc1 video and m4a audio. The merge is a
    // stream copy, so when avc1 is missing at 4K the vp9/av01 stream is still used.
    private const val VIDEO_SORT = "res,vcodec:avc1,acodec:mp4a"
    private const val INSTAGRAM_VIDEO = "best[ext=mp4]/best"

    /**
     * Best video at or below the requested height plus the best audio track, with a
     * progressive fallback. There is deliberately no video-only branch: a video
     * download must always contain both a video and an audio stream.
     */
    private fun videoSelector(height: Int?): String =
        if (height == null) {
            "bv*+ba/b"
        } else {
            "bv*[height<=$height]+ba/b[height<=$height]"
        }

    /** Progressive-only selector used for the single corrective retry. */
    private fun progressiveSelector(height: Int?): String =
        if (height == null) "b" else "b[height<=$height]/b"

    fun applyPreset(
        request: YoutubeDLRequest,
        preset: QualityPreset,
        platform: UrlValidator.Platform,
        forceProgressive: Boolean = false
    ) {
        if (preset == QualityPreset.PHOTO) return

        if (platform == UrlValidator.Platform.INSTAGRAM) {
            // Instagram does not post-process well with fragmented downloads. Native
            // downloader + progressive MP4 is the reliable path.
            when {
                preset.isVideo -> {
                    request.addOption("-f", INSTAGRAM_VIDEO)
                    request.addOption("--merge-output-format", "mp4")
                }

                preset == QualityPreset.AUDIO_M4A -> {
                    request.addOption("-f", INSTAGRAM_VIDEO)
                    request.addOption("-x")
                    request.addOption("--audio-format", "m4a")
                }

                preset == QualityPreset.AUDIO_MP3 -> {
                    request.addOption("-f", INSTAGRAM_VIDEO)
                    request.addOption("-x")
                    request.addOption("--audio-format", "mp3")
                    request.addOption("--audio-quality", "0")
                }
            }
            return
        }

        when {
            preset.isVideo -> {
                request.addOption(
                    "-f",
                    if (forceProgressive) progressiveSelector(preset.height) else videoSelector(preset.height)
                )
                if (!forceProgressive) {
                    request.addOption("-S", VIDEO_SORT)
                }
                request.addOption("--merge-output-format", "mp4/mkv")
            }

            preset == QualityPreset.AUDIO_M4A -> {
                // Prefer a native m4a stream. Anything else is remuxed/converted so the
                // saved file really is an M4A, never a leftover webm/opus file.
                request.addOption("-f", "ba[ext=m4a]/ba")
                request.addOption("-x")
                request.addOption("--audio-format", "m4a")
                request.addOption("--audio-quality", "0")
            }

            preset == QualityPreset.AUDIO_MP3 -> {
                request.addOption("-x")
                request.addOption("--audio-format", "mp3")
                request.addOption("--audio-quality", "0")
            }

            else -> Unit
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

    fun mimeTypeFor(preset: QualityPreset): String = when {
        preset.isVideo -> "video/mp4"
        preset == QualityPreset.AUDIO_M4A -> "audio/mp4"
        preset == QualityPreset.AUDIO_MP3 -> "audio/mpeg"
        else -> "image/jpeg"
    }

    fun extensionFor(preset: QualityPreset): String = when {
        preset.isVideo -> "mp4"
        preset == QualityPreset.AUDIO_M4A -> "m4a"
        preset == QualityPreset.AUDIO_MP3 -> "mp3"
        else -> "jpg"
    }
}
