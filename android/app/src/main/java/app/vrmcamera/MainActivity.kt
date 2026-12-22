package app.vrmcamera

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var stage: Stage
    private lateinit var camera: Camera
    private lateinit var message: TextView
    private lateinit var metrics: TextView
    private lateinit var panel: View
    private lateinit var calibrate: Button
    private val main = Handler(Looper.getMainLooper())
    private val files = Executors.newSingleThreadExecutor()
    private var problem = ""
    private var coaching = false
    private var quietUntil = 0L
    @Volatile private var latest: Map<String, Float>? = null
    private val takes = ArrayList<Map<String, Float>>()
    @Volatile private var taking = false
    private var demo = false
    private val rows = ArrayList<Pair<Slider, () -> Unit>>()

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) camera.start(prefs.getBoolean("front", true)) else { problem = "The app needs the camera. Allow it in Android settings under Apps."; message.text = problem }
    }
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) load(uri) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("app", MODE_PRIVATE)
        for ((_, g) in Settings.groups) for (s in g) Settings[s.key] = prefs.getFloat("s-" + s.key, s.normal).coerceIn(s.from, s.to)
        Face.calm = scores("calm"); Face.most = scores("most") ?: emptyMap()
        demo = intent.getBooleanExtra("demo", false)
        stage = Stage(this) { camera.giveBack(it) }
        camera = Camera(this, this, ::arrived) { t -> runOnUiThread { problem = t; message.text = t } }
        setContentView(screen())
        loadSaved()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera.start(prefs.getBoolean("front", true)) else ask.launch(Manifest.permission.CAMERA)
        tick()
    }
    override fun onResume() { super.onResume(); stage.onResume() }
    override fun onPause() { stage.onPause(); super.onPause() }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); camera.close(); files.shutdown(); super.onDestroy() }

    /** Called by the tracker for every picture. */
    private fun arrived(f: Frame) {
        if (demo && f.head == null) { // moves the head by itself, for testing without a face
            val t = SystemClock.elapsedRealtime() / 1000f
            f.head = M4.move(M4.mul(M4.rotY(.3f * sin(t)), M4.rotZ(.12f * sin(t * 1.3f))), 0f, -3f, -60f)
            f.raw = mapOf("jawOpen" to .35f + .3f * sin(t * 3), "mouthSmileLeft" to .6f, "mouthSmileRight" to .6f)
        }
        val r = f.raw
        if (r != null && f.head != null) { latest = r; if (taking) synchronized(takes) { takes += r } }
        stage.put(f)
    }

    // ---------- screen ----------
    private val accent = Color.rgb(255, 106, 61)
    private fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()
    private fun label(t: String, size: Float, bold: Boolean = false) = TextView(this).apply { text = t; textSize = size; setTextColor(Color.rgb(246, 239, 236)); if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD) }
    private fun button(t: String, act: (Button) -> Unit) = Button(this).apply { text = t; isAllCaps = false; minHeight = dp(48); setOnClickListener { act(this) } }
    private fun row(vararg v: View) = LinearLayout(this).apply { v.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) } }

    private fun screen(): View {
        message = label("", 16f).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10)); setBackgroundColor(Color.argb(190, 11, 8, 7)); visibility = View.GONE }
        metrics = label("", 13f).apply { setPadding(dp(12), dp(6), dp(12), dp(6)); setBackgroundColor(Color.argb(150, 11, 8, 7)) }
        val top = FrameLayout(this).apply {
            addView(stage, FrameLayout.LayoutParams(-1, -1))
            addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(metrics, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            contentDescription = "Preview. Tap to show or hide the controls."
            setOnClickListener { panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(24)) }
        calibrate = button("Calibrate my face") { coach() }
        list.addView(row(button("Load head file") { pick.launch(arrayOf("*/*")) }, button("Switch camera") { val f = !camera.front; prefs.edit().putBoolean("front", f).apply(); problem = ""; stage.forgetFrames(); camera.start(f) }))
        list.addView(row(calibrate, button("Set relaxed face") { relax() }))
        list.addView(row(button("Avatar: on") { stage.avatarOn = !stage.avatarOn; it.text = if (stage.avatarOn) "Avatar: on" else "Avatar: off" }, button("Copy results") { copy() }))
        for ((title, sliders) in Settings.groups) {
            val mine = ArrayList<() -> Unit>()
            list.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, 0)
                addView(label(title, 20f, true), LinearLayout.LayoutParams(0, -2, 1f)); addView(button("Reset") { mine.forEach { it() } }) })
            for (s in sliders) {
                val value = label("", 15f).apply { gravity = Gravity.END }
                val bar = SeekBar(this).apply { max = ((s.to - s.from) / s.step).toInt(); contentDescription = s.name; progressTintList = android.content.res.ColorStateList.valueOf(accent); thumbTintList = progressTintList }
                fun put() { val v = Settings[s.key]; bar.progress = Math.round((v - s.from) / s.step); value.text = if (v == Math.round(v).toFloat()) "${Math.round(v)}" else "$v" }
                bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { if (user) { Settings[s.key] = s.from + p * s.step; put() } }
                    override fun onStartTrackingTouch(b: SeekBar) {}
                    override fun onStopTrackingTouch(b: SeekBar) { prefs.edit().putFloat("s-" + s.key, Settings[s.key]).apply() }
                })
                put(); rows += s to ::put
                mine += { Settings[s.key] = s.normal; prefs.edit().remove("s-" + s.key).apply(); put() }
                list.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(46)
                    addView(label(s.name, 15f), LinearLayout.LayoutParams(dp(124), -2)); addView(bar, LinearLayout.LayoutParams(0, -2, 1f)); addView(value, LinearLayout.LayoutParams(dp(44), -2)) })
            }
        }
        panel = ScrollView(this).apply { addView(list) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(18, 13, 11))
            addView(top, LinearLayout.LayoutParams(-1, 0, 3f)); addView(panel, LinearLayout.LayoutParams(-1, 0, 2f))
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, i -> val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()); v.setPadding(b.left, b.top, b.right, b.bottom); i }
        }
    }

    private fun say(t: String, ms: Long = 0) { message.text = t; message.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE; quietUntil = SystemClock.uptimeMillis() + ms }
    private fun tick() {
        val s = stage.stats()
        metrics.text = "${s.shown} pictures/s   ${s.tracked} head updates/s   ${s.delay} ms delay   ${s.tracking} ms tracking"
        if (!coaching && SystemClock.uptimeMillis() > quietUntil) say(when {
            problem.isNotEmpty() -> problem
            stage.avatar == null -> "Load your head file to start."
            s.shown == 0 -> "Starting the camera…"
            !s.face -> "No face found"
            else -> "" })
        main.postDelayed(::tick, 400)
    }

    // ---------- head file ----------
    private fun load(uri: Uri) {
        say("Loading the head…", 60_000)
        files.execute {
            try {
                val size = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
                require(size < 60_000_000) { "that file is ${size / 1_000_000} MB. Use the small head file, not the full avatar" }
                val b = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val a = Avatar(b)
                File(filesDir, "head.glb").writeBytes(b)
                stage.setAvatar(a); runOnUiThread { say("Head loaded.", 1200) }
            } catch (e: Throwable) { runOnUiThread { say("Could not load it: ${e.message}", 5000) } }
        }
    }
    private fun loadSaved() = files.execute {
        val f = listOfNotNull(File(filesDir, "head.glb"), getExternalFilesDir(null)?.let { File(it, "head.glb") }).firstOrNull { it.exists() } ?: return@execute
        try { stage.setAvatar(Avatar(f.readBytes())) } catch (e: Throwable) { runOnUiThread { say("The saved head could not be read: ${e.message}", 5000) } }
    }

    // ---------- calibration ----------
    private fun scores(k: String) = prefs.getString(k, null)?.split(";")?.filter { "=" in it }?.associate { it.substringBefore("=") to it.substringAfter("=").toFloat() }
    private fun keep() { fun w(m: Map<String, Float>) = m.entries.joinToString(";") { "${it.key}=${it.value}" }
        prefs.edit().putString("calm", Face.calm?.let(::w)).putString("most", w(Face.most)).apply() }
    private fun relax() { val l = latest?.takeIf { stage.stats().face }; if (l != null) { Face.calm = l; keep() }; say(if (l != null) "Relaxed face saved." else "Show your face first.", 1500) }

    private val steps = listOf(
        "Relax your face and look at the camera" to emptyList(), "Raise your eyebrows high" to listOf("browInnerUp", "browOuterUpLeft", "browOuterUpRight"),
        "Look angry: pull your eyebrows down" to listOf("browDownLeft", "browDownRight"), "Close both eyes until you feel a buzz" to listOf("eyeBlinkLeft", "eyeBlinkRight"),
        "Smile big" to listOf("mouthSmileLeft", "mouthSmileRight"), "Look sad: pull your mouth corners down" to listOf("mouthFrownLeft", "mouthFrownRight"),
        "Open your mouth wide" to listOf("jawOpen"), "Pucker your lips, like a kiss" to listOf("mouthPucker"), "Snarl: show your upper teeth" to listOf("mouthUpperUpLeft", "mouthUpperUpRight"))
    private fun coach() {
        if (coaching) return
        coaching = true; calibrate.isEnabled = false
        val best = HashMap<String, Float>(); val weak = ArrayList<String>(); var rest = emptyMap<String, Float>()
        fun end(t: String, ms: Long) { taking = false; coaching = false; calibrate.isEnabled = true; say(t, ms) }
        fun step(i: Int) {
            if (i == steps.size) {
                Face.calm = rest; Face.most = best; keep()
                for (k in arrayOf("brows", "eyes", "mouth")) { Settings[k] = 100f; prefs.edit().putFloat("s-$k", 100f).apply() }; rows.forEach { it.second() }
                end("Done. The avatar now uses your own range." + if (weak.isEmpty()) "" else " Barely picked up: ${weak.joinToString("; ")}.", if (weak.isEmpty()) 2500 else 6000); return
            }
            val (text, keys) = steps[i]; say("${i + 1} of ${steps.size}: $text")
            main.postDelayed({ synchronized(takes) { takes.clear() }; taking = true
                main.postDelayed({ taking = false; stage.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    val seen = synchronized(takes) { takes.toList() }
                    if (seen.size < 8) end("I lost your face, so nothing was changed. Try again in better light.", 4000)
                    else {
                        fun at(k: String, q: Float) = seen.map { it[k] ?: 0f }.sorted()[((seen.size - 1) * q).toInt()]
                        if (keys.isEmpty()) rest = seen[0].keys.associateWith { at(it, .5f) }
                        else { var ok = false; for (k in keys) { val v = at(k, .75f); if (v - (rest[k] ?: 0f) >= .12f) { best[k] = v; ok = true } }; if (!ok) weak += text.substringBefore(":").lowercase() }
                        step(i + 1)
                    } }, 1500) }, 1700)
        }
        step(0)
    }

    private fun copy() {
        val s = stage.stats(); val p = getSystemService(PowerManager::class.java)
        val heat = if (Build.VERSION.SDK_INT >= 29) listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(p.currentThermalStatus) { "?" } else "unknown"
        val t = listOf("Native app ${packageManager.getPackageInfo(packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${if (camera.front) "front" else "back"} camera ${s.w} × ${s.h}",
            "Pictures/s: ${s.shown}, head updates/s: ${s.tracked}, delay ms: ${s.delay}, tracking ms: ${s.tracking}, draw ms: ${String.format(Locale.US, "%.1f", s.draw)}, power saving ${if (p.isPowerSaveMode) "ON" else "off"}, heat $heat",
            "Sliders: " + rows.joinToString(", ") { "${it.first.key} ${Settings[it.first.key]}".removeSuffix(".0") },
            "Calibrated: " + (Face.most.entries.joinToString(", ") { "${it.key} ${Math.round((Face.calm?.get(it.key) ?: 0f) * 100)}-${Math.round(it.value * 100)}" }.ifEmpty { "no" })).joinToString("\n")
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("results", t)); say("Copied. Paste it into the chat.", 1500)
    }
}
