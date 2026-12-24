package app.yipsnap

import android.graphics.Bitmap
import android.opengl.GLES30 as G
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Portrait {
    /** A small picture of the whole head, long ears included. */
    fun of(a: Avatar): Bitmap? {
        val egl = Egl()
        try {
            val n = 900; val painter = Painter(); painter.start(); painter.setAvatar(a); painter.size(n, n)
            painter.head(M4.move(M4.id(), 0f, -8f, -95f), mapOf("mouthSmileLeft" to .4f, "mouthSmileRight" to .4f), .033f, true); a.bounce(null, 0f)
            val b = ByteBuffer.allocateDirect(n * n * 4).order(ByteOrder.nativeOrder()); painter.readHead(b); check(G.glGetError() == 0) { "the preview could not be drawn" }
            val px = IntArray(n * n); b.asIntBuffer().get(px) // rows from the bottom up, bytes R G B A
            var l = n; var r = -1; var lo = n; var hi = -1
            for (y in 0 until n) for (x in 0 until n) if (px[y * n + x] ushr 24 > 40) { if (x < l) l = x; if (x > r) r = x; if (y < lo) lo = y; if (y > hi) hi = y }
            if (r - l < 20) return null
            val w = r - l + 1; val h = hi - lo + 1
            val out = IntArray(w * h) { i -> val c = px[(lo + h - 1 - i / w) * n + l + i % w]; (c and 0xff00ff00.toInt()) or (c and 0xff shl 16) or (c shr 16 and 0xff) }
            val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, w, 0, 0, w, h) }
            val k = 256f / w; return Bitmap.createScaledBitmap(full, 256, maxOf(1, (h * k).toInt()), true)
        } finally { egl.close() }
    }
    /** The same for the avatar buttons: at most square, with long ears cut off so the face stays large. */
    fun face(whole: Bitmap): Bitmap { val h = minOf(whole.width, whole.height); return Bitmap.createBitmap(whole, 0, whole.height - h, whole.width, h) }
}
