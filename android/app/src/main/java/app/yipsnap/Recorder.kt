package app.yipsnap

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Surface
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Writes one video with sound to the gallery. Pictures arrive on the drawing thread with the time the camera took them,
 * and sound carries the time the microphone heard it, on the same clock. So both stay together however long the drawing took.
 * A pause is a piece of that clock that is left out: nothing from it is written, and everything later moves up by its length.
 */
class Recorder(private val context: Context, val w: Int, val h: Int, private val sound: Boolean, soft: Boolean, private val style: Int, private val front: Boolean, private val voice: Voice?, private val done: (Recorder, Uri?, String?) -> Unit) {
    private val video: MediaCodec = if (soft) try { MediaCodec.createByCodecName("c2.android.avc.encoder") } catch (_: Exception) { MediaCodec.createEncoderByType("video/avc") } else MediaCodec.createEncoderByType("video/avc")
    private val encoder = video.name
    @Volatile private var stopAt = 0L
    @Volatile private var closed = false
    private val came = intArrayOf(0, 0) // pieces from the picture and sound encoders
    private val ends = arrayOf("open", "open")
    /** True when pictures were drawn but the encoder never returned any. */
    val silent get() = pictures > 5 && came[0] == 0
    /** What happened, for finding faults. */
    fun note() = "$encoder, drawn $pictures, encoded ${came[0]} (${ends[0]}), sound ${came[1]} (${ends[1]}, ${arrayOf("camera", "clear voice", "natural")[style]}, $channels ch${if (aimed) ", aimed" else ""}), file ${if (writing) "open" else "not started"}${if (cuts.isEmpty()) "" else ", paused ${cuts.size} times"}${problem?.let { ", $it" } ?: ""}"
    private var audio: MediaCodec? = null
    private var mic: AudioRecord? = null
    private var channels = 1
    private var aimed = false
    private val uri: Uri
    private val file: android.os.ParcelFileDescriptor
    private val muxer: MediaMuxer
    private var surface: Surface? = null
    private var egl: EGLSurface? = null
    private val lock = Any()
    @Volatile private var writing = false
    @Volatile private var stopping = false
    @Volatile private var first = -1L // time of the first picture, in microseconds, without pauses
    @Volatile private var last = -1L
    @Volatile private var problem: String? = null
    @Volatile var pictures = 0; private set
    @Volatile var waited = 0L; private set
    private var awake = 0L
    private val startedAt = micros()

    /** A pause, from and to in microseconds. It is open while the recording is paused. */
    private class Cut(val from: Long, val to: Long = Long.MAX_VALUE)
    @Volatile private var cuts = emptyList<Cut>()
    private fun micros() = SystemClock.elapsedRealtimeNanos() / 1000
    /** Where a moment lies once the pauses are left out; null if it belongs to a pause. */
    private fun without(us: Long): Long? { var t = us; for (c in cuts) if (us >= c.to) t -= c.to - c.from else if (us > c.from) return null; return t }
    val paused get() = cuts.lastOrNull()?.to == Long.MAX_VALUE
    /** How long the video is so far, in seconds. */
    val seconds get(): Long { val c = cuts.lastOrNull(); val now = if (c != null && c.to == Long.MAX_VALUE) c.from else micros(); return ((without(now) ?: now) - startedAt) / 1_000_000 }
    fun pause() { if (!paused && !stopping) cuts = cuts + Cut(micros()) }
    /** Goes on in the same video. The other camera may be in use by now, so the microphone is aimed again. */
    fun resume(front: Boolean) {
        val c = cuts.lastOrNull() ?: return; if (!paused || stopping) return
        try { mic?.let { aimed = aim(it, front) } } catch (_: Exception) {}
        try { video.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } catch (_: Exception) {} // a new scene begins, so it gets a complete picture
        cuts = cuts.dropLast(1) + Cut(c.from, micros())
    }
    private fun aim(m: AudioRecord, front: Boolean) = m.setPreferredMicrophoneDirection(if (front) MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER else MicrophoneDirection.MIC_DIRECTION_AWAY_FROM_USER)

    private class Sample(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)
    private val tracks = intArrayOf(-1, -1)
    private val early = ArrayList<Sample>()
    private val written = longArrayOf(-1, -1)

    init {
        val name = "YipSnap_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val r = context.contentResolver
        uri = r.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/YipSnap"); put(MediaStore.Video.Media.IS_PENDING, 1)
        }) ?: throw IllegalStateException("the gallery did not accept a new video")
        try {
            file = r.openFileDescriptor(uri, "rw")!!
            muxer = MediaMuxer(file.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            video.configure(MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 30 * .32f).toInt()); setInteger(MediaFormat.KEY_FRAME_RATE, 30); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = video.createInputSurface(); video.start()
        } catch (e: Throwable) { r.delete(uri, null, null); video.release(); throw e }
        val listening = if (sound) try { openMic(); true } catch (e: Throwable) { problem = "without sound: ${e.message}"; audio?.release(); audio = null; mic?.release(); mic = null; false } else false
        val a = if (listening) thread(name = "sound") { guard { listen() } } else null
        val v = thread(name = "video") { guard { drain(video, 0, true) } }
        thread(name = "finish") { v.join(); finish(); a?.join(4000); close() }
    }

    @SuppressLint("MissingPermission")
    private fun openMic() {
        val source = when (style) { 1 -> MediaRecorder.AudioSource.VOICE_COMMUNICATION; 2 -> MediaRecorder.AudioSource.MIC; else -> MediaRecorder.AudioSource.CAMCORDER }
        // Two channels keep the phone's microphones apart; mixing them into one can sound hollow. Voice cleaning works on one channel.
        for (n in if (style == 1) intArrayOf(1) else intArrayOf(2, 1)) {
            val shape = if (n == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val size = AudioRecord.getMinBufferSize(RATE, shape, AudioFormat.ENCODING_PCM_16BIT); if (size <= 0) continue
            val m = try { AudioRecord(source, RATE, shape, AudioFormat.ENCODING_PCM_16BIT, maxOf(size * 4, RATE * n)) } catch (_: Exception) { continue }
            if (m.state == AudioRecord.STATE_INITIALIZED) { mic = m; channels = n; break } else m.release()
        }
        checkNotNull(mic) { "the microphone is in use" }
        aimed = aim(mic!!, front)
        audio = MediaCodec.createEncoderByType("audio/mp4a-latm").apply {
            configure(MediaFormat.createAudioFormat("audio/mp4a-latm", RATE, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, 128_000 * channels); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start()
        }
        mic!!.startRecording()
        check(mic!!.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "the microphone is in use" }
    }

    /** Drawing thread: runs `draw` onto the video. */
    fun picture(taken: Long, draw: () -> Unit): Unit = synchronized(lock) {
        val us = taken / 1000
        if (stopping || us <= last || us < awake) return
        val at = without(us) ?: return // pictures from before the pause may still arrive during it, and belong to the video
        val d = EGL14.eglGetCurrentDisplay(); val c = EGL14.eglGetCurrentContext()
        val s = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW); val rs = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        try {
            val e = egl ?: open(d, c).also { egl = it }
            check(EGL14.eglMakeCurrent(d, e, e, c)) { "drawing the video failed (${EGL14.eglGetError()})" }
            draw()
            // The very first picture can take the encoder a moment, so the clock starts with the second one.
            if (pictures == 1) first = at - 33_333
            last = us
            EGLExt.eglPresentationTimeANDROID(d, e, if (pictures == 0) 0 else (at - first) * 1000)
            val t = System.nanoTime()
            check(EGL14.eglSwapBuffers(d, e)) { "drawing the video failed (${EGL14.eglGetError()})" }
            if (pictures == 0) awake = SystemClock.elapsedRealtimeNanos() / 1000 // older pictures waited while the encoder woke up
            pictures++; waited += (System.nanoTime() - t) / 1_000_000
        } catch (e: Throwable) { problem = e.message; finish() }
        finally { EGL14.eglMakeCurrent(d, s, rs, c) }
    }
    private fun open(d: android.opengl.EGLDisplay, c: android.opengl.EGLContext): EGLSurface {
        val id = IntArray(1); EGL14.eglQueryContext(d, c, EGL14.EGL_CONFIG_ID, id, 0)
        val list = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, list, 0, 1, n, 0)
        val e = EGL14.eglCreateWindowSurface(d, list[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(e != null && e != EGL14.EGL_NO_SURFACE) { "this phone could not open the video for drawing (${EGL14.eglGetError()})" }
        return e
    }
    /** Drawing thread, once recording has ended. */
    fun forget() { egl?.let { EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), it) }; egl = null }

    /** Ends the video. May be called from any thread, more than once. */
    fun finish(): Unit = synchronized(lock) { if (!stopping) { stopAt = SystemClock.elapsedRealtime(); stopping = true; try { video.signalEndOfInputStream() } catch (e: Throwable) { problem = problem ?: e.message } } }

    private fun guard(run: () -> Unit) = try { run() } catch (e: Throwable) { problem = problem ?: (e.message ?: e.toString()); finish() }

    private val heard = ShortArray(2048)
    private fun listen() {
        val mic = mic!!; val codec = audio!!; val at = AudioTimestamp(); var frames = 0L; var ended = false; var prev = -1L; var i = -1
        while (!ended) {
            if (i < 0) i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val b = codec.getInputBuffer(i)!!; b.clear()
                val bytes = mic.read(b, minOf(b.capacity(), 4096)); val n = bytes / channels; check(bytes >= 0) { "the microphone stopped" }
                // When was the first of these samples heard?
                val us = if (mic.getTimestamp(at, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) (at.nanoTime + (frames - at.framePosition) * 1_000_000_000L / RATE) / 1000
                    else SystemClock.elapsedRealtimeNanos() / 1000 - n / 2 * 1_000_000L / RATE
                frames += n / 2
                if (voice != null && n > 1) { b.position(0); b.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().get(heard, 0, bytes / 2); b.position(0); voice.feed(heard, n / 2, channels, us) }
                ended = stopping && (last < 0 || us > last || SystemClock.elapsedRealtime() - stopAt > 1500)
                val part = without(us) // null during a pause: what was heard is not written, and the next piece uses the same buffer
                if (part != null || ended) {
                    val t = maxOf(part ?: 0, prev + 1); prev = t
                    codec.queueInputBuffer(i, 0, if (part == null) 0 else bytes, t, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0); i = -1
                }
            }
            drain(codec, 1, ended)
        }
    }

    /** Moves finished pieces into the file. With `all`, keeps going until the encoder says it is finished. */
    private fun drain(codec: MediaCodec, kind: Int, all: Boolean) {
        val info = MediaCodec.BufferInfo(); var heard = SystemClock.elapsedRealtime()
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (all) 20_000 else 0)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!all) return
                // Some phones never announce the end. Everything they gave us is already in the file, so stop waiting.
                if (stopping && SystemClock.elapsedRealtime() - maxOf(heard, stopAt) > 2000) { ends[kind] = "no end signal"; return }
                continue
            }
            heard = SystemClock.elapsedRealtime()
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { ready(kind, codec.outputFormat); continue }
            if (i < 0) continue
                        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) put(kind, codec.getOutputBuffer(i)!!, info)
            codec.releaseOutputBuffer(i, false)
            if (end && !testNoEnd) { ends[kind] = "ended"; return }
        }
    }
    private fun ready(kind: Int, f: MediaFormat) = synchronized(early) {
        if (closed || writing) return@synchronized
        tracks[kind] = muxer.addTrack(f)
        if (tracks[0] >= 0 && (audio == null || tracks[1] >= 0)) { muxer.start(); writing = true; early.forEach { write(it.track, it.data, it.info) }; early.clear() }
    }
    private fun put(kind: Int, b: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(early) {
        if (closed) return@synchronized
        came[kind]++
        if (writing) write(kind, b, info) else {
            b.position(info.offset); b.limit(info.offset + info.size)
            early += Sample(kind, ByteBuffer.allocateDirect(info.size).put(b).apply { flip() }, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) })
        }
    }
    private fun write(kind: Int, b: ByteBuffer, info: MediaCodec.BufferInfo) {
        val t = if (kind == 0) info.presentationTimeUs else info.presentationTimeUs - first
        if (t < 0 || t <= written[kind] || (kind == 1 && first < 0)) return // sound from before the first picture
        written[kind] = t; info.presentationTimeUs = t; info.flags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
        muxer.writeSampleData(tracks[kind], b, info)
    }

    private fun close() {
        synchronized(early) {
            // Without any sound the file was never opened: save the pictures alone rather than nothing.
            if (!writing && tracks[0] >= 0) try { muxer.start(); writing = true; early.forEach { if (it.track == 0) write(0, it.data, it.info) }; problem = problem ?: "the microphone gave no sound" } catch (e: Throwable) { problem = problem ?: e.message }
            closed = true
        }
        var ok = writing && written[0] > 0
        if (!ok && problem == null) problem = if (silent) "the video encoder returned nothing" else "it was too short"
        try { if (writing) muxer.stop() } catch (e: Throwable) { ok = false; problem = problem ?: e.message }
        for (c in arrayOf<() -> Unit>({ muxer.release() }, { file.close() }, { mic?.stop() }, { mic?.release() }, { audio?.stop() }, { audio?.release() }, { video.stop() }, { video.release() }, { surface?.release() })) try { c() } catch (_: Throwable) {}
        val r = context.contentResolver
        if (ok) { if (!publish(r, uri)) problem = problem ?: "it may only show up in your gallery app" } else r.delete(uri, null, null)
        done(this, if (ok) uri else null, problem)
    }
    companion object { private const val RATE = 48_000; @Volatile var testNoEnd = false }
}

/**
 * Makes a finished video or picture visible in the gallery. Android still looks at the file for a moment after it was closed;
 * announcing it during that moment can make the entry disappear. So this waits first and then
 * checks the entry itself, because the file can also be opened while it is still hidden. True once the video is in the list the app reads.
 */
fun publish(r: android.content.ContentResolver, uri: Uri): Boolean {
    Thread.sleep(500)
    repeat(4) {
        try { r.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) } catch (_: Exception) {}
        Thread.sleep(250)
        if (listed(r, uri)) return true
    }
    return false
}
/** Is it in the list, and no longer hidden? */
private fun listed(r: android.content.ContentResolver, uri: Uri): Boolean = try {
    r.query(uri, arrayOf(MediaStore.Video.Media._ID), "is_pending = 0", null, null)?.use { it.moveToFirst() } == true
} catch (_: Exception) { false }

/** Listens without recording, so the live picture can use the voice too. Nothing is saved. */
class Ear(private val voice: Voice) {
    @Volatile private var on = true
    @Volatile var problem: String? = null; private set
    @Volatile var heard = 0L; private set
    private val run = thread(name = "ear") { try { listen() } catch (e: Throwable) { problem = e.message ?: "$e" } }
    @SuppressLint("MissingPermission")
    private fun listen() {
        val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT); check(size > 0) { "no microphone" }
        val mic = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(size * 2, RATE / 2))
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "the microphone is in use" }; mic.startRecording()
            val b = ShortArray(960); val at = AudioTimestamp()
            while (on) {
                val n = mic.read(b, 0, b.size); check(n >= 0) { "the microphone stopped" }
                val us = if (mic.getTimestamp(at, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) (at.nanoTime + (heard - at.framePosition) * 1_000_000_000L / RATE) / 1000 else SystemClock.elapsedRealtimeNanos() / 1000 - n * 1_000_000L / RATE
                heard += n; if (n > 0) voice.feed(b, n, 1, us)
            }
        } finally { try { mic.stop() } catch (_: Exception) {}; mic.release() }
    }
    /** Lets go of the microphone; waits until it is really free. */
    fun close() { on = false; run.join(600) }
    private companion object { const val RATE = 48_000 }
}
