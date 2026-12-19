package com.seahorsedl.app.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File

/**
 * Reads the real tracks of a finished download with Android's own
 * [MediaExtractor]. No external tool or extra dependency is involved.
 *
 * This is the guard that makes a video download never count as successful unless it
 * contains both a video track and an audio track.
 */
object MediaInspector {

    private const val TAG = "MediaInspector"

    data class Info(
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val width: Int?,
        val height: Int?
    )

    /** Returns null when the file cannot be read at all. */
    fun inspect(file: File): Info? {
        if (!file.exists() || file.length() <= 0L) return null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasVideo = false
            var hasAudio = false
            var width: Int? = null
            var height: Int? = null

            for (index in 0 until extractor.trackCount) {
                val format = runCatching { extractor.getTrackFormat(index) }.getOrNull() ?: continue
                val mime = format.getString(MediaFormat.KEY_MIME)?.lowercase().orEmpty()
                when {
                    mime.startsWith("video/") -> {
                        hasVideo = true
                        if (width == null) {
                            width = format.intOrNull(MediaFormat.KEY_WIDTH)
                            height = format.intOrNull(MediaFormat.KEY_HEIGHT)
                            if (height == null) {
                                height = format.intOrNull("crop-bottom")
                            }
                        }
                    }

                    mime.startsWith("audio/") -> hasAudio = true
                }
            }
            Info(hasVideo, hasAudio, width, height)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to inspect ${file.name}", t)
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun MediaFormat.intOrNull(key: String): Int? =
        runCatching { if (containsKey(key)) getInteger(key) else null }.getOrNull()
}
