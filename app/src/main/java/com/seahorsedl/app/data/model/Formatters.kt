package com.seahorsedl.app.data.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

private const val KILO = 1024.0
private const val MEGA = KILO * 1024.0
private const val GIGA = MEGA * 1024.0

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return "—"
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
    if (bytesPerSecond <= 0L) return "—"
    val mb = bytesPerSecond / MEGA
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB/s", mb)
    } else {
        String.format(Locale.US, "%.0f KB/s", bytesPerSecond / KILO)
    }
}

fun formatDuration(seconds: Long?): String {
    if (seconds == null || seconds <= 0L) return "—"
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
    if (seconds <= 0L) return "—"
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
