package app.vrmcamera

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
    private var auto = false
    private lateinit var record: Button
    private lateinit var watch: Button
    private var starting = false
    private var current: Recorder? = null
    private var before = intArrayOf(0, 0, 0)
    private var lastVideo: Uri? = null
    private var lastNote = ""
    private val rows = ArrayList<Pair<Slider, () -> Unit>>()

    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { if (clip == null) startCamera() } else { problem = "The app needs the camera. Allow it in Android settings under Apps."; message.text = problem }
    }
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> ready(ok) }
    private val pickClip = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) openClip(uri) }
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) load(uri) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("app", MODE_PRIVATE)
        readList(); readSliders()
        if (prefs.getInt("sound", 2) == 1) prefs.edit().remove("sound").apply() // that choice was too quiet and is gone
        Face.calm = scores("calm"); Face.most = scores("most") ?: emptyMap()
        Face.learn = prefs.getBoolean("learn", true); prefs.getString("habits", null)?.let { Face.habits.read(it) }
        demo = intent.getBooleanExtra("demo", false); auto = demo || intent.getBooleanExtra("auto", false)
        if (intent.hasExtra("wait")) prefs.edit().putInt("wait", intent.getIntExtra("wait", 3)).apply()
        if (intent.hasExtra("ear")) prefs.edit().putBoolean("ear", intent.getBooleanExtra("ear", false)).apply()
        if (intent.hasExtra("hd")) prefs.edit().putBoolean("hd", intent.getBooleanExtra("hd", false)).apply()
        stage = Stage(this) { camera.giveBack(it) }
        camera = Camera(this, this, ::arrived) { t -> runOnUiThread { problem = t; message.text = t } }
        setContentView(screen())
        loadSaved()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera() else ask.launch(Manifest.permission.CAMERA)
        ViewCompat.setAccessibilityLiveRegion(message, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        tick()
        intent.getIntExtra("record", 0).let { n -> if (n > 0) main.postDelayed({ wantRecording(); main.postDelayed({ stop() }, (n + prefs.getInt("wait", 3)) * 1000L) }, 8000) }
        if (intent.getBooleanExtra("twin", false)) main.postDelayed({ files.execute { // for the automatic test
            add(File(getExternalFilesDir(null), "head.glb").readBytes(), "Second"); runOnUiThread { Settings["size"] = 140f; prefs.edit().putFloat("s-$active-size", 140f).apply(); readSliders() } } }, 5000)
        if (intent.getBooleanExtra("clip", false)) main.postDelayed({ openClip(Uri.fromFile(File(getExternalFilesDir(null), "clip.mp4"))) }, 5000)
        Recorder.testNoEnd = intent.getBooleanExtra("noend", false) // for the automatic test
    }
    override fun onResume() { super.onResume(); stage.onResume(); seenNow = true; listen() }
    override fun onPause() { prefs.edit().putString("habits", Face.habits.write()).apply(); if (count > 0) stopCount(); if (stage.recorder != null) stop(); seenNow = false; deaf(); stage.onPause(); super.onPause() }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); camera.close(); files.shutdown(); clip?.cancel = true; clips.shutdown(); super.onDestroy() }

    /** Called by the tracker for every picture. */
    private fun arrived(f: Frame) {
        if (demo && f.head == null) { // moves the head by itself, for testing without a face
            val t = SystemClock.elapsedRealtime() / 1000f
            f.head = M4.move(M4.mul(M4.rotY(.3f * sin(t)), M4.rotZ(.12f * sin(t * 1.3f))), 0f, -3f, -60f)
            f.raw = mapOf("jawOpen" to .35f + .3f * sin(t * 3), "mouthSmileLeft" to .6f, "mouthSmileRight" to .6f)
        }
        val r = f.raw
        if (r != null && f.head != null && f.mirror && !demo && Face.learn) Face.habits.watch(r, f.head!!) // the front camera shows the owner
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
        record = Button(this).apply { isAllCaps = false; textSize = 17f; setTextColor(Color.WHITE); minWidth = dp(150); setOnClickListener { if (count > 0) stopCount() else if (clip != null) clipButton() else if (stage.recorder != null) stop() else if (!starting && current == null) wantRecording() } }
        look(false)
        val top = FrameLayout(this).apply {
            addView(stage, FrameLayout.LayoutParams(-1, -1))
            addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(metrics, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(record, FrameLayout.LayoutParams(-2, dp(56), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(40) })
            contentDescription = "Preview. Tap to show or hide the controls."
            setOnClickListener { panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(24)) }
        calibrate = button("Calibrate my face") { coach() }
        clipBar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(label("Your clip", 20f, true)); addView(label("Look through the pictures and set the sliders. The video gets exactly these settings.", 14f))
            place = SeekBar(context).apply { contentDescription = "Moment in the clip"; progressTintList = android.content.res.ColorStateList.valueOf(accent); thumbTintList = progressTintList
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { clip?.stills?.getOrNull(p)?.let(stage::showStill) }
                    override fun onStartTrackingTouch(b: SeekBar) {}; override fun onStopTrackingTouch(b: SeekBar) {} }) }
            addView(place, LinearLayout.LayoutParams(-1, dp(48))); addView(row(button("Back to the camera") { closeClip() })) }
        list.addView(clipBar)
        clipOpen = button("Add avatar to a video") { if (avatars.isEmpty()) say("Add an avatar first.", 2000) else if (stage.recorder == null && !coaching) pickClip.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
        list.addView(clipOpen)
        chips = LinearLayout(this)
        manage = row(button("Rename") { rename() }, button("Remove") { remove() })
        list.addView(label("Avatars", 20f, true))
        list.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        list.addView(manage)
        list.addView(row(button("Switch camera") { if (clip != null) return@button; val f = !camera.front; prefs.edit().putBoolean("front", f).apply(); problem = ""; stage.forgetFrames(); startCamera() }, button("Set relaxed face") { relax() }))
        fun learnName() = "Learn my face while I use the app: " + if (Face.learn) "on" else "off"
        list.addView(row(calibrate))
        list.addView(row(button(learnName()) { Face.learn = !Face.learn; prefs.edit().putBoolean("learn", Face.learn).apply(); it.text = learnName() }))
        list.addView(row(button("Forget what it learned") { android.app.AlertDialog.Builder(this).setTitle("Start over?").setMessage("This forgets your learned range and your calibration. The app starts learning again straight away.").setNegativeButton("Cancel", null)
            .setPositiveButton("Forget") { _, _ -> Face.habits.forget(); Face.calm = null; Face.most = emptyMap(); keep(); prefs.edit().remove("habits").apply(); say("Forgotten.", 1500) }.show() }))
        earButton = button(earName()) { toggleEar() }; list.addView(row(earButton))
        list.addView(row(button("Avatar: on") { stage.avatarOn = !stage.avatarOn; it.text = if (stage.avatarOn) "Avatar: on" else "Avatar: off" }, button("Copy results") { copy() }))
        watch = button("Watch last video") { lastVideo?.let { u -> try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (e: Exception) { say("No app could open it. Look in your gallery.", 2500) } } }.apply { visibility = View.GONE }
        fun waitName() = prefs.getInt("wait", 3).let { if (it == 0) "Countdown: off" else "Countdown: $it s" }
        fun hdName() = "Quality: " + if (prefs.getBoolean("hd", false)) "1080p" else "720p"
        fun hideName() = "Blur the picture if my face is lost: " + if (stage.hideLost) "on" else "off"
        stage.hideLost = prefs.getBoolean("hide", true)
        list.addView(label("Recording", 20f, true))
        list.addView(row(button(hdName()) { if (stage.recorder == null && count == 0) { prefs.edit().putBoolean("hd", !prefs.getBoolean("hd", false)).apply(); it.text = hdName(); if (clip == null) { stage.forgetFrames(); startCamera() } } },
            button(waitName()) { prefs.edit().putInt("wait", when (prefs.getInt("wait", 3)) { 0 -> 3; 3 -> 10; else -> 0 }).apply(); it.text = waitName() }))
        list.addView(button(hideName()) { stage.hideLost = !stage.hideLost; prefs.edit().putBoolean("hide", stage.hideLost).apply(); it.text = hideName(); clip?.markStills(stage.hideLost) })
        val kinds = arrayOf("Camera", "", "Natural")
        list.addView(button("Sound: ${kinds[prefs.getInt("sound", 2)]}") { val n = 2 - prefs.getInt("sound", 2); prefs.edit().putInt("sound", n).apply(); it.text = "Sound: ${kinds[n]}" })
        list.addView(watch)
        for (place in intArrayOf(0, 3, 1, 2)) {
            val (title, sliders) = Settings.groups[place]
            val mine = ArrayList<() -> Unit>()
            val fold = title == FINE
            val into = if (fold) LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE } else list
            if (fold) {
                val head = button("$title: show") { val on = into.visibility != View.VISIBLE; into.visibility = if (on) View.VISIBLE else View.GONE; it.text = "$title: ${if (on) "hide" else "show"}" }
                list.addView(head); list.addView(into); into.addView(label("Hold an expression and move its slider until it looks right. Each slider is also a limit: at 60, it never goes past 60%.", 14f))
                if (intent.getBooleanExtra("fine", false)) { head.performClick(); main.postDelayed({ (panel as ScrollView).scrollTo(0, head.top) }, 6000) } // for the automatic test
            }
            into.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14), 0, 0)
                addView(label(title, 20f, true), LinearLayout.LayoutParams(0, -2, 1f)); addView(button("Reset") { mine.forEach { it() } }) })
            for (s in sliders) {
                val value = label("", 15f).apply { gravity = Gravity.END }
                val bar = SeekBar(this).apply { max = ((s.to - s.from) / s.step).toInt(); contentDescription = s.name; progressTintList = android.content.res.ColorStateList.valueOf(accent); thumbTintList = progressTintList }
                fun put() { val v = Settings[s.key]; bar.progress = Math.round((v - s.from) / s.step); value.text = if (v == Math.round(v).toFloat()) "${Math.round(v)}" else "$v" }
                bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { if (user) { Settings[s.key] = s.from + p * s.step; put() } }
                    override fun onStartTrackingTouch(b: SeekBar) {}
                    override fun onStopTrackingTouch(b: SeekBar) { prefs.edit().putFloat(key(s), Settings[s.key]).apply() }
                })
                put(); rows += s to ::put
                mine += { Settings[s.key] = s.normal; prefs.edit().remove(key(s)).apply(); put() }
                into.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(46)
                    addView(label(s.name, 15f), LinearLayout.LayoutParams(dp(124), -2)); addView(bar, LinearLayout.LayoutParams(0, -2, 1f)); addView(value, LinearLayout.LayoutParams(dp(44), -2)) })
            }
        }
        drawAvatars()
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
        val hot = Build.VERSION.SDK_INT >= 29 && getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        stage.easeOff = hot
        val since = stage.recorder?.let { (SystemClock.elapsedRealtime() - it.startedAt) / 1000 }
        metrics.visibility = if (clip != null) View.GONE else View.VISIBLE
        metrics.text = (since?.let { String.format(Locale.US, "REC %d:%02d   ", it / 60, it % 60) } ?: "") + (if (hot) "phone is hot   " else "") + "${s.shown} pictures/s   ${s.tracked} head updates/s   ${s.delay} ms delay   ${s.tracking} ms tracking"
        if (!coaching && SystemClock.uptimeMillis() > quietUntil) say(when {
            clip != null -> ""
            problem.isNotEmpty() -> problem
            avatars.isEmpty() -> "Add your avatar's head file to start."
            s.shown == 0 -> "Starting the camera…"
            !s.face -> if (stage.hideLost) "No face found, picture hidden" else "No face found"
            else -> "" })
        if (auto) android.util.Log.i("AVATAR", "${s.shown} shown ${s.tracked} tracked ${s.draw} draw ${camera.note()} video ${current?.note()} ear ${ear?.let { "${it.heard} ${it.problem}" }} voice ${stage.voice.at(SystemClock.elapsedRealtimeNanos() / 1000 - 200_000)?.let { "%.2f %.2f %.2f %.2f".format(Locale.US, it.round, it.wide, it.open, it.teeth) }} last $lastNote")
        main.postDelayed(::tick, 400)
    }

    // ---------- recording ----------
    private fun startCamera() = camera.start(prefs.getBoolean("front", true), prefs.getBoolean("hd", false))
    private var count = 0 // seconds left until recording starts
    private fun countDown(sound: Boolean) {
        if (count <= 0) { record.text = "Starting…"; say(""); begin(sound); return }
        record.text = "Cancel"; panel.visibility = View.GONE; say("$count", 5000); message.textSize = 64f; stage.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        main.postDelayed({ if (count > 0) { count--; message.textSize = 16f; countDown(sound) } }, 1000)
    }
    private fun stopCount() { count = 0; message.textSize = 16f; look(false); panel.visibility = View.VISIBLE; say("") }
    private fun ready(sound: Boolean) { count = prefs.getInt("wait", 3); countDown(sound) }
    private fun look(on: Boolean) {
        record.text = if (on) "Stop" else "Record"
        record.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(if (on) Color.rgb(200, 24, 24) else Color.rgb(217, 58, 11)); setStroke(dp(2), Color.WHITE) }
    }
    private fun stop() {
        val r = current ?: return
        stage.stopRecording(); record.isEnabled = false; record.text = "Saving…"; say("Saving…", 12_000)
        main.postDelayed({ if (current === r) ended(r, null, "saving took too long") }, 12_000) // never leave the button stuck
    }
    private fun wantRecording() {
        if (coaching || clip != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ready(true) else askMic.launch(Manifest.permission.RECORD_AUDIO)
    }
    private fun begin(sound: Boolean) {
        val s = stage.stats()
        if (s.w == 0 || stage.recorder != null) { look(false); panel.visibility = View.VISIBLE; say("The camera is not ready yet.", 1500); return }
        starting = true; val e = ear; ear = null
        files.execute {
            try {
                e?.close() // the recording uses the microphone itself and passes on what it hears
                val r = Recorder(applicationContext, s.w, s.h, sound, prefs.getBoolean("soft", false), prefs.getInt("sound", 2), camera.front, stage.voice) { me, uri, problem -> runOnUiThread { if (current === me) ended(me, uri, problem) } }
                runOnUiThread { starting = false; current = r; before = intArrayOf(camera.came, camera.skipped, stage.dropped); stage.record(r); look(true); panel.visibility = View.GONE; if (!sound) say("Recording without sound, because the microphone is not allowed.", 3000) }
            } catch (e: Throwable) { runOnUiThread { starting = false; listen(); lastNote = "could not start, $e"; look(false); panel.visibility = View.VISIBLE; say("Could not start recording: ${e.message}", 5000) } }
        }
    }
    private fun describe(u: Uri): String = try {
        val m = android.media.MediaMetadataRetriever(); m.setDataSource(this, u)
        val ms = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toFloat() ?: 0f; val n = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toFloat() ?: 0f
        val sound = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null; m.release()
        String.format(Locale.US, "%.1f s, %.1f pictures/s, %s", ms / 1000, n / (ms / 1000), if (sound) "with sound" else "no sound")
    } catch (e: Exception) { "saved" }
    private fun ended(r: Recorder, uri: Uri?, problem: String?) {
        stage.stopRecording(); current = null; record.isEnabled = true; look(false); listen()
        // If this phone's own encoder stays silent, use Android's built-in one from now on.
        if (r.silent) prefs.edit().putBoolean("soft", true).apply()
        panel.visibility = View.VISIBLE
        lastNote = if (uri == null) "failed, $problem" else describe(uri) + (problem?.let { ", $it" } ?: "")
        lastNote += " [" + r.note() + ", camera gave ${camera.came - before[0]}, tracker missed ${camera.skipped - before[1]}, screen missed ${stage.dropped - before[2]}]"
        if (uri != null) { lastVideo = uri; watch.visibility = View.VISIBLE }
        say(if (uri == null) "The video could not be saved${problem?.let { ": $it" } ?: ""}." + (if (r.silent) " Please record again: the app will now use a different encoder." else " Please tap Copy results.") else "Saved to your gallery${problem?.let { ", but $it" } ?: "."}", if (problem == null) 2000 else 6000)
    }

    // ---------- live listening ----------
    private var ear: Ear? = null
    private var seenNow = false // never listens in the background
    private lateinit var earButton: Button
    private val askEar = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) { prefs.edit().putBoolean("ear", true).apply(); listen() } else say("The live voice shapes need the microphone. Recordings and clips are not affected.", 4000); earButton.text = earName() }
    private fun earName() = "Live voice shapes (uses the microphone): " + if (prefs.getBoolean("ear", false)) "on" else "off"
    private fun mic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun listen() { if (ear == null && current == null && !starting && clip == null && prefs.getBoolean("ear", false) && mic() && seenNow) ear = Ear(stage.voice) }
    private fun deaf() { val e = ear ?: return; ear = null; files.execute { e.close() } }
    private fun toggleEar() {
        if (prefs.getBoolean("ear", false)) { prefs.edit().putBoolean("ear", false).apply(); deaf() }
        else if (mic()) { prefs.edit().putBoolean("ear", true).apply(); listen() } else { askEar.launch(Manifest.permission.RECORD_AUDIO); return }
        earButton.text = earName()
    }

    // ---------- finished clips ----------
    private var clip: Clip? = null
    private var working = false
    private lateinit var clipBar: View
    private lateinit var clipOpen: Button
    private lateinit var place: SeekBar
    private val clips = Executors.newSingleThreadExecutor()
    private fun work(on: Boolean) {
        working = on; panel.visibility = if (on) View.GONE else View.VISIBLE; record.isEnabled = true
        if (clip == null) look(false) else { look(on); record.text = if (on) "Cancel" else "Save video" }
    }
    private fun left(began: Long, f: Float): String { val s = (SystemClock.elapsedRealtime() - began) / 1000f; return if (f < .08f || s < 2) "" else ", about ${maxOf(1, Math.round(s / f * (1 - f)))} s left" }
    private fun openClip(uri: Uri) {
        val c = Clip(applicationContext, uri); clip = c; deaf(); camera.stop(); stage.forgetFrames(); problem = ""; work(true); say("Opening the clip…", 600_000)
        val began = SystemClock.elapsedRealtime()
        clips.execute {
            try {
                c.study(if (demo) { t -> Found(M4.move(M4.id(), 0f, 0f, -45f), mapOf("jawOpen" to .3f), null) } else null) { f -> runOnUiThread { if (clip === c && !c.cancel) say("Step 1 of 2: following your face, ${Math.round(f * 100)}%${left(began, f)}", 600_000) } }
                c.markStills(stage.hideLost)
                runOnUiThread { if (clip === c) { work(false); clipBar.visibility = View.VISIBLE; clipOpen.visibility = View.GONE; place.max = c.stills.size - 1; place.progress = c.stills.size / 2; stage.showStill(c.stills[c.stills.size / 2]); lastNote = "clip ${c.note}"; say("Set the sliders, then tap Save video.", 2500)
                    if (auto) main.postDelayed(::clipButton, 6000) } }
            } catch (e: Throwable) { runOnUiThread { if (clip === c) { lastNote = "clip failed, $e"; closeClip(); say(if (e is Cancelled) "Cancelled." else "Could not use this clip: ${e.message}.", if (e is Cancelled) 1500 else 6000) } } }
        }
    }
    private fun clipButton() {
        val c = clip ?: return
        if (working) { c.cancel = true; record.isEnabled = false; say("Cancelling…", 600_000); return }
        c.cancel = false; work(true); say("Step 2 of 2: adding your avatar…", 600_000); val began = SystemClock.elapsedRealtime(); val id = active
        clips.execute {
            try {
                val uri = c.make(Avatar(headFile(id).readBytes()), prefs.getBoolean("soft", false), stage.hideLost) { f -> runOnUiThread { if (!c.cancel) say("Step 2 of 2: adding your avatar, ${Math.round(f * 100)}%${left(began, f)}", 600_000) } }
                runOnUiThread { lastVideo = uri; watch.visibility = View.VISIBLE; lastNote = "clip ${c.note}"; work(false); say("Saved to your gallery.", 2500) }
            } catch (e: Throwable) { runOnUiThread { if (e !is Cancelled) lastNote = "clip failed, $e, ${c.note}"; work(false); say(if (e is Cancelled) "Cancelled." else "The video could not be made: ${e.message}. Please tap Copy results.", if (e is Cancelled) 1500 else 7000) } }
        }
    }
    private fun closeClip() { clip?.cancel = true; clip = null; work(false); clipBar.visibility = View.GONE; clipOpen.visibility = View.VISIBLE; stage.showStill(null); say("", 0); startCamera(); listen() }

    // ---------- avatars: each has its own head file and slider settings ----------
    private class Saved(val id: String, var name: String)
    private val avatars = ArrayList<Saved>()
    private var active = ""
    private lateinit var chips: LinearLayout
    private lateinit var manage: View
    private fun headFile(id: String) = File(File(filesDir, "avatars").apply { mkdirs() }, "$id.glb")
    /** Smoothness belongs to the phone, everything else to the avatar. */
    private fun key(s: Slider, id: String = active) = if (s.key == "flow" || id.isEmpty()) "s-${s.key}" else "s-$id-${s.key}"
    private fun readList() {
        avatars.clear(); prefs.getString("avatars", "")!!.lines().filter { "\t" in it }.forEach { avatars += Saved(it.substringBefore("\t"), it.substringAfter("\t")) }
        active = prefs.getString("active", "")!!.takeIf { a -> avatars.any { it.id == a } } ?: avatars.firstOrNull()?.id ?: ""
    }
    private fun keepList() = prefs.edit().putString("avatars", avatars.joinToString("\n") { it.id + "\t" + it.name }).putString("active", active).apply()
    private fun readSliders() { for ((_, g) in Settings.groups) for (s in g) Settings[s.key] = prefs.getFloat(key(s), s.normal).coerceIn(s.from, s.to); rows.forEach { it.second() } }
    private fun activeName() = avatars.find { it.id == active }?.name ?: "none"

    private fun drawAvatars() {
        chips.removeAllViews()
        for (a in avatars) chips.addView(button(a.name) { if (a.id != active) switchTo(a.id) }.apply {
            if (a.id == active) { backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(217, 58, 11)); setTextColor(Color.WHITE); contentDescription = "${a.name}, in use" } })
        chips.addView(button("+ Add avatar") { pick.launch(arrayOf("*/*")) })
        manage.visibility = if (active.isEmpty()) View.GONE else View.VISIBLE
    }
    private fun use(id: String, a: Avatar?) { active = id; keepList(); readSliders(); stage.setAvatar(a); drawAvatars() }
    private fun switchTo(id: String) {
        say("Changing avatar…", 20_000)
        files.execute {
            try { val a = Avatar(headFile(id).readBytes()); runOnUiThread { if (avatars.any { it.id == id }) use(id, a); say("") } }
            catch (e: Throwable) { runOnUiThread { say("This avatar could not be read: ${e.message}", 5000) } }
        }
    }
    /** Runs on the file thread. */
    private fun add(b: ByteArray, name: String) {
        val a = Avatar(b); val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
        headFile(id).writeBytes(b)
        runOnUiThread {
            // Fit starts fresh, but the light is the same room.
            prefs.edit().apply { for (s in Settings.groups[1].second) putFloat(key(s, id), Settings[s.key]) }.apply()
            avatars += Saved(id, name); use(id, a); say("$name added.", 1500)
        }
    }
    private fun load(uri: Uri) {
        say("Loading the avatar…", 60_000)
        files.execute {
            try {
                val size = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
                require(size < 60_000_000) { "that file is ${size / 1_000_000} MB. Use the small head file, not the full avatar" }
                val shown = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Avatar"
                val name = shown.substringBeforeLast(".").replace(Regex("[\\t\\n]"), " ").replace(Regex("[-_ ]head$", RegexOption.IGNORE_CASE), "").replace('_', ' ').trim().take(24).ifEmpty { "Avatar" }
                add(contentResolver.openInputStream(uri)!!.use { it.readBytes() }, name)
            } catch (e: Throwable) { runOnUiThread { say("Could not load it: ${e.message}", 5000) } }
        }
    }
    private fun loadSaved() {
        if (active.isNotEmpty()) { switchTo(active); return }
        files.execute { // a head from an older version of the app keeps its settings
            val f = listOfNotNull(File(filesDir, "head.glb"), getExternalFilesDir(null)?.let { File(it, "head.glb") }).firstOrNull { it.exists() } ?: return@execute
            try {
                val b = f.readBytes(); val a = Avatar(b); headFile("first").writeBytes(b); File(filesDir, "head.glb").delete()
                runOnUiThread {
                    prefs.edit().apply { for ((_, g) in Settings.groups) for (s in g) putFloat(key(s, "first"), Settings[s.key]) }.apply()
                    avatars += Saved("first", "Avatar 1"); use("first", a)
                }
            } catch (e: Throwable) { runOnUiThread { say("The saved head could not be read: ${e.message}", 5000) } }
        }
    }
    private fun rename() {
        val a = avatars.find { it.id == active } ?: return
        val box = android.widget.EditText(this).apply { setText(a.name); setSingleLine(); selectAll(); contentDescription = "New name" }
        android.app.AlertDialog.Builder(this).setTitle("Rename avatar").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Rename") { _, _ -> val n = box.text.toString().replace(Regex("[\\t\\n]"), " ").trim().take(24); if (n.isNotEmpty()) { a.name = n; keepList(); drawAvatars() } }.show()
    }
    private fun remove() {
        val a = avatars.find { it.id == active } ?: return
        android.app.AlertDialog.Builder(this).setTitle("Remove ${a.name}?").setMessage("This deletes its head file and settings from the app. The file you loaded it from stays where it is.").setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                avatars.remove(a); files.execute { headFile(a.id).delete() }
                prefs.edit().apply { for ((_, g) in Settings.groups) for (s in g) if (s.key != "flow") remove(key(s, a.id)) }.apply()
                val next = avatars.firstOrNull(); if (next != null) switchTo(next.id) else use("", null)
            }.show()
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
        "Open your mouth wide" to listOf("jawOpen"), "Say a long \"ooh\" and push your lips forward" to listOf("mouthPucker"), "Snarl: show your upper teeth" to listOf("mouthUpperUpLeft", "mouthUpperUpRight"))
    private fun coach() {
        if (coaching || clip != null) return
        coaching = true; calibrate.isEnabled = false
        val best = HashMap<String, Float>(); val weak = ArrayList<String>(); var rest = emptyMap<String, Float>()
        var again = false
        fun end(t: String, ms: Long) { taking = false; coaching = false; calibrate.isEnabled = true; say(t, ms) }
        fun step(i: Int) {
            if (i == steps.size) {
                Face.calm = rest; Face.most = best; keep()
                for (k in arrayOf("brows", "eyes", "mouth")) { Settings[k] = 100f; prefs.edit().putFloat(if (active.isEmpty()) "s-$k" else "s-$active-$k", 100f).apply() }; rows.forEach { it.second() }
                end("Done. The avatar now uses your own range." + if (weak.isEmpty()) "" else " Barely picked up: ${weak.joinToString("; ")}.", if (weak.isEmpty()) 2500 else 6000); return
            }
            val (text, keys) = steps[i]; say("${i + 1} of ${steps.size}: $text")
            main.postDelayed({ synchronized(takes) { takes.clear() }; taking = true
                main.postDelayed({ taking = false; stage.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    val seen = synchronized(takes) { takes.toList() }
                    if (seen.size < 8) end("I lost your face, so nothing was changed. Try again in better light.", 4000)
                    else {
                        fun at(k: String, q: Float) = seen.map { it[k] ?: 0f }.sorted()[((seen.size - 1) * q).toInt()]
                        if (keys.isEmpty()) {
                            rest = seen[0].keys.associateWith { at(it, .5f) }
                            // Tense lips would hide every later pucker, so ask once more before accepting them.
                            if ((rest["mouthPucker"] ?: 0f) > .3f && !again) { again = true; say("Let your lips hang loose. Once more…"); main.postDelayed({ step(0) }, 1500); return@postDelayed }
                        }
                        else { var ok = false; for (k in keys) { val v = at(k, .75f); if (v - (rest[k] ?: 0f) >= .12f) { best[k] = v; ok = true } }; if (!ok) weak += text.substringBefore(":").lowercase() }
                        step(i + 1)
                    } }, 1500) }, 1700)
        }
        step(0)
    }

    private fun hdNote() = "Quality ${if (prefs.getBoolean("hd", false)) "1080p" else "720p"}, countdown ${prefs.getInt("wait", 3)} s, blur ${if (stage.hideLost) "on" else "off"}"
    private fun copy() {
        val s = stage.stats(); val p = getSystemService(PowerManager::class.java)
        val heat = if (Build.VERSION.SDK_INT >= 29) listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(p.currentThermalStatus) { "?" } else "unknown"
        val t = listOf("Native app ${packageManager.getPackageInfo(packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${if (camera.front) "front" else "back"} camera ${s.w} × ${s.h}",
            "Pictures/s: ${s.shown}, head updates/s: ${s.tracked}, delay ms: ${s.delay}, tracking ms: ${s.tracking}, draw ms: ${String.format(Locale.US, "%.1f", s.draw)}, power saving ${if (p.isPowerSaveMode) "ON" else "off"}, heat $heat",
            "Live voice: " + (if (prefs.getBoolean("ear", false)) "on" + (ear?.problem?.let { ", $it" } ?: "") else "off"),
            "Last video: " + (current?.let { "still running [" + it.note() + "]" } ?: lastNote.ifEmpty { "none" }),
            "Avatar: ${activeName()}, ${avatars.size} saved. ${hdNote()}",
            "Sliders: " + rows.joinToString(", ") { "${it.first.key} ${Settings[it.first.key]}".removeSuffix(".0") },
            "Learned: " + (if (!Face.learn) "off" else listOf("jawOpen", "lipGap", "lipCorner", "mouthSmileLeft", "mouthFrownLeft", "mouthPucker", "mouthUpperUpLeft", "browInnerUp", "browDownLeft", "eyeBlinkLeft", "eyeWideLeft").mapNotNull { k -> Face.habits.ranges[k]?.let { "$k ${if (k == "lipCorner") "%.3f".format(Locale.US, it[0]) else "${Math.round(it[0] * 100)}-${Math.round(it[1] * 100)}"} (${Math.round(it[2] * 100)}/${Math.round(it[3] * 100)}%)" } }.joinToString(", ").ifEmpty { "nothing yet" }),
            "Calibrated: " + (Face.most.entries.joinToString(", ") { "${it.key} ${Math.round((Face.calm?.get(it.key) ?: 0f) * 100)}-${Math.round(it.value * 100)}" }.ifEmpty { "no" })).joinToString("\n")
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("results", t)); say("Copied. Paste it into the chat.", 1500)
    }
}
