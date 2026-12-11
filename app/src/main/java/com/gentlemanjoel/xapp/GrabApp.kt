package com.gentlemanjoel.xapp

import android.app.Application
import android.os.Build

class GrabApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DLog.init(this)
        DLog.i("App start v${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            DLog.e("CRASH on thread ${t.name}", e)
            prev?.uncaughtException(t, e)
        }
    }
}

/** Tracks whether one of GrabTrim's own screens is on top, so the buffer can skip them. */
object AppState {
    @Volatile private var resumed = 0
    val inFront: Boolean get() = resumed > 0
    fun onResume() { resumed++ }
    fun onPause() { if (resumed > 0) resumed-- }
}
