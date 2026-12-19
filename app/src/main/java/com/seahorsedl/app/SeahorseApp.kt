package com.seahorsedl.app

import android.app.Application
import android.util.Log
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.di.ApplicationScope
import com.seahorsedl.app.engine.EngineBootstrap
import com.seahorsedl.app.engine.YtDlpEngine
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class SeahorseApp : Application() {

    @Inject
    lateinit var engine: YtDlpEngine

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "SeahorseDL starting")

        // [ApplicationScope] is backed by Dispatchers.IO. yt-dlp and ffmpeg are
        // extracted off the main thread and the first frame is never blocked.
        EngineBootstrap.warmUp(this, applicationScope)

        applicationScope.launch {
            runCatching { EngineBootstrap.awaitReadyBlocking() }
                .onFailure { Log.w(TAG, "Engine not ready for the automatic update check", it) }
                .onSuccess {
                    maybeAutoUpdateEngine()
                }
        }
    }

    /**
     * Checks for a newer yt-dlp build at most once every 24 hours. Failures are
     * intentionally silent: the bundled engine remains fully usable offline.
     */
    private suspend fun maybeAutoUpdateEngine() {
        val settings = runCatching { settingsRepository.current() }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        val lastCheck = settings.lastEngineUpdateCheck
        if (lastCheck > 0L && now - lastCheck < AUTO_UPDATE_INTERVAL_MILLIS) return
        // Never replace the engine while a download process is running.
        if (engine.isBusy()) return

        runCatching { engine.updateEngine(settings.engineChannel) }
            .onSuccess { version -> Log.i(TAG, "Engine auto-updated to $version") }
            .onFailure { error -> Log.w(TAG, "Automatic engine update check failed", error) }

        runCatching { settingsRepository.setLastEngineUpdateCheck(now) }
    }

    private companion object {
        const val TAG = "SeahorseApp"
        const val AUTO_UPDATE_INTERVAL_MILLIS = 24L * 60L * 60L * 1000L
    }
}
