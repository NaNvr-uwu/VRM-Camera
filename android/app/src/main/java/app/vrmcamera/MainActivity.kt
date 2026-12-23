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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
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
    private var starting = false
    private var current: Recorder? = null
    private var before = intArrayOf(0, 0, 0)
    private var lastNote = ""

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
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(Color.TRANSPARENT), androidx.activity.SystemBarStyle.dark(Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        stage.hideLost = prefs.getBoolean("hide", true); stage.avatarOn = prefs.getBoolean("shown", true)
        setContentView(screen()); paint(); showVideos()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { if (!back()) moveTaskToBack(true) } })
        loadSaved()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera() else ask.launch(Manifest.permission.CAMERA)
        ViewCompat.setAccessibilityLiveRegion(message, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        tick()
        if (intent.getBooleanExtra("tour", false)) for ((i, k) in listOf("fit", "face", "set", "av", "").withIndex()) main.postDelayed({ open(k); if (k == "face") { tabs[k] = "Mouth"; fill() }; if (k.isEmpty()) videosPage() }, 14_000L + i * 9_000) // for the automatic test
        intent.getIntExtra("record", 0).let { n -> if (n > 0) main.postDelayed({ wantRecording(); main.postDelayed({ stop() }, (n + prefs.getInt("wait", 3)) * 1000L) }, 8000) }
        if (intent.getBooleanExtra("twin", false)) main.postDelayed({ files.execute { // for the automatic test
            add(File(getExternalFilesDir(null), "head.glb").readBytes(), "Second"); runOnUiThread { Settings["size"] = 140f; prefs.edit().putFloat("s-$active-size", 140f).apply(); readSliders() } } }, 5000)
        if (intent.getBooleanExtra("clip", false)) main.postDelayed({ openClip(Uri.fromFile(File(getExternalFilesDir(null), "clip.mp4"))) }, 5000)
        Recorder.testNoEnd = intent.getBooleanExtra("noend", false) // for the automatic test
    }
    override fun onResume() { super.onResume(); stage.onResume(); seenNow = true; listen() }
    override fun onPause() { prefs.edit().putString("habits", Face.habits.write()).apply(); if (count > 0) stopCount(); if (stage.recorder != null) stop(); seenNow = false; deaf(); player?.pause(); stage.onPause(); super.onPause() }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); camera.close(); files.shutdown(); clip?.cancel = true; clips.shutdown(); thumbs.shutdown(); super.onDestroy() }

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
    private lateinit var top: LinearLayout
    private lateinit var clock: TextView
    private lateinit var big: TextView
    private lateinit var dock: LinearLayout
    private lateinit var shade: View
    private lateinit var mainRow: FrameLayout
    private lateinit var clipRow: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var sheet: Sheet
    private lateinit var page: FrameLayout
    private lateinit var recordButton: RecordButton
    private lateinit var videosButton: VideosButton
    private lateinit var avatarButton: AvatarButton
    private lateinit var avatarName: TextView
    private lateinit var cancel: TextView
    private lateinit var place: SeekBar
    private lateinit var stills: LinearLayout
    private val quietOnes = ArrayList<View>() // everything that steps aside while recording
    private var saving = false
    private var insetTop = 0; private var insetBottom = 0
    private fun dp(x: Number) = (x.toFloat() * resources.displayMetrics.density).toInt()
    private fun label(t: String, size: Float, weight: Int = 500) = TextView(this).apply { text = t; textSize = size; setTextColor(-1); typeface = Style.letters(context, weight) }
    private fun TextView.shadowed() = apply { setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.argb(200, 0, 0, 0)) }
    private fun pill(t: String, main: Boolean = false, act: () -> Unit) = label(t, 15f, 600).apply {
        gravity = Gravity.CENTER; minHeight = dp(44); setPadding(dp(18), 0, dp(18), 0); maxLines = 1; isFocusable = true
        background = Style.box(if (main) Style.strong else Style.firm, dp(24).toFloat(), if (main) Style.strong else Color.argb(180, 255, 255, 255), dp(1.5)); setOnClickListener { act() }; asButton() }
    private fun View.asButton(role: String = "android.widget.Button") { ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(v: View, i: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) { super.onInitializeAccessibilityNodeInfo(v, i); i.className = role } }) }
    private fun iconButton(d: String, name: String, act: () -> Unit) = android.widget.ImageView(this).apply { setImageDrawable(Icon(d, dp(26))); scaleType = android.widget.ImageView.ScaleType.CENTER; contentDescription = name; isFocusable = true
        background = Style.box(Color.TRANSPARENT, dp(22).toFloat()); setOnClickListener { act() }; asButton() }

    private val panels = linkedMapOf(
        "fit" to linkedMapOf("Position" to listOf("size", "up", "fwd", "tip"), "Eyes" to listOf("brows", "eyes"), "Mouth" to listOf("mouth", "voice"), "Ears" to listOf("ears")),
        "face" to linkedMapOf("Brows" to listOf("x-raise", "x-lower"), "Eyes" to listOf("x-blink", "x-wide", "x-squint"), "Mouth" to listOf("x-open", "x-smile", "x-frown", "x-pucker", "x-lip"), "Moods" to listOf("x-angry", "x-sad", "x-nose")),
        "light" to linkedMapOf("Room" to listOf("match", "bright", "warm", "colour"), "Shading" to listOf("shade", "side"), "Edges" to listOf("shadow", "soft")),
        "set" to linkedMapOf("Video" to emptyList(), "Tracking" to emptyList(), "Live" to listOf("flow"), "More" to emptyList()))
    private val tabs = HashMap<String, String>()
    private var opened = ""

    private fun screen(): View {
        message = label("", 15f, 600).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(8), dp(16), dp(8)); background = Style.box(Style.firm, dp(20).toFloat()); visibility = View.GONE }
        metrics = label("", 12f).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER; alpha = .9f; visibility = View.GONE }.shadowed()
        clock = label("", 16f, 600).apply { setPadding(dp(14), dp(6), dp(14), dp(6)); background = Style.box(Style.firm, dp(20).toFloat()); visibility = View.GONE }
        top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), dp(6), dp(16), 0)
            for (v in arrayOf(metrics, clock, message)) addView(v, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(8) }) }
        big = label("", 130f, 700).shadowed().apply { gravity = Gravity.CENTER }
        shade = View(this).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.argb(150, 20, 10, 14), Color.argb(215, 20, 10, 14))) }
        dock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // videos, record, avatar
        recordButton = RecordButton(this).apply { setOnClickListener { if (count > 0) stopCount() else if (stage.recorder != null) stop() else if (!starting && current == null) wantRecording() } }
        videosButton = VideosButton(this).apply { contentDescription = "Your videos"; setOnClickListener { videosPage() } }
        avatarButton = AvatarButton(this, true).apply { icon = Icon(Icon.PLUS, 0); setOnClickListener { if (avatars.isEmpty()) pick.launch(arrayOf("*/*")) else open(if (opened == "av") "" else "av") } }
        avatarName = label("", 13f).shadowed().apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        val flip = iconButton(Icon.FLIP, "Switch camera") { val f = !camera.front; prefs.edit().putBoolean("front", f).apply(); problem = ""; stage.forgetFrames(); startCamera() }.apply { background = Style.box(Style.firm, dp(22).toFloat()) }
        val openVideo = pill("Open video") { if (avatars.isEmpty()) say("Add an avatar first.", 2000) else if (!coaching) pickClip.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
        fun column(v: View, w: Int, h: Int, name: TextView, gap: Int) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false
            addView(v, LinearLayout.LayoutParams(dp(w), dp(h)).apply { topMargin = dp(gap) }); addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }) }
        val side = (resources.displayMetrics.widthPixels / resources.displayMetrics.density * .28f - 72).coerceIn(12f, 60f)
        val left = column(videosButton, 70, 90, label("Videos", 13f).shadowed().apply { gravity = Gravity.CENTER }, 24); val right = column(avatarButton, 68, 68, avatarName, 38)
        mainRow = FrameLayout(this).apply { clipChildren = false; clipToPadding = false
            addView(left, FrameLayout.LayoutParams(dp(74), -2, Gravity.START).apply { marginStart = dp(side) }); addView(right, FrameLayout.LayoutParams(dp(92), -2, Gravity.END).apply { marginEnd = dp(side - 12) })
            addView(recordButton, FrameLayout.LayoutParams(dp(78), dp(78), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(20) })
            addView(openVideo, FrameLayout.LayoutParams(-2, dp(44), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(112) })
            addView(flip, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { marginStart = dp(100); topMargin = 0 }) }
        quietOnes += listOf(left, right, flip, openVideo)
        // a clip instead of the camera
        stills = LinearLayout(this).apply { background = Style.box(Style.firm, dp(12).toFloat(), -1, dp(2)); setPadding(dp(2), dp(2), dp(2), dp(2)); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
        place = bar("Moment in the video").apply { setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { clip?.stills?.getOrNull(p)?.let(stage::showStill); for (i in 0 until stills.childCount) stills.getChildAt(i).alpha = if (i == p) 1f else .5f }
            override fun onStartTrackingTouch(b: SeekBar) {}; override fun onStopTrackingTouch(b: SeekBar) {} }) }
        clipRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, dp(18), dp(10))
            addView(stills, LinearLayout.LayoutParams(-1, dp(58))); addView(place, LinearLayout.LayoutParams(-1, dp(46)))
            addView(LinearLayout(context).apply { addView(pill("Back to camera") { closeClip() }, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(View(context), dp(10), 1); addView(pill("Save video", true) { clipButton() }, LinearLayout.LayoutParams(0, dp(48), 1f)) }) }
        tabRow = LinearLayout(this).apply { setPadding(dp(8), 0, dp(8), 0) }; quietOnes += tabRow
        dock.addView(mainRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }); dock.addView(clipRow, LinearLayout.LayoutParams(-1, -2)); dock.addView(tabRow, LinearLayout.LayoutParams(-1, dp(62)))
        sheet = Sheet(this, { (stage.height * .5f).toInt().coerceAtLeast(dp(200)) }) { open("") }.apply { visibility = View.GONE; setPadding(dp(12), dp(14), dp(6), dp(8)) }
        sheet.addOnLayoutChangeListener { _, _, t, _, _, _, _, _, _ -> stage.cover = if (opened.isEmpty()) 0 else t }
        cancel = pill("Cancel") { if (clip != null && working) clipButton() }
        page = FrameLayout(this).apply { setBackgroundColor(Style.page); visibility = View.GONE; isClickable = true }
        stage.contentDescription = "Camera picture"; stage.setOnClickListener { if (opened.isNotEmpty()) open("") }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(20, 10, 14)); clipChildren = false
            addView(stage, FrameLayout.LayoutParams(-1, -1)); addView(shade, FrameLayout.LayoutParams(-1, dp(330), Gravity.BOTTOM)); addView(big, FrameLayout.LayoutParams(-1, -1))
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP)); addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)); addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(cancel, FrameLayout.LayoutParams(-2, dp(48), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)); addView(page, FrameLayout.LayoutParams(-1, -1)) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()); val keys = i.getInsets(WindowInsetsCompat.Type.ime()).bottom
            insetTop = b.top; insetBottom = b.bottom; stage.topEdge = b.top
            top.setPadding(dp(16), b.top + dp(6), dp(16), 0); dock.setPadding(b.left, 0, b.right, b.bottom + dp(8)); page.setPadding(b.left, b.top, b.right, b.bottom)
            sheet.layoutParams = (sheet.layoutParams as FrameLayout.LayoutParams).apply { setMargins(dp(8) + b.left, 0, dp(8) + b.right, b.bottom + dp(78)) }
            cancel.layoutParams = (cancel.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = b.bottom + dp(90) }
            sheet.post { sheet.translationY = if (keys > 0) -maxOf(0, keys - b.bottom - dp(70)).toFloat() else 0f } // typing a number keeps its field in sight
            i }
        dock.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ -> stage.floor = b - t }
        drawAvatars()
        return root
    }

    /** Shows what belongs to the moment: camera, countdown, recording, clip or work in progress. */
    private fun paint() {
        val rec = stage.recorder != null; val busy = count > 0 || starting || rec || saving || coaching
        dock.visibility = if (working) View.GONE else View.VISIBLE; shade.visibility = if (rec || count > 0) View.GONE else View.VISIBLE
        cancel.visibility = if (working) View.VISIBLE else View.GONE
        mainRow.visibility = if (clip != null) View.GONE else if (opened.isEmpty()) View.VISIBLE else View.INVISIBLE
        clipRow.visibility = if (clip == null) View.GONE else if (opened.isEmpty()) View.VISIBLE else View.INVISIBLE
        for (v in quietOnes) v.visibility = if (busy) View.INVISIBLE else View.VISIBLE
        recordButton.visibility = if (coaching) View.INVISIBLE else View.VISIBLE
        recordButton.running = rec || count > 0; recordButton.isEnabled = !starting && !saving; recordButton.contentDescription = if (count > 0) "Cancel" else if (rec) "Stop" else "Record"
        tabRow.removeAllViews()
        for ((k, d, name) in listOf(Triple("fit", Icon.FIT, "Fit"), Triple("face", Icon.FACE, "Face"), Triple("light", Icon.LIGHT, "Light"), Triple("timer", Icon.TIMER, "Timer"), Triple("set", Icon.SET, "Settings"))) {
            if (k == "timer" && clip != null) continue
            val on = opened == k; val wait = prefs.getInt("wait", 3)
            val pic = FrameLayout(this).apply { addView(android.widget.ImageView(context).apply { setImageDrawable(Icon(d, dp(28))) }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
                if (k == "timer" && wait > 0) addView(label("$wait", 12f, 700).apply { setTextColor(Style.strong); gravity = Gravity.CENTER; background = Style.box(-1, dp(9).toFloat()); setPadding(dp(5), 0, dp(5), 0) }, FrameLayout.LayoutParams(-2, dp(18), Gravity.BOTTOM or Gravity.END)) }
            tabRow.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isFocusable = true; background = Style.box(if (on) Style.strong else Color.TRANSPARENT, dp(16).toFloat()); isSelected = on
                contentDescription = if (k == "timer") "Timer: ${if (wait == 0) "off" else "$wait seconds"}" else name; asButton()
                addView(pic, LinearLayout.LayoutParams(dp(48), dp(30))); addView(label(name, 13f).apply { if (!on) shadowed(); maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                setOnClickListener { if (k == "timer") { val n = when (wait) { 0 -> 3; 3 -> 10; else -> 0 }; prefs.edit().putInt("wait", n).apply(); say(if (n == 0) "Timer off" else "Recording starts after $n seconds", 1800); paint() } else open(if (on) "" else k) }
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(1); marginEnd = dp(1) })
        }
    }

    private fun open(k: String) {
        if (k == opened) return
        val before = opened; opened = k
        currentFocus?.let { it.clearFocus(); getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        sheet.animate().cancel()
        if (k.isEmpty()) { stage.cover = 0; sheet.visibility = View.GONE; sheet.translationY = 0f }
        else { fill(); sheet.visibility = View.VISIBLE; if (before.isEmpty()) { sheet.translationY = dp(40).toFloat(); sheet.alpha = 0f; sheet.animate().translationY(0f).alpha(1f).setDuration(180).start() } else { sheet.translationY = 0f; sheet.alpha = 1f } }
        paint()
    }
    /** One step back; false when there is nothing left to close. */
    private fun back(): Boolean {
        when { page.visibility == View.VISIBLE -> if (player != null) videosPage() else closePage(); opened.isNotEmpty() -> open(""); working -> clipButton(); clip != null -> closeClip(); count > 0 -> stopCount(); stage.recorder != null -> stop(); else -> return false }
        return true
    }

    private fun bar(name: String) = SeekBar(this).apply {
        contentDescription = name; progressTintList = android.content.res.ColorStateList.valueOf(Style.accent); progressBackgroundTintList = android.content.res.ColorStateList.valueOf(-1); splitTrack = false
        thumb = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(-1); setStroke(dp(6), Style.accent); setSize(dp(25), dp(25)) }; thumbOffset = dp(12); setPadding(dp(14), 0, dp(14), 0) }

    /** Rebuilds the open panel. */
    private fun fill() {
        if (opened.isEmpty() || !::sheet.isInitialized) return
        sheet.removeAllViews(); sheet.background = Style.box(Style.glass, dp(24).toFloat(), Color.argb(45, 255, 255, 255), dp(1)).let { (it as android.graphics.drawable.RippleDrawable).getDrawable(0) }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val scroll = ScrollView(this).apply { addView(body); isVerticalScrollBarEnabled = false }; sheet.scroll = scroll
        fun close() = head.addView(iconButton(Icon.CLOSE, "Close") { open("") }, dp(40), dp(44))
        if (opened == "av") { head.addView(label("Avatars", 18f, 600).shadowed(), LinearLayout.LayoutParams(0, -2, 1f)); close(); avatarGrid(body) }
        else {
            val kinds = panels.getValue(opened); val tab = tabs.getOrPut(opened) { kinds.keys.first() }; val keys = kinds.getValue(tab)
            val names = LinearLayout(this)
            for (t in kinds.keys) names.addView(label(t, 15f, 600).apply { gravity = Gravity.CENTER; setPadding(dp(10), 0, dp(10), 0); isFocusable = true; isSelected = t == tab; if (t == tab) setTextColor(Style.dark) else shadowed(); asButton()
                background = Style.box(if (t == tab) -1 else Color.TRANSPARENT, dp(21).toFloat()); setOnClickListener { tabs[opened] = t; fill() } }, LinearLayout.LayoutParams(-2, dp(42)))
            head.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(names) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (opened != "set") head.addView(iconButton(Icon.RESET, "Reset ${tab.lowercase()}") { for (k in keys) { val s = Settings.find(k); Settings[k] = s.normal; prefs.edit().remove(key(s)).apply() }; fill(); say("Back to normal", 1200) }, dp(40), dp(44))
            close()
            if (opened == "set") options(tab, body)
            for (k in keys) body.addView(sliderRow(Settings.find(k), head, body), LinearLayout.LayoutParams(-1, dp(44)))
        }
        sheet.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }); sheet.addView(scroll, LinearLayout.LayoutParams(-1, -2))
    }

    private fun sliderRow(s: Slider, head: View, body: LinearLayout): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, dp(6), 0) }
        val b = bar(s.name).apply { max = ((s.to - s.from) / s.step).toInt() }
        val n = EditText(this).apply { textSize = 16f; setTextColor(-1); typeface = Style.letters(context, 500); gravity = Gravity.CENTER; setSingleLine(); setSelectAllOnFocus(true); setPadding(0, 0, 0, 0); contentDescription = "${s.name}, exact number"
            background = Style.box(Color.argb(38, 255, 255, 255), dp(10).toFloat(), Color.argb(60, 255, 255, 255), dp(1)); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or (if (s.from < 0) android.text.InputType.TYPE_NUMBER_FLAG_SIGNED else 0) or (if (s.step < 1) android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL else 0) }
        fun put() { val v = Settings[s.key]; b.progress = Math.round((v - s.from) / s.step); n.setText(if (v == Math.round(v).toFloat()) "${Math.round(v)}" else "$v") }
        fun keepIt() = prefs.edit().putFloat(key(s), Settings[s.key]).apply()
        fun fade(on: Boolean) { // while a slider moves, only that slider stays in view
            sheet.background.alpha = if (on) 18 else 255; head.animate().alpha(if (on) .1f else 1f).setDuration(150).start()
            for (i in 0 until body.childCount) { val v = body.getChildAt(i); if (v !== row) v.animate().alpha(if (on) .1f else 1f).setDuration(150).start() }
            row.background = if (on) android.graphics.drawable.GradientDrawable().apply { setColor(Color.argb(160, 24, 16, 20)); cornerRadius = dp(14).toFloat() } else null }
        b.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(x: SeekBar, p: Int, user: Boolean) { if (user) { Settings[s.key] = s.from + p * s.step; put() } }
            override fun onStartTrackingTouch(x: SeekBar) { n.clearFocus(); fade(true) }
            override fun onStopTrackingTouch(x: SeekBar) { fade(false); keepIt() } })
        fun typed() { val v = n.text.toString().replace(',', '.').toFloatOrNull(); if (v != null) { Settings[s.key] = s.from + Math.round((v.coerceIn(s.from, s.to) - s.from) / s.step) * s.step; keepIt() }; put() }
        n.setOnEditorActionListener { _, _, _ -> typed(); n.clearFocus(); getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(n.windowToken, 0); true }
        n.setOnFocusChangeListener { _, on -> if (!on) typed() }
        put(); row.addView(label(s.name, 15f).shadowed().apply { maxLines = 2 }, LinearLayout.LayoutParams(dp(108), -2)); row.addView(b, LinearLayout.LayoutParams(0, -1, 1f)); row.addView(n, LinearLayout.LayoutParams(dp(56), dp(36))); return row
    }

    // ---------- settings ----------
    private fun options(tab: String, body: LinearLayout) {
        fun row(name: String, note: String, end: View?, act: () -> Unit) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52); setPadding(dp(6), dp(4), dp(8), dp(4)); isFocusable = true; background = Style.box(Color.TRANSPARENT, dp(12).toFloat()); setOnClickListener { act() }
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(label(name, 15f).shadowed()); if (note.isNotEmpty()) addView(label(note, 13f, 400).shadowed()) }, LinearLayout.LayoutParams(0, -2, 1f)); if (end != null) addView(end) }.also { body.addView(it) }
        fun toggle(name: String, note: String, on: Boolean, act: () -> Unit) { row(name, note, android.widget.Switch(this).apply { isChecked = on; isClickable = false; isFocusable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            thumbTintList = android.content.res.ColorStateList.valueOf(-1); trackTintList = android.content.res.ColorStateList.valueOf(if (on) Style.accent else Color.LTGRAY) }) { act(); fill() }.contentDescription = "$name, ${if (on) "on" else "off"}" }
        fun choice(name: String, note: String, now: String, act: () -> Unit) { row(name, note, label(now, 15f, 600).shadowed().apply { setTextColor(Color.rgb(255, 182, 141)) }) { act(); fill() } }
        when (tab) {
            "Video" -> {
                choice("Quality", "1080p looks sharper, 720p runs cooler", if (prefs.getBoolean("hd", false)) "1080p" else "720p") { prefs.edit().putBoolean("hd", !prefs.getBoolean("hd", false)).apply(); if (clip == null) { stage.forgetFrames(); startCamera() } }
                val kinds = arrayOf("Camera", "", "Natural"); choice("Sound", "", kinds[prefs.getInt("sound", 2)]) { prefs.edit().putInt("sound", 2 - prefs.getInt("sound", 2)).apply() }
                toggle("Blur if my face is lost", "So nobody sees you by accident", stage.hideLost) { stage.hideLost = !stage.hideLost; prefs.edit().putBoolean("hide", stage.hideLost).apply(); clip?.markStills(stage.hideLost) }
            }
            "Tracking" -> {
                toggle("Learn my face", "Adjusts to you while you use the app", Face.learn) { Face.learn = !Face.learn; prefs.edit().putBoolean("learn", Face.learn).apply() }
                if (clip == null) { row("Set relaxed face", "Look normally at the camera, then tap", null) { relax() }; row("Calibrate step by step", "For expressions that are hard to trigger", null) { coach() } }
                row("Forget what it learned", "", null) { android.app.AlertDialog.Builder(this).setTitle("Start over?").setMessage("This forgets your learned range and your calibration. The app starts learning again straight away.").setNegativeButton("Cancel", null)
                    .setPositiveButton("Forget") { _, _ -> Face.habits.forget(); Face.calm = null; Face.most = emptyMap(); keep(); prefs.edit().remove("habits").apply(); say("Forgotten.", 1500) }.show() }
            }
            "Live" -> toggle("Live voice shapes", "Uses the microphone while you are not recording", prefs.getBoolean("ear", false)) { toggleEar() }
            "More" -> {
                toggle("Show debug info", "Small numbers at the top of the picture", prefs.getBoolean("debug", false)) { prefs.edit().putBoolean("debug", !prefs.getBoolean("debug", false)).apply() }
                row("Copy results", "To paste into a chat when something looks wrong", null) { copy() }
                row("Version ${packageManager.getPackageInfo(packageName, 0).versionName}", "Nothing leaves your phone: this app has no internet access", null) {}
            }
        }
    }

    // ---------- avatar pictures ----------
    private val faces = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    private fun faceFile(id: String) = File(File(filesDir, "avatars").apply { mkdirs() }, "$id.png")
    /** Runs on the file thread: reads the small picture of an avatar or draws it once. */
    private fun preview(id: String, a: Avatar?) {
        if (faces.containsKey(id)) return
        try {
            val f = faceFile(id); val b = (if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path) else null) ?: Portrait.of(a ?: Avatar(headFile(id).readBytes()))?.also { p -> f.outputStream().use { p.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } ?: return
            faces[id] = b; runOnUiThread { drawAvatars() }
        } catch (e: Throwable) { android.util.Log.w("AVATAR", "preview", e) }
    }
    private fun show(on: Boolean) { stage.avatarOn = on; prefs.edit().putBoolean("shown", on).apply(); drawAvatars() }
    private fun use(id: String, a: Avatar?) { active = id; keepList(); readSliders(); stage.setAvatar(a); drawAvatars() }
    private fun switchTo(id: String) {
        say("Changing avatar…", 20_000); show(true)
        files.execute {
            try { val a = Avatar(headFile(id).readBytes()); preview(id, a); runOnUiThread { if (avatars.any { it.id == id }) use(id, a); say("") } }
            catch (e: Throwable) { runOnUiThread { say("This avatar could not be read: ${e.message}", 5000) } }
        }
    }
    /** Runs on the file thread. */
    private fun add(b: ByteArray, name: String) {
        val a = Avatar(b); val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
        headFile(id).writeBytes(b); preview(id, a)
        runOnUiThread {
            // Fit starts fresh, but the light is the same room.
            prefs.edit().apply { for (s in Settings.groups[1].second) putFloat(key(s, id), Settings[s.key]) }.apply()
            avatars += Saved(id, name); show(true); use(id, a); say("$name added.", 1500)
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
                val b = f.readBytes(); val a = Avatar(b); headFile("first").writeBytes(b); preview("first", a); File(filesDir, "head.glb").delete()
                runOnUiThread {
                    prefs.edit().apply { for ((_, g) in Settings.groups) for (s in g) putFloat(key(s, "first"), Settings[s.key]) }.apply()
                    avatars += Saved("first", "Avatar 1"); use("first", a)
                }
            } catch (e: Throwable) { runOnUiThread { say("The saved head could not be read: ${e.message}", 5000) } }
        }
    }
    private fun rename(a: Saved) {
        val box = android.widget.EditText(this).apply { setText(a.name); setSingleLine(); selectAll(); contentDescription = "New name" }
        android.app.AlertDialog.Builder(this).setTitle("Rename avatar").setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Rename") { _, _ -> val n = box.text.toString().replace(Regex("[\\t\\n]"), " ").trim().take(24); if (n.isNotEmpty()) { a.name = n; keepList(); drawAvatars() } }.show()
    }
    private fun remove(a: Saved) {
        android.app.AlertDialog.Builder(this).setTitle("Remove ${a.name}?").setMessage("This deletes its head file and settings from the app. The file you loaded it from stays where it is.").setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                avatars.remove(a); faces.remove(a.id); files.execute { headFile(a.id).delete(); faceFile(a.id).delete() }
                prefs.edit().apply { for ((_, g) in Settings.groups) for (s in g) if (s.key != "flow") remove(key(s, a.id)) }.apply()
                if (a.id != active) { keepList(); drawAvatars(); return@setPositiveButton }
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
        coaching = true; open(""); paint()
        val best = HashMap<String, Float>(); val weak = ArrayList<String>(); var rest = emptyMap<String, Float>()
        var again = false
        fun end(t: String, ms: Long) { taking = false; coaching = false; paint(); say(t, ms) }
        fun step(i: Int) {
            if (i == steps.size) {
                Face.calm = rest; Face.most = best; keep()
                for (k in arrayOf("brows", "eyes", "mouth")) { Settings[k] = 100f; prefs.edit().putFloat(if (active.isEmpty()) "s-$k" else "s-$active-$k", 100f).apply() }; fill()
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
            "Sliders: " + Settings.groups.flatMap { it.second }.joinToString(", ") { "${it.key} ${Settings[it.key]}".removeSuffix(".0") },
            "Learned: " + (if (!Face.learn) "off" else listOf("jawOpen", "lipGap", "lipCorner", "mouthSmileLeft", "mouthFrownLeft", "mouthPucker", "mouthUpperUpLeft", "browInnerUp", "browDownLeft", "eyeBlinkLeft", "eyeWideLeft").mapNotNull { k -> Face.habits.ranges[k]?.let { "$k ${if (k == "lipCorner") "%.3f".format(Locale.US, it[0]) else "${Math.round(it[0] * 100)}-${Math.round(it[1] * 100)}"} (${Math.round(it[2] * 100)}/${Math.round(it[3] * 100)}%)" } }.joinToString(", ").ifEmpty { "nothing yet" }),
            "Calibrated: " + (Face.most.entries.joinToString(", ") { "${it.key} ${Math.round((Face.calm?.get(it.key) ?: 0f) * 100)}-${Math.round(it.value * 100)}" }.ifEmpty { "no" })).joinToString("\n")
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("results", t)); say("Copied. Paste it into the chat.", 1500)
    }
}
