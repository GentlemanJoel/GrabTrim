package com.gentlemanjoel.xapp

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity

/**
 * Invisible screen that shows Android's capture prompt (entire screen or one app),
 * then starts the capture service.
 */
class CaptureConsentActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        TempOverlay.show(applicationContext)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        DLog.i("Asking for screen capture consent")
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ)
        } catch (e: Exception) {
            DLog.e("Could not show the capture prompt", e)
            TempOverlay.remove()
            finish()
        }
    }

    // The old result callback is used on purpose: Android delivers it right away even when
    // a single app was picked and that app is now in front of this screen.
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ) return
        if (resultCode == RESULT_OK && data != null) {
            DLog.i("Capture consent granted")
            try {
                startForegroundService(
                    Intent(this, CaptureService::class.java)
                        .setAction(CaptureService.ACTION_START)
                        .putExtra(CaptureService.EXTRA_CODE, resultCode)
                        .putExtra(CaptureService.EXTRA_DATA, data)
                )
            } catch (e: Exception) {
                DLog.e("Could not start the capture service", e)
                TempOverlay.remove()
                Toast.makeText(applicationContext, "GrabTrim could not start. Open the app and tap Start.", Toast.LENGTH_LONG).show()
            }
        } else {
            DLog.i("Capture consent cancelled")
            TempOverlay.remove()
        }
        finish()
    }

    private companion object {
        const val REQ = 4207
    }
}

/**
 * Small dot shown while the capture prompt is open. A visible overlay lets Android start
 * the capture service even when the picked app is already in front.
 */
object TempOverlay {
    private var view: View? = null
    private var wm: WindowManager? = null
    private val handler = Handler(Looper.getMainLooper())

    fun show(app: Context) {
        if (view != null || !Settings.canDrawOverlays(app)) return
        try {
            val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            val wctx = app.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val w = wctx.getSystemService(WindowManager::class.java)
            val d = wctx.resources.displayMetrics.density
            val size = (56 * d).toInt()
            val b = w.currentWindowMetrics.bounds
            val lp = WindowManager.LayoutParams(
                size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                fitInsetsTypes = 0
                alpha = 0.8f
                x = b.right - size - (8 * d).toInt()
                y = b.top + b.height() / 3
            }
            val v = DotView(wctx, d)
            w.addView(v, lp)
            view = v
            wm = w
            handler.postDelayed({ remove() }, 120_000L)
        } catch (e: Exception) {
            DLog.e("Temporary overlay failed", e)
        }
    }

    fun remove() {
        handler.removeCallbacksAndMessages(null)
        val v = view ?: return
        try { wm?.removeView(v) } catch (_: Exception) {}
        view = null
        wm = null
    }
}
