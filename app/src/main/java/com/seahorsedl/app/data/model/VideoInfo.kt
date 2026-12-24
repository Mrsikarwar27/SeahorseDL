package com.seahorsedl.app.data.model

data class SizeEstimate(
    val bytes: Long?,
    val approximate: Boolean
) {
    val isKnown: Boolean get() = bytes != null && bytes > 0L

    companion object {
        val Unknown = SizeEstimate(bytes = null, approximate = true)
    }
}

enum class PostType {
    VIDEO,
    PHOTO,
    CAROUSEL,
    PLAYLIST
}

/**
 * One Instagram carousel slide. Photo slides carry the highest-resolution image
 * URL; video slides carry a poster thumbnail and are downloaded as video.
 */
data class MediaSlide(
    val index: Int,
    val id: String,
    val title: String?,
    val thumbnailUrl: String?,
    val imageUrl: String?,
    val isVideo: Boolean,
    val durationSeconds: Long?,
    val width: Int?,
    val height: Int?,
    val sourceLabel: String? = null,
    val aspectWidth: Int? = null,
    val aspectHeight: Int? = null
)

/**
 * Metadata for a single public video, reel, photo or carousel.
 */
data class VideoInfo(
    val url: String,
    val id: String,
    val title: String,
    val channel: String?,
    val thumbnailUrl: String?,
    val durationSeconds: Long?,
    val isPlaylist: Boolean,
    val entries: List<PlaylistEntry>,
    val sizes: Map<QualityPreset, SizeEstimate>,
    val availableHeights: Set<Int> = emptySet(),
    val postType: PostType = PostType.VIDEO,
    val slides: List<MediaSlide> = emptyList()
) {
    val itemCount: Int get() = if (isPlaylist) entries.size else 1

    val isPhotoPost: Boolean
        get() = postType == PostType.PHOTO || postType == PostType.CAROUSEL

    companion object {
        fun empty(url: String): VideoInfo = VideoInfo(
            url = url,
            id = "",
            title = "",
            channel = null,
            thumbnailUrl = null,
            durationSeconds = null,
            isPlaylist = false,
            entries = emptyList(),
            sizes = emptyMap()
        )
    }
}

data class PlaylistEntry(
    val url: String,
    val id: String,
    val title: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long?,
    val sizes: Map<QualityPreset, SizeEstimate>
) {
    fun sizeFor(preset: QualityPreset): SizeEstimate =
        sizes[preset] ?: SizeEstimate.Unknown
}
