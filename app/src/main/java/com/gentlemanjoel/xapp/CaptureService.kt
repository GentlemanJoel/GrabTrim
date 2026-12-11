package com.gentlemanjoel.xapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import java.io.File

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "grabtrim.START"
        const val ACTION_STOP = "grabtrim.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        @Volatile var running = false
        @Volatile var statusLine = ""
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: Recorder? = null
    private var overlay: OverlayController? = null
    private val buffer = ReplayBuffer()
    private var ended = false
    private var startedAt = 0L
    private var ticks = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DLog.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startCapture(intent)
            ACTION_STOP -> shutdown("Stop pressed")
            else -> if (!running) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun buildNote(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("grab", "GrabTrim capture", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, "grab")
            .setContentTitle("GrabTrim is buffering")
            .setContentText("The last 60 seconds are ready to grab")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
    }

    private fun startCapture(intent: Intent) {
        try {
            startForeground(1, buildNote(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: Exception) {
            DLog.e("startForeground failed", e)
            TempOverlay.remove()
            toast("GrabTrim could not start: ${e.javaClass.simpleName}")
            stopSelf()
            return
        }
        if (running) {
            TempOverlay.remove()
            return
        }
        ended = false
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data = intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = try {
            if (data != null) mpm.getMediaProjection(code, data) else null
        } catch (e: Exception) {
            DLog.e("getMediaProjection failed", e)
            null
        }
        if (proj == null) {
            toast("Screen capture could not start")
            shutdown("no projection")
            return
        }
        projection = proj
        val rec = Recorder(this, proj, buffer)
        recorder = rec
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                DLog.i("Capture ended by the system")
                shutdown("projection stopped")
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                rec.setContentSize(width, height)
            }

            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                rec.contentVisible = isVisible
                DLog.i("Captured content visible: $isVisible")
            }
        }, main)

        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val wctx = createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        val bounds = wctx.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        try {
            rec.start(bounds.width(), bounds.height(), resources.displayMetrics.densityDpi)
        } catch (e: Exception) {
            DLog.e("Recorder failed to start", e)
            toast("Recording could not start: ${e.javaClass.simpleName}")
            shutdown("recorder failed")
            return
        }
        overlay = OverlayController(
            wctx,
            onGrab = { s, at -> grab(s, at) },
            onStop = { shutdown("X pressed") },
            onApp = { openApp() }
        ).also { it.show() }
        TempOverlay.remove()
        running = true
        startedAt = SystemClock.elapsedRealtime()
        Queue.onChange = { main.post { overlay?.setQueueCount(Queue.load(this).size) } }
        overlay?.setQueueCount(Queue.load(this).size)
        main.post(ticker)
        DLog.i("Capture running, screen ${bounds.width()}x${bounds.height()}")
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val rec = recorder ?: return
            val now = SystemClock.elapsedRealtime()
            val secs = (buffer.bufferedMs() / 1000).toInt()
            val noVideo = buffer.videoFramesIn == 0L && now - startedAt > 3000
            val label = when {
                noVideo -> "no video"
                !rec.gateOpen() -> "paused"
                else -> "${minOf(secs, 60)}s"
            }
            overlay?.setStatus(label, minOf(secs, 60) / 60f, noVideo)
            statusLine = "Buffer ${secs}s | video ${rec.sizeText} | frames ${buffer.videoFramesIn} | " +
                "keyframes ${buffer.keyFramesIn} | audio ${rec.audioState}" +
                (rec.lastError?.let { " | $it" } ?: "")
            if (ticks++ % 30 == 0) DLog.i("Status: $statusLine")
            main.postDelayed(this, 500)
        }
    }

    private fun grab(seconds: Int, pressRealUs: Long) {
        Thread {
            val out = File(File(filesDir, "clips"), "grab_${System.currentTimeMillis()}.mp4")
            val res = try {
                buffer.save(seconds, pressRealUs, out)
            } catch (e: Exception) {
                DLog.e("Grab failed", e)
                ReplayBuffer.Result(false, "Save failed: ${e.javaClass.simpleName}")
            }
            DLog.i("Grab ${seconds}s: " + if (res.ok) "saved ${res.durationMs} ms" else res.message)
            main.post {
                if (res.ok && out.exists()) {
                    try {
                        startActivity(
                            Intent(this, EditorActivity::class.java)
                                .putExtra(EditorActivity.EXTRA_PATH, out.absolutePath)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) {
                        DLog.e("Could not open the editor", e)
                        toast("Saved. Open GrabTrim to edit it.")
                    }
                } else {
                    toast(res.message)
                }
            }
        }.start()
    }

    private fun openApp() {
        try {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            DLog.e("Could not open the app", e)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun shutdown(reason: String) {
        if (ended) return
        ended = true
        DLog.i("Shutting down: $reason")
        running = false
        statusLine = ""
        main.removeCallbacks(ticker)
        Queue.onChange = null
        overlay?.hide()
        overlay = null
        recorder?.stop()
        recorder = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        buffer.clearAll()
        TempOverlay.remove()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        shutdown("service destroyed")
        super.onDestroy()
    }
}
