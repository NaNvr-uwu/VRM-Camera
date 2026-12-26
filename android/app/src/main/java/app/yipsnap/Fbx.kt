package app.yipsnap

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.PI

// Reads FBX files, the format VRChat avatars are passed on in. Plain Kotlin without Android, like Core.kt.

/** One entry of an FBX file. Long lists of numbers stay packed until someone asks for them, because an avatar has far more of them than a head needs. */
internal class FbxNode(val name: String, private val data: ByteBuffer, private val values: List<Any?>) {
    class Packed(val type: Char, val count: Int, val squeezed: Boolean, val at: Int, val bytes: Int)
    val children = ArrayList<FbxNode>()
    operator fun get(name: String) = children.firstOrNull { it.name == name }
    fun all(name: String) = children.filter { it.name == name }
    fun text(i: Int) = (values.getOrNull(i) as? String) ?: ""
    fun long(i: Int) = (values.getOrNull(i) as? Number)?.toLong() ?: 0L
    fun number(i: Int) = (values.getOrNull(i) as? Number)?.toDouble() ?: 0.0
    fun raw(i: Int): ByteArray? = (values.getOrNull(i) as? Packed)?.takeIf { it.type == 'R' }?.let { p -> ByteArray(p.bytes).also { o -> val b = data.duplicate(); b.position(p.at); b.get(o) } }

    private fun unpacked(): Pair<Packed, ByteBuffer>? {
        val p = values.firstOrNull() as? Packed ?: return null
        val size = when (p.type) { 'd', 'l' -> 8; 'f', 'i' -> 4; else -> 1 }
        val need = p.count.toLong() * size; require(p.count >= 0 && need < 400_000_000) { "the file is damaged" }
        val raw = ByteArray(p.bytes); data.duplicate().let { b -> b.position(p.at); b.get(raw) }
        val out = if (!p.squeezed) raw else ByteArray(need.toInt()).also { o ->
            val z = Inflater(); try { z.setInput(raw); var n = 0; while (n < o.size) { val k = z.inflate(o, n, o.size - n); if (k == 0) break; n += k }; require(n == o.size) { "the file is damaged" } } finally { z.end() }
        }
        require(out.size >= need) { "the file is damaged" }
        return p to ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
    }
    fun floats(): FloatArray { val (p, b) = unpacked() ?: return FloatArray(0); return FloatArray(p.count) { when (p.type) { 'd' -> b.getDouble(it * 8).toFloat(); 'f' -> b.getFloat(it * 4); 'i' -> b.getInt(it * 4).toFloat(); else -> 0f } } }
    fun ints(): IntArray { val (p, b) = unpacked() ?: return IntArray(0); return IntArray(p.count) { when (p.type) { 'i' -> b.getInt(it * 4); 'l' -> b.getLong(it * 8).toInt(); else -> 0 } } }

    /** The entry of this name in the list of properties, whose values begin at the fifth place. */
    private fun property(name: String) = this["Properties70"]?.children?.firstOrNull { it.text(0) == name }
    fun triple(name: String, normal: Float = 0f) = property(name)?.let { p -> FloatArray(3) { p.number(4 + it).toFloat() } } ?: FloatArray(3) { normal }
    fun setting(name: String, normal: Double) = property(name)?.number(4) ?: normal

    companion object {
        private const val START = "Kaydara FBX Binary  "
        fun isFbx(b: ByteBuffer) = b.limit() > 40 && START.indices.all { b.get(it).toInt().toChar() == START[it] }
        fun isText(b: ByteBuffer) = String(ByteArray(minOf(400, b.limit())) { b.get(it) }, Charsets.ISO_8859_1).let { "FBX" in it && ";" in it }
        fun read(file: ByteBuffer): FbxNode {
            val b = file.duplicate().order(ByteOrder.LITTLE_ENDIAN); val version = b.getInt(23)
            require(version >= 7000) { "this FBX is too old. Please save it again as binary FBX 7.4" }
            val wide = version >= 7500; val top = FbxNode("", b, emptyList()); var at = 27
            while (at + 13 <= b.limit()) { val (n, end) = entry(b, at, wide, 0); if (n == null) break; top.children += n; at = end }
            return top
        }
        private fun entry(b: ByteBuffer, start: Int, wide: Boolean, depth: Int): Pair<FbxNode?, Int> {
            fun ok(x: Boolean) = require(x) { "the file is damaged" }
            ok(depth < 40); val w = if (wide) 8 else 4; ok(start + w * 3 + 1 <= b.limit())
            fun size(i: Int) = if (wide) b.getLong(start + i * 8) else b.getInt(start + i * 4).toLong() and 0xffffffffL
            val end = size(0); val count = size(1); val long = b.get(start + w * 3).toInt() and 0xff; var at = start + w * 3 + 1
            if (end == 0L) return null to at
            ok(end in (at + long).toLong()..b.limit().toLong() && count <= end)
            fun text(n: Int): String { ok(n >= 0 && at.toLong() + n <= end); val s = ByteArray(n) { b.get(at + it) }; at += n; return String(s, Charsets.UTF_8) }
            val name = text(long); val stop = at + size(2); ok(stop <= end)
            val values = ArrayList<Any?>()
            for (i in 0 until count.toInt()) {
                ok(at < stop); val type = (b.get(at++).toInt() and 0xff).toChar()
                when (type) {
                    'Y' -> { values += b.getShort(at).toInt(); at += 2 }
                    'C', 'B' -> { values += b.get(at).toInt(); at += 1 }
                    'I' -> { values += b.getInt(at); at += 4 }
                    'F' -> { values += b.getFloat(at); at += 4 }
                    'D' -> { values += b.getDouble(at); at += 8 }
                    'L' -> { values += b.getLong(at); at += 8 }
                    'S' -> { val n = b.getInt(at); at += 4; values += text(n) }
                    'R' -> { val n = b.getInt(at); at += 4; ok(n >= 0 && at.toLong() + n <= stop); values += Packed('R', n, false, at, n); at += n }
                    'f', 'd', 'l', 'i', 'b', 'c' -> { val n = b.getInt(at); val how = b.getInt(at + 4); val bytes = b.getInt(at + 8); at += 12; ok(bytes >= 0 && at.toLong() + bytes <= stop); values += Packed(type, n, how == 1, at, bytes); at += bytes }
                    else -> throw IllegalArgumentException("the file is damaged")
                }
            }
            val node = FbxNode(name, b, values); at = stop.toInt()
            while (at < end) { val (n, next) = entry(b, at, wide, depth + 1); if (n == null) break; node.children += n; at = next }
            return node to end.toInt()
        }
    }
}

/** An avatar from an FBX file. Everything it hands out is in metres with Y up. */
internal class Fbx(file: ByteBuffer) : Body() {
    private class Link(val from: Long, val to: Long, val what: String)
    private val top = FbxNode.read(file)
    private val things = HashMap<Long, FbxNode>()
    private val into = HashMap<Long, ArrayList<Link>>() // what hangs on a thing
    private val models: List<FbxNode>
    private val place = HashMap<Long, Int>() // a model's id, and its number among the joints
    private val world: FloatArray
    private val posed: Array<FloatArray>
    private val numbers = HashMap<Long, Int>() // a material's id, and its number among the surfaces

    private fun FbxNode.id() = long(0)
    private fun FbxNode.title() = text(1).substringBefore('\u0000').substringAfterLast("::")
    private fun FbxNode.hanging(kind: String, sort: String? = null) = into[id()].orEmpty().mapNotNull { things[it.from] }.filter { it.name == kind && (sort == null || it.text(2) == sort) }

    init {
        for (o in top["Objects"]?.children.orEmpty()) things[o.id()] = o
        for (c in top["Connections"]?.all("C").orEmpty()) into.getOrPut(c.long(2)) { ArrayList() } += Link(c.long(1), c.long(2), c.text(3))
        val g = top["GlobalSettings"]; val unit = (g?.setting("UnitScaleFactor", 1.0) ?: 1.0).toFloat() / 100
        world = FloatArray(16).also { m ->
            fun axis(name: String, normal: Int) = (g?.setting(name, normal.toDouble()) ?: normal.toDouble()).toInt()
            val a = intArrayOf(axis("CoordAxis", 0).coerceIn(0, 2), axis("UpAxis", 1).coerceIn(0, 2), axis("FrontAxis", 2).coerceIn(0, 2))
            val s = floatArrayOf(axis("CoordAxisSign", 1).toFloat(), axis("UpAxisSign", 1).toFloat(), axis("FrontAxisSign", 1).toFloat())
            if (a.toSet().size == 3) for (i in 0..2) m[a[i] * 4 + i] = s[i] * unit else for (i in 0..2) m[i * 5] = unit
            if (det(m) < 0) for (i in 0..2) m[i * 4 + 2] = -m[i * 4 + 2]
            m[15] = 1f
        }
        models = things.values.filter { it.name == "Model" }; models.forEachIndexed { i, m -> place[m.id()] = i }
        val parent = IntArray(models.size) { -1 }
        for (m in models) for (c in m.hanging("Model")) parent[place.getValue(c.id())] = place.getValue(m.id())
        // Where a bone was when the skin was put on counts more than the pose the file happens to be in.
        val bound = arrayOfNulls<FloatArray>(models.size)
        for (d in things.values) if (d.name == "Deformer" && d.text(2) == "Cluster") { val l = d["TransformLink"]?.floats() ?: continue; if (l.size == 16) for (b in d.hanging("Model")) bound[place.getValue(b.id())] = l }
        val found = arrayOfNulls<FloatArray>(models.size)
        fun pose(i: Int, depth: Int): FloatArray = found[i] ?: (if (parent[i] < 0 || depth > 500) own(models[i]) else M4.mul(pose(parent[i], depth + 1), own(models[i]))).also { found[i] = it }
        for (i in models.indices) joints += Joint(models[i].title(), parent[i], M4.mul(world, bound[i] ?: pose(i, 0)))
        posed = Array(models.size) { pose(it, 0) }
        for (m in things.values) if (m.name == "Material") {
            val t = into[m.id()].orEmpty().filter { things[it.from]?.name == "Texture" }.sortedByDescending { l -> listOf("DiffuseColor", "Maya|baseColor", "3dsMax|Parameters|base_color_map").indexOf(l.what).let { if (it < 0) -9 else -it } }.firstOrNull { Regex("diff|base|color", RegexOption.IGNORE_CASE).containsMatchIn(it.what) && !it.what.startsWith("Transp") }?.let { things[it.from] }
            val v = t?.hanging("Video")?.firstOrNull()
            val hint = listOf(t?.get("RelativeFilename"), t?.get("FileName"), v?.get("RelativeFilename"), v?.get("Filename")).firstNotNullOfOrNull { n -> n?.text(0)?.ifBlank { null } }?.substringAfterLast('/')?.substringAfterLast('\\') ?: ""
            numbers[m.id()] = surfaces.size
            surfaces += Surface(m.title().ifBlank { "no name" }, v?.get("Content")?.raw(0)?.takeIf(::isTexture), hint, m.triple("DiffuseColor", .8f))
        }
        surfaces += Surface("no name", null, "", floatArrayOf(.8f, .8f, .8f))
    }
    private fun euler(v: FloatArray, order: Int = 0): FloatArray {
        var m = M4.id()
        for (axis in listOf("XYZ", "XZY", "YZX", "YXZ", "ZXY", "ZYX").getOrElse(order) { "XYZ" }) { val a = v[axis - 'X'] * PI.toFloat() / 180; m = M4.mul(when (axis) { 'X' -> M4.rotX(a); 'Y' -> M4.rotY(a); else -> M4.rotZ(a) }, m) }
        return m
    }
    private fun shift(v: FloatArray, k: Float = 1f) = M4.move(M4.id(), v[0] * k, v[1] * k, v[2] * k)
    private fun size(v: FloatArray) = M4.id().also { for (i in 0..2) it[i * 5] = v[i] }
    /** A model's own place, seen from what it hangs on. The order of the steps is laid down by the format. */
    private fun own(m: FbxNode): FloatArray {
        val turn = m.triple("RotationPivot"); val grow = m.triple("ScalingPivot")
        return listOf(shift(m.triple("Lcl Translation")), shift(m.triple("RotationOffset")), shift(turn), euler(m.triple("PreRotation")), euler(m.triple("Lcl Rotation"), m.setting("RotationOrder", 0.0).toInt()),
            back(euler(m.triple("PostRotation"))), shift(turn, -1f), shift(m.triple("ScalingOffset")), shift(grow), size(m.triple("Lcl Scaling", 1f)), shift(grow, -1f)).reduce { a, b -> M4.mul(a, b) }
    }

    /** One value for each corner of each surface, or for each point: a list, and maybe a second one that says which to take. */
    private class Layer(n: FbxNode, list: String, index: String) {
        val how = n["MappingInformationType"]?.text(0) ?: ""; val values = n[list]?.floats() ?: FloatArray(0)
        val which = if (n["ReferenceInformationType"]?.text(0)?.startsWith("Index") == true) n[index]?.ints() else null
        fun at(corner: Int, point: Int, polygon: Int): Int { val i = when { how.startsWith("ByPolygonVertex") -> corner; how.startsWith("ByVert") -> point; how == "ByPolygon" -> polygon; else -> 0 }; return if (which != null) which.getOrElse(i) { 0 } else i }
    }

    override fun pieces(inside: BooleanArray, head: Int, done: (Float) -> Unit): List<Piece> {
        val out = ArrayList<Piece>(); val meshes = models.filter { it.hanging("Geometry", "Mesh").isNotEmpty() }
        meshes.forEachIndexed { i, m -> done(i.toFloat() / meshes.size); for (g in m.hanging("Geometry", "Mesh")) out += cut(m, g, inside, head) }
        return out
    }

    private fun cut(model: FbxNode, g: FbxNode, inside: BooleanArray, head: Int): List<Piece> {
        val at = place.getValue(model.id())
        val clusters = g.hanging("Deformer", "Skin").flatMap { it.hanging("Deformer", "Cluster") }
        val bones = clusters.map { c -> c.hanging("Model").firstOrNull()?.let { place.getValue(it.id()) } ?: -1 }
        if (clusters.isEmpty() && !inside[at] || clusters.isNotEmpty() && bones.none { it >= 0 && inside[it] }) return emptyList()
        val points = g["Vertices"]?.floats() ?: return emptyList(); val n = points.size / 3
        val hold = Hold(n)
        if (clusters.isEmpty()) for (p in 0 until n) hold.add(p, at, 1f)
        else clusters.forEachIndexed { i, c -> val which = c["Indexes"]?.ints() ?: return@forEachIndexed; val w = c["Weights"]?.floats() ?: return@forEachIndexed
            for (k in which.indices) if (which[k] in 0 until n && k < w.size) hold.add(which[k], if (bones[i] >= 0 && inside[bones[i]]) bones[i] else -1, w[k]) }
        hold.settle(head)
        if (hold.kept.none { it }) return emptyList()
        val geometry = listOf(shift(model.triple("GeometricTranslation")), euler(model.triple("GeometricRotation")), size(model.triple("GeometricScaling", 1f))).reduce { a, b -> M4.mul(a, b) }
        val put = clusters.firstNotNullOfOrNull { c -> val a = c["TransformLink"]?.floats(); val b = c["Transform"]?.floats(); if (a?.size == 16 && b?.size == 16) M4.mul(a, b) else null } ?: posed[at]
        val m = M4.mul(world, M4.mul(put, geometry)); val flip = det(m) < 0; val upright = back(m)
        val pos = FloatArray(n * 3); for (p in 0 until n) if (hold.kept[p]) { val q = M4.point(m, points[p * 3], points[p * 3 + 1], points[p * 3 + 2]); for (k in 0..2) pos[p * 3 + k] = q[k] }

        val corners = g["PolygonVertexIndex"]?.ints() ?: return emptyList()
        val normals = g["LayerElementNormal"]?.let { Layer(it, "Normals", "NormalsIndex") }?.takeIf { it.values.size >= 3 }
        val uvs = g["LayerElementUV"]?.let { Layer(it, "UV", "UVIndex") }?.takeIf { it.values.size >= 2 }
        val paint = g["LayerElementMaterial"]?.let { l -> l["Materials"]?.ints()?.let { it to (l["MappingInformationType"]?.text(0) == "ByPolygon") } }
        val mine = model.hanging("Material").map { numbers.getValue(it.id()) }
        val made = HashMap<Int, Builder>()
        var from = 0; var polygon = 0
        while (from < corners.size) {
            var to = from; while (to < corners.size && corners[to] >= 0) to++
            if (to == corners.size) break
            fun point(c: Int) = if (corners[c] < 0) corners[c].inv() else corners[c]
            for (k in from + 1 until to) {
                val three = if (flip) intArrayOf(from, k + 1, k) else intArrayOf(from, k, k + 1)
                if (three.any { point(it) !in 0 until n || !hold.kept[point(it)] }) continue
                val number = paint?.let { (l, each) -> l.getOrElse(if (each) polygon else 0) { 0 } } ?: 0
                val b = made.getOrPut(mine.getOrElse(number) { mine.firstOrNull() ?: (surfaces.size - 1) }) { Builder() }
                for (c in three) {
                    val p = point(c); val uv = uvs?.at(c, p, polygon) ?: 0; val nor = normals?.at(c, p, polygon) ?: 0
                    var x = 0f; var y = 0f; var z = 0f
                    if (normals != null && nor * 3 + 2 < normals.values.size && nor >= 0) { val a = normals.values[nor * 3]; val e = normals.values[nor * 3 + 1]; val f = normals.values[nor * 3 + 2] // normals go through the matrix turned over
                        x = upright[0] * a + upright[1] * e + upright[2] * f; y = upright[4] * a + upright[5] * e + upright[6] * f; z = upright[8] * a + upright[9] * e + upright[10] * f }
                    val ok = uvs != null && uv >= 0 && uv * 2 + 1 < uvs.values.size
                    b.corner(p, x, y, z, if (ok) uvs!!.values[uv * 2] else 0f, if (ok) 1 - uvs!!.values[uv * 2 + 1] else 0f)
                }
            }
            from = to + 1; polygon++
        }
        if (made.isEmpty()) return emptyList()
        val shapes = LinkedHashMap<String, Shape>()
        for (d in g.hanging("Deformer", "BlendShape")) for (c in d.hanging("Deformer", "BlendShapeChannel")) {
            val s = c.hanging("Geometry", "Shape").lastOrNull() ?: continue; val which = s["Indexes"]?.ints() ?: continue; val v = s["Vertices"]?.floats() ?: continue
            val good = which.indices.filter { which[it] in 0 until n && hold.kept[which[it]] && it * 3 + 2 < v.size }
            shapes[c.title().substringAfterLast('.')] = Shape(IntArray(good.size) { which[good[it]] }, FloatArray(good.size * 3) { val o = good[it / 3] * 3; val k = it % 3; m[k] * v[o] + m[4 + k] * v[o + 1] + m[8 + k] * v[o + 2] })
        }
        return made.map { (paintOf, b) -> b.piece(model.title().ifBlank { "no name" }, paintOf, pos, hold, shapes) }
    }
}
