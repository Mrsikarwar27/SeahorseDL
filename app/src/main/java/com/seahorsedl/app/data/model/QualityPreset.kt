package com.seahorsedl.app.data.model

/**
 * The five fixed download quality presets supported by SeahorseDL.
 * There is no free-form format selection anywhere in the app.
 */
enum class MediaKind {
    VIDEO,
    AUDIO
}

enum class QualityPreset(
    val key: String,
    val title: String,
    val shortLabel: String,
    val mediaKind: MediaKind
) {
    VIDEO_MAX("video_max", "Video · Maximum", "Maximum", MediaKind.VIDEO),
    VIDEO_720("video_720", "Video · 720p", "720p", MediaKind.VIDEO),
    VIDEO_480("video_480", "Video · 480p", "480p", MediaKind.VIDEO),
    AUDIO_M4A("audio_m4a", "Audio · M4A", "M4A", MediaKind.AUDIO),
    AUDIO_MP3("audio_mp3", "Audio · MP3", "MP3", MediaKind.AUDIO);

    val isVideo: Boolean get() = mediaKind == MediaKind.VIDEO

    val sectionLabel: String get() = if (isVideo) "Video" else "Audio"

    companion object {
        fun fromKey(key: String?): QualityPreset =
            entries.firstOrNull { it.key == key } ?: VIDEO_720

        val videoPresets: List<QualityPreset> = entries.filter { it.isVideo }
        val audioPresets: List<QualityPreset> = entries.filter { !it.isVideo }
    }
}
