package com.seahorsedl.app.data.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

private const val KILO = 1024.0
private const val MEGA = KILO * 1024.0
private const val GIGA = MEGA * 1024.0

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return "-"
    return when {
        bytes >= GIGA -> String.format(Locale.US, "%.2f GB", bytes / GIGA)
        bytes >= MEGA -> String.format(Locale.US, "%.1f MB", bytes / MEGA)
        bytes >= KILO -> String.format(Locale.US, "%.0f KB", bytes / KILO)
        else -> "$bytes B"
    }
}

fun formatSizeEstimate(estimate: SizeEstimate?): String {
    if (estimate?.isKnown != true) return "Size unknown"
    val prefix = if (estimate.approximate) "~" else ""
    return prefix + formatBytes(estimate.bytes)
}

fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return "0 MB/s"
    val mb = bytesPerSecond / MEGA
    return if (mb >= 10.0) {
        String.format(Locale.US, "%.1f MB/s", mb)
    } else {
        String.format(Locale.US, "%.2f MB/s", mb)
    }
}

fun formatDuration(seconds: Long?): String {
    if (seconds == null || seconds <= 0L) return "-"
    val total = seconds
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, secs)
    }
}

fun formatEta(seconds: Long): String {
    if (seconds <= 0L) return "-"
    val minutes = (seconds / 60.0).roundToLong()
    return when {
        seconds < 60L -> "${seconds}s"
        minutes < 60L -> "${minutes}m"
        else -> "${minutes / 60}h ${minutes % 60}m"
    }
}

fun formatDate(epochMillis: Long): String {
    val formatter = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault())
    return formatter.format(Date(epochMillis))
}

fun formatCount(count: Int, singular: String, plural: String = "${singular}s"): String =
    if (count == 1) "1 $singular" else "$count $plural"

/** Compact size for live progress, for example "60 MB" or "1.2 GB". */
fun formatSizeShort(bytes: Long): String {
    if (bytes < 0L) return "0 B"
    return when {
        bytes >= GIGA -> {
            val gb = bytes / GIGA
            if (gb == gb.toLong().toDouble()) String.format(Locale.US, "%.0f GB", gb)
            else String.format(Locale.US, "%.1f GB", gb)
        }
        bytes >= MEGA -> String.format(Locale.US, "%.0f MB", bytes / MEGA)
        bytes >= KILO -> String.format(Locale.US, "%.0f KB", bytes / KILO)
        else -> "$bytes B"
    }
}

/** One line with percentage, size, speed and ETA for the card and the notification. */
fun progressSummary(p: DownloadProgress): String {
    if (p.preparing) return "Preparing download"
    if (p.finalizing) return "Finalizing"
    if (p.done) return "Done"
    val percent = (p.percent * 100f).toInt().coerceIn(0, 99)
    val parts = mutableListOf<String>()
    parts += "$percent%"
    if (p.totalKnown) {
        val total = p.totalBytes ?: 0L
        val downloaded = p.downloadedBytes ?: (p.percent * total).toLong()
        val sizeText = "${formatSizeShort(downloaded)} of " +
            (if (p.totalApproximate) "~" else "") + formatSizeShort(total)
        parts += sizeText
        parts += formatSpeed(p.speedBps)
        val eta = p.etaSec
        parts += if (p.percent > 0.01f && eta != null && eta > 0L) {
            "ETA ${formatEta(eta)}"
        } else {
            "ETA calculating"
        }
    } else {
        p.downloadedBytes?.takeIf { it > 0L }?.let { parts += formatSizeShort(it) }
        if (p.speedBps > 0L) parts += formatSpeed(p.speedBps)
    }
    return parts.joinToString(" · ")
}
