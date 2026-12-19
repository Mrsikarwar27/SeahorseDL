package com.seahorsedl.app.data.repository

import android.os.SystemClock
import com.seahorsedl.app.data.model.DownloadProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

/** Parses a yt-dlp progress line, for example "[download] 45.3% of 60.00MiB at 2.50MiB/s ETA 00:12". */
object ProgressLineParser {
    data class Parsed(
        val percent: Float,
        val totalBytes: Long?,
        val totalApproximate: Boolean,
        val speedBps: Long?,
        val etaSec: Long?
    )

    private val regex = Regex(
        """(\d+(?:\.\d+)?)%\s+of\s+(~?)\s*([\d.]+)\s*([KMGTP]?i?B)\b""" +
            """(?:.*?at\s+(?:~?)\s*([\d.]+)\s*([KMGTP]?i?B)/s)?""" +
            """(?:.*?ETA\s+(\d+):(\d{2})(?::(\d{2}))?)?"""
    )

    fun parse(rawLine: String): Parsed? {
        val match = regex.find(rawLine) ?: return null
        val groups = match.groupValues
        val percent = groups[1].toFloatOrNull()?.coerceIn(0f, 100f) ?: return null
        val totalBytes = groups[3].toDoubleOrNull()?.let { it * multiplier(groups[4]) }?.toLong()
        val speedBps = groups[5].toDoubleOrNull()?.let { it * multiplier(groups[6]) }?.toLong()
        val etaSec = parseEta(groups[7], groups[8], groups[9])
        return Parsed(
            percent = percent,
            totalBytes = totalBytes?.takeIf { it > 0L },
            totalApproximate = groups[2] == "~",
            speedBps = speedBps?.takeIf { it > 0L },
            etaSec = etaSec
        )
    }

    private fun parseEta(h: String, m: String, s: String): Long? {
        if (h.isEmpty() || m.isEmpty()) return null
        return if (s.isEmpty()) {
            h.toLong() * 60L + m.toLong()
        } else {
            h.toLong() * 3600L + m.toLong() * 60L + s.toLong()
        }
    }

    private fun multiplier(unit: String): Double = when (unit.lowercase()) {
        "kb", "kib" -> 1024.0
        "mb", "mib" -> 1024.0 * 1024.0
        "gb", "gib" -> 1024.0 * 1024.0 * 1024.0
        "tb", "tib" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
        else -> 1.0
    }
}

/**
 * Single in-memory progress store for all downloads. It publishes at most every
 * 500 ms, smooths speed (0.3 new + 0.7 old) and tracks merged streams separately.
 */
@Singleton
class DownloadProgressRepository @Inject constructor() {

    private data class Stream(val fraction: Float, val totalBytes: Long?)

    private class TaskState(
        var totalFromTask: Long?,
        var totalApproximate: Boolean,
        var preparing: Boolean = true
    ) {
        val streams = mutableListOf<Stream>()
        var lastRawPercent = -1f
        var speed = 0.0
        var lastOverall = 0f
        var lastTickMs = 0L
        var lastBytes: Long? = null
        var lastPublished: DownloadProgress? = null
        var lastPublishMs = 0L
    }

    private val states = ConcurrentHashMap<String, TaskState>()
    private val _progress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val progress: StateFlow<Map<String, DownloadProgress>> = _progress.asStateFlow()

    fun start(taskId: String, totalBytes: Long?, totalApproximate: Boolean = false) {
        states[taskId] = TaskState(totalBytes, totalApproximate, preparing = true)
        publish(
            taskId,
            DownloadProgress(
                totalBytes = totalBytes,
                totalApproximate = totalApproximate,
                preparing = true
            ),
            force = true
        )
    }

    fun onProgress(taskId: String, fraction: Float, etaSeconds: Long, rawLine: String) {
        val state = states[taskId] ?: return
        val parsed = ProgressLineParser.parse(rawLine)
        if (parsed != null || fraction > 0f) {
            state.preparing = false
        }
        val rawPercent = (parsed?.percent ?: (fraction * 100f)).coerceIn(0f, 100f)
        val rawFraction = rawPercent / 100f

        // A drop of more than 5 points means a new stream (video then audio).
        if (state.streams.isEmpty() || rawPercent < state.lastRawPercent - 5f) {
            state.streams.add(Stream(rawFraction, parsed?.totalBytes))
        } else {
            val last = state.streams.last()
            state.streams[state.streams.lastIndex] = Stream(
                fraction = max(last.fraction, rawFraction),
                totalBytes = parsed?.totalBytes ?: last.totalBytes
            )
        }
        state.lastRawPercent = rawPercent

        if (state.streams.size == 1 && parsed?.totalBytes != null) {
            state.totalFromTask = parsed.totalBytes
            state.totalApproximate = parsed.totalApproximate
        }

        val streamTotals = state.streams.map { it.totalBytes }
        val allSizesKnown = streamTotals.all { it != null && it > 0L }
        val totalBytes: Long? = when {
            state.streams.size > 1 -> if (allSizesKnown) streamTotals.sumOf { it!! } else null
            else -> state.totalFromTask
        }

        val computed = if (state.streams.size == 1) {
            state.streams[0].fraction
        } else if (allSizesKnown) {
            val sum = streamTotals.sumOf { it!! }.toDouble()
            state.streams.indices.sumOf { (state.streams[it].fraction * streamTotals[it]!! / sum) }.toFloat()
        } else {
            state.streams.map { it.fraction }.average().toFloat()
        }
        var overall = max(state.lastOverall, computed.coerceIn(0f, 1f))
        state.lastOverall = overall

        val now = SystemClock.elapsedRealtime()
        val downloaded = totalBytes?.let { (overall * it).toLong() }
        val instant = parsed?.speedBps?.toDouble() ?: run {
            val previous = state.lastBytes
            val dt = now - state.lastTickMs
            if (previous != null && downloaded != null && dt >= 200L) {
                (downloaded - previous).coerceAtLeast(0L) * 1000.0 / dt
            } else {
                null
            }
        }
        if (instant != null && instant > 0.0) {
            state.speed = if (state.speed <= 0.0) instant else state.speed * 0.7 + instant * 0.3
        }
        state.lastTickMs = now
        state.lastBytes = downloaded

        val mergeLine = rawLine.contains("[Merger]") || rawLine.contains("[Fixup")
        if (mergeLine || overall >= 0.99f) {
            overall = 0.99f
            state.lastOverall = 0.99f
        }
        val finalizing = mergeLine || state.lastOverall >= 0.99f

        val eta = if (totalBytes != null && overall > 0.01f) {
            (parsed?.etaSec ?: etaSeconds.takeIf { it > 0L })?.takeIf { it > 0L }
        } else {
            null
        }

        val model = DownloadProgress(
            percent = overall,
            downloadedBytes = totalBytes?.let { (overall * it).toLong() },
            totalBytes = totalBytes,
            speedBps = state.speed.toLong(),
            etaSec = if (finalizing) null else eta,
            finalizing = finalizing,
            totalApproximate = state.totalApproximate,
            preparing = state.preparing
        )
        val previous = state.lastPublished
        val force = previous == null || previous.preparing != model.preparing ||
            previous.finalizing != model.finalizing || previous.totalBytes != model.totalBytes
        if (force || now - state.lastPublishMs >= UI_THROTTLE_MS) {
            publish(taskId, model, force = true)
            state.lastPublishMs = now
        }
    }

    fun markDone(taskId: String) {
        val state = states[taskId] ?: return
        val total = state.lastPublished?.totalBytes
        publish(
            taskId,
            DownloadProgress(
                percent = 1f,
                downloadedBytes = total,
                totalBytes = total,
                etaSec = 0L,
                finalizing = false,
                totalApproximate = state.totalApproximate
            ),
            force = true
        )
    }

    fun markFinalizing(taskId: String) {
        val state = states[taskId] ?: return
        val last = state.lastPublished ?: return
        publish(taskId, last.copy(percent = 0.99f, etaSec = null, finalizing = true, preparing = false), force = true)
    }

    fun get(taskId: String): DownloadProgress? = _progress.value[taskId]

    fun remove(taskId: String) {
        states.remove(taskId)
        _progress.update { it - taskId }
    }

    private fun publish(taskId: String, value: DownloadProgress, @Suppress("UNUSED_PARAMETER") force: Boolean) {
        states[taskId]?.lastPublished = value
        _progress.update { it + (taskId to value) }
    }

    private companion object {
        const val UI_THROTTLE_MS = 500L
    }
}
