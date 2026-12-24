package app.yipsnap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker

class Found(val head: FloatArray?, val raw: Map<String, Float>?, val light: Light?)

/** Finds one face in upright pictures. Make it, use it and close it on the same thread, with rising times. `single` is for pictures that have nothing to do with each other. */
class Follower(context: Context, private val single: Boolean = false) {
    private val tiny = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(48 * 48)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tracker = FaceLandmarker.createFromOptions(context, FaceLandmarker.FaceLandmarkerOptions.builder()
        .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").setDelegate(Delegate.CPU).build())
        .setRunningMode(if (single) RunningMode.IMAGE else RunningMode.VIDEO).setNumFaces(1).setOutputFaceBlendshapes(true).setOutputFacialTransformationMatrixes(true).build())

    fun follow(s: Bitmap, ms: Long, wantLight: Boolean): Found {
        val p = BitmapImageBuilder(s).build(); val r = if (single) tracker.detect(p) else tracker.detectForVideo(p, ms)
        val points = r.faceLandmarks().firstOrNull()
        return Found(r.facialTransformationMatrixes().orElse(null)?.firstOrNull()?.let { M4.columns(it) },
            r.faceBlendshapes().orElse(null)?.firstOrNull()?.associateTo(HashMap()) { it.categoryName() to it.score() }?.also { m -> if (points != null) { m["lipGap"] = gap(points, s.width, s.height); r.facialTransformationMatrixes().orElse(null)?.firstOrNull()?.let { h -> m["lipCorner"] = corner(points, s.width, s.height, M4.columns(h)) } } },
            if (wantLight) light(s, points?.let { floatArrayOf(it[50].x(), it[50].y(), it[280].x(), it[280].y()) }) else null)
    }
    fun close() = tracker.close()

    /** How far the mouth corners hang below the middle of the lips, measured along the head's own upright so nodding does not count. */
    private fun corner(p: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>, w: Int, h: Int, m: FloatArray): Float {
        fun mid(a: Int, b: Int, f: (com.google.mediapipe.tasks.components.containers.NormalizedLandmark) -> Float) = (f(p[a]) + f(p[b])) / 2
        val x = (mid(13, 14) { it.x() } - mid(61, 291) { it.x() }) * w; val y = -(mid(13, 14) { it.y() } - mid(61, 291) { it.y() }) * h; val z = -(mid(13, 14) { it.z() } - mid(61, 291) { it.z() }) * w
        val k = kotlin.math.sqrt(m[4] * m[4] + m[5] * m[5] + m[6] * m[6])
        return (m[4] * x + m[5] * y + m[6] * z) / k / maxOf(1f, kotlin.math.hypot((p[10].x() - p[152].x()) * w, (p[10].y() - p[152].y()) * h))
    }
    /** Opening between the inner lips, as a share of the face's height. */
    private fun gap(p: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>, w: Int, h: Int): Float {
        fun d(a: Int, b: Int) = kotlin.math.hypot((p[a].x() - p[b].x()) * w, (p[a].y() - p[b].y()) * h)
        return (d(13, 14) + d(82, 87) + d(312, 317)) / 3 / maxOf(1f, d(10, 152))
    }

    private fun light(s: Bitmap, cheeks: FloatArray?): Light {
        Canvas(tiny).drawBitmap(s, null, android.graphics.Rect(0, 0, 48, 48), paint)
        tiny.getPixels(pixels, 0, 48, 0, 0, 48, 48)
        val c = FloatArray(3)
        for (p in pixels) { c[0] += (p shr 16 and 255).toFloat(); c[1] += (p shr 8 and 255).toFloat(); c[2] += (p and 255).toFloat() }
        fun at(fx: Float, fy: Float): Float {
            val x = Math.round(fx * 48); val y = Math.round(fy * 48); var v = 0f; var n = 0
            for (a in x - 1..x + 1) for (b in y - 1..y + 1) if (a in 0..47 && b in 0..47) { val p = pixels[b * 48 + a]; v += (p shr 16 and 255) * .3f + (p shr 8 and 255) * .59f + (p and 255) * .11f; n++ }
            return if (n > 0) v / n else 0f
        }
        var side = 0f
        if (cheeks != null) { val l = at(cheeks[0], cheeks[1]); val r = at(cheeks[2], cheeks[3]); if (l + r > 20) side = ((r - l) / (l + r) * 3).coerceIn(-1f, 1f); if (cheeks[2] < cheeks[0]) side = -side }
        return Light(FloatArray(3) { c[it] / (48 * 48 * 255) }, side)
    }
}
