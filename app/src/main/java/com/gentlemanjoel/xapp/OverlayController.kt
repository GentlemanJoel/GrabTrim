package com.gentlemanjoel.xapp

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot

const val C_PANEL = 0xFF3A434C.toInt()
const val C_ACCENT = 0xFF4A90D9.toInt()
const val C_TEXT = 0xFFE4EAF0.toInt()
const val C_DARK = 0xFF1A1D20.toInt()
const val C_MUTED = 0xFF8FA3B8.toInt()
const val C_RED = 0xFFE5534B.toInt()
const val C_RIM = 0xFFF2F6FA.toInt()
const val C_RIM_DARK = 0xFF0D0F11.toInt()

/**
 * Floating panel: [grip] [GRAB] [App] [dot] [X]. Shrinks to a draggable dot.
 * All windows use screen coordinates and are kept fully on screen.
 */
class OverlayController(
    private val ctx: Context,
    private val onGrab: (Int, Long) -> Unit,
    private val onStop: () -> Unit,
    private val onApp: () -> Unit
) {
    private val wm: WindowManager = ctx.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private var panel: View? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var grabView: GrabButtonView? = null
    private var dot: DotView? = null
    private var dotLp: WindowManager.LayoutParams? = null
    private var picker: PickerView? = null
    private var pickerLp: WindowManager.LayoutParams? = null
    private var pickerPressUs = 0L

    private var queueCount = 0
    private var statusLabel = ""
    private var statusProgress = 0f
    private var statusError = false

    private val shrink = Runnable { toDot() }
    private val pickerTimeout = Runnable { dismissPicker(); resetShrink() }
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            handler.post { onScreenChanged() }
        }

        override fun onLowMemory() {}
    }

    fun show() {
        try { ctx.registerComponentCallbacks(configCallbacks) } catch (_: Exception) {}
        showPanel()
    }

    fun hide() {
        handler.removeCallbacksAndMessages(null)
        try { ctx.unregisterComponentCallbacks(configCallbacks) } catch (_: Exception) {}
        dismissPicker()
        removeView(panel)
        panel = null; panelLp = null; grabView = null
        removeView(dot)
        dot = null; dotLp = null
    }

    fun setQueueCount(n: Int) {
        queueCount = n
        dot?.let { it.count = n; it.invalidate() }
    }

    fun setStatus(label: String, progress: Float, error: Boolean) {
        statusLabel = label
        statusProgress = progress
        statusError = error
        grabView?.let {
            if (it.sub != label || it.error != error) {
                it.sub = label; it.error = error; it.invalidate()
            }
        }
        dot?.let { it.progress = progress; it.error = error; it.invalidate() }
    }

    // ---------- window helpers ----------

    private fun params(w: Int, h: Int, touchable: Boolean = true): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    /** Usable area: the screen minus status bar, navigation bar and camera cutout. */
    private fun area(): Rect {
        val m = wm.currentWindowMetrics
        val b = m.bounds
        val ins = m.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return Rect(b.left + ins.left, b.top + ins.top, b.right - ins.right, b.bottom - ins.bottom)
    }

    private fun isLandscape(): Boolean {
        val b = wm.currentWindowMetrics.bounds
        return b.width() > b.height()
    }

    /** Positions are remembered separately for portrait and landscape. */
    private fun posKey(base: String) = base + if (isLandscape()) "L" else "P"

    private fun clampInto(lp: WindowManager.LayoutParams, w: Int, h: Int) {
        val a = area()
        lp.x = if (w >= a.width()) a.left else lp.x.coerceIn(a.left, a.right - w)
        lp.y = if (h >= a.height()) a.top else lp.y.coerceIn(a.top, a.bottom - h)
    }

    private fun safeAdd(v: View, lp: WindowManager.LayoutParams): Boolean =
        try {
            wm.addView(v, lp); true
        } catch (e: Exception) {
            DLog.e("Overlay window could not be added", e); false
        }

    private fun safeUpdate(v: View, lp: WindowManager.LayoutParams) {
        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    private fun removeView(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (_: Exception) {}
    }

    private fun roundRect(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius.toFloat()
    }

    /**
     * Panel background. With the border on, a light rim sits just inside a dark line,
     * so one of the two always stands out against whatever is behind the overlay.
     */
    private fun panelBg(radius: Int): Drawable {
        val b = Prefs.border(ctx)
        if (b <= 0) return roundRect(C_PANEL, radius)
        val w = if (b >= 2) dp(2) else dp(1)
        val outer = GradientDrawable().apply {
            setColor(C_RIM_DARK)
            cornerRadius = (radius + w).toFloat()
        }
        val inner = GradientDrawable().apply {
            setColor(C_PANEL)
            cornerRadius = radius.toFloat()
            setStroke(w, C_RIM)
        }
        return LayerDrawable(arrayOf(outer, inner)).apply { setLayerInset(1, w, w, w, w) }
    }

    private fun haptic(strong: Boolean) {
        if (!Prefs.haptic(ctx)) return
        try {
            val vib = ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
            vib.vibrate(
                VibrationEffect.createPredefined(
                    if (strong) VibrationEffect.EFFECT_HEAVY_CLICK else VibrationEffect.EFFECT_TICK
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun resetShrink() {
        handler.removeCallbacks(shrink)
        val s = Prefs.autoShrinkSec(ctx)
        if (s > 0 && panel != null) handler.postDelayed(shrink, s * 1000L)
    }

    // ---------- panel ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun showPanel() {
        handler.removeCallbacks(shrink)
        dismissPicker()
        removeView(dot)
        dot = null; dotLp = null
        removeView(panel)
        panel = null; panelLp = null; grabView = null

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = panelBg(dp(18))
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }
        val grip = GripView(ctx, d)
        val grab = GrabButtonView(ctx, d).apply { sub = statusLabel; error = statusError }
        val app = TextView(ctx).apply {
            text = "App"
            setTextColor(C_TEXT)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundRect(C_DARK, dp(14))
        }
        val dotBtn = DotView(ctx, d).apply { mini = true }
        val close = CloseView(ctx, d)

        row.addView(grip, LinearLayout.LayoutParams(dp(26), dp(52)))
        row.addView(grab, LinearLayout.LayoutParams(dp(84), dp(52)).apply { marginStart = dp(4) })
        row.addView(app, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(6) })
        row.addView(dotBtn, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) })
        row.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(6); marginEnd = dp(2) })

        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        val a = area()
        val pos = Prefs.getPos(ctx, posKey("panel"), a.left + dp(12), a.top + dp(180))
        lp.x = pos[0]; lp.y = pos[1]
        clampInto(lp, row.measuredWidth, row.measuredHeight)

        // Drag the panel by the grip.
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y
                    handler.removeCallbacks(shrink)
                    dismissPicker()
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = ox + (e.rawX - sx).toInt()
                    lp.y = oy + (e.rawY - sy).toInt()
                    clampInto(lp, row.width, row.height)
                    safeUpdate(row, lp)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    Prefs.setPos(ctx, posKey("panel"), lp.x, lp.y)
                    resetShrink()
                }
            }
            true
        }

        // GRAB: press and slide up onto a time, or tap and then tap a time.
        var dir = -1; var pressUs = 0L
        grab.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressUs = System.nanoTime() / 1000
                    handler.removeCallbacks(shrink)
                    dismissPicker()
                    dir = -1
                    grab.down = true; grab.invalidate()
                    showPicker(v, pressUs)
                    haptic(false)
                }
                MotionEvent.ACTION_MOVE -> {
                    val nd = pickerHitRaw(e.rawX, e.rawY)
                    if (nd != dir) {
                        dir = nd
                        picker?.let { it.active = dir; it.invalidate() }
                        if (dir >= 0) haptic(false)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    grab.down = false; grab.invalidate()
                    if (dir >= 0) doGrab(Prefs.dirSeconds(ctx)[dir], pressUs) else armPickerForTap()
                }
                MotionEvent.ACTION_CANCEL -> {
                    grab.down = false; grab.invalidate()
                    dismissPicker()
                    resetShrink()
                }
            }
            true
        }

        app.setOnClickListener { onApp(); toDot() }
        dotBtn.setOnClickListener { toDot() }
        close.setOnClickListener { onStop() }

        if (safeAdd(row, lp)) {
            panel = row; panelLp = lp; grabView = grab
            resetShrink()
        }
    }

    // ---------- time picker ----------

    /** Row of times, centred above GRAB. Drops below GRAB when there is no room above. */
    private fun showPicker(anchor: View, pressUs: Long) {
        pickerPressUs = pressUs
        val pv = PickerView(ctx, Prefs.dirSeconds(ctx), d, Prefs.border(ctx))
        val w = dp(PickerView.W_DP)
        val h = dp(PickerView.H_DP)
        val gap = dp(8)
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val lp = params(w, h, touchable = false)
        lp.x = loc[0] + anchor.width / 2 - w / 2
        val above = loc[1] - gap - h
        val a = area()
        if (above >= a.top) {
            lp.y = above
        } else {
            lp.y = loc[1] + anchor.height + gap
            pv.below = true
        }
        clampInto(lp, w, h)
        if (safeAdd(pv, lp)) {
            picker = pv; pickerLp = lp
        }
    }

    /** Which time the finger is over, from screen coordinates. */
    private fun pickerHitRaw(rawX: Float, rawY: Float): Int {
        val pv = picker ?: return -1
        val lp = pickerLp ?: return -1
        return pv.hitLoose(rawX - lp.x, rawY - lp.y)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun armPickerForTap() {
        val pv = picker ?: return
        val lp = pickerLp ?: return
        lp.flags = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()) or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        pv.tapMode = true
        var downOn = -1
        pv.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { dismissPicker(); resetShrink() }
                MotionEvent.ACTION_DOWN -> {
                    downOn = pv.hit(e.x, e.y)
                    pv.active = downOn; pv.invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val up = pv.hit(e.x, e.y)
                    if (up >= 0 && up == downOn) doGrab(Prefs.dirSeconds(ctx)[up], pickerPressUs)
                    else { dismissPicker(); resetShrink() }
                }
                MotionEvent.ACTION_CANCEL -> { dismissPicker(); resetShrink() }
            }
            true
        }
        pv.invalidate()
        safeUpdate(pv, lp)
        handler.postDelayed(pickerTimeout, 4000)
    }

    private fun dismissPicker() {
        handler.removeCallbacks(pickerTimeout)
        removeView(picker)
        picker = null; pickerLp = null
    }

    private fun doGrab(seconds: Int, pressUs: Long) {
        dismissPicker()
        haptic(true)
        onGrab(seconds, pressUs)
        toDot()
    }

    // ---------- dot ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun toDot() {
        handler.removeCallbacks(shrink)
        dismissPicker()
        removeView(panel)
        panel = null; panelLp = null; grabView = null
        removeView(dot)
        dot = null; dotLp = null

        val size = dp(62)
        val a = area()
        val lp = params(size, size)
        val pos = Prefs.getPos(ctx, posKey("dot"), a.right - size - dp(6), a.top + a.height() / 4)
        lp.x = pos[0]; lp.y = pos[1]
        clampInto(lp, size, size)
        val v = DotView(ctx, d).apply {
            count = queueCount; progress = statusProgress; error = statusError
        }
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                    v.down = true; v.invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && hypot(e.rawX - sx, e.rawY - sy) > dp(8)) moved = true
                    if (moved) {
                        lp.x = ox + (e.rawX - sx).toInt()
                        lp.y = oy + (e.rawY - sy).toInt()
                        clampInto(lp, size, size)
                        safeUpdate(v, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.down = false; v.invalidate()
                    if (moved) Prefs.setPos(ctx, posKey("dot"), lp.x, lp.y) else showPanel()
                }
                MotionEvent.ACTION_CANCEL -> { v.down = false; v.invalidate() }
            }
            true
        }
        if (safeAdd(v, lp)) {
            dot = v; dotLp = lp
            v.scaleX = 0.8f; v.scaleY = 0.8f
            v.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
        }
    }

    /** Rotation: move to the spot saved for this orientation and keep everything on screen. */
    private fun onScreenChanged() {
        dismissPicker()
        val a = area()
        val p = panel
        val plp = panelLp
        if (p != null && plp != null) {
            val pos = Prefs.getPos(ctx, posKey("panel"), a.left + dp(12), a.top + dp(120))
            plp.x = pos[0]; plp.y = pos[1]
            clampInto(plp, p.width, p.height)
            safeUpdate(p, plp)
        }
        val v = dot
        val dlp = dotLp
        if (v != null && dlp != null) {
            val size = dp(62)
            val pos = Prefs.getPos(ctx, posKey("dot"), a.right - size - dp(6), a.top + a.height() / 4)
            dlp.x = pos[0]; dlp.y = pos[1]
            clampInto(dlp, size, size)
            safeUpdate(v, dlp)
        }
    }
}

/** Big GRAB button with a small status line (seconds buffered). */
class GrabButtonView(ctx: Context, private val d: Float) : View(ctx) {
    var sub = ""
    var error = false
    var down = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        p.style = Paint.Style.FILL
        p.color = when {
            error -> C_RED
            down -> 0xFF3A78B8.toInt()
            else -> C_ACCENT
        }
        c.drawRoundRect(r, 16 * d, 16 * d, p)
        p.color = Color.WHITE
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.DEFAULT_BOLD
        val cx = width / 2f
        val cy = height / 2f
        if (sub.isEmpty()) {
            p.textSize = 18 * d
            c.drawText("GRAB", cx, cy + 6 * d, p)
        } else {
            p.textSize = 17 * d
            c.drawText("GRAB", cx, cy + 1 * d, p)
            p.typeface = Typeface.DEFAULT
            p.textSize = 11 * d
            c.drawText(sub, cx, cy + 16 * d, p)
        }
    }
}

/**
 * Ring-in-a-ring push button with a light outer rim. The buffer fills as a slim arc
 * along that rim, so the dot keeps its size and shape as it fills.
 */
class DotView(ctx: Context, private val d: Float) : View(ctx) {
    var count = 0
    var down = false
    var mini = false
    var progress = 0f
    var error = false
    private val arcW = Prefs.arcDp(ctx).coerceIn(1, 6) * d
    private val border = Prefs.border(ctx)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = RectF()

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val pressed = down || isPressed
        val cx = width / 2f
        val cy = height / 2f
        val edge = minOf(cx, cy)

        if (mini) {
            val r = edge - 2 * d
            p.style = Paint.Style.FILL
            p.color = C_DARK
            c.drawCircle(cx, cy, r, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 3 * d
            p.strokeCap = Paint.Cap.ROUND
            p.color = C_ACCENT
            c.drawCircle(cx, cy, r - 2 * d, p)
            p.style = Paint.Style.FILL
            p.color = C_TEXT
            c.drawCircle(cx, cy, r * (if (pressed) 0.40f else 0.52f), p)
            p.color = C_ACCENT
            c.drawCircle(cx, cy, r * (if (pressed) 0.20f else 0.28f), p)
            return
        }

        val bw = when {
            border >= 2 -> 2 * d
            border == 1 -> 1 * d
            else -> 0f
        }
        val rRim = edge - bw - arcW / 2f - 1 * d

        // Body.
        p.style = Paint.Style.FILL
        p.color = C_DARK
        c.drawCircle(cx, cy, rRim + arcW / 2f, p)

        // Dark line just outside the rim, so the rim shows on a light screen too.
        if (bw > 0f) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = bw
            p.color = C_RIM_DARK
            c.drawCircle(cx, cy, rRim + arcW / 2f + bw / 2f, p)
        }

        // Light rim, with the buffer running along it.
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 1.6f * d
        p.color = if (error) C_RED else C_RIM
        c.drawCircle(cx, cy, rRim, p)
        if (!error && progress > 0f) {
            p.strokeWidth = arcW
            p.color = C_ACCENT
            arc.set(cx - rRim, cy - rRim, cx + rRim, cy + rRim)
            c.drawArc(arc, -90f, 360f * progress.coerceIn(0f, 1f), false, p)
        }

        // The original ring-in-a-ring face.
        val rFace = rRim - arcW / 2f - 3 * d
        p.strokeWidth = 3 * d
        p.color = if (error) C_RED else C_ACCENT
        c.drawCircle(cx, cy, rFace, p)
        p.style = Paint.Style.FILL
        p.color = C_TEXT
        c.drawCircle(cx, cy, rFace * (if (pressed) 0.52f else 0.66f), p)
        p.color = C_ACCENT
        c.drawCircle(cx, cy, rFace * (if (pressed) 0.26f else 0.36f), p)

        if (count > 0) {
            p.color = C_RED
            c.drawCircle(width - 10 * d, 10 * d, 9 * d, p)
            p.color = Color.WHITE
            p.textSize = 11 * d
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            c.drawText(if (count > 99) "99" else count.toString(), width - 10 * d, 14 * d, p)
        }
    }
}

/** Red circle with a white X. */
class CloseView(ctx: Context, private val d: Float) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - 1 * d
        p.style = Paint.Style.FILL
        p.color = if (isPressed) 0xFFB8423B.toInt() else C_RED
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3 * d
        p.strokeCap = Paint.Cap.ROUND
        p.color = Color.WHITE
        val k = r * 0.4f
        c.drawLine(cx - k, cy - k, cx + k, cy + k, p)
        c.drawLine(cx + k, cy - k, cx - k, cy + k, p)
    }
}

/** Six dots: the drag handle. */
class GripView(ctx: Context, private val d: Float) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C_MUTED }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        for (col in 0..1) for (row in -1..1) {
            c.drawCircle(cx + (col * 2 - 1) * 4 * d, cy + row * 8 * d, 2.2f * d, p)
        }
    }
}

/** Row of grab times above GRAB. Slide up onto one, or tap it. */
class PickerView(
    ctx: Context,
    private val secs: IntArray,
    private val d: Float,
    private val border: Int
) : View(ctx) {
    companion object {
        const val W_DP = 272
        const val H_DP = 60
        const val PAD_DP = 8
        const val GAP_DP = 6
    }

    var active = -1
    var tapMode = false
    var below = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rects = Array(4) { RectF() }
    private val bg = RectF()
    private val outer = RectF()

    private fun layoutRects() {
        val pad = PAD_DP * d
        val gap = GAP_DP * d
        val cw = (width - pad * 2 - gap * 3) / 4f
        for (i in 0..3) {
            val l = pad + i * (cw + gap)
            rects[i].set(l, pad, l + cw, height - pad)
        }
    }

    /** Strict hit, for tapping. */
    fun hit(x: Float, y: Float): Int {
        if (width <= 0) return -1
        layoutRects()
        val pad = 6 * d
        for (i in 0..3) {
            val r = rects[i]
            if (x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad) return i
        }
        return -1
    }

    /** Forgiving hit, for sliding up off GRAB: the finger only has to reach the row. */
    fun hitLoose(x: Float, y: Float): Int {
        if (width <= 0) return -1
        val near = 10 * d
        val far = 40 * d
        if (below) {
            if (y < -near || y > height + far) return -1
        } else {
            if (y < -far || y > height + near) return -1
        }
        if (x < -near || x > width + near) return -1
        layoutRects()
        val cx = x.coerceIn(0f, width - 1f)
        val half = GAP_DP * d / 2f
        for (i in 0..2) if (cx <= rects[i].right + half) return i
        return 3
    }

    override fun onDraw(c: Canvas) {
        layoutRects()
        val bw = when {
            border >= 2 -> 2 * d
            border == 1 -> 1 * d
            else -> 0f
        }
        if (bw > 0f) {
            outer.set(0f, 0f, width.toFloat(), height.toFloat())
            p.style = Paint.Style.FILL
            p.color = C_RIM_DARK
            c.drawRoundRect(outer, 20 * d, 20 * d, p)
        }
        bg.set(bw, bw, width - bw, height - bw)
        p.style = Paint.Style.FILL
        p.color = 0xF21A1D20.toInt()
        c.drawRoundRect(bg, 18 * d, 18 * d, p)
        if (bw > 0f) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = bw
            p.color = C_RIM
            c.drawRoundRect(bg, 18 * d, 18 * d, p)
        }
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.DEFAULT_BOLD
        for (i in 0..3) {
            val r = rects[i]
            p.style = Paint.Style.FILL
            p.color = if (i == active) C_ACCENT else C_PANEL
            c.drawRoundRect(r, 12 * d, 12 * d, p)
            p.color = if (i == active) Color.WHITE else C_TEXT
            p.textSize = 16 * d
            c.drawText("${secs[i]}s", r.centerX(), r.centerY() + 6 * d, p)
        }
    }
}
