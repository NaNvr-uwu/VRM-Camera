package app.yipsnap

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30 as G
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.view.Choreographer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

class Stats(val shown: Int, val tracked: Int, val delay: Int, val tracking: Int, val draw: Float, val w: Int, val h: Int, val face: Boolean)

/** Draws the camera picture with the avatar's head on it. */
class Stage(context: Context, private val giveBack: (Bitmap) -> Unit) : GLSurfaceView(context), GLSurfaceView.Renderer, Choreographer.FrameCallback {
    private val waiting = ArrayDeque<Frame>()
    private val lags = ArrayDeque<Float>()
    private var hold = 0f
    @Volatile var dropped = 0; private set
    @Volatile var avatar: Avatar? = null; private set
    @Volatile var avatarOn = true
    private var last: Frame? = null
    private var lastTime = 0L
    private val shown = ArrayDeque<Long>(); private val tracked = ArrayDeque<Long>()
    private var delay = 0f; private var tracking = 0f; private var drawing = 0f

    private val painter = Painter()
    private var viewW = 1; private var viewH = 1
    @Volatile private var still: Frame? = null
    private var loaded: Frame? = null // the still that the painter holds; only used on the drawing thread
    @Volatile private var drawn: (() -> Unit)? = null
    private var beat = 0
    /** Blur the picture whenever there is no face to put the avatar on. */
    @Volatile var hideLost = true
    @Volatile private var wanted: ((Frame) -> Unit)? = null
    private var lit: Light? = null
    /** Gives a copy of the next live picture with everything known about it. Called on the drawing thread. */
    fun grab(then: (Frame) -> Unit) { wanted = then }
    private var sure: Frame? = null // the last picture with a face

    init {
        setEGLContextClientVersion(3); setEGLConfigChooser(::choose); preserveEGLContextOnPause = true
        setRenderer(this); renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** A drawing format that the video encoder accepts too. */
    private fun choose(egl: EGL10, d: EGLDisplay): EGLConfig {
        for (extra in arrayOf(intArrayOf(0x3142 /* EGL_RECORDABLE_ANDROID */, 1), intArrayOf())) {
            val want = intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_RENDERABLE_TYPE, 0x40 /* ES 3 */) + extra + intArrayOf(EGL10.EGL_NONE)
            val list = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
            if (egl.eglChooseConfig(d, want, list, 1, n) && n[0] > 0) return list[0]!!
        }
        throw IllegalStateException("no usable drawing format")
    }

    @Volatile var recorder: Recorder? = null; private set
    /** True while the phone is so hot that the costly effects should rest. */
    @Volatile var easeOff = false
    fun record(r: Recorder) { recorder = r }
    fun stopRecording() { val r = recorder ?: return; recorder = null; r.finish(); queueEvent { r.forget() } }

    override fun onResume() { super.onResume(); Choreographer.getInstance().removeFrameCallback(this); Choreographer.getInstance().postFrameCallback(this) }
    override fun onPause() { Choreographer.getInstance().removeFrameCallback(this); forgetFrames(); super.onPause() }
    override fun doFrame(t: Long) { Choreographer.getInstance().postFrameCallback(this); if (if (still != null) ++beat % 6 == 0 else due(false) != null) requestRender() }

    fun put(f: Frame): Unit = synchronized(waiting) {
        if (still != null) { giveBack(f.picture); return }
        waiting += f; val now = f.ready
        tracked += now; while (tracked.first() < now - 2_000_000_000L) tracked.removeFirst()
        lags += (now - f.taken) / 1e6f; if (lags.size > 40) lags.removeFirst()
        // Quick shows every picture at once; smooth waits a little so late ones do not cause a stutter.
        val flow = Settings["flow"] / 100
        val want = if (flow < .02f || lags.size < 8) 0f else lags.sorted()[((lags.size - 1) * (.4f + .57f * flow)).toInt()] + 4 * flow
        hold = if (want == 0f) 0f else if (hold == 0f) want else hold + (want - hold) * .05f
        while (waiting.size > if (recorder != null) 8 else 5) { giveBack(waiting.removeFirst().picture); dropped++ }
    }
    fun forgetFrames() = synchronized(waiting) { while (waiting.isNotEmpty()) giveBack(waiting.removeFirst().picture); lags.clear(); hold = 0f }

    /** The newest picture whose time has come. */
    private fun due(take: Boolean): Frame? = synchronized(waiting) {
        val now = SystemClock.elapsedRealtimeNanos(); var n = 0
        while (n < waiting.size && waiting[n].taken + (hold * 1e6).toLong() <= now) n++
        if (n == 0) return null
        if (!take) return waiting[n - 1]
        if (recorder != null) return waiting.removeFirst() // a video should not skip pictures
        repeat(n - 1) { giveBack(waiting.removeFirst().picture) }
        waiting.removeFirst()
    }

    fun setAvatar(a: Avatar?) = queueEvent { avatar = a; Face.meet(a); painter.setAvatar(a); requestRender() }
    /** Shows one picture of a clip instead of the camera; null goes back to the camera. `then` runs once it has been drawn. */
    fun showStill(f: Frame?, then: (() -> Unit)? = null) { forgetFrames(); still = f; drawn = then; if (f == null) queueEvent { last = null }; requestRender() }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) { painter.start(); painter.setAvatar(avatar); loaded = null }
    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { viewW = w; viewH = h }

    override fun onDrawFrame(gl: GL10?) {
        val t0 = System.nanoTime()
        val s = still; val f = s ?: due(true)
        painter.graded = s == null; painter.tight = !Trial.whole
        if (f != null) {
            if (s == null || loaded !== s) { loaded = s; painter.picture(f.picture) }
            painter.size(f.w, f.h)
            val dt = if (s != null) .033f else ((f.taken - lastTime) / 1e9f).coerceIn(.008f, .1f); lastTime = f.taken
            if (last?.mirror != f.mirror || (last !== f && s != null)) painter.look.forget()
            painter.look.learn(f.light, .3f)
            if (f.light != null) lit = f.light
            val ask = if (s == null) wanted else null; val copy = if (ask != null) f.picture.copy(Bitmap.Config.ARGB_8888, false) else null
            if (s == null) giveBack(f.picture)
            // A face that is missing for a blink keeps its place; after that it counts as lost.
            if (s == null) {
                val k = sure
                if (f.head != null) sure = f else if (k != null && k.mirror == f.mirror && f.taken - k.taken < 150_000_000L) { f.head = k.head; f.raw = k.raw }
                f.hide = hideLost && f.head == null
            }
            if (ask != null && copy != null) { wanted = null; ask(Frame(copy, f.turn, f.mirror, f.taken, f.born).also { it.head = f.head; it.raw = f.raw; it.light = lit }) }
            painter.head(if (f.hide) null else f.head, f.shapes?.invoke() ?: Face.shape(f.raw ?: emptyMap(), if (s == null) talk(f) else 0f, if (s == null) swing(f) else 0f, if (s == null) voice.at(f.taken / 1000) else null), dt, avatarOn)
            last = f
            if (s == null) {
                recorder?.let { r -> r.picture(f.taken) { painter.blend(f.head, f.turn, false, 0, 0, r.w, r.h, easeOff, f.hide) } }
                val now = SystemClock.elapsedRealtimeNanos()
                synchronized(waiting) {
                    shown += now; while (shown.first() < now - 2_000_000_000L) shown.removeFirst()
                    delay += ((now - f.taken) / 1e6f - delay) * .1f; tracking += (f.tracking - tracking) * .1f
                }
            }
        }
        val p = last
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, 0); G.glViewport(0, 0, viewW, viewH); G.glClearColor(.04f, .03f, .03f, 1f); G.glClear(G.GL_COLOR_BUFFER_BIT)
        if (p != null) {
            val k = min(viewW / p.w.toFloat(), viewH / p.h.toFloat()); val w = (p.w * k).toInt(); val h = (p.h * k).toInt()
            // Upright pictures start right below the clock and run down behind the buttons; wide ones sit in the middle of the free space.
            val top = if (h > viewH * .6f) min(topEdge, viewH - h) else max(0, (viewH - floor - h) / 2 + topEdge / 2)
            rise(p, top, w, h, s != null); placed = Placed((viewW - w) / 2f, top - lift, w, h, p.turn, p.mirror)
            painter.blend(if (p.hide) null else p.head, p.turn, p.mirror, (viewW - w) / 2, viewH - h - top + lift.toInt(), w, h, easeOff, p.hide)
        }
        if (f != null) drawing += ((System.nanoTime() - t0) / 1e6f - drawing) * .1f
        if (s != null && s === still) drawn?.let { drawn = null; post(it) }
    }

    private class Placed(val x: Float, val y: Float, val w: Int, val h: Int, val turn: Int, val mirror: Boolean)
    @Volatile private var placed: Placed? = null
    /** Which place of the camera's own, sideways picture lies under this point of the screen; both from 0 to 1. Null beside the picture. */
    fun under(x: Float, y: Float): FloatArray? {
        val p = placed ?: return null; val v = (y - p.y) / p.h; var u = (x - p.x) / p.w
        if (u !in 0f..1f || v !in 0f..1f) return null
        if (p.mirror) u = 1 - u
        val (tx, ty) = Shaders.turn(p.turn); return floatArrayOf(tx[0] * u + tx[1] * v + tx[2], ty[0] * u + ty[1] * v + ty[2])
    }

    /** Hears what the microphone hears, while live listening or recording is on. Keeps three seconds of numbers, no sound. */
    val voice = Voice(48_000, 300)
    private val gaps = ArrayDeque<Pair<Long, Float>>()
    private fun swing(f: Frame): Float {
        val x = f.raw?.get("lipGap") ?: return 0f
        gaps += f.taken to x; while (gaps.first().first < f.taken - 400_000_000L || gaps.first().first > f.taken) gaps.removeFirst()
        return Swing.of(x, gaps.minOf { it.second }, gaps.maxOf { it.second })
    }

    /** Height of the status bar and of the buttons at the bottom, in pixels. */
    @Volatile var topEdge = 0
    @Volatile var floor = 0
    /** Where an open panel begins, counted from the top; 0 when there is none. */
    @Volatile var cover = 0
    private var lift = 0f; private var aim = 0f
    /** Moves the picture up just enough to keep the chin above an open panel. Small head movements do not move it again. */
    private fun rise(p: Frame, top: Int, w: Int, h: Int, now: Boolean) {
        val m = p.head; val c = cover
        if (c == 0) aim = 0f else if (m != null && !p.hide) {
            val q = M4.point(M4.perspective(FOV, w / h.toFloat(), 1f, 1000f), m[12], m[13], m[14])
            val chin = top + (.5f - q[1] / q[3] * .5f) * h + 13f * Settings["size"] / 100 / max(10f, -m[14]) / (2 * tan(FOV * PI / 360)).toFloat() * h
            val need = (chin - c + h * .015f).coerceIn(0f, h * .32f); if (abs(need - aim) > h * .05f || aim == 0f) aim = need
        }
        lift = if (now || abs(aim - lift) < 1) aim else lift + (aim - lift) * .22f
    }

    private var openAt = 0L; private var openBy = 0f
    /** How clearly the mouth was open within the last third of a second. */
    private fun talk(f: Frame): Float {
        val g = ((f.raw?.get("lipGap") ?: 0f) / .03f).coerceAtMost(1f)
        if (g > .3f) { openAt = f.taken; openBy = g }
        return if (f.taken - openAt < 350_000_000L) openBy else 0f
    }

    fun stats(): Stats = synchronized(waiting) {
        fun rate(l: ArrayDeque<Long>) = if (l.size < 6 || SystemClock.elapsedRealtimeNanos() - l.last() > 1_000_000_000L) 0 else Math.round((l.size - 1) * 1e9f / (l.last() - l.first()))
        Stats(rate(shown), rate(tracked), Math.round(delay), Math.round(tracking), drawing, painter.w, painter.h, last?.head != null && last?.hide != true)
    }
}
