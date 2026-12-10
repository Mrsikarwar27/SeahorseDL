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

/**
 * Metadata for a single public video or reel.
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
    val sizes: Map<QualityPreset, SizeEstimate>
) {
    val itemCount: Int get() = if (isPlaylist) entries.size else 1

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
