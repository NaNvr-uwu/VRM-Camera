package app.yipsnap

import org.json.JSONArray
import org.json.JSONObject

/** What an avatar has on: a skin by its id, empty for the original, the pieces that are switched off, and its own shapes in percent, without those at 0. */
data class Worn(val skin: String = "", val off: Set<String> = emptySet(), val shapes: Map<String, Int> = emptyMap()) {
    fun shaped(name: String, percent: Int) = copy(shapes = if (percent > 0) shapes + (name to percent) else shapes - name)
    fun json(): JSONObject = JSONObject().put("skin", skin).put("off", JSONArray(off.sorted())).also { if (shapes.isNotEmpty()) it.put("shapes", JSONObject(shapes)) }
    companion object {
        fun of(o: JSONObject?) = if (o == null) Worn() else Worn(o.optString("skin"), o.optJSONArray("off").strings().toSet(), o.optJSONObject("shapes")?.let { s -> s.keys().asSequence().associateWith { s.getInt(it) } } ?: emptyMap())
        fun of(text: String?) = try { of(text?.let(::JSONObject)) } catch (_: org.json.JSONException) { Worn() }
    }
}
/** Another set of colours for an avatar: for each material it changes, the name of the picture file. */
class Skin(val id: String, var name: String, var pictures: Map<String, String>)
/** A saved combination of a skin, accessories and shapes. */
class SavedLook(var name: String, val worn: Worn)

/** The skins and looks of one avatar, which of its pieces are offered as accessories, and which of its shapes get a slider; both null until the user chooses. */
class Wardrobe(text: String?) {
    val skins = ArrayList<Skin>()
    val looks = ArrayList<SavedLook>()
    var chosen: Set<String>? = null
    var sliders: Set<String>? = null
    init {
        val o = try { JSONObject(text ?: "{}") } catch (_: org.json.JSONException) { JSONObject() }
        o.optJSONArray("skins").objects().forEach { s -> val p = s.getJSONObject("pictures"); skins += Skin(s.getString("id"), s.getString("name"), p.keys().asSequence().associateWith { p.getString(it) }) }
        o.optJSONArray("looks").objects().forEach { looks += SavedLook(it.getString("name"), Worn.of(it)) }
        chosen = o.optJSONArray("chosen")?.strings()?.toSet(); sliders = o.optJSONArray("sliders")?.strings()?.toSet()
    }
    fun text(): String = JSONObject().put("skins", JSONArray(skins.map { JSONObject().put("id", it.id).put("name", it.name).put("pictures", JSONObject(it.pictures)) }))
        .put("looks", JSONArray(looks.map { it.worn.json().put("name", it.name) })).also { o -> chosen?.let { o.put("chosen", JSONArray(it.sorted())) }; sliders?.let { o.put("sliders", JSONArray(it.sorted())) } }.toString()
    fun skinName(id: String) = skins.find { it.id == id }?.name ?: "Original"
    /** A name that no look has yet: Sky, Sky 2, Sky 3. */
    fun freeName(name: String): String { var n = name; var i = 2; while (looks.any { it.name == n }) n = "$name ${i++}"; return n }
}
private fun JSONArray?.strings() = if (this == null) emptyList() else (0 until length()).map { getString(it) }
private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
