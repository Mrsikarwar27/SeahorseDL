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
    val mediaKind: MediaKind,
    val height: Int? = null
) {
    VIDEO_MAX("video_max", "Video · Maximum", "Maximum", MediaKind.VIDEO),
    VIDEO_2160("video_2160", "Video · 4K (2160p)", "4K (2160p)", MediaKind.VIDEO, 2160),
    VIDEO_1440("video_1440", "Video · 1440p", "1440p", MediaKind.VIDEO, 1440),
    VIDEO_1080("video_1080", "Video · 1080p", "1080p", MediaKind.VIDEO, 1080),
    VIDEO_720("video_720", "Video · 720p", "720p", MediaKind.VIDEO, 720),
    VIDEO_480("video_480", "Video · 480p", "480p", MediaKind.VIDEO, 480),
    VIDEO_360("video_360", "Video · 360p", "360p", MediaKind.VIDEO, 360),
    VIDEO_240("video_240", "Video · 240p", "240p", MediaKind.VIDEO, 240),
    VIDEO_144("video_144", "Video · 144p", "144p", MediaKind.VIDEO, 144),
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

        val fixedVideoPresets: List<QualityPreset> = listOf(
            VIDEO_2160, VIDEO_1440, VIDEO_1080, VIDEO_720, VIDEO_480, VIDEO_360
        )
        val selectablePresets: List<QualityPreset> =
            listOf(VIDEO_MAX) + fixedVideoPresets + listOf(AUDIO_M4A, AUDIO_MP3)
        val videoPresets: List<QualityPreset> = entries.filter { it.isVideo }
        val audioPresets: List<QualityPreset> = entries.filter { it.isAudio }

        /**
         * Maps a real decoded video height to the closest displayed preset. Used for
         * history, cards and notifications so they show the quality that was actually
         * downloaded rather than the one that was requested.
         */
        fun forHeight(height: Int?): QualityPreset? {
            if (height == null || height <= 0) return null
            return (fixedVideoPresets + VIDEO_240 + VIDEO_144)
                .firstOrNull { height >= it.height!! * 9 / 10 }
                ?: VIDEO_144
        }

        /** Short label for a real video height, for example "1080p". */
        fun labelForHeight(height: Int?): String? {
            if (height == null || height <= 0) return null
            return when {
                height >= 2160 -> "4K"
                height >= 1440 -> "1440p"
                height >= 1080 -> "1080p"
                height >= 720 -> "720p"
                height >= 480 -> "480p"
                height >= 360 -> "360p"
                else -> "${height}p"
            }
        }
    }
}
