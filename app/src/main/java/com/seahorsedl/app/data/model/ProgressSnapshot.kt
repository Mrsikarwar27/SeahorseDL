package com.seahorsedl.app.data.model

/**
 * Live, in-memory download progress. Persisted only at coarse status changes.
 */
data class ProgressSnapshot(
    val progress: Float,
    val downloadedBytes: Long?,
    val totalBytes: Long?,
    val speedBytesPerSec: Long,
    val etaSeconds: Long
) {
    companion object {
        fun queued(totalBytes: Long?): ProgressSnapshot = ProgressSnapshot(
            progress = 0f,
            downloadedBytes = 0L,
            totalBytes = totalBytes,
            speedBytesPerSec = 0L,
            etaSeconds = 0L
        )
    }
}
