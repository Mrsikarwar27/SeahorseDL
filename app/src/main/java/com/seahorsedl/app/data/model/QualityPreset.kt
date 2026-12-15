package com.seahorsedl.app.data.model

/**
 * Download media kinds. PHOTO is used internally by Instagram photo/carousel
 * slides and never appears as a user-selectable quality option.
 */
enum class MediaKind {
    VIDEO,
    AUDIO,
    IMAGE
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
    AUDIO_MP3("audio_mp3", "Audio · MP3", "MP3", MediaKind.AUDIO),
    PHOTO("photo", "Photo", "Photo", MediaKind.IMAGE);

    val isVideo: Boolean get() = mediaKind == MediaKind.VIDEO
    val isAudio: Boolean get() = mediaKind == MediaKind.AUDIO
    val isImage: Boolean get() = mediaKind == MediaKind.IMAGE

    val sectionLabel: String get() = if (isVideo) "Video" else "Audio"

    companion object {
        fun fromKey(key: String?): QualityPreset =
            entries.firstOrNull { it.key == key } ?: VIDEO_720

        val videoPresets: List<QualityPreset> = entries.filter { it.isVideo }
        val audioPresets: List<QualityPreset> = entries.filter { it.isAudio }
    }
}
