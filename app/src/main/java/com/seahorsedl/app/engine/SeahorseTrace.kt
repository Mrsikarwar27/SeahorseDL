package com.seahorsedl.app.engine

import android.os.SystemClock
import android.util.Log

/**
 * Lightweight timing marks for the instant sheet flow. All times are milliseconds
 * since the first mark for the current link, based on elapsedRealtimeNanos.
 */
object SeahorseTrace {
    private const val TAG = "SeahorseTiming"
    private var baseNanos = 0L
    private val marks = mutableMapOf<String, Long>()

    @Synchronized
    fun reset() {
        baseNanos = SystemClock.elapsedRealtimeNanos()
        marks.clear()
    }

    @Synchronized
    fun mark(event: String, detail: String = "") {
        if (baseNanos == 0L) baseNanos = SystemClock.elapsedRealtimeNanos()
        val now = SystemClock.elapsedRealtimeNanos()
        val ms = (now - baseNanos) / 1_000_000.0
        marks[event] = now
        if (detail.isBlank()) {
            Log.i(TAG, "$event at ${"%.1f".format(ms)} ms")
        } else {
            Log.i(TAG, "$event at ${"%.1f".format(ms)} ms ($detail)")
        }
    }

    @Synchronized
    fun logVersion(label: String, nanos: Long) {
        Log.i(TAG, "version_$label ${"%.1f".format(nanos / 1_000_000.0)} ms")
    }
}
