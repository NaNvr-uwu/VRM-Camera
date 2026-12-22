package app.vrmcamera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30 as G
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.Choreographer
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    private var fresh = true
    private val look = Look()
    private var last: Frame? = null
    private var lastTime = 0L
    private val shown = ArrayDeque<Long>(); private val tracked = ArrayDeque<Long>()
    private var delay = 0f; private var tracking = 0f; private var drawing = 0f

    private var headP = 0; private var mixP = 0; private var film = 0; private var layer = 0
    private var filmW = 0; private var filmH = 0; private var W = 0; private var H = 0; private var viewW = 1; private var viewH = 1
    private val fbo = IntArray(2); private val rbo = IntArray(2)
    private class Mesh(val vao: Int, val points: Int, val count: Int, val texture: Int, val part: Avatar.Part)
    private var meshes = emptyList<Mesh>()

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
    override fun doFrame(t: Long) { Choreographer.getInstance().postFrameCallback(this); if (due(false) != null) requestRender() }

    fun put(f: Frame) = synchronized(waiting) {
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

    fun setAvatar(a: Avatar?) = queueEvent { avatar = a; fresh = true; requestRender() }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        headP = program(Shaders.HEAD_V, Shaders.HEAD_F); mixP = program(Shaders.MIX_V, Shaders.MIX_F)
        film = 0; layer = 0; filmW = 0; W = 0; meshes = emptyList(); fresh = true
        G.glDisable(G.GL_DITHER)
    }
    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { viewW = w; viewH = h }

    override fun onDrawFrame(gl: GL10?) {
        val t0 = System.nanoTime()
        val f = due(true)
        if (f != null) {
            upload(f); sizes(f)
            val dt = ((f.taken - lastTime) / 1e9f).coerceIn(.008f, .1f); lastTime = f.taken
            if (last?.mirror != f.mirror) look.forget()
            look.learn(f.light, .3f)
            giveBack(f.picture)
            drawHead(f, dt)
            last = f
            // Inside `picture`, framebuffer 0 is the video's own surface.
            recorder?.let { r -> r.picture(f.taken) { G.glBindFramebuffer(G.GL_FRAMEBUFFER, 0); blend(f, 0, 0, r.w, r.h, false) } }
            val now = SystemClock.elapsedRealtimeNanos()
            synchronized(waiting) {
                shown += now; while (shown.first() < now - 2_000_000_000L) shown.removeFirst()
                delay += ((now - f.taken) / 1e6f - delay) * .1f; tracking += (f.tracking - tracking) * .1f
            }
        }
        val s = last
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, 0); G.glViewport(0, 0, viewW, viewH); G.glClearColor(.04f, .03f, .03f, 1f); G.glClear(G.GL_COLOR_BUFFER_BIT)
        if (s != null) { val k = min(viewW / s.w.toFloat(), viewH / s.h.toFloat()); val w = (s.w * k).toInt(); val h = (s.h * k).toInt(); blend(s, (viewW - w) / 2, (viewH - h) / 2, w, h, s.mirror) }
        if (f != null) drawing += ((System.nanoTime() - t0) / 1e6f - drawing) * .1f
    }

    private fun drawHead(f: Frame, dt: Float) {
        val a = avatar; val head = f.head
        if (fresh) { meshes.forEach { G.glDeleteVertexArrays(1, intArrayOf(it.vao), 0); G.glDeleteBuffers(1, intArrayOf(it.points), 0); G.glDeleteTextures(1, intArrayOf(it.texture), 0) }; meshes = a?.let(::build) ?: emptyList(); fresh = false }
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, fbo[0]); G.glViewport(0, 0, W, H)
        G.glEnable(G.GL_DEPTH_TEST); G.glDisable(G.GL_CULL_FACE); G.glDisable(G.GL_BLEND)
        G.glClearColor(0f, 0f, 0f, 0f); G.glClear(G.GL_COLOR_BUFFER_BIT or G.GL_DEPTH_BUFFER_BIT)
        look.update(max(W, H))
        a?.bounce(head, dt)
        if (a != null && head != null && avatarOn) {
            a.move(Face.shape(f.raw ?: emptyMap()))
            G.glUseProgram(headP)
            G.glUniformMatrix4fv(G.glGetUniformLocation(headP, "model"), 1, false, a.place(head), 0)
            G.glUniformMatrix4fv(G.glGetUniformLocation(headP, "view"), 1, false, M4.perspective(FOV, W / H.toFloat(), 1f, 1000f), 0)
            G.glUniform3fv(G.glGetUniformLocation(headP, "uTint"), 1, look.tint, 0); G.glUniform3fv(G.glGetUniformLocation(headP, "uSun"), 1, look.sun, 0)
            G.glUniform1f(G.glGetUniformLocation(headP, "uColour"), look.colour); G.glUniform1f(G.glGetUniformLocation(headP, "uShade"), look.shade)
            G.glUniform1i(G.glGetUniformLocation(headP, "map"), 0); G.glActiveTexture(G.GL_TEXTURE0)
            for (m in meshes) {
                G.glBindVertexArray(m.vao); G.glBindBuffer(G.GL_ARRAY_BUFFER, m.points)
                G.glBufferData(G.GL_ARRAY_BUFFER, m.part.count * 24, m.part.out, G.GL_STREAM_DRAW)
                G.glBindTexture(G.GL_TEXTURE_2D, m.texture); G.glUniform4fv(G.glGetUniformLocation(headP, "base"), 1, m.part.colour, 0)
                G.glDrawElements(G.GL_TRIANGLES, m.count, G.GL_UNSIGNED_INT, 0)
            }
            G.glBindVertexArray(0)
        }
        G.glDisable(G.GL_DEPTH_TEST)
        G.glBindFramebuffer(G.GL_READ_FRAMEBUFFER, fbo[0]); G.glBindFramebuffer(G.GL_DRAW_FRAMEBUFFER, fbo[1])
        G.glBlitFramebuffer(0, 0, W, H, 0, 0, W, H, G.GL_COLOR_BUFFER_BIT, G.GL_NEAREST)
        G.glInvalidateFramebuffer(G.GL_READ_FRAMEBUFFER, 2, intArrayOf(G.GL_COLOR_ATTACHMENT0, G.GL_DEPTH_ATTACHMENT), 0)
        G.glBindTexture(G.GL_TEXTURE_2D, layer); G.glGenerateMipmap(G.GL_TEXTURE_2D)
    }

    /** Puts camera picture and avatar together. Works for the screen now and for recording later. */
    private fun blend(f: Frame, x: Int, y: Int, w: Int, h: Int, mirror: Boolean) {
        G.glViewport(x, y, w, h); G.glUseProgram(mixP)
        fun u(n: String) = G.glGetUniformLocation(mixP, n)
        G.glActiveTexture(G.GL_TEXTURE0); G.glBindTexture(G.GL_TEXTURE_2D, film); G.glUniform1i(u("film"), 0)
        G.glActiveTexture(G.GL_TEXTURE1); G.glBindTexture(G.GL_TEXTURE_2D, layer); G.glUniform1i(u("layer"), 1); G.glActiveTexture(G.GL_TEXTURE0)
        val (tx, ty) = Shaders.turn(f.turn); G.glUniform3fv(u("turnX"), 1, tx, 0); G.glUniform3fv(u("turnY"), 1, ty, 0)
        G.glUniform1f(u("mirror"), if (mirror) 1f else 0f); G.glUniform2f(u("px"), 1f / W, 1f / H)
        G.glUniform1f(u("soft"), if (easeOff) 0f else look.soft); G.glUniform1f(u("shadow"), if (easeOff) 0f else look.shadow)
        val m = f.head
        if (m != null) {
            val p = M4.point(M4.perspective(FOV, W / H.toFloat(), 1f, 1000f), m[12], m[13], m[14])
            G.glUniform2f(u("mid"), p[0] / p[3] * .5f + .5f, p[1] / p[3] * .5f + .5f)
            G.glUniform1f(u("head"), (28 * Settings["size"] / 100 / max(10f, -m[14]) / (2 * tan(FOV * PI / 360)) * H).toFloat())
        } else { G.glUniform2f(u("mid"), .5f, .5f); G.glUniform1f(u("head"), 1f) }
        G.glDrawArrays(G.GL_TRIANGLES, 0, 3)
    }

    private fun upload(f: Frame) {
        val b = f.picture
        if (film == 0) film = texture(false)
        G.glBindTexture(G.GL_TEXTURE_2D, film)
        if (filmW != b.width || filmH != b.height) { GLUtils.texImage2D(G.GL_TEXTURE_2D, 0, b, 0); filmW = b.width; filmH = b.height } else GLUtils.texSubImage2D(G.GL_TEXTURE_2D, 0, 0, 0, b)
    }

    private fun sizes(f: Frame) {
        if (W == f.w && H == f.h) return
        if (layer != 0) { G.glDeleteTextures(1, intArrayOf(layer), 0); G.glDeleteFramebuffers(2, fbo, 0); G.glDeleteRenderbuffers(2, rbo, 0) }
        W = f.w; H = f.h
        layer = texture(true); G.glTexStorage2D(G.GL_TEXTURE_2D, 32 - Integer.numberOfLeadingZeros(max(W, H)), G.GL_RGBA8, W, H)
        G.glGenFramebuffers(2, fbo, 0); G.glGenRenderbuffers(2, rbo, 0)
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, fbo[0])
        G.glBindRenderbuffer(G.GL_RENDERBUFFER, rbo[0]); G.glRenderbufferStorageMultisample(G.GL_RENDERBUFFER, 4, G.GL_RGBA8, W, H); G.glFramebufferRenderbuffer(G.GL_FRAMEBUFFER, G.GL_COLOR_ATTACHMENT0, G.GL_RENDERBUFFER, rbo[0])
        G.glBindRenderbuffer(G.GL_RENDERBUFFER, rbo[1]); G.glRenderbufferStorageMultisample(G.GL_RENDERBUFFER, 4, G.GL_DEPTH_COMPONENT24, W, H); G.glFramebufferRenderbuffer(G.GL_FRAMEBUFFER, G.GL_DEPTH_ATTACHMENT, G.GL_RENDERBUFFER, rbo[1])
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, fbo[1]); G.glFramebufferTexture2D(G.GL_FRAMEBUFFER, G.GL_COLOR_ATTACHMENT0, G.GL_TEXTURE_2D, layer, 0)
    }

    private fun build(a: Avatar): List<Mesh> = a.parts.map { p ->
        val ids = IntArray(4); G.glGenVertexArrays(1, ids, 0); G.glGenBuffers(3, ids, 1)
        G.glBindVertexArray(ids[0])
        G.glBindBuffer(G.GL_ARRAY_BUFFER, ids[1]); G.glEnableVertexAttribArray(0); G.glVertexAttribPointer(0, 3, G.GL_FLOAT, false, 24, 0); G.glEnableVertexAttribArray(1); G.glVertexAttribPointer(1, 3, G.GL_FLOAT, false, 24, 12)
        val uv = ByteBuffer.allocateDirect(p.uv.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(p.uv).apply { position(0) }
        G.glBindBuffer(G.GL_ARRAY_BUFFER, ids[2]); G.glBufferData(G.GL_ARRAY_BUFFER, p.uv.size * 4, uv, G.GL_STATIC_DRAW); G.glEnableVertexAttribArray(2); G.glVertexAttribPointer(2, 2, G.GL_FLOAT, false, 0, 0)
        val tri = ByteBuffer.allocateDirect(p.tri.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().put(p.tri).apply { position(0) }
        G.glBindBuffer(G.GL_ELEMENT_ARRAY_BUFFER, ids[3]); G.glBufferData(G.GL_ELEMENT_ARRAY_BUFFER, p.tri.size * 4, tri, G.GL_STATIC_DRAW)
        G.glBindVertexArray(0)
        val t = texture(true); G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_S, G.GL_REPEAT); G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_T, G.GL_REPEAT)
        val image = a.images.getOrNull(p.image)
        val b = image?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inScaled = false; inPremultiplied = false }) } ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
        // Uploaded by hand because Android refuses pictures whose colours are not premultiplied.
        val px = ByteBuffer.allocateDirect(b.width * b.height * 4).order(ByteOrder.nativeOrder()); val argb = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
        argb.copyPixelsToBuffer(px); px.position(0)
        G.glTexImage2D(G.GL_TEXTURE_2D, 0, G.GL_RGBA, b.width, b.height, 0, G.GL_RGBA, G.GL_UNSIGNED_BYTE, px); G.glGenerateMipmap(G.GL_TEXTURE_2D)
        Mesh(ids[0], ids[1], p.tri.size, t, p)
    }

    private fun texture(mip: Boolean): Int {
        val t = IntArray(1); G.glGenTextures(1, t, 0); G.glBindTexture(G.GL_TEXTURE_2D, t[0])
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MIN_FILTER, if (mip) G.GL_LINEAR_MIPMAP_LINEAR else G.GL_LINEAR); G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_MAG_FILTER, G.GL_LINEAR)
        G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_S, G.GL_CLAMP_TO_EDGE); G.glTexParameteri(G.GL_TEXTURE_2D, G.GL_TEXTURE_WRAP_T, G.GL_CLAMP_TO_EDGE)
        return t[0]
    }
    private fun program(v: String, f: String): Int {
        val p = G.glCreateProgram()
        for ((type, src) in listOf(G.GL_VERTEX_SHADER to v, G.GL_FRAGMENT_SHADER to f)) {
            val s = G.glCreateShader(type); G.glShaderSource(s, src); G.glCompileShader(s); val ok = IntArray(1); G.glGetShaderiv(s, G.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + G.glGetShaderInfoLog(s) }; G.glAttachShader(p, s)
        }
        G.glLinkProgram(p); val ok = IntArray(1); G.glGetProgramiv(p, G.GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { "shader: " + G.glGetProgramInfoLog(p) }
        return p
    }

    fun stats(): Stats = synchronized(waiting) {
        fun rate(l: ArrayDeque<Long>) = if (l.size < 6 || SystemClock.elapsedRealtimeNanos() - l.last() > 1_000_000_000L) 0 else Math.round((l.size - 1) * 1e9f / (l.last() - l.first()))
        Stats(rate(shown), rate(tracked), Math.round(delay), Math.round(tracking), drawing, W, H, last?.head != null)
    }
}
