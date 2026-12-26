package app.yipsnap

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Targa files (.tga), which many avatars bring as textures. Android cannot read them, so they are made into PNG, row by row to need little memory. */
class Targa private constructor(private val b: ByteBuffer) {
    private fun at(i: Int) = b.get(i).toInt() and 255
    private fun two(i: Int) = at(i) or (at(i + 1) shl 8)
    private val kind = at(2) and 7; private val packed = at(2) and 8 != 0
    val width = two(12); val height = two(14)
    private val bits = at(16); private val step = (bits + 7) / 8
    private val paletteBits = at(7); private val paletteFirst = two(3); private val paletteSize = if (at(1) == 1) two(5) else 0
    private val palette = 18 + at(0); private val first = palette + paletteSize * ((paletteBits + 7) / 8)
    private val upsideDown = at(17) and 32 == 0; private val mirrored = at(17) and 16 != 0
    // Where each row begins. In a packed file that can be in the middle of a run: `left` points of it are still to come.
    private val rows = IntArray(height); private val left = IntArray(height); private val same = BooleanArray(height)

    private fun five(v: Int) = (v and 31 shl 3) or (v and 31 shr 2)
    /** The colour at this place of the file as alpha, red, green, blue. */
    private fun colour(i: Int, bits: Int): Int = when (bits) {
        32 -> (at(i + 3) shl 24) or (at(i + 2) shl 16) or (at(i + 1) shl 8) or at(i)
        24 -> (255 shl 24) or (at(i + 2) shl 16) or (at(i + 1) shl 8) or at(i)
        8 -> (255 shl 24) or at(i) * 0x10101
        else -> { val v = two(i); (255 shl 24) or (five(v shr 10) shl 16) or (five(v shr 5) shl 8) or five(v) }
    }
    private fun point(i: Int): Int {
        if (kind == 1) { val n = (if (step == 1) at(i) else two(i)) - paletteFirst; return if (n in 0 until paletteSize) colour(palette + n * ((paletteBits + 7) / 8), paletteBits) else 255 shl 24 }
        if (kind == 3 && step == 2) return (at(i + 1) shl 24) or at(i) * 0x10101 // grey with alpha
        return colour(i, bits)
    }
    /** Goes through one row as it lies in the file and fills `to`, if given. Returns where the next one begins. */
    private fun row(y: Int, to: IntArray?) {
        var i = rows[y]; var n = left[y]; var run = same[y]; var x = 0
        if (!packed) { if (to != null) while (x < width) { to[x] = point(i); i += step; x++ }; if (y + 1 < height) rows[y + 1] = rows[y] + width * step; return }
        while (x < width) {
            if (n == 0) { val h = at(i++); run = h and 128 != 0; n = (h and 127) + 1 }
            val k = minOf(n, width - x)
            if (run) { if (to != null) to.fill(point(i), x, x + k); if (k == n) i += step } else { if (to != null) for (q in 0 until k) to[x + q] = point(i + q * step); i += k * step }
            x += k; n -= k
        }
        if (y + 1 < height) { rows[y + 1] = i; left[y + 1] = n; same[y + 1] = run }
    }
    private fun write(out: OutputStream) {
        rows[0] = first; val line = IntArray(width)
        // Many programs write an alpha that is empty everywhere, which means that there is none.
        val may = if (kind == 1) paletteBits == 32 else bits == 32 || kind == 3 && step == 2; var alpha = false
        for (y in 0 until height) { val look = may && !alpha; row(y, if (look) line else null); if (look) alpha = line.any { it ushr 24 != 0 } }
        // Textures larger than the app can draw are made smaller on the way.
        var s = 1; while (maxOf(width, height) / s > 4096) s *= 2
        val w = maxOf(1, width / s); val h = maxOf(1, height / s); val c = if (alpha) 4 else 3
        fun part(name: String, d: ByteArray, n: Int = d.size) {
            fun number(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
            val t = name.toByteArray(Charsets.ISO_8859_1); val sum = CRC32().apply { update(t); update(d, 0, n) }; out.write(number(n)); out.write(t); out.write(d, 0, n); out.write(number(sum.value.toInt()))
        }
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        part("IHDR", ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(if (alpha) 6 else 2).put(0).put(0).put(0).array())
        val chunk = object : ByteArrayOutputStream(1 shl 16) { fun send(all: Boolean) { if (count > 0 && (all || count >= 1 shl 16)) { part("IDAT", buf, count); reset() } } }
        val press = Deflater(3); val zip = DeflaterOutputStream(chunk, press, 1 shl 14); val raw = ByteArray(1 + w * c)
        for (y in 0 until h) {
            row((y * s).let { if (upsideDown) height - 1 - it else it }, line); raw[0] = 1 // each point is written as the difference to the one before it
            var r = 0; var g = 0; var bl = 0; var a = 0; var o = 1
            for (x in 0 until w) { val v = line[(x * s).let { if (mirrored) width - 1 - it else it }]; val r2 = v shr 16 and 255; val g2 = v shr 8 and 255; val b2 = v and 255
                raw[o] = (r2 - r).toByte(); raw[o + 1] = (g2 - g).toByte(); raw[o + 2] = (b2 - bl).toByte(); r = r2; g = g2; bl = b2
                if (alpha) { val a2 = v ushr 24; raw[o + 3] = (a2 - a).toByte(); a = a2 }; o += c }
            zip.write(raw); chunk.send(false)
        }
        zip.finish(); press.end(); chunk.send(true); part("IEND", ByteArray(0))
    }

    companion object {
        /** A Targa file has no mark at its beginning, so every number there has to make sense. */
        fun isOne(b: ByteBuffer): Boolean {
            if (b.limit() < 19) return false
            fun at(i: Int) = b.get(i).toInt() and 255
            val kind = at(2); val bits = at(16); val w = at(12) or (at(13) shl 8); val h = at(14) or (at(15) shl 8); val colours = at(5) or (at(6) shl 8)
            if (w == 0 || h == 0 || at(1) > 1 || w > 16384 || h > 16384) return false
            val fits = when (kind) { 1, 9 -> at(1) == 1 && (bits == 8 || bits == 16) && at(7) in listOf(15, 16, 24, 32) && colours > 0; 2, 10 -> bits in listOf(15, 16, 24, 32); 3, 11 -> bits == 8 || bits == 16; else -> false }
            val start = 18L + at(0) + if (at(1) == 1) colours * ((at(7) + 7) / 8) else 0
            return fits && if (kind < 8) b.limit() >= start + w.toLong() * h * ((bits + 7) / 8) else b.limit() > start
        }
        /** Writes the texture as a PNG file. */
        fun png(b: ByteBuffer, out: OutputStream) = try { Targa(b).write(out) } catch (e: IndexOutOfBoundsException) { throw IllegalArgumentException("the file is not complete") }
        /** A texture from inside an avatar file, in a kind that Android can read. */
        fun plain(d: ByteArray): ByteArray = if (isPicture(d) || !isOne(ByteBuffer.wrap(d))) d else ByteArrayOutputStream().also { png(ByteBuffer.wrap(d), it) }.toByteArray()
    }
}
