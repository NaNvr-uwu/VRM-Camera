package app.yipsnap

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.math.abs

/** Colours, letters and drawn parts of the screen. */
object Style {
    val accent = Color.rgb(255, 122, 51); val strong = Color.rgb(201, 71, 12); val dark = Color.rgb(36, 19, 24); val page = Color.rgb(43, 29, 36); val skin = Color.rgb(231, 182, 140)
    val glass = Color.argb(118, 24, 16, 20); val firm = Color.argb(189, 24, 16, 20)
    private var file: File? = null
    private val made = HashMap<Int, Typeface>()
    fun letters(c: Context, weight: Int): Typeface = made.getOrPut(weight) {
        try {
            val f = file ?: File(c.cacheDir, "outfit.ttf").also { f -> c.resources.openRawResource(R.raw.outfit).use { i -> f.outputStream().use { i.copyTo(it) } }; file = f }
            Typeface.Builder(f).setFontVariationSettings("'wght' $weight").build()!!
        } catch (_: Throwable) { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    }
    fun round(r: Float) = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, r) }
    fun box(fill: Int, radius: Float, line: Int = 0, width: Int = 0): Drawable =
        RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), GradientDrawable().apply { setColor(fill); cornerRadius = radius; if (width > 0) setStroke(width, line) }, GradientDrawable().apply { setColor(-1); cornerRadius = radius })
}

/** A line drawing on a 28 by 28 field. */
class Icon(d: String, private val size: Int, private val solid: Boolean = false, width: Float = 1.9f) : Drawable() {
    private val path: Path = androidx.core.graphics.PathParser.createPathFromPathData(d)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; style = if (solid) Paint.Style.FILL else Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    override fun draw(c: Canvas) { val b = bounds; val k = minOf(b.width(), b.height()) / 28f; c.save(); c.translate(b.left + (b.width() - 28 * k) / 2, b.top + (b.height() - 28 * k) / 2); c.scale(k, k); c.drawPath(path, paint); c.restore() }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(a: Int) { paint.alpha = a; invalidateSelf() }
    override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
    override fun setTint(t: Int) { paint.color = t; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    companion object {
        private fun o(x: Float, y: Float, r: Float) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"
        val FIT = "M3.5 19.5L19.5 3.5L24.5 8.5L8.5 24.5zM8 15L10.5 17.5M11.5 11.5L13.2 13.2M15 8L17.5 10.5"
        val FACE = o(14f, 14f, 10.5f) + "M9 16.5C11.3 20.5 16.7 20.5 19 16.5M10.3 10.5V11.1M17.7 10.5V11.1"
        val LIGHT = o(14f, 14f, 5f) + "M14 2.5V5.5M14 22.5V25.5M2.5 14H5.5M22.5 14H25.5M5.9 5.9L8 8M20 20L22.1 22.1M5.9 22.1L8 20M20 8L22.1 5.9"
        val TIMER = o(13f, 16f, 9f) + "M13 11V16M10.5 3.5H15.5M21 6.5L23 8.500"
        const val STYLE = "M10 4L3 8L5.5 13.5L8 12.5V24H20V12.5L22.5 13.5L25 8L18 4A4 4 0 0 1 10 4z"
        val SET = o(14f, 14f, 3.7f) + "M12 3l-.6 3l-2.1 .9l-2.6 -1.7l-2.8 2.8l1.7 2.6l-.9 2.1l-3 .6v2l3 .6l.9 2.1l-1.7 2.6l2.8 2.8l2.6 -1.7l2.1 .9l.6 3h4l.6 -3l2.1 -.9l2.6 1.7l2.8 -2.8l-1.7 -2.6l.9 -2.1l3 -.6v-2l-3 -.6l-.9 -2.1l1.7 -2.6l-2.8 -2.8l-2.6 1.7l-2.1 -.9l-.6 -3z"
        const val FLIP = "M4.5 12A10 10 0 0 1 22 8L24 10.5M24 4.5V10.5H18M23.5 16A10 10 0 0 1 6 20L4 17.5M4 23.5V17.5H10"
        val TOOLS = "M4 7.5H13M18 7.5H24M4 14H6M11 14H24M4 20.5H16M21 20.5H24" + o(15.5f, 7.5f, 2.5f) + o(8.5f, 14f, 2.5f) + o(18.5f, 20.5f, 2.5f)
        const val LOCK = "M7 13H21V23H7zM10 13V9A4 4 0 0 1 18 9V13"
        const val CLOSE = "M7 7L21 21M21 7L7 21"
        const val RESET = "M6 8.5A10 10 0 1 1 4 14M5.5 3.5V9H11"
        const val SWAP = "M5 10H22M17 5L22 10L17 15M23 19H6M11 14L6 19L11 24"
        const val PLAY = "M10 6.5V21.5L22 14z"
        const val CHECK = "M7 14.5L12 19.5L21.5 9"
        const val BACK = "M23 14H5.5M13 6L5 14L13 22"
        const val PLUS = "M14 5V23M5 14H23"
    }
}

/** The big round button: record, take a picture, open a file, stop, or cancel the countdown. */
class RecordButton(c: Context) : View(c) {
    var running = false; set(v) { field = v; invalidate() }
    /** 0 records a video, 1 takes a picture, 2 opens a file. */
    var mode = 0; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    // An open folder on a 48 by 48 field: its back, its front and a plus.
    private val back = path("M4 12.5A4 4 0 0 1 8 8.5H17.2A4 4 0 0 1 20.2 9.9L22.8 12.8H37A4 4 0 0 1 41 16.8V37H4Z")
    private val front = path("M10.6 22.6A3.5 3.5 0 0 1 14 20H44.2A2.6 2.6 0 0 1 46.7 23.3L42.9 37.2A3.8 3.8 0 0 1 39.2 40H7.6A2.6 2.6 0 0 1 5.1 36.7Z")
    private val plus = path("M25.5 25V35M20.5 30H30.5")
    private fun path(d: String): Path = androidx.core.graphics.PathParser.createPathFromPathData(d)
    init { isClickable = true; isFocusable = true }
    override fun onDraw(c: Canvas) {
        val u = width / 78f; val m = width / 2f
        p.style = Paint.Style.FILL; p.color = Color.argb(60, 0, 0, 0); c.drawCircle(m, m, m - u, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 4 * u; p.color = -1; c.drawCircle(m, m, m - 2 * u, p)
        p.style = Paint.Style.FILL; p.color = if (running || mode == 0) Color.rgb(238, 36, 52) else if (mode == 1) -1 else Style.accent
        if (running) c.drawRoundRect(m - 16 * u, m - 16 * u, m + 16 * u, m + 16 * u, 8 * u, 8 * u, p) else c.drawCircle(m, m, 29 * u, p)
        if (running || mode != 2) return
        val k = 40 * u / 48; c.save(); c.translate(m - 24 * k, m - 24 * k); c.scale(k, k); p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
        p.color = Style.dark; c.drawPath(back, p); p.color = Color.rgb(255, 241, 223); c.drawPath(front, p)
        p.style = Paint.Style.STROKE; p.color = Style.dark; p.strokeWidth = 2.2f; c.drawPath(front, p); p.strokeWidth = 3.4f; c.drawPath(plus, p); c.restore()
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); alpha = if (!isEnabled) .45f else if (isPressed) .75f else 1f }
    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/** The record button while a video is made: Pause and Stop side by side, or Resume and Save while it is paused. */
@SuppressLint("ViewConstructor")
class PauseButtons(c: Context, letters: Typeface, private val left: () -> Unit, private val right: () -> Unit) : LinearLayout(c) {
    private val d = resources.displayMetrics.density
    private val halves = List(2) { n -> TextView(c).apply { textSize = 13f; setTextColor(-1); typeface = letters; gravity = Gravity.CENTER; maxLines = 1; isFocusable = true
        setPadding(0, (11 * d).toInt(), 0, (8 * d).toInt()); compoundDrawablePadding = (3 * d).toInt(); background = Style.box(Color.TRANSPARENT, 34 * d); setOnClickListener { if (n == 0) left() else right() } } }
    var paused = true; set(v) {
        if (field == v) return
        field = v
        for ((n, h) in halves.withIndex()) { h.text = if (n == 0) (if (v) "Resume" else "Pause") else if (v) "Save" else "Stop"; h.setCompoundDrawables(null, Sign(if (n == 0) (if (v) 1 else 0) else if (v) 3 else 2).apply { setBounds(0, 0, (24 * d).toInt(), (24 * d).toInt()) }, null, null) }
    }
    init {
        background = GradientDrawable().apply { setColor(Style.firm); cornerRadius = 36 * d; setStroke((2 * d).toInt(), -1) }
        addView(halves[0], LayoutParams(0, -1, 1f)); addView(View(c).apply { setBackgroundColor(Color.argb(90, 255, 255, 255)) }, LayoutParams((1.5f * d).toInt(), -1)); addView(halves[1], LayoutParams(0, -1, 1f)); paused = false
    }

    /** 0 pause, 1 record, 2 stop, 3 done, on a 24 by 24 field. */
    private class Sign(private val kind: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val k = bounds.width() / 24f; c.save(); c.translate(bounds.left.toFloat(), bounds.top.toFloat()); c.scale(k, k)
            p.style = Paint.Style.FILL; p.color = if (kind == 1 || kind == 2) Color.rgb(238, 36, 52) else -1
            when (kind) {
                0 -> { c.drawRect(3f, 1f, 9f, 23f, p); c.drawRect(15f, 1f, 21f, 23f, p) }
                1 -> c.drawCircle(12f, 12f, 11.5f, p)
                2 -> c.drawRoundRect(1f, 1f, 23f, 23f, 6f, 6f, p)
                else -> { p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; c.drawPath(Path().apply { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19.5f, 7f) }, p) }
            }
            c.restore()
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/** Shows where the camera focuses, with a sun beside it that slides up and down for a brighter or darker picture. */
@SuppressLint("ViewConstructor")
class FocusRing(c: Context, private val moved: (Float) -> Unit, private val still: () -> Unit) : View(c) {
    private val d = resources.displayMetrics.density; private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sun = Icon(Icon.LIGHT, 0, width = 2.2f).apply { setTint(Style.accent) }; private val lock = Icon(Icon.LOCK, 0, width = 2.6f).apply { setTint(Style.dark) }
    private var x0 = -1f; private var y0 = 0f; private var from = 0f; private var start = 0f; private var dragging = false
    var locked = false; private set
    private val gone = Runnable { animate().alpha(0f).setDuration(350).withEndAction { if (!locked) { hide(); still() } }.start() }
    init { visibility = GONE }

    fun show(x: Float, y: Float, lock: Boolean) {
        x0 = x; y0 = y; locked = lock; dragging = false; contentDescription = if (lock) "Focus and exposure locked" else "Focus point"
        visibility = VISIBLE; wake(); invalidate()
    }
    fun hide() { removeCallbacks(gone); animate().cancel(); locked = false; dragging = false; visibility = GONE; alpha = 1f }
    /** Shows the lock again, at the place that was held or else in the middle. */
    fun again() { val v = parent as View; if (x0 < 0) show(v.width / 2f, v.height * .4f, true) else show(x0, y0, true) }
    fun forget() { hide(); x0 = -1f }
    /** Out of the way while the zoom slider moves. */
    fun veil(on: Boolean) { if (visibility == VISIBLE) { animate().cancel(); alpha = if (on) 0f else 1f } }
    /** Pixels at the bottom that the sun keeps clear of. */
    var below = 0
    private fun wake() { removeCallbacks(gone); animate().cancel(); alpha = 1f; if (!locked && !dragging) postDelayed(gone, 5000) }
    override fun onDetachedFromWindow() { removeCallbacks(gone); super.onDetachedFromWindow() }

    private val sunX get() = if (x0 + 106 * d < width) x0 + 80 * d else x0 - 80 * d
    private val sunY get() = y0.coerceIn(minOf(120 * d, height / 2f), maxOf(minOf(120 * d, height / 2f), height - below - 90 * d))
    override fun onDraw(c: Canvas) {
        p.setShadowLayer(3 * d, 0f, d, Color.argb(150, 0, 0, 0)); p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d; p.color = -1
        c.drawCircle(x0, y0, 42 * d, p); c.drawLine(sunX, sunY - 76 * d, sunX, sunY + 76 * d, p); p.clearShadowLayer(); p.style = Paint.Style.FILL
        fun badge(icon: Icon, x: Float, y: Float, r: Float, s: Float, fill: Int) { p.color = fill; c.drawCircle(x, y, r * d, p); icon.setBounds((x - s * d).toInt(), (y - s * d).toInt(), (x + s * d).toInt(), (y + s * d).toInt()); icon.draw(c) }
        badge(sun, sunX, sunY - Settings["ev"] * 38 * d, 18f, 13f, Style.firm)
        if (locked) badge(lock, x0, y0 + 42 * d, 15f, 10f, Style.accent)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { if (abs(e.x - sunX) > 28 * d || abs(e.y - sunY) > 96 * d) return false; dragging = true; from = e.y; start = Settings["ev"]; wake() }
            MotionEvent.ACTION_MOVE -> { moved(Math.round((start - (e.y - from) / (38 * d)).coerceIn(-2f, 2f) * 10) / 10f); invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { dragging = false; wake() }
        }
        return true
    }
}

/** A slider for the zoom. Its marks are evenly spaced; near one it snaps, and anything between them works too. */
@SuppressLint("ViewConstructor")
class ZoomBar(c: Context, private val camera: Camera, private val held: (Boolean) -> Unit) : View(c) {
    private val d = resources.displayMetrics.density; private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var stays = false; var dragging = false; private set
    private val gone = Runnable { animate().alpha(0f).setDuration(350).withEndAction { hide() }.start() }
    init { visibility = GONE }
    /** Comes with the focus ring and goes by itself, unless `stay` is set. */
    fun show(stay: Boolean) { stays = stay; if (camera.marks().size < 2) { hide(); return }; visibility = VISIBLE; wake(); refresh() }
    fun hide() { removeCallbacks(gone); animate().cancel(); if (dragging) { dragging = false; held(false) }; alpha = 1f; if (visibility != GONE) { visibility = GONE; away() } }
    /** Called once the slider has gone. */
    var away: () -> Unit = {}
    fun wake() { removeCallbacks(gone); animate().cancel(); alpha = 1f; if (!stays && !dragging) postDelayed(gone, 5000) }
    fun refresh() { contentDescription = "Zoom slider, ${name(camera.zoom)}"; invalidate() }
    override fun onDetachedFromWindow() { removeCallbacks(gone); super.onDetachedFromWindow() }

    private val from get() = 34 * d
    private val long get() = width - 68 * d
    override fun onDraw(c: Canvas) {
        val l = camera.marks(); val n = l.size - 1; if (n < 1) return
        val z = camera.zoom; val i = (l.indexOfLast { it <= z }).coerceIn(0, n - 1); val at = ((i + (z - l[i]) / (l[i + 1] - l[i])) / n).coerceIn(0f, 1f)
        p.clearShadowLayer(); p.color = Color.argb(92, 24, 16, 20); c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 24 * d, 24 * d, p)
        p.color = Color.argb(190, 255, 255, 255); c.drawRoundRect(from, 21 * d, from + long, 24 * d, 2 * d, 2 * d, p)
        p.textSize = 13 * d; p.typeface = Style.letters(context, 600)
        for ((k, m) in l.withIndex()) {
            val x = from + long * k / n; p.color = if (camera.allows(m)) -1 else Color.argb(90, 255, 255, 255)
            p.clearShadowLayer(); c.drawRoundRect(x - 1.5f * d, 15 * d, x + 1.5f * d, 30 * d, 2 * d, 2 * d, p)
            if (abs(at * n - k) > .01f) { p.setShadowLayer(3 * d, 0f, d, Color.argb(170, 0, 0, 0)); c.drawText(name(m), x, 50 * d, p) }
        }
        p.clearShadowLayer(); val x = from + long * at; p.color = Style.accent; c.drawRoundRect(x - 27 * d, 7.5f * d, x + 27 * d, 37.5f * d, 15 * d, 15 * d, p)
        p.color = Style.dark; p.textSize = 15 * d; p.typeface = Style.letters(context, 700); c.drawText(name(z), x, 28 * d, p)
    }
    private fun slide(x: Float) {
        val l = camera.marks(); val n = l.size - 1; if (n < 1) return
        val step = long / n; var at = ((x - from) / step).coerceIn(0f, n.toFloat()); val mark = Math.round(at)
        if (abs(at - mark) * step < 9 * d) at = mark.toFloat()
        val i = at.toInt().coerceAtMost(n - 1); camera.zoomTo(l[i] + (l[i + 1] - l[i]) * (at - i)); refresh()
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dragging = true; wake(); held(true); slide(e.x) }
            MotionEvent.ACTION_MOVE -> if (dragging) slide(e.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) { if (e.actionMasked == MotionEvent.ACTION_UP) slide(e.x); dragging = false; wake(); held(false) } // counts where the finger left, not the last move before it
        }
        return true
    }
    companion object { fun name(z: Float) = String.format(java.util.Locale.US, "%.1f", z).removeSuffix(".0") + "x" }
}

/** Round means avatar: a face in a ring. */
class AvatarButton(c: Context, private val badge: Boolean) : View(c) {
    var face: Bitmap? = null; set(v) { field = v; invalidate() }
    var icon: Drawable? = null
    var ring = badge; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val clip = Path()
    private val swap = Icon(Icon.SWAP, 0, width = 2.7f).apply { setTint(Style.dark) }
    init { isClickable = true; isFocusable = true }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val side = minOf(width, height).toFloat(); val m = side / 2; val x0 = (width - side) / 2; c.save(); c.translate(x0, 0f)
        val b = face; p.style = Paint.Style.FILL
        p.color = if (b != null && ring) Style.skin else Color.argb(if (b != null) 90 else 70, 255, 255, 255); c.drawCircle(m, m, m - d, p)
        if (b != null) {
            clip.reset(); clip.addCircle(m, m, m - 2.5f * d, Path.Direction.CW); c.save(); c.clipPath(clip)
            val w = side * .86f; val h = w * b.height / b.width; p.color = -1; val y = if (b.height >= b.width * .97f) side * .93f - h else m - h / 2
            c.drawBitmap(b, null, RectF(m - w / 2, y, m + w / 2, y + h), p); c.restore()
        } else icon?.let { val s = (13 * d).toInt(); it.setBounds((m - s).toInt(), (m - s).toInt(), (m + s).toInt(), (m + s).toInt()); it.draw(c) }
        if (ring) { p.style = Paint.Style.STROKE; p.strokeWidth = 3 * d; p.color = Style.accent; c.drawCircle(m, m, m - 1.5f * d, p); p.style = Paint.Style.FILL }
        if (badge) { val r = 13 * d; val q = side - r + 0f; p.color = Style.accent; c.drawCircle(q, q, r, p); val s = 9 * d; swap.setBounds((q - s).toInt(), (q - s).toInt(), (q + s).toInt(), (q + s).toInt()); swap.draw(c) }
        c.restore()
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); alpha = if (isPressed) .7f else 1f }
    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/** The avatar in a ring that fills up while a file is opened or saved. */
class ProgressRing(c: Context) : View(c) {
    var face: Bitmap? = null; set(v) { field = v; invalidate() }
    /** From 0 to 1; below 0 the length of the wait is not known. */
    var part = 0f; set(v) { field = v; invalidate() }
    var turning = false; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val m = width / 2f; val r = m - 8 * d
        p.style = Paint.Style.STROKE; p.strokeWidth = 11 * d; p.strokeCap = Paint.Cap.ROUND; p.color = Color.argb(36, 255, 255, 255); c.drawCircle(m, m, r, p)
        p.color = Style.accent; val from = if (part < 0) (android.os.SystemClock.uptimeMillis() % 1200) * .3f - 90 else -90f
        if (part != 0f) c.drawArc(m - r, m - r, m + r, m + r, from, if (part < 0) 90f else 360 * minOf(part, 1f), false, p)
        // sized so that the corners stay inside the ring
        face?.let { val k = 178 * d / kotlin.math.hypot(it.width.toFloat(), it.height.toFloat()); val w = it.width * k / 2; val h = it.height * k / 2; p.color = -1; c.drawBitmap(it, null, RectF(m - w, m - h, m + w, m + h), p) }
        if (turning && isShown) postInvalidateOnAnimation()
    }
}

/** A stack means the gallery: videos and pictures lying on each other. A video on top has a play sign and its length. */
class VideosButton(c: Context) : View(c) {
    var picture: Bitmap? = null; var length = ""
    fun show(b: Bitmap?, l: String) { picture = b; length = l; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val play = Icon(Icon.PLAY, 0, true)
    init { isClickable = true; isFocusable = true }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density; val w = 58 * d; val h = 78 * d; val r = 10 * d
        for (i in 2 downTo 0) {
            val x = i * 5 * d + d; val y = (2 - i) * 5 * d + d; val b = RectF(x, y, x + w, y + h)
            p.shader = null; p.style = Paint.Style.FILL; p.color = if (i == 0) Color.rgb(74, 52, 62) else Color.rgb(141, 106, 92); c.drawRoundRect(b, r, r, p)
            val q = picture
            if (i == 0 && q != null) {
                val k = maxOf(w / q.width, h / q.height)
                p.color = -1; p.shader = BitmapShader(q, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(k, k); postTranslate(x + (w - q.width * k) / 2, y + (h - q.height * k) / 2) }) }
                c.drawRoundRect(b, r, r, p); p.shader = null
            }
            p.style = Paint.Style.STROKE; p.strokeWidth = 2 * d; p.color = if (i == 0) -1 else Color.argb(if (i == 1) 210 else 130, 255, 255, 255); c.drawRoundRect(b, r, r, p)
        }
        if (length.isEmpty()) return
        p.style = Paint.Style.FILL; p.color = Color.argb(158, 0, 0, 0); val m = d + w / 2; val n = 11 * d + h / 2; c.drawCircle(m, n, 13 * d, p); val s = 9 * d; play.setBounds((m - s).toInt(), (n - s).toInt(), (m + s).toInt(), (n + s).toInt()); play.draw(c)
        p.color = -1; p.textSize = 13 * d; p.typeface = Style.letters(context, 600); p.textAlign = Paint.Align.RIGHT; p.setShadowLayer(3 * d, 0f, d, Color.BLACK); c.drawText(length, w - 3 * d, 11 * d + h - 6 * d, p); p.clearShadowLayer()
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); alpha = if (isPressed) .7f else 1f }
    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
}

/** A picture with round corners. */
class RoundImage(c: Context, private val r: Float) : android.widget.ImageView(c) {
    private val p = Path()
    override fun onDraw(c: Canvas) { p.reset(); p.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW); c.clipPath(p); super.onDraw(c) }
}

/** The on and off sign at the end of a settings row. */
@SuppressLint("ViewConstructor")
class Knob(c: Context, private val on: Boolean) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) { val h = height.toFloat(); p.color = if (on) Style.accent else Color.argb(90, 255, 255, 255); c.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, p); p.color = -1; c.drawCircle(if (on) width - h / 2 else h / 2, h / 2, h * .4f, p) }
}

/** The list inside a panel. A finger that moves up or down scrolls, also when it starts on a slider; only a sideways move changes the slider. */
@SuppressLint("ViewConstructor")
class Roll(c: Context, private val place: String, private var spot: Int) : ScrollView(c) {
    private var x0 = 0f; private var y0 = 0f; private val slop = ViewConfiguration.get(c).scaledTouchSlop
    init { isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength((16 * resources.displayMetrics.density).toInt()) }
    /** Where the list stands, for the next one that shows the same. */
    fun spotFor(k: String) = if (k == place) maxOf(spot, scrollY) else 0
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { x0 = e.x; y0 = e.y }
        if (super.onInterceptTouchEvent(e)) return true
        // Without this, an up or down move over a slider would count as a tap on it whenever there is nothing to scroll.
        return e.actionMasked == MotionEvent.ACTION_MOVE && abs(e.y - y0) > slop && abs(e.y - y0) > abs(e.x - x0)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); if (spot > 0) { scrollTo(0, spot); spot = 0 } }
}

/** A panel that always has the same height. Its top strip can be pulled down to close it. */
@SuppressLint("ViewConstructor")
class Sheet(c: Context, private val tall: () -> Int, private val close: () -> Unit) : LinearLayout(c) {
    private var x0 = 0f; private var y0 = 0f; private var strip = false; private var pulling = false; private val slop = ViewConfiguration.get(c).scaledTouchSlop
    var scroll: Roll? = null; set(v) { field = v; v?.setOnScrollChangeListener { _, _, _, _, _ -> invalidate() } }
    /** While a slider is dragged, everything else steps back. */
    var faint = false; set(v) { field = v; invalidate() }
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG)
    init { orientation = VERTICAL; isClickable = true; setWillNotDraw(false) }
    override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(tall(), MeasureSpec.EXACTLY))
    override fun onDraw(c: Canvas) { val d = resources.displayMetrics.density; grip.color = Color.argb(140, 255, 255, 255); c.drawRoundRect(width / 2f - 20 * d, 7 * d, width / 2f + 20 * d, 11 * d, 2 * d, 2 * d, grip) }
    /** A thin bar at the edge shows how much more there is above and below. */
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val s = scroll ?: return; val all = s.getChildAt(0)?.height ?: return
        if (all <= s.height) return
        val d = resources.displayMetrics.density; val h = s.height.toFloat() * s.height / all; val y = s.top + s.scrollY.toFloat() * s.height / all
        grip.color = Color.argb(if (faint) 20 else 178, 255, 255, 255); c.drawRoundRect(width - 8 * d, y, width - 4 * d, y + h, 2 * d, 2 * d, grip)
    }
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; pulling = false; strip = e.y < (scroll?.top ?: height) }
            MotionEvent.ACTION_MOVE -> { val dy = e.rawY - y0; if (strip && dy > slop && dy > 1.5f * abs(e.rawX - x0)) { pulling = true; return true } }
        }
        return false
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { if (strip && !pulling && e.rawY - y0 > slop) pulling = true; if (pulling) translationY = maxOf(0f, e.rawY - y0) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val far = e.rawY - y0 > 60 * resources.displayMetrics.density && e.actionMasked == MotionEvent.ACTION_UP; if (pulling && far) close() else if (pulling) animate().translationY(0f).setDuration(120).start(); pulling = false }
        }
        return true
    }
}
