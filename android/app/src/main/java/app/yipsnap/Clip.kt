package app.yipsnap

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30 as G
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

class Cancelled : Exception("cancelled")

/** Drawing without a screen. */
class Egl {
    val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)!!
    private val config: EGLConfig
    val c: android.opengl.EGLContext
    private val blank: EGLSurface
    init {
        val v = IntArray(2); check(EGL14.eglInitialize(d, v, 0, v, 1)) { "drawing is not available" }
        val l = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, 0x3142, 1, EGL14.EGL_NONE), 0, l, 0, 1, n, 0)
        check(n[0] > 0) { "this phone cannot draw into videos" }; config = l[0]!!
        c = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        blank = EGL14.eglCreatePbufferSurface(d, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        use(blank)
    }
    fun use(s: EGLSurface = blank) = check(EGL14.eglMakeCurrent(d, s, s, c)) { "drawing failed (${EGL14.eglGetError()})" }
    fun window(s: Surface): EGLSurface = EGL14.eglCreateWindowSurface(d, config, s, intArrayOf(EGL14.EGL_NONE), 0).also { check(it != null && it != EGL14.EGL_NO_SURFACE) { "the video could not be opened for drawing" } }
    /** A sheet to draw on that is read back afterwards. */
    fun sheet(w: Int, h: Int): EGLSurface = EGL14.eglCreatePbufferSurface(d, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0).also { check(it != null && it != EGL14.EGL_NO_SURFACE) { "there is not enough memory for this picture" } }
    fun close(vararg s: EGLSurface?) {
        EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        s.forEach { if (it != null) EGL14.eglDestroySurface(d, it) }; EGL14.eglDestroySurface(d, blank); EGL14.eglDestroyContext(d, c)
    }
}

/** Puts the avatar on a video that already exists. First `study` finds the face, then `make` can run as often as wanted. */
class Clip(private val context: Context, private val source: Uri) {
    private val track = Track()
    val stills = ArrayList<Frame>()
    @Volatile var cancel = false
    var note = ""; private set
    private var turn = 0; private var rawW = 0; private var rawH = 0; private var length = 0L; private var frames = 0; private var first = -1L
    private val outW get() = if (turn % 180 == 0) filmW else filmH
    private val outH get() = if (turn % 180 == 0) filmH else filmW
    private var filmW = 0; private var filmH = 0

    /** Decodes the clip and calls `each` for every picture we keep, at most about 30 a second. */
    private fun decode(egl: Egl, each: (Long, FloatArray, Int) -> Unit) {
        val ids = IntArray(1); G.glGenTextures(1, ids, 0); G.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        for (p in intArrayOf(G.GL_TEXTURE_MIN_FILTER, G.GL_TEXTURE_MAG_FILTER)) G.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, G.GL_LINEAR)
        for (p in intArrayOf(G.GL_TEXTURE_WRAP_S, G.GL_TEXTURE_WRAP_T)) G.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p, G.GL_CLAMP_TO_EDGE)
        val listener = HandlerThread("clip pictures").apply { start() }; val arrived = Semaphore(0)
        val pictures = SurfaceTexture(ids[0]).apply { setOnFrameAvailableListener({ arrived.release() }, Handler(listener.looper)) }
        val surface = Surface(pictures); val ex = MediaExtractor(); var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, source, null)
            val i = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") } ?: throw IllegalStateException("this file has no video")
            val f = ex.getTrackFormat(i); ex.selectTrack(i)
            turn = if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0
            rawW = f.getInteger(MediaFormat.KEY_WIDTH); rawH = f.getInteger(MediaFormat.KEY_HEIGHT); length = if (f.containsKey(MediaFormat.KEY_DURATION)) min(f.getLong(MediaFormat.KEY_DURATION), LIMIT) else LIMIT
            val k = min(1f, 1920f / max(rawW, rawH)); filmW = (rawW * k / 2).toInt() * 2; filmH = (rawH * k / 2).toInt() * 2
            f.setInteger(MediaFormat.KEY_ROTATION, 0) // turned by us, the same way on every phone
            if (Build.VERSION.SDK_INT >= 31) f.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            val mime = f.getString(MediaFormat.KEY_MIME)!!
            codec = try { MediaCodec.createDecoderByType(mime).apply { configure(f, surface, null, 0); start() } } catch (e: Exception) { throw IllegalStateException("this phone cannot read the clip's format (${mime.substringAfter("/")})") }
            val info = MediaCodec.BufferInfo(); var fed = false; var last = -1L; var start = -1L; var alive = SystemClock.elapsedRealtime(); val fit = FloatArray(16)
            while (true) {
                if (cancel) throw Cancelled()
                while (!fed) {
                    val b = codec.dequeueInputBuffer(0); if (b < 0) break
                    val n = ex.readSampleData(codec.getInputBuffer(b)!!, 0); if (start < 0) start = ex.sampleTime
                    if (n < 0 || ex.sampleTime > start + LIMIT) { codec.queueInputBuffer(b, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { codec.queueInputBuffer(b, 0, n, ex.sampleTime, 0); ex.advance() }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o < 0) { check(SystemClock.elapsedRealtime() - alive < 15_000) { "the clip stopped playing back" }; continue }
                alive = SystemClock.elapsedRealtime()
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0; val t = info.presentationTimeUs
                val keep = !(end && info.size == 0) && (last < 0 || t - last >= 28_300)
                codec.releaseOutputBuffer(o, keep)
                if (keep) {
                    check(arrived.tryAcquire(5, TimeUnit.SECONDS)) { "a picture of the clip got lost" }
                    pictures.updateTexImage(); pictures.getTransformMatrix(fit); last = t; each(t, fit, ids[0])
                }
                if (end) return
            }
        } finally { try { codec?.stop() } catch (_: Exception) {}; codec?.release(); ex.release(); surface.release(); pictures.release(); listener.quitSafely(); G.glDeleteTextures(1, ids, 0) }
    }

    private fun copy(program: Int, texture: Int, fit: FloatArray, turned: Int) {
        G.glUseProgram(program); G.glActiveTexture(G.GL_TEXTURE0); G.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        G.glUniform1i(G.glGetUniformLocation(program, "clip"), 0); G.glUniformMatrix4fv(G.glGetUniformLocation(program, "fit"), 1, false, fit, 0)
        val (x, y) = Shaders.turn(turned); G.glUniform3fv(G.glGetUniformLocation(program, "turnX"), 1, x, 0); G.glUniform3fv(G.glGetUniformLocation(program, "turnY"), 1, y, 0)
        G.glDrawArrays(G.GL_TRIANGLES, 0, 3)
    }

    /** A picture small enough to read back quickly. */
    private inner class Reader(painter: Painter, val w: Int, val h: Int) {
        private val t = painter.texture(false); private val f = IntArray(1); private val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        init { G.glTexImage2D(G.GL_TEXTURE_2D, 0, G.GL_RGBA, w, h, 0, G.GL_RGBA, G.GL_UNSIGNED_BYTE, null); G.glGenFramebuffers(1, f, 0); G.glBindFramebuffer(G.GL_FRAMEBUFFER, f[0]); G.glFramebufferTexture2D(G.GL_FRAMEBUFFER, G.GL_COLOR_ATTACHMENT0, G.GL_TEXTURE_2D, t, 0) }
        fun read(program: Int, texture: Int, fit: FloatArray, into: Bitmap) {
            G.glBindFramebuffer(G.GL_FRAMEBUFFER, f[0]); G.glViewport(0, 0, w, h); copy(program, texture, fit, turn)
            b.position(0); G.glReadPixels(0, 0, w, h, G.GL_RGBA, G.GL_UNSIGNED_BYTE, b); b.position(0); into.copyPixelsFromBuffer(b)
        }
    }

    // ---------- the clip's sound ----------
    @Volatile private var voiceNote = ", no voice in the clip"
    @Volatile private var heard: Pair<Voice, Long>? = null
    /** Decodes the sound once and keeps only what is needed to shape the mouth. */
    private fun hear() {
        val ex = MediaExtractor(); var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, source, null)
            val i = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") } ?: return
            val f = ex.getTrackFormat(i); ex.selectTrack(i); val c = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!); codec = c
            c.configure(f, null, null, 0); c.start()
            var rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); var wide = false; var voice: Voice? = null; var from = 0L
            val info = MediaCodec.BufferInfo(); var fed = false; var pcm = ShortArray(0); var alive = SystemClock.elapsedRealtime()
            while (!cancel) {
                if (!fed) { val b = c.dequeueInputBuffer(5_000); if (b >= 0) { val n = ex.readSampleData(c.getInputBuffer(b)!!, 0)
                    if (n < 0 || ex.sampleTime > LIMIT + 1_000_000) { c.queueInputBuffer(b, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { c.queueInputBuffer(b, 0, n, ex.sampleTime, 0); ex.advance() } } }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { val g = c.outputFormat; rate = g.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = g.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    wide = g.containsKey(MediaFormat.KEY_PCM_ENCODING) && g.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT }
                if (o < 0) { check(SystemClock.elapsedRealtime() - alive < 15_000) { "sound stopped" }; continue }
                alive = SystemClock.elapsedRealtime()
                if (info.size > 0) {
                    val b = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()); b.position(info.offset); b.limit(info.offset + info.size)
                    val n = info.size / if (wide) 4 else 2; if (pcm.size < n) pcm = ShortArray(n)
                    if (wide) { val q = b.asFloatBuffer(); for (k in 0 until n) pcm[k] = (q.get(k) * 32767).coerceIn(-32768f, 32767f).toInt().toShort() } else b.asShortBuffer().get(pcm, 0, n)
                    val v = voice ?: Voice(rate, 40_000).also { voice = it; from = info.presentationTimeUs }
                    v.feed(pcm, n / channels, channels, info.presentationTimeUs)
                }
                c.releaseOutputBuffer(o, false); if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            voice?.let { heard = it to from }
        } finally { try { codec?.stop() } catch (_: Exception) {}; codec?.release(); ex.release() }
    }

    // ---------- step 1 ----------
    /** `stand` replaces a missing face, only for the automatic test. */
    fun study(stand: ((Long) -> Found)? = null, progress: (Float) -> Unit) {
        val began = SystemClock.elapsedRealtime(); val worker = Executors.newSingleThreadExecutor(); var follower: Follower? = null; val egl = Egl(); val painter = Painter()
        try {
            painter.start(); val program = painter.program(Shaders.COPY_V, Shaders.COPY_F)
            val ears = kotlin.concurrent.thread(name = "clip sound") { try { hear() } catch (e: Throwable) { voiceNote = ", voice not used (${e.message})" } }
            worker.submit { follower = Follower(context) }.get()
            var small: Reader? = null; var large: Reader? = null; val pages = arrayOfNulls<Bitmap>(2); val busy = arrayOfNulls<Future<*>>(2); val found = ArrayList<Pair<Frame, Long>>(); var stamp = -1L
            decode(egl) { t, fit, texture ->
                if (first < 0) first = t
                if (small == null) {
                    val k = 640f / max(outW, outH); small = Reader(painter, (outW * k).toInt(), (outH * k).toInt())
                    val q = min(1f, 1280f / max(outW, outH)); large = Reader(painter, (outW * q).toInt(), (outH * q).toInt())
                }
                val i = frames % 2; busy[i]?.get()
                val page = pages[i] ?: Bitmap.createBitmap(small!!.w, small!!.h, Bitmap.Config.ARGB_8888).also { pages[i] = it }
                small!!.read(program, texture, fit, page)
                val at = t - first
                if (stills.size < STILLS && at >= length * (stills.size * 2 + 1) / (STILLS * 2)) {
                    val b = Bitmap.createBitmap(large!!.w, large!!.h, Bitmap.Config.ARGB_8888); large!!.read(program, texture, fit, b)
                    val s = Frame(b, 0, false, at * 1000, 0); stills += s; found += s to at
                }
                stamp = max(stamp + 1, at / 1000); val ms = stamp; val n = frames++
                busy[i] = worker.submit { var r = follower!!.follow(page, ms, n % 12 == 0); if (r.head == null && stand != null) r = stand(at); track.add(at, r.head, r.raw, r.light) }
                if (n % 6 == 0) progress((at.toFloat() / length).coerceIn(0f, 1f))
            }
            busy.forEach { it?.get() }
            check(track.size > 0) { "no face was found in this clip" }
            if (stills.isEmpty()) throw IllegalStateException("this clip is too short")
            while (ears.isAlive) { if (cancel) throw Cancelled(); ears.join(100) }
            heard?.let { (v, from) -> track.voice = v; track.voiceFrom = first; voiceNote = ", voice heard" + if (from > 0) " from ${from / 1000} ms" else "" }
            for ((s, at) in found) { s.shapes = { track.still(at) }; s.head = track.at(at)?.head; s.raw = track.raw(at); s.light = track.light(at) }
            note = "$rawW × $rawH turned $turn, ${"%.1f".format(Locale.US, length / 1e6)} s, face in ${track.size} of $frames pictures, following ${(SystemClock.elapsedRealtime() - began) / 1000} s$voiceNote"
        } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
        finally { worker.execute { follower?.close() }; worker.shutdown(); egl.close() }
    }

    // ---------- step 2 ----------
    fun make(avatar: Avatar, soft: Boolean, hideLost: Boolean, progress: (Float) -> Unit): Uri {
        val began = SystemClock.elapsedRealtime(); val r = context.contentResolver
        val uri = r.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "YipSnap_clip_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/YipSnap"); put(MediaStore.Video.Media.IS_PENDING, 1) }) ?: throw IllegalStateException("the gallery did not accept a new video")
        var ok = false
        try { r.openFileDescriptor(uri, "rw")!!.use { write(it, avatar, soft, hideLost, progress) }; if (!publish(r, uri)) android.util.Log.w("AVATAR", "clip entry unreadable"); ok = true }
        finally { if (!ok) r.delete(uri, null, null) }
        note = note.substringBefore(", making") + ", making ${"%.1f".format(Locale.US, (SystemClock.elapsedRealtime() - began) / 1000f)} s$soundNote"
        return uri
    }
    private var soundNote = ""
    fun markStills(hideLost: Boolean) = stills.forEach { it.hide = hideLost && track.lost(it.taken / 1000) }

    private fun write(file: android.os.ParcelFileDescriptor, avatar: Avatar, soft: Boolean, hideLost: Boolean, progress: (Float) -> Unit) {
        var hidden = 0
        val egl = Egl(); val painter = Painter(); var window: EGLSurface? = null; var codec: MediaCodec? = null; var into: Surface? = null
        val muxer = MediaMuxer(file.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4); val sound = Sound(muxer); var video = -1; var written = -1L; var open = false
        val info = MediaCodec.BufferInfo()
        fun drain(all: Boolean) {
            val c = codec!!; var heard = SystemClock.elapsedRealtime()
            while (true) {
                val i = c.dequeueOutputBuffer(info, if (all) 10_000 else 0)
                if (i == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!all || SystemClock.elapsedRealtime() - heard > 3000) return; continue }
                heard = SystemClock.elapsedRealtime()
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { video = muxer.addTrack(c.outputFormat); sound.join(); muxer.start(); open = true; continue }
                if (i < 0) continue
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && open && info.presentationTimeUs > written) {
                    written = info.presentationTimeUs; info.flags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                    muxer.writeSampleData(video, c.getOutputBuffer(i)!!, info); sound.until(written)
                }
                c.releaseOutputBuffer(i, false); if (end) return
            }
        }
        try {
            painter.start(); painter.setAvatar(avatar); val program = painter.program(Shaders.COPY_V, Shaders.COPY_F); avatar.bounce(null, 0f)
            codec = if (soft) try { MediaCodec.createByCodecName("c2.android.avc.encoder") } catch (_: Exception) { MediaCodec.createEncoderByType("video/avc") } else MediaCodec.createEncoderByType("video/avc")
            codec.configure(MediaFormat.createVideoFormat("video/avc", outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface); setInteger(MediaFormat.KEY_BIT_RATE, min(20_000_000f, outW * outH * 30 * .26f).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, 30); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            into = codec.createInputSurface(); codec.start(); window = egl.window(into); egl.use(window)
            var before = -33_333L; var n = 0
            decode(egl) { t, fit, texture ->
                val at = t - first
                painter.pictureTarget(filmW, filmH); copy(program, texture, fit, 0)
                painter.size(outW, outH); painter.look.learn(track.light(at), if (n == 0) 1f else .05f)
                val hide = hideLost && track.lost(at); if (hide) hidden++
                val p = if (hide) null else track.at(at); painter.head(p?.head, p?.shapes ?: emptyMap(), ((at - before) / 1e6f).coerceIn(.008f, .1f), true); before = at
                painter.blend(p?.head, turn, false, 0, 0, outW, outH, false, hide)
                EGLExt.eglPresentationTimeANDROID(egl.d, window, at * 1000); check(EGL14.eglSwapBuffers(egl.d, window)) { "drawing the video failed (${EGL14.eglGetError()})" }
                drain(false); if (n++ % 6 == 0) progress((at.toFloat() / length).coerceIn(0f, 1f))
            }
            codec.signalEndOfInputStream(); drain(true)
            check(open && written > 0) { "the video encoder returned nothing" }
            sound.until(written + 33_333); muxer.stop(); soundNote = sound.result() + if (hidden > 0) ", $hidden pictures blurred" else ""
        } finally {
            try { codec?.stop() } catch (_: Exception) {}; codec?.release(); egl.close(window); into?.release(); sound.close(); try { muxer.release() } catch (_: Exception) {}
        }
    }

    /** Copies the original sound untouched. */
    private inner class Sound(private val muxer: MediaMuxer) {
        private val ex = MediaExtractor(); private var from = -1; private var to = -1; private var last = -1L
        private var b = ByteBuffer.allocateDirect(1 shl 18); private val info = MediaCodec.BufferInfo(); var note = ", no sound in the clip"
        init { ex.setDataSource(context, source, null); from = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") } ?: -1 }
        fun join() {
            if (from < 0) return
            val f = ex.getTrackFormat(from)
            try { to = muxer.addTrack(f); ex.selectTrack(from); note = ", with sound" } catch (e: Exception) { note = ", sound format ${f.getString(MediaFormat.KEY_MIME)} could not be kept" }
        }
        fun until(t: Long) {
            if (to < 0) return
            while (true) {
                val at = ex.sampleTime - first; if (ex.sampleTrackIndex < 0 || at > t) return // times may start just below zero, so only the track tells the end
                val n = ex.readSampleData(b, 0); if (n < 0) return
                if (at >= 0 && at > last) { info.set(0, n, at, MediaCodec.BUFFER_FLAG_KEY_FRAME); muxer.writeSampleData(to, b, info); last = at }
                ex.advance()
            }
        }
        fun result() = if (to >= 0 && last < 0) ", but its sound was lost" else note
        fun close() = ex.release()
    }

    private companion object { const val LIMIT = 300_000_000L; const val STILLS = 8 }
}
