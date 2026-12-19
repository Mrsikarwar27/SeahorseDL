package com.seahorsedl.app.engine

import android.content.Context
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Initialises youtubedl-android (python + yt-dlp + ffmpeg) on a background
 * thread. The engine is unusable until [awaitReadyBlocking] returns, so every engine
 * entry point waits on the latch first.
 */
object EngineBootstrap {

    private const val TAG = "EngineBootstrap"
    private const val INIT_TIMEOUT_SECONDS = 180L
    private const val PREFS_NAME = "engine_bootstrap"
    private const val KEY_BUNDLED_VERSION = "bundled_engine_version"
    const val BUNDLED_ENGINE_VERSION = "2026.12.12"

    private val latch = CountDownLatch(1)
    private val started = AtomicBoolean(false)

    @Volatile
    private var failure: Throwable? = null

    fun warmUp(context: Context, scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        scope.launch {
            try {
                seedBundledEngine(appContext)
                YoutubeDL.init(appContext)
                FFmpeg.init(appContext)
                ensureFfmpegRuntime(appContext)
                Log.i(TAG, "yt-dlp engine ready: ${YoutubeDL.version(appContext)}")
            } catch (t: Throwable) {
                failure = t
                Log.e(TAG, "Failed to initialise yt-dlp engine", t)
            } finally {
                latch.countDown()
            }
        }
    }

    /**
     * The bundled yt-dlp is newer than the library's default build. On the first run
     * after an app update, drop the engine copied by an older build so [YoutubeDL.init]
     * installs the current bundled binary instead of keeping the stale one.
     */
    private fun seedBundledEngine(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val installed = prefs.getString(KEY_BUNDLED_VERSION, null)
        if (installed == BUNDLED_ENGINE_VERSION) return

        val baseDir = File(context.noBackupFilesDir, YoutubeDL.baseName)
        val ytdlpDir = File(baseDir, YoutubeDL.ytdlpDirName)
        runCatching { ytdlpDir.deleteRecursively() }
            .onFailure { Log.w(TAG, "Unable to remove stale bundled engine", it) }

        prefs.edit().putString(KEY_BUNDLED_VERSION, BUNDLED_ENGINE_VERSION).apply()
    }

    /**
     * The bundled FFmpeg binary is dynamically linked and needs libc++_shared.so,
     * which the FFmpeg package does not ship. The Python package does ship a copy
     * under curl_cffi.libs. Place it on the library's LD_LIBRARY_PATH so yt-dlp can
     * actually merge video and audio instead of treating FFmpeg as missing.
     */
    private fun ensureFfmpegRuntime(context: Context) {
        val pythonLibDir = File(
            context.noBackupFilesDir,
            "${YoutubeDL.baseName}/packages/python/usr/lib"
        )
        val target = File(pythonLibDir, "libc++_shared.so")
        if (target.exists() || !pythonLibDir.isDirectory) return
        val source = pythonLibDir.walkTopDown()
            .firstOrNull { it.isFile && it.name.startsWith("libc++_shared") }
            ?: return
        runCatching { source.copyTo(target, overwrite = false) }
            .onFailure { Log.w(TAG, "Unable to provide libc++_shared for FFmpeg", it) }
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
