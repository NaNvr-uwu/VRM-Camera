package app.yipsnap

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// Turns a whole avatar, FBX or VRM, into the small head file the app works with. Plain Kotlin without Android, like Core.kt.

internal class Joint(val name: String, val parent: Int, val world: FloatArray)
/** What a piece is painted with. `file` is the name of the texture the avatar was made with, if the file tells. */
internal class Surface(val name: String, val texture: ByteArray?, val file: String, val colour: FloatArray, val both: Boolean = false, val holes: Boolean = false)
/** The points a shape moves, and how far. */
internal class Shape(val at: IntArray, val d: FloatArray)
internal class Piece(val name: String, val surface: Int, val pos: FloatArray, val nor: FloatArray, val uv: FloatArray, val tri: IntArray, val joint: IntArray, val weight: FloatArray, val shapes: Map<String, Shape>)

/** A whole avatar in metres with Y up, before anything is cut away. */
internal abstract class Body {
    val joints = ArrayList<Joint>()
    val surfaces = ArrayList<Surface>()
    /** The bones the file itself calls head and eyes, if it does. */
    var head = -1; var eyes: Pair<Int, Int>? = null
    /** The parts that hang on the bones marked in `inside`. What hangs only partly on them counts for `head`. */
    abstract fun pieces(inside: BooleanArray, head: Int, done: (Float) -> Unit): List<Piece>
}

internal fun det(m: FloatArray) = m[0] * (m[5] * m[10] - m[6] * m[9]) - m[4] * (m[1] * m[10] - m[2] * m[9]) + m[8] * (m[1] * m[6] - m[2] * m[5])
/** The matrix that undoes another one, for moves, turns and sizes. */
internal fun back(m: FloatArray): FloatArray {
    val d = det(m).let { if (abs(it) < 1e-30f) 1f else it }; val r = M4.id()
    r[0] = (m[5] * m[10] - m[6] * m[9]) / d; r[4] = (m[8] * m[6] - m[4] * m[10]) / d; r[8] = (m[4] * m[9] - m[8] * m[5]) / d
    r[1] = (m[9] * m[2] - m[1] * m[10]) / d; r[5] = (m[0] * m[10] - m[8] * m[2]) / d; r[9] = (m[8] * m[1] - m[0] * m[9]) / d
    r[2] = (m[1] * m[6] - m[5] * m[2]) / d; r[6] = (m[4] * m[2] - m[0] * m[6]) / d; r[10] = (m[0] * m[5] - m[4] * m[1]) / d
    for (i in 0..2) r[12 + i] = -(r[i] * m[12] + r[4 + i] * m[13] + r[8 + i] * m[14])
    return r
}
internal fun kind(b: ByteArray): String? = when {
    b.size > 12 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "image/png"
    b.size > 12 && b[0] == 0xff.toByte() && b[1] == 0xd8.toByte() -> "image/jpeg"
    b.size > 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "image/webp"
    else -> null
}
internal fun isPicture(b: ByteArray) = kind(b) != null
internal fun isTexture(b: ByteArray) = isPicture(b) || Targa.isOne(ByteBuffer.wrap(b))

/** Which bones hold each point, the strongest four of them. */
internal class Hold(private val n: Int) {
    val kept = BooleanArray(n)
    val joint = IntArray(n * 4) { -1 }; val weight = FloatArray(n * 4)
    private val away = FloatArray(n) // how much of a point hangs on the rest of the body
    fun add(p: Int, bone: Int, w: Float) {
        if (!(w > 0)) return
        if (bone < 0) { away[p] += w; return }
        var least = p * 4; for (k in p * 4 until p * 4 + 4) { if (joint[k] == bone) { weight[k] += w; return }; if (weight[k] < weight[least]) least = k }
        if (w > weight[least]) { joint[least] = bone; weight[least] = w }
    }
    /** Keeps what hangs mostly on the head. */
    fun settle(head: Int) { for (p in 0 until n) {
        var sum = 0f; for (k in p * 4 until p * 4 + 4) sum += weight[k]
        kept[p] = sum > 0 && sum >= away[p]; if (!kept[p]) continue
        if (away[p] > 0) { add(p, head, away[p]); sum = 0f; for (k in p * 4 until p * 4 + 4) sum += weight[k] }
        for (k in p * 4 until p * 4 + 4) { weight[k] /= sum; if (joint[k] < 0) joint[k] = head }
    } }
}

/** Collects the corners of one piece. Corners that agree in everything become one point. */
internal class Builder {
    private data class Corner(val p: Int, val x: Int, val y: Int, val z: Int, val u: Float, val v: Float)
    private val known = HashMap<Corner, Int>()
    private val from = ArrayList<Int>(); private val nor = ArrayList<Float>(); private val uv = ArrayList<Float>(); private val tri = ArrayList<Int>()
    fun corner(p: Int, x: Float, y: Float, z: Float, u: Float, v: Float) {
        val l = sqrt(x * x + y * y + z * z).let { if (it < 1e-20f) 1f else it }; val a = x / l; val b = y / l; val c = z / l
        tri += known.getOrPut(Corner(p, Math.round(a * 500), Math.round(b * 500), Math.round(c * 500), u, v)) { from += p; nor += a; nor += b; nor += c; uv += u; uv += v; from.size - 1 }
    }
    fun piece(name: String, surface: Int, pos: FloatArray, hold: Hold, shapes: Map<String, Shape>): Piece {
        val n = from.size; val at = FloatArray(n * 3) { pos[from[it / 3] * 3 + it % 3] }; val t = tri.toIntArray(); val normal = nor.toFloatArray()
        if (normal.all { it == 0f }) { // the file has none: the surfaces themselves tell
            for (i in t.indices step 3) { fun d(a: Int, b: Int, k: Int) = at[t[i + a] * 3 + k] - at[t[i + b] * 3 + k]
                val x = d(1, 0, 1) * d(2, 0, 2) - d(1, 0, 2) * d(2, 0, 1); val y = d(1, 0, 2) * d(2, 0, 0) - d(1, 0, 0) * d(2, 0, 2); val z = d(1, 0, 0) * d(2, 0, 1) - d(1, 0, 1) * d(2, 0, 0)
                for (k in 0..2) { val o = t[i + k] * 3; normal[o] += x; normal[o + 1] += y; normal[o + 2] += z } }
            for (i in 0 until n) { val l = sqrt(normal[i * 3] * normal[i * 3] + normal[i * 3 + 1] * normal[i * 3 + 1] + normal[i * 3 + 2] * normal[i * 3 + 2]); if (l > 0) for (k in 0..2) normal[i * 3 + k] /= l }
        }
        val twins = HashMap<Int, ArrayList<Int>>(); from.forEachIndexed { i, p -> twins.getOrPut(p) { ArrayList(1) } += i }
        val moved = LinkedHashMap<String, Shape>()
        for ((k, s) in shapes) { val which = ArrayList<Int>(); val d = ArrayList<Float>()
            for (i in s.at.indices) { val x = s.d[i * 3]; val y = s.d[i * 3 + 1]; val z = s.d[i * 3 + 2]; if (abs(x) + abs(y) + abs(z) < 1e-5f) continue
                for (q in twins[s.at[i]] ?: continue) { which += q; d += x; d += y; d += z } }
            if (which.isNotEmpty()) moved[k] = Shape(which.toIntArray(), d.toFloatArray()) }
        return Piece(name, surface, at, normal, uv.toFloatArray(), t, IntArray(n * 4) { hold.joint[from[it / 4] * 4 + it % 4] }, FloatArray(n * 4) { hold.weight[from[it / 4] * 4 + it % 4] }, moved)
    }
}

/** An avatar from a VRM or GLB file. */
internal class Gltf(private val b: ByteBuffer) : Body() {
    private val g: Map<String, Any?>; private val bin: Int
    private val views: List<Any?>; private val accs: List<Any?>; private val nodes: List<Map<String, Any?>>; private val skins: List<Any?>
    init {
        b.order(ByteOrder.LITTLE_ENDIAN); val jl = b.getInt(12); require(jl > 0 && 20L + jl <= b.limit()) { "the file is damaged" }
        g = Json(String(ByteArray(jl) { b.get(20 + it) }, Charsets.UTF_8)).read().obj(); bin = 20 + jl + 8
        require(g.list("extensionsRequired").none { "draco" in it.toString() || "meshopt" in it.toString() }) { "it is packed in a way the app cannot read. Please save it without compression" }
        views = g.list("bufferViews"); accs = g.list("accessors"); nodes = g.list("nodes").map { it.obj() }; skins = g.list("skins")
        val parent = IntArray(nodes.size) { -1 }; nodes.forEachIndexed { i, n -> for (c in n.list("children")) parent[(c as Double).toInt()] = i }
        fun Any?.floats() = (this as? List<*>)?.map { (it as Double).toFloat() }?.toFloatArray()
        val world = arrayOfNulls<FloatArray>(nodes.size)
        fun place(i: Int, depth: Int): FloatArray = world[i] ?: run {
            val n = nodes[i]; val m = n["matrix"].floats() ?: (n["rotation"].floats()?.let { M4.quat(it[0], it[1], it[2], it[3]) } ?: M4.id()).also { m ->
                n["scale"].floats()?.let { s -> for (c in 0..2) for (w in 0..2) m[c * 4 + w] *= s[c] }; n["translation"].floats()?.let { M4.move(m, it[0], it[1], it[2]) } }
            (if (parent[i] < 0 || depth > 500) m else M4.mul(place(parent[i], depth + 1), m)).also { world[i] = it }
        }
        nodes.forEachIndexed { i, n -> joints += Joint((n["name"] ?: "").toString(), parent[i], place(i, 0)) }
        val ext = g["extensions"] as? Map<*, *>
        val named = HashMap<String, Int>()
        ((ext?.get("VRM") as? Map<*, *>)?.get("humanoid") as? Map<*, *>)?.let { h -> for (x in h["humanBones"] as? List<*> ?: emptyList<Any>()) { val o = x.obj(); named[o["bone"].toString()] = o.int("node") } }
        ((ext?.get("VRMC_vrm") as? Map<*, *>)?.get("humanoid") as? Map<*, *>)?.let { h -> for ((k, x) in h["humanBones"] as? Map<*, *> ?: emptyMap<Any, Any>()) named[k.toString()] = x.obj().int("node") }
        head = named["head"] ?: -1; val l = named["leftEye"]; val r = named["rightEye"]; if (l != null && r != null) eyes = l to r
        val texs = g.list("textures"); val imgs = g.list("images")
        for (m0 in g.list("materials")) { val m = m0.obj(); val p = m["pbrMetallicRoughness"]?.obj()
            val image = p?.get("baseColorTexture")?.obj()?.let { t -> imgs.getOrNull(texs[t.int("index")].obj().int("source")) }?.obj()
            val bytes = image?.get("bufferView")?.let { v -> val w = views[(v as Double).toInt()].obj(); val o = bin + w.int("byteOffset"); ByteArray(w.int("byteLength")) { b.get(o + it) } }
            surfaces += Surface((m["name"] ?: "no name").toString(), bytes?.takeIf(::isTexture), (image?.get("name") ?: "").toString(), p?.get("baseColorFactor").floats()?.takeIf { it.size >= 3 } ?: floatArrayOf(1f, 1f, 1f), m["doubleSided"] == true, m["alphaMode"] == "MASK" || m["alphaMode"] == "BLEND") }
        surfaces += Surface("no name", null, "", floatArrayOf(.8f, .8f, .8f))
    }
    private fun numbers(i: Int) = gltfNumbers(b, bin, views, accs[i])

    override fun pieces(inside: BooleanArray, head: Int, done: (Float) -> Unit): List<Piece> {
        val out = ArrayList<Piece>(); val meshes = g.list("meshes")
        nodes.forEachIndexed { at, node -> done(at.toFloat() / nodes.size)
            val mesh = meshes.getOrNull((node["mesh"] as? Double)?.toInt() ?: return@forEachIndexed)?.obj() ?: return@forEachIndexed
            val skin = (node["skin"] as? Double)?.let { skins[it.toInt()].obj() }; val bones = skin?.list("joints")?.map { (it as Double).toInt() }
            if (bones == null && !inside[at] || bones != null && bones.none { inside[it] }) return@forEachIndexed
            val undo = skin?.get("inverseBindMatrices")?.let { numbers((it as Double).toInt()) }
            val put = bones?.mapIndexed { i, j -> if (undo == null) joints[j].world else M4.mul(joints[j].world, undo.copyOfRange(i * 16, i * 16 + 16)) }
            for (p0 in mesh.list("primitives")) { val p = p0.obj(); val a = p["attributes"].obj(); if ((p["mode"] as? Double ?: 4.0) != 4.0) continue
                val points = numbers(a.int("POSITION")); val n = points.size / 3; val hold = Hold(n)
                // Several pieces can share one list of points, so only the points this piece uses count.
                val tri = p["indices"]?.let { q -> numbers((q as Double).toInt()).let { f -> IntArray(f.size) { f[it].toInt() } } } ?: IntArray(n) { it }
                val used = BooleanArray(n); for (t in tri) used[t] = true
                val whole = FloatArray(n * 12)
                if (put == null) for (i in 0 until n) { if (!used[i]) continue; hold.add(i, at, 1f); for (k in 0..11) whole[i * 12 + k] = joints[at].world[k / 3 * 4 + k % 3] }
                else { val j = numbers(a.int("JOINTS_0")); val w = numbers(a.int("WEIGHTS_0"))
                    for (i in 0 until n) if (used[i]) for (k in 0..3) { val v = w[i * 4 + k]; if (v <= 0) continue; val s = j[i * 4 + k].toInt(); hold.add(i, if (inside[bones[s]]) bones[s] else -1, v); for (q in 0..11) whole[i * 12 + q] += put[s][q / 3 * 4 + q % 3] * v } }
                hold.settle(head); if (hold.kept.none { it }) continue
                val pos = FloatArray(n * 3); for (i in 0 until n) if (hold.kept[i]) for (k in 0..2) { val o = i * 12 + k; pos[i * 3 + k] = whole[o] * points[i * 3] + whole[o + 3] * points[i * 3 + 1] + whole[o + 6] * points[i * 3 + 2] + whole[o + 9] }
                val nor = a["NORMAL"]?.let { numbers((it as Double).toInt()) }; val uv = a["TEXCOORD_0"]?.let { numbers((it as Double).toInt()) }; val make = Builder(); var any = false
                for (i in 0 until tri.size / 3) { val c = IntArray(3) { tri[i * 3 + it] }; if (c.any { !hold.kept[it] }) continue; any = true
                    for (q in c) { fun d(k: Int) = if (nor == null) 0f else whole[q * 12 + k] * nor[q * 3] + whole[q * 12 + k + 3] * nor[q * 3 + 1] + whole[q * 12 + k + 6] * nor[q * 3 + 2]
                        make.corner(q, d(0), d(1), d(2), uv?.get(q * 2) ?: 0f, uv?.get(q * 2 + 1) ?: 0f) } }
                if (!any) continue
                val names = ((mesh["extras"] as? Map<*, *>)?.get("targetNames") ?: (p["extras"] as? Map<*, *>)?.get("targetNames")) as? List<*> ?: emptyList<Any>()
                val shapes = LinkedHashMap<String, Shape>()
                p.list("targets").forEachIndexed { i, t -> val d = numbers(t.obj()["POSITION"]?.let { (it as Double).toInt() } ?: return@forEachIndexed)
                    val hit = (0 until n).filter { hold.kept[it] && abs(d[it * 3]) + abs(d[it * 3 + 1]) + abs(d[it * 3 + 2]) > 1e-7f }.toIntArray()
                    shapes[(names.getOrNull(i) ?: "$i").toString()] = Shape(hit, FloatArray(hit.size * 3) { x -> val q = hit[x / 3]; val o = q * 12 + x % 3; whole[o] * d[q * 3] + whole[o + 3] * d[q * 3 + 1] + whole[o + 6] * d[q * 3 + 2] }) }
                out += make.piece((node["name"] ?: mesh["name"] ?: "no name").toString(), (p["material"] as? Double)?.toInt() ?: (surfaces.size - 1), pos, hold, shapes)
            }
        }
        return out
    }
}

/** What the shapes of face tracking are called, in the different ways avatars are made. */
internal object FaceNames {
    /** The app's own name (ARKit), then the ways to put it together from other names: VRChat's own, its older short ones and SRanipal. `{S}` is Left or Right. */
    private val table = """
eyeBlink{S} = eyeClosed{S} | eye{S}Blink
eyeLookUp{S} = eye{S}Up
eyeLookDown{S} = eye{S}Down
eyeLookIn{S} = {IN}
eyeLookOut{S} = {OUT}
eyeSquint{S} = eye{S}Squeeze
eyeWide{S} = eye{S}Wide
browDown{S} = browLowerer{S} + browPinch{S}
browInnerUp = browInnerUpLeft + browInnerUpRight | browUp | browUpLeft + browUpRight
browOuterUp{S} = browUp{S}
cheekPuff = cheekPuffLeft + cheekPuffRight | cheekPuffSuck
cheekSquint{S} =
noseSneer{S} =
jawOpen =
jawForward =
jawLeft =
jawRight =
mouthClose = mouthClosed | mouthApeShape
mouthFunnel = lipFunnel | lipFunnelUpper + lipFunnelLower | lipFunnelUpperLeft + lipFunnelUpperRight + lipFunnelLowerLeft + lipFunnelLowerRight
mouthPucker = lipPucker | lipPuckerUpper + lipPuckerLower | lipPuckerUpperLeft + lipPuckerUpperRight + lipPuckerLowerLeft + lipPuckerLowerRight | mouthPout
mouthLeft = mouthUpperLeft + mouthLowerLeft
mouthRight = mouthUpperRight + mouthLowerRight
mouthRollUpper = lipSuckUpper | lipSuckUpperLeft + lipSuckUpperRight | mouthUpperInside
mouthRollLower = lipSuckLower | lipSuckLowerLeft + lipSuckLowerRight | mouthLowerInside
mouthShrugUpper = mouthRaiserUpper
mouthShrugLower = mouthRaiserLower
mouthSmile{S} = mouthCornerPull{S} + mouthCornerSlant{S}
mouthFrown{S} = mouthSad{S}
mouthUpperUp{S} =
mouthLowerDown{S} =
mouthStretch{S} =
mouthDimple{S} =
mouthPress{S} =
tongueOut = tongueLongStep1
""".trim().lines()
    /** Other shapes of these families, which are no use as sliders. */
    private val spare = ("eyeDilation eyeConstrict nasalDilation nasalConstrict cheekSuck jawBackward jawClench jawMandibleRaise lipSuckCorner mouthUpperDeepen mouthTightener softPalateClose throatSwallow neckFlex " +
        "tongueUp tongueDown tongueRight tongueLeft tongueRoll tongueBendDown tongueCurlUp tongueSquish tongueFlat tongueTwist tongueLongStep2 mouthLowerOverlay").split(" ").map { it.lowercase() }
    /** The app's names, each with its ways. */
    val ways: Map<String, List<List<String>>> = LinkedHashMap<String, List<List<String>>>().also { m ->
        for (line in table) { val (own, rest) = line.split("=").map { it.trim() }
            for (s in if ("{S}" in own) listOf("Left", "Right") else listOf("")) { val o = if (s == "Left") "Right" else "Left"
                fun fill(t: String) = t.replace("{IN}", "eye{S}$o").replace("{OUT}", "eye{S}$s").replace("{S}", s).lowercase()
                m[own.replace("{S}", s)] = listOf(listOf(own.replace("{S}", s).lowercase())) + rest.split("|").filter { it.isNotBlank() }.map { w -> w.split("+").map { fill(it.trim()) } } } }
    }
    private val all = ways.values.flatten().flatten().toSet()
    fun isSpare(key: String) = spare.any { key.startsWith(it) }
    /** A name without capitals, signs and the usual additions in front, so that eyeBlink_L and EyeBlinkLeft are the same. */
    fun key(name: String): String {
        val s = name.trim().replace(Regex("(?<=[a-z])[_. -]?L$|[_. -]l$"), "Left").replace(Regex("(?<=[a-z])[_. -]?R$|[_. -]r$"), "Right").lowercase()
        val k = s.filter { it.isLetterOrDigit() }; if (k in all) return k
        for (tail in listOf(s.substringAfterLast('/'), s.substringAfterLast('.'), s.replaceFirst(Regex("^(arkit|vrcft|ft|ue|sr|unified|face)[_. -]"), ""))) { val t = tail.filter { it.isLetterOrDigit() }; if (t in all) return t }
        return k
    }

    /** Gives the shapes of all pieces the app's names. Where the file has only one shape for both sides, each side gets its half. The head looks along -Z, so its left is at -X. */
    fun translate(pieces: List<Piece>): List<Piece> {
        val names = pieces.flatMap { it.shapes.keys }.distinct(); val by = LinkedHashMap<String, String>()
        for (n in names.sortedByDescending { it in ways }) by.putIfAbsent(key(n), n)
        val plan = LinkedHashMap<String, Pair<List<String>, Int>>() // the app's name, the file's names, and the side if it has to be halved
        for ((own, list) in ways) {
            val hit = list.firstOrNull { w -> w.any { it in by } }
            if (hit != null) { plan[own] = hit.mapNotNull { by[it] } to 0; continue }
            val side = if (own.endsWith("Left")) -1 else if (own.endsWith("Right")) 1 else continue
            if (own.startsWith("eyeLookIn") || own.startsWith("eyeLookOut")) continue
            val both = list.map { w -> w.map { it.replace(if (side < 0) "left" else "right", "") } } + (if (own.startsWith("eyeBlink")) listOf(listOf("eyesclosed"), listOf("blink"), listOf("eyeblinkboth")) else emptyList())
            both.firstOrNull { w -> w.any { it in by } }?.let { w -> plan[own] = w.mapNotNull { by[it] } to side }
        }
        val gone = plan.values.flatMap { it.first }.toSet() + by.filter { (k, _) -> k in all || isSpare(k) }.values
        return pieces.map { p ->
            val out = LinkedHashMap<String, Shape>()
            for ((own, way) in plan) { val (from, side) = way; val parts = from.mapNotNull { p.shapes[it] }
                if (parts.size == 1 && side == 0) { out[own] = parts[0]; continue }
                val n = p.pos.size / 3; val sum = FloatArray(n * 3); val hit = BooleanArray(n)
                for (s in parts) {
                    for (i in s.at.indices) { val q = s.at[i]; val k = if (side == 0) 1f else (.5f + side * p.pos[q * 3] / .02f).coerceIn(0f, 1f); if (k <= 0) continue
                        hit[q] = true; for (c in 0..2) sum[q * 3 + c] += s.d[i * 3 + c] * k } }
                val at = (0 until n).filter { hit[it] }.toIntArray(); if (at.isNotEmpty()) out[own] = Shape(at, FloatArray(at.size * 3) { sum[at[it / 3] * 3 + it % 3] }) }
            for ((n, s) in p.shapes) if (n !in gone && n !in out) out[n] = s
            Piece(p.name, p.surface, p.pos, p.nor, p.uv, p.tri, p.joint, p.weight, out)
        }
    }

    /** What a person would notice, and the shapes it needs. Only what the camera can see. */
    private val groups = listOf("blinking" to listOf("eyeBlinkLeft", "eyeBlinkRight"), "looking around" to listOf("eyeLookUpLeft", "eyeLookOutLeft"), "wide eyes" to listOf("eyeWideLeft", "eyeWideRight"), "squinting" to listOf("eyeSquintLeft", "eyeSquintRight"),
        "raised brows" to listOf("browInnerUp", "browOuterUpLeft"), "lowered brows" to listOf("browDownLeft", "browDownRight"), "smile" to listOf("mouthSmileLeft", "mouthSmileRight"), "frown" to listOf("mouthFrownLeft", "mouthFrownRight"),
        "round lips" to listOf("mouthPucker", "mouthFunnel"), "upper lip" to listOf("mouthUpperUpLeft", "mouthUpperUpRight"), "lower lip" to listOf("mouthLowerDownLeft", "mouthLowerDownRight"), "nose wrinkle" to listOf("noseSneerLeft", "noseSneerRight"))
    fun missing(have: Set<String>) = groups.filter { (_, l) -> l.none { it in have } }.map { it.first }
}

/** Why a file cannot be used, when it is the avatar and not the file that is at fault. */
class NoFaceTracking : IllegalArgumentException("it has no face tracking blendshapes")

/** Something that is painted. `file` is the texture the avatar was made with, if known, and `own` the texture inside the file. */
class Painted(val name: String, val pieces: List<String>, val file: String, val own: ByteArray?, internal val colour: FloatArray, internal val both: Boolean, internal val holes: Boolean)

/** A head that is ready except for its textures. Its points already lie in the file `bin`, so that they do not take up memory while the user chooses. */
class Head internal constructor(val paints: List<Painted>, /** What will not move, in plain words. */ val missing: List<String>, val bin: File, private val views: List<String>, private val rest: String) {
    /** Which texture files belong to which paint, judged by their names. */
    fun match(files: List<String>): Map<Int, String> {
        fun plain(s: String) = s.substringBeforeLast('.').lowercase().filter { it.isLetterOrDigit() }
        val other = Regex("normal|_n\\b|_nrm|rough|metal|smooth|emis|mask|_ao\\b|occlusion|height|specular|matcap", RegexOption.IGNORE_CASE); val out = LinkedHashMap<Int, String>()
        val good = files.filter { !other.containsMatchIn(it.substringBeforeLast('.')) }.ifEmpty { files }
        paints.forEachIndexed { i, p ->
            files.firstOrNull { p.file.isNotEmpty() && plain(it) == plain(p.file) }?.let { out[i] = it; return@forEachIndexed }
            fun fits(names: List<String>) = good.mapNotNull { f -> names.map(::plain).filter { it.length > 2 && it in plain(f) }.maxOfOrNull { it.length }?.let { f to it } }.maxByOrNull { (f, n) -> n * 100 - f.length }?.first
            (fits(listOf(p.name)) ?: fits(p.pieces) ?: files.singleOrNull()?.takeIf { paints.size == 1 })?.let { out[i] = it }
        }
        return out
    }

    /** Writes the head as a GLB file. `textures` are the ones the user chose, by the number of the paint; they count more than the file's own. */
    fun save(to: File, textures: Map<Int, File> = emptyMap()) {
        val size = bin.length(); var at = size; val all = ArrayList(views); val images = ArrayList<String>(); val adds = ArrayList<Pair<ByteArray, Int>>()
        val materials = paints.mapIndexed { i, p -> val t = textures[i]?.readBytes() ?: p.own
            val image = t?.let { val pad = ((4 - it.size % 4) % 4); all += """{"buffer":0,"byteOffset":$at,"byteLength":${it.size}}"""; at += it.size + pad; adds += it to pad
                images += """{"mimeType":"${kind(it) ?: "image/png"}","bufferView":${all.size - 1}}"""; ""","baseColorTexture":{"index":${images.size - 1}}""" } ?: ""
            // With a texture, the file's own colour is mostly a leftover of the program it was made in.
            val c = if (t != null) floatArrayOf(1f, 1f, 1f) else p.colour
            """{"name":${quoted(p.name)},"doubleSided":${p.both},"alphaMode":"${if (p.holes && t != null) "MASK" else "OPAQUE"}","pbrMetallicRoughness":{"baseColorFactor":[${c[0]},${c[1]},${c[2]},1]$image}}""" }
        val pictures = if (images.isEmpty()) "" else ""","textures":[${images.indices.joinToString(",") { """{"source":$it}""" }}],"images":[${images.joinToString(",")}]"""
        var json = """{"asset":{"version":"2.0","generator":"YipSnap"},$rest,"materials":[${materials.joinToString(",")}]$pictures,"bufferViews":[${all.joinToString(",")}],"buffers":[{"byteLength":$at}]}""".toByteArray()
        json += ByteArray((4 - json.size % 4) % 4) { ' '.code.toByte() }
        require(28 + json.size + at < Int.MAX_VALUE) { "it is too large" }
        fun head(vararg n: Int) = ByteBuffer.allocate(n.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> n.forEach { b.putInt(it) } }.array()
        to.outputStream().buffered().use { o ->
            o.write(head(0x46546C67, 2, (28 + json.size + at).toInt(), json.size, 0x4E4F534A)); o.write(json); o.write(head(at.toInt(), 0x004E4942))
            bin.inputStream().use { it.copyTo(o) }; for ((b, pad) in adds) { o.write(b); o.write(ByteArray(pad)) }
        }
    }
}
private fun quoted(s: String) = buildString { append('"'); for (c in s) when { c == '"' || c == '\\' -> { append('\\'); append(c) }; c < ' ' -> append(' '); else -> append(c) }; append('"') }

/** A whole avatar being made into a head. `done` hears how far it is: step 1 or 2, and a part from 0 to 1. It may throw to stop. */
class Import private constructor(file: ByteBuffer, done: (Int, Float) -> Unit) {
    private val paints: List<Painted>
    private val missing: List<String>
    private val used: List<Int>; private val body: Body; private val pieces: List<Piece>; private val nodes = ArrayList<Pair<String, FloatArray>>(); private val parent = ArrayList<Int>()

    init {
        done(1, 0f)
        body = when { FbxNode.isFbx(file) -> Fbx(file); isGlb(file) -> Gltf(file)
            FbxNode.isText(file) -> throw IllegalArgumentException("it is an FBX in text form. Please save it again as binary FBX")
            else -> throw IllegalArgumentException("this is neither an FBX nor a VRM file") }
        done(1, 1f)
        val j = body.joints; val head = if (body.head in j.indices) body.head else headBone(j); require(head >= 0) { "no head bone was found in it" }
        val inside = BooleanArray(j.size); val twin = tokens(j[head].name)
        for (i in j.indices) { var k = i; var n = 0; while (k >= 0 && n++ < 500) { if (k == head || tokens(j[k].name) == twin) { inside[i] = true; break }; k = j[k].parent } }
        var cut = body.pieces(inside, head) { done(2, it * .7f) }
        require(cut.isNotEmpty()) { "nothing hangs on its head bone" }
        cut = straight(cut, inside, head); done(2, .8f)
        cut = FaceNames.translate(cut); val have = cut.flatMap { it.shapes.keys }.toSet()
        if ("jawOpen" !in have || FaceNames.ways.keys.count { it in have } < 6) throw NoFaceTracking()
        cut = gaze(cut, have); missing = FaceNames.missing(cut.flatMap { it.shapes.keys }.toSet())
        pieces = cut; used = cut.map { it.surface }.distinct()
        val names = HashSet<String>()
        paints = used.map { s -> val x = body.surfaces[s]; var n = clean(x.name); var i = 2; while (!names.add(n)) n = clean(x.name) + " " + i++ // skins go by these names, so each has its own
            Painted(n, cut.filter { it.surface == s }.map { clean(it.name) }.distinct(), x.file, x.texture?.let(Targa::plain), x.colour, x.both, x.holes || Regex("lash|cutout|transp|alpha|blush|tear", RegexOption.IGNORE_CASE).containsMatchIn(n)) }
        done(2, 1f)
    }
    private lateinit var left: List<Int>; private lateinit var right: List<Int> // the eye bones, and what hangs on them
    private fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim().ifEmpty { "no name" }

    /** Turns the head so that it looks along -Z, brings it to a human size, and makes the few bones the app needs. */
    private fun straight(cut: List<Piece>, inside: BooleanArray, head: Int): List<Piece> {
        val j = body.joints; fun spot(i: Int) = FloatArray(3) { k -> j[i].world[12 + k] }
        val pair = body.eyes?.takeIf { inside[it.first] && inside[it.second] } ?: eyeBones(j, inside)
        // Without eye bones, the lids show where the eyes are.
        fun lid(name: String): FloatArray? { val s = FloatArray(3); var sum = 0f
            for (p in cut) for ((n, m) in p.shapes) if (FaceNames.key(n) in FaceNames.ways.getValue(name).flatten()) for (i in m.at.indices) { val w = sqrt(m.d[i * 3] * m.d[i * 3] + m.d[i * 3 + 1] * m.d[i * 3 + 1] + m.d[i * 3 + 2] * m.d[i * 3 + 2]); sum += w; for (k in 0..2) s[k] += p.pos[m.at[i] * 3 + k] * w }
            return if (sum > 0) FloatArray(3) { s[it] / sum } else null }
        fun far(a: FloatArray, b: FloatArray) = sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[2] - b[2]) * (a[2] - b[2]))
        val bones = pair?.let { spot(it.first) to spot(it.second) }?.takeIf { far(it.first, it.second) > .002f }
        val lids = if (bones != null) null else { val l = lid("eyeBlinkLeft"); val r = lid("eyeBlinkRight"); if (l != null && r != null && far(l, r) > .002f) l to r else null }
        val (l, r) = bones ?: lids ?: throw (if (cut.none { p -> p.shapes.keys.any { FaceNames.key(it) == "jawopen" } }) NoFaceTracking() else IllegalArgumentException("its eyes could not be found"))
        fun below(top: Int?) = if (top == null || bones == null) emptyList() else j.indices.filter { i -> var k = i; var n = 0; while (k >= 0 && k != top && n++ < 500) k = j[k].parent; k == top }
        left = below(pair?.first); right = below(pair?.second)
        val turn = M4.rotY((PI - atan2(-(l[2] - r[2]).toDouble(), (l[0] - r[0]).toDouble())).toFloat())
        var low = Float.MAX_VALUE; var high = -Float.MAX_VALUE
        cut.maxByOrNull { p -> p.shapes.size }!!.let { p -> for (i in p.pos.indices step 3) { low = min(low, p.pos[i + 1]); high = max(high, p.pos[i + 1]) } }
        val mid = spot(head)
        // A file whose units are wrong would give a giant or a dwarf. Mostly it is metres taken for centimetres or the other way round.
        val k = (high - low).let { h -> listOf(1f, .01f, 100f, .1f, 10f).firstOrNull { h * it in 0.12f..0.8f } ?: (.3f / h) }
        val m = M4.mul(M4.scale(turn, k), M4.move(M4.id(), -(l[0] + r[0]) / 2, -mid[1], -(l[2] + r[2]) / 2))
        fun move(a: FloatArray) = M4.point(m, a[0], a[1], a[2]).copyOf(3)
        val number = IntArray(j.size) { -1 }; nodes += "head" to move(mid); parent += -1; val hairs = j.indices.count { inside[it] && "hair" in tokens(j[it].name) && "hair" !in tokens(j.getOrNull(j[it].parent)?.name ?: "") }
        fun add(i: Int): Int { if (number[i] >= 0) return number[i]; if (i == head || !inside[j[i].parent.takeIf { it >= 0 } ?: return 0]) { number[i] = 0; return 0 }
            val up = add(j[i].parent); val t = tokens(j[i].name); val before = tokens(j[j[i].parent].name)
            // The app lets ears and hair swing by these names, and only from their first bone on.
            val sort = when { isEar(t) && !isEar(before) -> "ear1 "; "hair" in t && "hair" !in before && hairs <= 12 -> "hair0 "; else -> "b " }
            nodes += (sort + j[i].name) to move(spot(i)); parent += up; number[i] = nodes.size - 1; return number[i] }
        for (i in j.indices) if (inside[i]) add(i)
        for ((n, p) in listOf("eyeL" to l, "eyeR" to r)) { nodes += n to move(p).also { if (bones == null) it[2] += .012f }; parent += 0 } // the lids lie in front of the eye's middle
        return cut.map { p -> val pos = FloatArray(p.pos.size); val nor = FloatArray(p.nor.size)
            fun turned(a: FloatArray, i: Int, o: FloatArray, s: Float) { val x = a[i]; val y = a[i + 1]; val z = a[i + 2]; for (c in 0..2) o[i + c] = (m[c] * x + m[4 + c] * y + m[8 + c] * z) * s }
            for (i in pos.indices step 3) { turned(p.pos, i, pos, 1f); for (c in 0..2) pos[i + c] += m[12 + c]; turned(p.nor, i, nor, 1 / k) }
            Piece(p.name, p.surface, pos, nor, p.uv, p.tri, IntArray(p.joint.size) { number[p.joint[it]] }, p.weight, p.shapes.onEach { (_, s) -> for (i in s.d.indices step 3) turned(s.d, i, s.d, 1f) }) }
    }

    /** Many avatars turn their eyes with bones. The app moves shapes only, so the turned eyes are written down as shapes. */
    private fun gaze(cut: List<Piece>, have: Set<String>): List<Piece> {
        if (left.isEmpty() || have.any { it.startsWith("eyeLook") }) return cut
        val names = nodes.map { it.first }; val l = nodes[names.indexOf("eyeL")].second; val r = nodes[names.indexOf("eyeR")].second
        val eyeNodes = listOf(left to l, right to r).map { (bones, at) -> bones.map { "b " + body.joints[it].name }.toSet() to at }
        return cut.map { p -> val out = LinkedHashMap(p.shapes)
            for ((side, eye) in listOf("Left", "Right").zip(eyeNodes)) { val (bones, at) = eye; val hold = nodes.indices.filter { nodes[it].first in bones }.toSet()
                val hit = (0 until p.pos.size / 3).mapNotNull { i -> var w = 0f; for (k in 0..3) if (p.joint[i * 4 + k] in hold) w += p.weight[i * 4 + k]; if (w > .01f) i to w else null }; if (hit.isEmpty()) continue
                val a = 15 * PI.toFloat() / 180; val b = 12 * PI.toFloat() / 180
                for ((n, m) in listOf("eyeLookUp" to M4.rotX(b), "eyeLookDown" to M4.rotX(-b), "eyeLookOut" to M4.rotY(if (side == "Left") a else -a), "eyeLookIn" to M4.rotY(if (side == "Left") -a else a))) {
                    val d = FloatArray(hit.size * 3); hit.forEachIndexed { q, (i, w) -> val x = p.pos[i * 3] - at[0]; val y = p.pos[i * 3 + 1] - at[1]; val z = p.pos[i * 3 + 2] - at[2]; val t = M4.point(m, x, y, z); d[q * 3] = (t[0] - x) * w; d[q * 3 + 1] = (t[1] - y) * w; d[q * 3 + 2] = (t[2] - z) * w }
                    out[n + side] = Shape(IntArray(hit.size) { hit[it].first }, d) } }
            Piece(p.name, p.surface, p.pos, p.nor, p.uv, p.tri, p.joint, p.weight, out) }
    }

    /** Writes all points to `file` and keeps only the notes on where they are. */
    private fun pack(file: File): Head {
        val views = ArrayList<String>(); val accs = ArrayList<String>(); var at = 0L; val o = file.outputStream().buffered(1 shl 16)
        fun view(d: ByteArray): Int { views += """{"buffer":0,"byteOffset":$at,"byteLength":${d.size}}"""; o.write(d); val pad = (4 - d.size % 4) % 4; o.write(ByteArray(pad)); at += d.size + pad; return views.size - 1 }
        fun floats(a: FloatArray) = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(a) }.array()
        fun ints(a: IntArray) = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asIntBuffer().put(a) }.array()
        fun put(d: ByteArray, part: Int, count: Int, type: String): Int { accs += """{"bufferView":${view(d)},"componentType":$part,"count":$count,"type":"$type"}"""; return accs.size - 1 }
        val meshes = ArrayList<String>(); val holders = ArrayList<String>()
        for ((name, list) in pieces.groupBy { it.name }) {
            val names = list.flatMap { it.shapes.keys }.distinct()
            val parts = list.map { p -> val n = p.pos.size / 3
                val lo = (0..2).map { k -> (k until p.pos.size step 3).minOf { p.pos[it] } }; val hi = (0..2).map { k -> (k until p.pos.size step 3).maxOf { p.pos[it] } }
                accs += """{"bufferView":${view(floats(p.pos))},"componentType":5126,"count":$n,"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]}"""; val at = accs.size - 1
                val joints = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN).also { b -> p.joint.forEach { b.putShort(it.toShort()) } }.array()
                val rest = """"NORMAL":${put(floats(p.nor), 5126, n, "VEC3")},"TEXCOORD_0":${put(floats(p.uv), 5126, n, "VEC2")},"JOINTS_0":${put(joints, 5123, n, "VEC4")},"WEIGHTS_0":${put(floats(p.weight), 5126, n, "VEC4")}"""
                val targets = names.map { k -> val s = p.shapes[k]
                    accs += if (s == null) """{"componentType":5126,"count":$n,"type":"VEC3"}""" else { val order = s.at.indices.sortedBy { s.at[it] }
                        """{"componentType":5126,"count":$n,"type":"VEC3","sparse":{"count":${s.at.size},"indices":{"bufferView":${view(ints(IntArray(s.at.size) { s.at[order[it]] }))},"componentType":5125},"values":{"bufferView":${view(floats(FloatArray(s.d.size) { s.d[order[it / 3] * 3 + it % 3] }))}}}}""" }
                    """{"POSITION":${accs.size - 1}}""" }
                """{"attributes":{"POSITION":$at,$rest},"indices":${put(ints(p.tri), 5125, p.tri.size, "SCALAR")},"material":${used.indexOf(p.surface)}${if (targets.isEmpty()) "" else ""","targets":[${targets.joinToString(",")}]"""}}""" }
            meshes += """{"name":${quoted(name)},"primitives":[${parts.joinToString(",")}],"extras":{"targetNames":[${names.joinToString(",") { quoted(it) }}]}}"""
            holders += """{"name":${quoted(name)},"mesh":${meshes.size - 1},"skin":0}"""
        }
        val undo = FloatArray(nodes.size * 16); nodes.forEachIndexed { i, (_, p) -> M4.move(M4.id(), -p[0], -p[1], -p[2]).copyInto(undo, i * 16) }
        val bones = nodes.mapIndexed { i, (name, p) -> val up = parent[i].let { if (it < 0) FloatArray(3) else nodes[it].second }; val kids = nodes.indices.filter { parent[it] == i }
            """{"name":${quoted(name)},"translation":[${p[0] - up[0]},${p[1] - up[1]},${p[2] - up[2]}]${if (kids.isEmpty()) "" else ""","children":[${kids.joinToString(",")}]"""}}""" }
        val skin = """{"joints":[${nodes.indices.joinToString(",")}],"skeleton":0,"inverseBindMatrices":${put(floats(undo), 5126, nodes.size, "MAT4")}}"""
        o.close()
        return Head(paints, missing, file, views, """"scene":0,"scenes":[{"nodes":[0,${holders.indices.joinToString(",") { "${nodes.size + it}" }}]}],"nodes":[${(bones + holders).joinToString(",")}],"meshes":[${meshes.joinToString(",")}],"skins":[$skin],"accessors":[${accs.joinToString(",")}]""")
    }

    companion object {
        /** Makes the head of a whole avatar. `bin` is a file for its points. */
        fun head(file: ByteBuffer, bin: File, done: (Int, Float) -> Unit = { _, _ -> }) = Import(file, done).pack(bin)
        fun isGlb(b: ByteBuffer) = b.limit() > 28 && b.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(0) == 0x46546C67
        /** Whether a file has to be made into a head first. A GLB that is only a head already is used as it is. */
        fun whole(b: ByteBuffer): Boolean {
            if (!isGlb(b)) return true
            val o = b.duplicate().order(ByteOrder.LITTLE_ENDIAN); val jl = o.getInt(12); if (jl <= 0 || 20L + jl > b.limit()) return false
            val names = Json(String(ByteArray(jl) { o.get(20 + it) }, Charsets.UTF_8)).read().obj().list("nodes").map { tokens((it.obj()["name"] ?: "").toString()) }
            return names.any { t -> t.any { it in listOf("hips", "hip", "pelvis", "leg", "foot", "knee", "thigh") } }
        }
        /** The words of a name: J_Bip_L_FaceEye gives j, bip, l, face, eye. Numbers count as their own words and are left out. */
        internal fun tokens(name: String) = name.substringAfterLast(':').replace(Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])"), " ").lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        private fun isEar(t: List<String>) = t.any { it == "ear" || it == "ears" } && t.none { it.startsWith("ring") || it.startsWith("phone") }
        internal fun headBone(j: List<Joint>): Int {
            val under = IntArray(j.size); for (i in j.indices) { var k = j[i].parent; var n = 0; while (k >= 0 && n++ < 500) { under[k]++; k = j[k].parent } }
            val not = listOf("end", "nub", "top", "tip", "target", "ik", "ctrl", "mesh", "geo", "phones", "band", "twist")
            return j.indices.filter { i -> tokens(j[i].name).let { t -> t.any { it == "head" || it == "頭" || it == "kopf" } && t.none { it in not } } }
                .minWithOrNull(compareBy({ i -> tokens(j[i].name).size }, { i -> -under[i] })) ?: -1
        }
        internal fun eyeBones(j: List<Joint>, inside: BooleanArray): Pair<Int, Int>? {
            val not = listOf("lid", "brow", "lash", "end", "upper", "lower", "corner", "socket", "twist", "target", "master", "root", "highlight", "nub", "ctrl", "up", "down", "top", "bottom", "inner", "outer")
            fun side(vararg s: String) = j.indices.filter { i -> inside[i] && tokens(j[i].name).let { t -> (t.any { it == "eye" || it == "eyeball" } || s.any { "eye$it" in t }) && (t.any { it in s } || s.any { "eye$it" in t }) && t.none { w -> not.any { w == it || w.startsWith("eyelid") || w.startsWith("eyebrow") || w.startsWith("eyelash") } } } }.minByOrNull { j[it].name.length }
            return (side("l", "left") ?: return null) to (side("r", "right") ?: return null)
        }
    }
}
