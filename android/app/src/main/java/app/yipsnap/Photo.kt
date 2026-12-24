package app.yipsnap

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.opengl.GLES30 as G
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** A picture from the phone that waits to be saved with the avatar. `full` is the picture itself, `view` a smaller one for the screen. */
class Photo { @Volatile var cancel = false; var full: Frame? = null; var view: Frame? = null }

/** Puts the avatar on single pictures, taken with the camera or chosen from the phone. Use it on one thread only. */
class Photos(private val context: Context) {
    private var follower: Follower? = null
    private var avatar: Avatar? = null
    private var stamp = ""
    /** What was saved last, for finding faults. Holds sizes only. */
    var note = ""; private set

    /** Reads a head file once and keeps it until another one is wanted. */
    fun avatar(f: File): Avatar {
        val s = "${f.path} ${f.lastModified()} ${f.length()}"
        return avatar?.takeIf { s == stamp } ?: Avatar(f.readBytes()).also { avatar = it; stamp = s }
    }

    /** Opens a picture upright, as its file says, and not larger than needed. */
    fun open(uri: Uri): Frame {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val k = OUT / max(info.size.width, info.size.height).toFloat()
            if (k < 1) d.setTargetSize(max(1, (info.size.width * k).toInt()), max(1, (info.size.height * k).toInt()))
        }
        return Frame(if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false), 0, false, 0, 0)
    }

    /** An upright copy whose long side has at most this many pixels. */
    fun small(f: Frame, side: Int): Bitmap {
        val k = min(1f, side / max(f.w, f.h).toFloat()); val w = max(1, (f.w * k).toInt()); val h = max(1, (f.h * k).toInt())
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(f.picture, Matrix().apply {
            postTranslate(-f.picture.width / 2f, -f.picture.height / 2f); postRotate(f.turn.toFloat()); postScale(k, k); postTranslate(w / 2f, h / 2f) }, Paint(Paint.FILTER_BITMAP_FLAG)) }
    }

    /** Looks for the face in this very picture. */
    fun study(f: Frame) {
        val r = (follower ?: Follower(context, single = true).also { follower = it }).follow(small(f, 1280), 0, true)
        f.head = r.head; f.raw = r.raw; f.light = r.light
    }

    /** Draws the picture with the avatar and saves it. The gallery shows it only after `publish`. */
    fun make(f: Frame, avatar: Avatar?, on: Boolean, name: String, graded: Boolean = false): Uri {
        val b = draw(f, avatar, on, graded); val r = context.contentResolver
        val uri = r.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/YipSnap"); put(MediaStore.Images.Media.IS_PENDING, 1) }) ?: throw IllegalStateException("the gallery did not accept a new picture")
        var ok = false
        try { r.openOutputStream(uri)!!.use { check(b.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "the picture could not be written" } }; ok = true } finally { if (!ok) r.delete(uri, null, null) }
        note = "${b.width} × ${b.height} from ${f.w} × ${f.h}"; b.recycle()
        return uri
    }

    private fun draw(f: Frame, avatar: Avatar?, on: Boolean, graded: Boolean): Bitmap {
        val k = min(1f, OUT / max(f.w, f.h).toFloat()); val w = max(1, (f.w * k).toInt()); val h = max(1, (f.h * k).toInt())
        val q = min(1f, LAYER / max(w, h).toFloat()) // the head is drawn a little smaller than a very large picture, to save memory
        val egl = Egl(); val painter = Painter(); var sheet: android.opengl.EGLSurface? = null
        try {
            painter.graded = graded; painter.start(); painter.setAvatar(avatar); avatar?.bounce(null, 0f)
            painter.picture(f.picture); painter.size(max(1, (w * q).toInt()), max(1, (h * q).toInt())); painter.look.learn(f.light, 1f)
            painter.head(f.head, f.raw?.let { Face.shape(it) } ?: emptyMap(), .033f, on)
            sheet = egl.sheet(w, h); egl.use(sheet); painter.blend(f.head, f.turn, false, 0, 0, w, h)
            val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); G.glReadPixels(0, 0, w, h, G.GL_RGBA, G.GL_UNSIGNED_BYTE, b); b.position(0)
            val e = G.glGetError(); check(e == 0) { "the picture could not be drawn ($e)" }
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); raw.copyPixelsFromBuffer(b) // its rows run from the bottom up
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); Canvas(out).drawBitmap(raw, Matrix().apply { setScale(1f, -1f); postTranslate(0f, h.toFloat()) }, null)
            raw.recycle(); return out
        } finally { egl.close(sheet) }
    }

    fun close() { follower?.close(); follower = null }

    private companion object { const val OUT = 3072; const val LAYER = 2048 }
}
