package com.mihubx.app

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.util.Log
import com.mihubx.app.data.AppGraph

class MiHubXApplication : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        com.mihubx.app.data.TorrentPlayback.initialize(this)
        logPreviousProcessExit()
    }

    private fun logPreviousProcessExit() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val activityManager = getSystemService(ACTIVITY_SERVICE) as? ActivityManager ?: return
            val previous = activityManager.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull() ?: return
            // Keep this diagnostic free of URLs, provider payloads, and user credentials.
            Log.i(
                "MiHubXProcess",
                "Previous exit reason=${previous.reason}, status=${previous.status}, " +
                    "importance=${previous.importance}, pss=${previous.pss}KB, rss=${previous.rss}KB, time=${previous.timestamp}",
            )
        }
    }
}
