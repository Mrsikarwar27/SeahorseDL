package com.seahorsedl.app.data.model

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean get() = this == QUEUED || this == DOWNLOADING
    val isFinished: Boolean get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

data class DownloadSwitches(
    val removeSponsorSegments: Boolean = false,
    val embedSubtitles: Boolean = false,
    val saveAudioInfo: Boolean = false,
    val fastConnections: Boolean = false
) {
    companion object {
        val None = DownloadSwitches()
    }
}
