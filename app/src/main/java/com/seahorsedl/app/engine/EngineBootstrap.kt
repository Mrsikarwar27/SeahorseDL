package com.seahorsedl.app.engine

import android.content.Context
import android.util.Log
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Initialises youtubedl-android (python + yt-dlp + ffmpeg + aria2c) on a background
 * thread. The engine is unusable until [awaitReadyBlocking] returns, so every engine
 * entry point waits on the latch first.
 */
object EngineBootstrap {

    private const val TAG = "EngineBootstrap"
    private const val INIT_TIMEOUT_SECONDS = 180L

    private val latch = CountDownLatch(1)
    private val started = AtomicBoolean(false)

    @Volatile
    private var failure: Throwable? = null

    fun warmUp(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        Thread({
            try {
                YoutubeDL.init(appContext)
                FFmpeg.init(appContext)
                Aria2c.init(appContext)
                Log.i(TAG, "yt-dlp engine ready: ${YoutubeDL.version(appContext)}")
            } catch (t: Throwable) {
                failure = t
                Log.e(TAG, "Failed to initialise yt-dlp engine", t)
            } finally {
                latch.countDown()
            }
        }, "seahorse-engine-init").start()
    }

    /**
     * Blocks the calling (background) thread until the engine is ready.
     * Throws [IllegalStateException] when initialisation failed or timed out.
     */
    fun awaitReadyBlocking() {
        if (!started.get()) {
            throw IllegalStateException("Download engine has not been started")
        }
        val ready = try {
            latch.await(INIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Interrupted while initialising the download engine", e)
        }
        if (!ready) {
            throw IllegalStateException("Download engine initialisation timed out")
        }
        failure?.let { throw IllegalStateException("Download engine failed to initialise", it) }
    }

    fun isReady(): Boolean = started.get() && latch.count == 0L && failure == null
}
