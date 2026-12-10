package com.seahorsedl.app

import android.app.Application
import android.util.Log
import com.seahorsedl.app.engine.EngineBootstrap
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class SeahorseApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "SeahorseDL starting")
        // yt-dlp + ffmpeg + aria2c are extracted on a worker thread so the first frame
        // is not blocked; every engine call waits for this latch.
        EngineBootstrap.warmUp(this)
    }

    private companion object {
        const val TAG = "SeahorseApp"
    }
}
