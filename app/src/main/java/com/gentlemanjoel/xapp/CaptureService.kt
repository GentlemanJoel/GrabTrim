package com.gentlemanjoel.xapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import java.io.File

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "grabtrim.START"
        const val ACTION_STOP = "grabtrim.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        @Volatile var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: Recorder? = null
    private var overlay: OverlayController? = null
    private val buffer = ReplayBuffer()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startCapture(intent)
            ACTION_STOP -> shutdown()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        if (running) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("grab", "GrabTrim capture", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val note = Notification.Builder(this, "grab")
            .setContentTitle("GrabTrim is buffering")
            .setContentText("Last 60 seconds are ready to grab")
            .setSmallIcon(R.drawable.ic_launcher)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
        startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) { shutdown(); return }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = try { mpm.getMediaProjection(code, data) } catch (e: Exception) { null }
        if (proj == null) { shutdown(); return }
        projection = proj

        val rec = Recorder(this, proj, buffer)
        recorder = rec
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { shutdown() } }
            override fun onCapturedContentResize(width: Int, height: Int) {
                rec.resize(width, height)
            }
        }, main)

        val wm = getSystemService(WindowManager::class.java)
        val b = wm.currentWindowMetrics.bounds
        rec.start(b.width(), b.height(), resources.displayMetrics.densityDpi)

        overlay = OverlayController(this, onGrab = { sec -> grab(sec) }, onStop = { shutdown() }).also { it.show() }
        Queue.onChange = { main.post { overlay?.setQueueCount(Queue.load(this).size) } }
        overlay?.setQueueCount(Queue.load(this).size)
        running = true
    }

    private fun grab(seconds: Int) {
        Thread {
            val dir = File(filesDir, "clips")
            val out = File(dir, "grab_${System.currentTimeMillis()}.mp4")
            val ok = try { buffer.save(seconds, out) } catch (e: Exception) { false }
            main.post {
                if (ok && out.exists()) {
                    val i = Intent(this, EditorActivity::class.java)
                        .putExtra(EditorActivity.EXTRA_PATH, out.absolutePath)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    startActivity(i)
                } else {
                    overlay?.toast("Nothing buffered yet")
                }
            }
        }.start()
    }

    private fun shutdown() {
        running = false
        Queue.onChange = null
        overlay?.hide(); overlay = null
        recorder?.stop(); recorder = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        buffer.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) shutdown()
        super.onDestroy()
    }
}
