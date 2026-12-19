package com.seahorsedl.app.data.model

/**
 * Live, in-memory progress of one download. Percent is overall progress in 0f..1f.
 * A null [totalBytes] means the total size is unknown (indeterminate).
 */
data class DownloadProgress(
    val percent: Float = 0f,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val speedBps: Long = 0L,
    val etaSec: Long? = null,
    val finalizing: Boolean = false,
    val totalApproximate: Boolean = false,
    val preparing: Boolean = false
) {
    val totalKnown: Boolean get() = totalBytes != null && totalBytes > 0L
    val indeterminate: Boolean get() = preparing || (percent <= 0f && !totalKnown)
    val done: Boolean get() = percent >= 1f && !finalizing
}
