package com.gentlemanjoel.xapp

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small on-device log that can be shared from Settings. */
object DLog {
    private var file: File? = null
    private val lock = Any()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(ctx: Context) {
        if (file == null) file = File(ctx.applicationContext.filesDir, "grabtrim-log.txt")
    }

    fun file(ctx: Context): File {
        init(ctx)
        return file!!
    }

    fun i(msg: String) {
        Log.i("GrabTrim", msg)
        val f = file ?: return
        synchronized(lock) {
            try {
                if (f.length() > 400_000L) {
                    val all = f.readBytes()
                    f.writeBytes(all.copyOfRange(all.size - 200_000, all.size))
                }
                f.appendText(stamp.format(Date()) + "  " + msg + "\n")
            } catch (_: Exception) {
            }
        }
    }

    fun e(msg: String, t: Throwable? = null) {
        val detail = if (t == null) "" else
            ": " + t.javaClass.simpleName + ": " + t.message + "\n" + t.stackTraceToString().take(3000)
        i("ERROR $msg$detail")
    }
}
