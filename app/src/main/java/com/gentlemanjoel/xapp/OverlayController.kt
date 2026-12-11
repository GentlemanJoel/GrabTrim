package com.gentlemanjoel.xapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.hypot

private const val BG = 0xFF3A434C.toInt()
private const val ACCENT = 0xFF4A90D9.toInt()
private const val TEXT = 0xFFE4EAF0.toInt()
private const val DARK = 0xFF1A1D20.toInt()

class OverlayController(
    private val ctx: Context,
    private val onGrab: (Int) -> Unit,
    private val onStop: () -> Unit
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var panel: View? = null
    private var dot: DotView? = null
    private var radial: RadialView? = null
    private var chips: View? = null
    private var queueCount = 0
    private val shrink = Runnable { toDot() }

    private fun params(w: Int, h: Int, touchable: Boolean = true): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
    }

    fun show() {
        showPanel()
    }

    fun hide() {
        handler.removeCallbacksAndMessages(null)
        for (v in listOf(panel, dot, radial, chips)) safeRemove(v)
        panel = null; dot = null; radial = null; chips = null
    }

    fun setQueueCount(n: Int) {
        queueCount = n
        dot?.count = n
        dot?.invalidate()
    }

    fun toast(msg: String) { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }

    private fun safeRemove(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (_: Exception) {}
    }

    private fun haptic(strong: Boolean = false) {
        if (!Prefs.haptic(ctx)) return
        val vib = ctx.getSystemService(Vibrator::class.java)
        vib?.vibrate(VibrationEffect.createPredefined(if (strong) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_TICK))
    }

    private fun bg(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }

    private fun resetShrink() {
        handler.removeCallbacks(shrink)
        val s = Prefs.autoShrinkSec(ctx)
        if (s > 0) handler.postDelayed(shrink, s * 1000L)
    }

    // ---------- Panel ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        safeRemove(dot); dot = null
        safeRemove(panel)
        val pos = Prefs.getPos(ctx, "panel", dp(16), dp(220))
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg(BG, dp(18))
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        lp.x = pos[0]; lp.y = pos[1]

        val grip = TextView(ctx).apply {
            text = "|||"
            setTextColor(0xFF8FA3B8.toInt())
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(14), dp(10), dp(14))
        }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        grip.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; handler.removeCallbacks(shrink) }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                    try { wm.updateViewLayout(row, lp) } catch (_: Exception) {}
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    Prefs.setPos(ctx, "panel", lp.x, lp.y); resetShrink()
                }
            }
            true
        }

        val grab = makeGrabButton()
        val stop = smallButton("Stop") { onStop() }
        val toDotBtn = smallButton("To dot") { toDot() }

        row.addView(grip)
        row.addView(grab, LinearLayout.LayoutParams(dp(96), dp(52)).apply { setMargins(dp(4), 0, dp(4), 0) })
        row.addView(stop, LinearLayout.LayoutParams(dp(56), dp(52)).apply { setMargins(dp(4), 0, dp(4), 0) })
        row.addView(toDotBtn, LinearLayout.LayoutParams(dp(64), dp(52)).apply { setMargins(dp(4), 0, 0, 0) })

        wm.addView(row, lp)
        panel = row
        resetShrink()
    }

    private fun smallButton(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextColor(TEXT)
        textSize = 12f
        gravity = Gravity.CENTER
        background = bg(DARK, dp(14))
        setOnClickListener { resetShrink(); onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeGrabButton(): TextView {
        val b = TextView(ctx).apply {
            text = "GRAB"
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = bg(ACCENT, dp(16))
        }
        var sx = 0f; var sy = 0f; var dir = -1
        b.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(shrink)
                    sx = e.rawX; sy = e.rawY; dir = -1
                    dismissChips()
                    val loc = IntArray(2); v.getLocationOnScreen(loc)
                    showRadial(loc[0] + v.width / 2, loc[1] + v.height / 2)
                    haptic()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    dir = if (hypot(dx, dy) < dp(36)) -1
                    else if (abs(dx) > abs(dy)) (if (dx > 0) 1 else 3) else (if (dy > 0) 2 else 0)
                    radial?.active = dir
                    radial?.invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    hideRadial()
                    if (dir >= 0) {
                        haptic(true)
                        onGrab(Prefs.dirSeconds(ctx)[dir])
                        toDot()
                    } else {
                        showChips()
                    }
                }
                MotionEvent.ACTION_CANCEL -> { hideRadial(); resetShrink() }
            }
            true
        }
        return b
    }

    private fun showRadial(cx: Int, cy: Int) {
        val size = dp(280)
        val rv = RadialView(ctx, Prefs.dirSeconds(ctx), d)
        val lp = params(size, size, touchable = false)
        lp.x = cx - size / 2; lp.y = cy - size / 2
        wm.addView(rv, lp)
        radial = rv
    }

    private fun hideRadial() { safeRemove(radial); radial = null }

    private fun showChips() {
        dismissChips()
        val p = panel ?: return
        val loc = IntArray(2); p.getLocationOnScreen(loc)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = bg(BG, dp(18))
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        for (s in intArrayOf(5, 15, 30, 60)) {
            row.addView(TextView(ctx).apply {
                text = "${s}s"
                setTextColor(Color.WHITE)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = bg(ACCENT, dp(14))
                setOnClickListener { dismissChips(); haptic(true); onGrab(s); toDot() }
            }, LinearLayout.LayoutParams(dp(64), dp(52)).apply { setMargins(dp(4), 0, dp(4), 0) })
        }
        val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        lp.x = loc[0]; lp.y = (loc[1] - dp(72)).coerceAtLeast(0)
        wm.addView(row, lp)
        chips = row
        handler.postDelayed({ dismissChips(); resetShrink() }, 4000)
    }

    private fun dismissChips() { safeRemove(chips); chips = null }

    // ---------- Dot ----------
    @SuppressLint("ClickableViewAccessibility")
    private fun toDot() {
        handler.removeCallbacks(shrink)
        dismissChips(); hideRadial()
        safeRemove(panel); panel = null
        safeRemove(dot)
        val size = dp(56)
        val pos = Prefs.getPos(ctx, "dot", ctx.resources.displayMetrics.widthPixels - size - dp(8), dp(300))
        val v = DotView(ctx, d)
        v.count = queueCount
        val lp = params(size, size)
        lp.x = pos[0]; lp.y = pos[1]
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false; v.pressed2 = true; v.invalidate() }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(e.rawX - sx, e.rawY - sy) > dp(8)) moved = true
                    if (moved) {
                        lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt()
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.pressed2 = false; v.invalidate()
                    if (moved) Prefs.setPos(ctx, "dot", lp.x, lp.y) else showPanel()
                }
                MotionEvent.ACTION_CANCEL -> { v.pressed2 = false; v.invalidate() }
            }
            true
        }
        wm.addView(v, lp)
        dot = v
        v.animate().scaleX(1.35f).scaleY(1.35f).setDuration(140).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
        }.start()
    }
}

/** Ring-in-a-ring push-button dot with queue badge. */
class DotView(ctx: Context, private val d: Float) : View(ctx) {
    var count = 0
    var pressed2 = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(cx, cy) - 2 * d
        p.style = Paint.Style.FILL; p.color = DARK; c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = ACCENT
        c.drawCircle(cx, cy, r - 1.5f * d, p)
        p.strokeWidth = 3 * d; p.color = TEXT
        c.drawCircle(cx, cy, r * (if (pressed2) 0.40f else 0.55f), p)
        p.style = Paint.Style.FILL; p.color = ACCENT
        c.drawCircle(cx, cy, r * (if (pressed2) 0.20f else 0.30f), p)
        if (count > 0) {
            p.color = 0xFFE5534B.toInt(); c.drawCircle(width - 10 * d, 10 * d, 9 * d, p)
            p.color = Color.WHITE; p.textSize = 11 * d; p.textAlign = Paint.Align.CENTER
            c.drawText(count.toString(), width - 10 * d, 10 * d + 4 * d, p)
        }
    }
}

/** Four labeled pills (up/right/down/left) shown while GRAB is held. */
class RadialView(ctx: Context, private val secs: IntArray, private val d: Float) : View(ctx) {
    var active = -1
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val off = 96 * d
        val centers = arrayOf(cx to cy - off, cx + off to cy, cx to cy + off, cx - off to cy)
        for (i in 0 until 4) {
            val (x, y) = centers[i]
            val rect = RectF(x - 34 * d, y - 22 * d, x + 34 * d, y + 22 * d)
            p.style = Paint.Style.FILL
            p.color = if (i == active) ACCENT else BG
            c.drawRoundRect(rect, 16 * d, 16 * d, p)
            p.color = Color.WHITE
            p.textSize = 17 * d
            p.typeface = Typeface.DEFAULT_BOLD
            p.textAlign = Paint.Align.CENTER
            val arrow = arrayOf("↑", "→", "↓", "←")[i]
            c.drawText("$arrow ${secs[i]}s", x, y + 6 * d, p)
        }
    }
}
