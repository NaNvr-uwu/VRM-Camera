package app.yipsnap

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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.sin

class MainActivity : ComponentActivity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var stage: Stage
    private lateinit var camera: Camera
    private lateinit var zoomBar: ZoomBar
    private lateinit var zoomSign: TextView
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
        if (ok) { if (!editing) startCamera() } else { problem = "The app needs the camera. Allow it in Android settings under Apps."; message.text = problem }
    }
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> ready(ok) }
    private val pickFile = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) { if (contentResolver.getType(uri)?.startsWith("image/") == true) openPhoto(uri) else openClip(uri) } }
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) load(uri) }
    // Which avatar gets the new file is remembered on disk, because Android may close the app while files are being browsed.
    private val pickNew = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> val id = prefs.getString("swap", null); prefs.edit().remove("swap").apply(); if (uri != null && id != null) replace(id, uri) }

    private val pickTextures = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> if (l.isNotEmpty()) takeTextures(l, null) }
    private val pickTexture = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> val to = wanted; wanted = null; if (uri != null && to != null) takeTextures(listOf(uri), to) }
    private val pickSkin = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> val to = prefs.getString("skinfor", null)?.split("\t"); prefs.edit().remove("skinfor").apply(); if (uri != null && to != null && to.size == 2) loadSkin(to[0], to[1], uri) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("app", MODE_PRIVATE)
        readList(); moveRoomLight(); readSliders()
        if (prefs.getInt("sound", 2) == 1) prefs.edit().remove("sound").apply() // that choice was too quiet and is gone
        Face.calm = scores("calm"); Face.most = scores("most") ?: emptyMap()
        Face.learn = prefs.getBoolean("learn", true); prefs.getString("habits", null)?.let { Face.habits.read(it) }
        demo = intent.getBooleanExtra("demo", false); auto = demo || intent.getBooleanExtra("auto", false)
        if (intent.hasExtra("wait")) prefs.edit().putInt("wait", intent.getIntExtra("wait", 3)).apply()
        if (intent.hasExtra("ear")) prefs.edit().putBoolean("ear", intent.getBooleanExtra("ear", false)).apply()
        if (intent.hasExtra("hd")) prefs.edit().putBoolean("hd", intent.getBooleanExtra("hd", false)).apply()
        mode = prefs.getInt("mode", 0)
        stage = Stage(this) { camera.giveBack(it) }
        camera = Camera(this, this, ::arrived, ::zoomed) { t -> runOnUiThread { problem = t; message.text = t } }
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(Color.TRANSPARENT), androidx.activity.SystemBarStyle.dark(Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        stage.hideLost = prefs.getBoolean("hide", true); stage.avatarOn = prefs.getBoolean("shown", true)
        setContentView(screen()); paint(); showGallery()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { if (!back()) moveTaskToBack(true) } })
        loadSaved()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera() else ask.launch(Manifest.permission.CAMERA)
        ViewCompat.setAccessibilityLiveRegion(message, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        tick()
        if (intent.getBooleanExtra("tour", false)) for ((i, k) in listOf("fit", "face", "set", "av", "", "play").withIndex()) main.postDelayed({ if (k == "play") { films.firstOrNull { !it.picture }?.let(::play); return@postDelayed }; open(k); if (k == "face") { tabs[k] = "Mouth"; fill() }; if (k.isEmpty()) galleryPage() }, 14_000L + i * 9_000) // for the automatic test
        intent.getIntExtra("record", 0).let { n -> if (n > 0) main.postDelayed({ wantRecording(); main.postDelayed({ stop() }, (n + prefs.getInt("wait", 3)) * 1000L) }, 8000) }
        intent.getIntExtra("heat", 0).let { n -> if (n > 0) main.postDelayed({ heatTest(n) }, 8000) } // for the automatic test
        rounds = intent.getIntExtra("rounds", 0); if (rounds > 0) main.postDelayed(::nextRound, 8000)
        if (intent.getBooleanExtra("twin", false)) main.postDelayed({ files.execute { // for the automatic test
            add(File(getExternalFilesDir(null), "head.glb").readBytes(), "Second"); runOnUiThread { Settings["size"] = 140f; prefs.edit().putFloat("s-$active-size", 140f).apply(); readSliders() } } }, 5000)
        if (intent.getBooleanExtra("swap", false)) main.postDelayed({ files.execute { swapFile(active, File(getExternalFilesDir(null), "head.glb").readBytes()) } }, 6000)
        testTextures = intent.getBooleanExtra("import", false)
        if (testTextures) main.postDelayed({ bring(Uri.fromFile(File(getExternalFilesDir(null), "Test_avatar." + (if (File(getExternalFilesDir(null), "Test_avatar.vrm").exists()) "vrm" else "fbx"))), null) }, 6000)
        if (intent.getBooleanExtra("skin", false)) main.postDelayed({ val id = active; files.execute { newSkin(id, "", File(getExternalFilesDir(null), "skin.png").readBytes(), "Sky body") } }, 6000)
        if (intent.getBooleanExtra("clip", false)) main.postDelayed({ openClip(Uri.fromFile(File(getExternalFilesDir(null), "clip.mp4"))) }, 5000)
        if (intent.getBooleanExtra("photo", false)) main.postDelayed({ openPhoto(Uri.fromFile(File(getExternalFilesDir(null), "photo.jpg"))) }, 5000)
        Recorder.testNoEnd = intent.getBooleanExtra("noend", false) // for the automatic test
    }
    override fun onResume() { super.onResume(); stage.onResume(); seenNow = true; listen() }
    override fun onPause() { prefs.edit().putString("habits", Face.habits.write()).apply(); if (count > 0) stopCount(); if (stage.recorder != null) stop(); heat?.finish("stopped, the app was left"); hideAim(); camera.letGo(); seenNow = false; deaf(); player?.pause(); stage.onPause(); super.onPause() }
    override fun onDestroy() { main.removeCallbacksAndMessages(null); camera.close(); files.shutdown(); clip?.cancel = true; photo?.cancel = true; clips.execute { photos.close() }; clips.shutdown(); thumbs.shutdown(); super.onDestroy() }

    /** Called by the tracker for every picture. */
    private fun arrived(f: Frame) {
        if (demo && f.head == null) { // moves the head by itself, for testing without a face
            val t = SystemClock.elapsedRealtime() / 1000f
            f.head = M4.move(M4.mul(M4.rotY(.3f * sin(t)), M4.rotZ(.12f * sin(t * 1.3f))), 0f, -3f, -60f)
            f.raw = mapOf("jawOpen" to .35f + .3f * sin(t * 3), "mouthSmileLeft" to .6f, "mouthSmileRight" to .6f)
        }
        newest = f.taken; newestFront = f.mirror
        val r = f.raw
        if (r != null && f.head != null && f.mirror && !demo && Face.learn) Face.habits.watch(r, f.head!!) // the front camera shows the owner
        if (r != null && f.head != null) { latest = r; if (taking) synchronized(takes) { takes += r } }
        stage.put(f)
    }

    // ---------- screen ----------
    private lateinit var notes: LinearLayout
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
    private lateinit var pauseButtons: PauseButtons
    private lateinit var galleryButton: VideosButton
    private lateinit var modes: LinearLayout
    private lateinit var flip: android.widget.ImageView
    private lateinit var tools: android.widget.ImageView
    private lateinit var ring: FocusRing
    private lateinit var flash: View
    private lateinit var saveButton: TextView
    private lateinit var avatarButton: AvatarButton
    private lateinit var avatarName: TextView
    private lateinit var fileAvatar: AvatarButton // the same two again, for an open file
    private lateinit var fileAvatarName: TextView
    private lateinit var cancel: TextView
    private lateinit var waiting: FrameLayout
    private lateinit var circle: ProgressRing
    private lateinit var dashes: LinearLayout
    private lateinit var percent: TextView
    private lateinit var doing: TextView
    private lateinit var rest: TextView
    private lateinit var place: SeekBar
    private lateinit var stills: LinearLayout
    private val quietOnes = ArrayList<View>() // everything that steps aside while recording
    private val awayOnes = ArrayList<View>() // and what also stays away while the recording is paused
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
        "light" to linkedMapOf("Room" to listOf("room", "match"), "Colour" to listOf("bright", "warm", "colour"), "Shading" to listOf("shade", "side"), "Edges" to listOf("shadow", "soft")),
        "style" to linkedMapOf("Looks" to emptyList(), "Accessories" to emptyList(), "Skins" to emptyList(), "Shape" to emptyList()),
        "cam" to linkedMapOf("Look" to listOf("ev", "contrast", "saturation", "white"), "Focus" to emptyList()),
        "set" to linkedMapOf("Video" to emptyList(), "Tracking" to emptyList(), "Live" to listOf("flow"), "More" to emptyList()))
    private val tabs = HashMap<String, String>()
    private var opened = ""

    private fun screen(): View {
        message = label("", 15f, 600).apply { gravity = Gravity.CENTER; setPadding(dp(16), dp(8), dp(16), dp(8)); background = Style.box(Style.firm, dp(20).toFloat()); visibility = View.GONE }
        metrics = label("", 12f).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER; alpha = .9f; visibility = View.GONE }.shadowed()
        clock = label("", 16f, 600).apply { setPadding(dp(14), dp(6), dp(14), dp(6)); background = Style.box(Style.firm, dp(20).toFloat()); visibility = View.GONE }
        notes = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(16), dp(6), dp(16), 0)
            for (v in arrayOf(metrics, clock, message)) addView(v, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(8) }) }
        big = label("", 130f, 700).shadowed().apply { gravity = Gravity.CENTER }
        shade = View(this).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, Color.argb(150, 20, 10, 14), Color.argb(215, 20, 10, 14))) }
        dock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // gallery, record, avatar, and the switch for what the round button does
        recordButton = RecordButton(this).apply { setOnClickListener { if (count > 0) stopCount() else if (!starting && stage.recorder == null && !snapping && current == null) when (mode) { 0 -> wantRecording(); 1 -> wantPicture(); else -> wantFile() } } }
        pauseButtons = PauseButtons(this, Style.letters(this, 600), { if (paused) wantMore() else pause() }) { stop() }
        galleryButton = VideosButton(this).apply { contentDescription = "Your gallery"; setOnClickListener { galleryPage(); refreshPage() } }
        fun chooser() = AvatarButton(this, true).apply { icon = Icon(Icon.PLUS, 0); setOnClickListener { val to = if (avatars.isEmpty()) "add" else "av"; open(if (opened == to) "" else to) } }
        fun nameBelow() = label("", 13f).shadowed().apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        avatarButton = chooser(); avatarName = nameBelow(); fileAvatar = chooser(); fileAvatarName = nameBelow()
        flip = iconButton(Icon.FLIP, "Switch camera") { val f = !camera.front; prefs.edit().putBoolean("front", f).apply(); problem = ""; stage.forgetFrames(); startCamera() }.apply { background = Style.box(Style.firm, dp(22).toFloat()) }
        tools = iconButton(Icon.TOOLS, "Camera tools") { open("cam") }.apply { background = Style.box(Style.firm, dp(22).toFloat()) }
        modes = LinearLayout(this).apply { background = Style.box(Style.firm, dp(22).toFloat()); setPadding(dp(3), dp(3), dp(3), dp(3))
            for ((i, t) in listOf("Video", "Picture", "File").withIndex()) addView(label(t, 15f, 600).apply { gravity = Gravity.CENTER; maxLines = 1; isFocusable = true; asButton(); setOnClickListener { choose(i) } }, LinearLayout.LayoutParams(0, -1, 1f)) }
        fun column(v: View, w: Int, h: Int, name: TextView, gap: Int) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false
            addView(v, LinearLayout.LayoutParams(dp(w), dp(h)).apply { topMargin = dp(gap) }); addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }) }
        val wide = resources.displayMetrics.widthPixels / resources.displayMetrics.density; val side = (wide * .28f - 80).coerceIn(4f, 52f)
        val left = column(galleryButton, 70, 90, label("Gallery", 13f).shadowed().apply { gravity = Gravity.CENTER }, 31); val right = column(avatarButton, 68, 68, avatarName, 44)
        mainRow = FrameLayout(this).apply { clipChildren = false; clipToPadding = false
            addView(left, FrameLayout.LayoutParams(dp(74), -2, Gravity.START).apply { marginStart = dp(side) }); addView(right, FrameLayout.LayoutParams(dp(92), -2, Gravity.END).apply { marginEnd = dp((side - 12).coerceAtLeast(0f)) })
            addView(recordButton, FrameLayout.LayoutParams(dp(78), dp(78), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(44) })
            // As wide as fits between the avatar button and its mirror image.
            addView(pauseButtons, FrameLayout.LayoutParams(dp((wide - 2 * ((side - 12).coerceAtLeast(0f) + 80) - 8).coerceAtMost(176f)), dp(72), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(47) })
            addView(modes, FrameLayout.LayoutParams(dp(240), dp(44), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(153) })
            addView(flip, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { marginStart = dp((wide * .086f).coerceIn(25f, 33f) + 22) })
            addView(tools, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { marginEnd = dp((wide * .086f).coerceIn(25f, 33f) + 22) }) }
        quietOnes += listOf(left, right, flip, tools, modes); awayOnes += listOf(left, modes)
        // a clip instead of the camera
        stills = LinearLayout(this).apply { background = Style.box(Style.firm, dp(12).toFloat(), -1, dp(2)); setPadding(dp(2), dp(2), dp(2), dp(2)); clipToOutline = true; outlineProvider = Style.round(dp(13).toFloat()) }
        place = bar("Moment in the video").apply { setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { clip?.stills?.getOrNull(p)?.let(stage::showStill); for (i in 0 until stills.childCount) stills.getChildAt(i).alpha = if (i == p) 1f else .5f }
            override fun onStartTrackingTouch(b: SeekBar) {}; override fun onStopTrackingTouch(b: SeekBar) {} }) }
        clipRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, dp(18), dp(10))
            addView(LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(stills, LinearLayout.LayoutParams(-1, dp(58))); addView(place, LinearLayout.LayoutParams(-1, dp(46))) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(column(fileAvatar, 68, 68, fileAvatarName, 0), LinearLayout.LayoutParams(dp(76), -2).apply { marginStart = dp(12) }) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            addView(LinearLayout(context).apply { addView(pill("Back to camera") { leaveClip() }, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(View(context), dp(10), 1); saveButton = pill("Save video", true) { clipButton() }; addView(saveButton, LinearLayout.LayoutParams(0, dp(48), 1f)) }) }
        tabRow = LinearLayout(this).apply { setPadding(dp(8), 0, dp(8), 0) }; quietOnes += tabRow
        dock.addView(mainRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }); dock.addView(clipRow, LinearLayout.LayoutParams(-1, -2)); dock.addView(tabRow, LinearLayout.LayoutParams(-1, dp(62)))
        sheet = Sheet(this, { minOf(dp(250), maxOf(stage.height / 2, dp(200))) }) { open("") }.apply { visibility = View.GONE; setPadding(dp(12), dp(14), dp(6), dp(8)) }
        sheet.addOnLayoutChangeListener { _, _, t, _, _, _, _, _, _ -> stage.cover = if (opened.isEmpty()) 0 else t }
        // the wait while a file is opened or saved
        cancel = pill("Cancel") { if (bringing != null) stopBringing() else if (editing && working) clipButton() }
        circle = ProgressRing(this); percent = label("", 44f, 700); doing = label("", 21f, 600); rest = label("", 16f, 400).apply { alpha = .8f }
        dashes = LinearLayout(this).apply { gravity = Gravity.CENTER; for (i in 0..1) addView(View(context), LinearLayout.LayoutParams(dp(34), dp(5)).apply { marginStart = dp(4); marginEnd = dp(4) }) }
        waiting = FrameLayout(this).apply { setBackgroundColor(Style.page); visibility = View.GONE; isClickable = true
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                addView(circle, LinearLayout.LayoutParams(dp(216), dp(216)).apply { bottomMargin = dp(28) }); addView(dashes, LinearLayout.LayoutParams(-1, dp(5)).apply { bottomMargin = dp(12) })
                for (v in arrayOf(percent, doing, rest)) addView(v.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }) }, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { bottomMargin = dp(50) })
            addView(cancel, FrameLayout.LayoutParams(dp(130), dp(50), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(40) }) }
        flash = View(this).apply { setBackgroundColor(-1); alpha = 0f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        page = FrameLayout(this).apply { setBackgroundColor(Style.page); visibility = View.GONE; isClickable = true }
        stage.contentDescription = "Camera picture"
        ring = FocusRing(this, { ev -> Settings["ev"] = ev; prefs.edit().putFloat("s-ev", ev).apply(); camera.expose(); zoomBar.wake() }) { camera.letGo() }
        zoomBar = ZoomBar(this, camera) { on ->
            if (on && !ring.locked) { if (ring.visibility == View.VISIBLE) { ring.hide(); camera.letGo() } } else ring.veil(on) }.apply { away = { showZoom() } }
        zoomSign = label("", 16f, 600).apply { gravity = Gravity.CENTER; minWidth = dp(64); setPadding(dp(14), 0, dp(14), 0); background = Style.box(Style.firm, dp(22).toFloat()); visibility = View.GONE; asButton(); setOnClickListener { camera.zoomTo(1f); showZoom() } }
        var x = -1f; var y = -1f; var apart = 0f; var zoom0 = 1f; var two = false
        fun span(e: android.view.MotionEvent) = kotlin.math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
        stage.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { x = e.x; y = e.y; two = false }
                // A second finger zooms: the first one no longer counts as a tap or a hold.
                android.view.MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2 && zooming()) {
                    if (!two) { two = true; val c = android.view.MotionEvent.obtain(e); c.action = android.view.MotionEvent.ACTION_CANCEL; v.onTouchEvent(c); c.recycle() }
                    apart = span(e); zoom0 = camera.zoom
                    if (!ring.locked) { if (ring.visibility == View.VISIBLE) { ring.hide(); camera.letGo() }; zoomBar.hide() }
                } else apart = 0f
                android.view.MotionEvent.ACTION_MOVE -> if (two && apart > 0 && e.pointerCount == 2) { val z = zoom0 * span(e) / apart; camera.zoomTo(if (z in .96f..1.04f) 1f else z); showZoom() }
                android.view.MotionEvent.ACTION_POINTER_UP -> apart = 0f
            }
            two }
        stage.setOnClickListener { if (opened.isNotEmpty()) open("") else aim(x, y, false) }
        stage.setOnLongClickListener { if (opened.isEmpty()) aim(x, y, true); true }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(20, 10, 14)); clipChildren = false
            addView(stage, FrameLayout.LayoutParams(-1, -1)); addView(shade, FrameLayout.LayoutParams(-1, dp(330), Gravity.BOTTOM)); addView(big, FrameLayout.LayoutParams(-1, -1)); addView(ring, FrameLayout.LayoutParams(-1, -1)); addView(zoomBar, FrameLayout.LayoutParams(minOf(dp(304), resources.displayMetrics.widthPixels - dp(28)), dp(62), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)); addView(zoomSign, FrameLayout.LayoutParams(-2, dp(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL)); addView(flash, FrameLayout.LayoutParams(-1, -1))
            addView(notes, FrameLayout.LayoutParams(-1, -2, Gravity.TOP)); addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)); addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(waiting, FrameLayout.LayoutParams(-1, -1)); addView(page, FrameLayout.LayoutParams(-1, -1)) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()); val keys = i.getInsets(WindowInsetsCompat.Type.ime()).bottom
            insetTop = b.top; insetBottom = b.bottom; stage.topEdge = b.top; zoomSign.translationY = (b.top + dp(56)).toFloat()
            notes.setPadding(dp(16), b.top + dp(6), dp(16), 0); dock.setPadding(b.left, 0, b.right, b.bottom + dp(8)); page.setPadding(b.left, b.top, b.right, b.bottom); waiting.setPadding(b.left + dp(16), b.top, b.right + dp(16), b.bottom)
            sheet.layoutParams = (sheet.layoutParams as FrameLayout.LayoutParams).apply { setMargins(dp(8) + b.left, 0, dp(8) + b.right, b.bottom + dp(78)) }
            sheet.post { sheet.translationY = if (keys > 0) -maxOf(0, keys - b.bottom - dp(70)).toFloat() else 0f } // typing a number keeps its field in sight
            i }
        dock.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ -> stage.floor = b - t; zoomBar.translationY = (t - b - dp(6)).toFloat(); ring.below = b - t + dp(74) }
        drawAvatars()
        return root
    }

    /** Shows what belongs to the moment: camera, countdown, recording, clip or work in progress. */
    private fun paint() {
        val rec = stage.recorder != null; val still = paused; val busy = count > 0 || starting || rec && !still || saving || coaching
        dock.visibility = if (working) View.GONE else View.VISIBLE; shade.visibility = if (rec && !still || count > 0) View.GONE else View.VISIBLE
        waiting.visibility = if (working) View.VISIBLE else View.GONE; circle.turning = working && circle.part < 0
        mainRow.visibility = if (editing) View.GONE else if (opened.isEmpty()) View.VISIBLE else View.INVISIBLE
        clipRow.visibility = if (!editing) View.GONE else if (opened.isEmpty()) View.VISIBLE else View.INVISIBLE
        for (v in quietOnes) v.visibility = if (busy || still && v in awayOnes) View.INVISIBLE else View.VISIBLE
        for (v in arrayOf(flip, tools)) { v.isEnabled = mode < 2; v.imageAlpha = if (mode < 2) 255 else 82 } // no camera is used to open a file, but nothing moves
        if (!aiming()) dropAim() else if (camera.locked && ring.visibility != View.VISIBLE) { ring.again(); zoomBar.show(true) }
        camera.recording = rec && !still || starting; showZoom()
        for (i in 0 until modes.childCount) (modes.getChildAt(i) as TextView).apply { isSelected = i == mode; setTextColor(if (i == mode) Style.dark else Color.argb(224, 255, 255, 255)); background = Style.box(if (i == mode) Style.accent else Color.TRANSPARENT, dp(19).toFloat()) }
        for (v in arrayOf(stills, place)) v.visibility = if (photo != null) View.GONE else View.VISIBLE
        saveButton.text = if (photo != null) "Save picture" else "Save video"
        // While a video is made, the round button is two: Pause and Stop, then Resume and Save.
        val two = current != null && rec && count == 0 && !starting
        pauseButtons.visibility = if (two) View.VISIBLE else View.INVISIBLE; pauseButtons.paused = still
        recordButton.visibility = if (coaching || two) View.INVISIBLE else View.VISIBLE
        recordButton.mode = mode; recordButton.running = rec || count > 0; recordButton.isEnabled = !starting && !saving && !snapping; recordButton.contentDescription = if (count > 0) "Cancel" else if (rec) "Stop" else listOf("Record", "Take a picture", "Open a file")[mode]
        tabRow.removeAllViews()
        for ((k, d, name) in listOf(Triple("fit", Icon.FIT, "Fit"), Triple("face", Icon.FACE, "Face"), Triple("light", Icon.LIGHT, "Light"), Triple("style", Icon.STYLE, "Style"), Triple("timer", Icon.TIMER, "Timer"), Triple("set", Icon.SET, "Settings"))) {
            val on = opened == k; val wait = prefs.getInt("wait", 3)
            val pic = FrameLayout(this).apply { addView(android.widget.ImageView(context).apply { setImageDrawable(Icon(d, dp(28))) }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
                if (k == "timer" && wait > 0) addView(label("$wait", 12f, 700).apply { setTextColor(Style.strong); gravity = Gravity.CENTER; background = Style.box(-1, dp(9).toFloat()); setPadding(dp(5), 0, dp(5), 0) }, FrameLayout.LayoutParams(-2, dp(18), Gravity.BOTTOM or Gravity.END)) }
            tabRow.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isFocusable = true; background = Style.box(if (on) Style.strong else Color.TRANSPARENT, dp(16).toFloat()); isSelected = on
                contentDescription = if (k == "timer") "Timer: ${if (wait == 0) "off" else "$wait seconds"}" else name; asButton()
                addView(pic, LinearLayout.LayoutParams(dp(48), dp(30))); addView(label(name, 13f).apply { gravity = Gravity.CENTER; if (!on) shadowed(); maxLines = 1; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
                setOnClickListener { if (k == "timer") { val n = when (wait) { 0 -> 3; 3 -> 10; else -> 0 }; prefs.edit().putInt("wait", n).apply(); say(if (n == 0) "Timer off" else if (editing || mode == 2) "Timer: $n seconds, for the camera" else if (mode == 1) "The picture is taken after $n seconds" else if (paused) "Recording goes on after $n seconds" else "Recording starts after $n seconds", 1800); paint() } else open(if (on) "" else k) }
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(1); marginEnd = dp(1) })
        }
    }

    // Tapping the picture focuses there; holding also locks. Not while a panel, a file or a countdown is on the screen.
    private fun aiming() = opened.isEmpty() && !editing && mode < 2 && count == 0 && !coaching
    private fun hideAim() { ring.hide(); zoomBar.hide() }
    /** Two fingers zoom; that works during a countdown too. */
    private fun zooming() = opened.isEmpty() && !editing && mode < 2 && !coaching && !snapping
    /** The small sign with the zoom, shown while the slider is not. */
    private fun showZoom() { zoomBar.refresh(); val t = ZoomBar.name(camera.zoom); zoomSign.text = t; zoomSign.contentDescription = "Zoom $t, tap for 1x"; zoomSign.visibility = if (t != "1x" && zooming() && zoomBar.visibility != View.VISIBLE) View.VISIBLE else View.GONE }
    /** The camera has started, or its lens is about to change, which also ends a lock. */
    private fun zoomed(change: Boolean) { if (change) fresh = SystemClock.elapsedRealtimeNanos(); if (change && ring.locked) { ring.hide(); if (zoomBar.visibility == View.VISIBLE) zoomBar.show(false) }; showZoom() }
    private fun dropAim() {
        zoomBar.hide()
        if (ring.visibility != View.VISIBLE) return
        ring.hide(); if (camera.locked) return
        // A picture with the timer should still get the focus that was tapped before.
        if (count > 0) main.postDelayed({ if (!camera.locked && ring.visibility != View.VISIBLE) camera.letGo() }, (count + 3) * 1000L) else camera.letGo()
    }
    private fun aim(x: Float, y: Float, lock: Boolean) {
        if (!aiming() || snapping) return
        val at = stage.under(x, y) ?: return; val was = camera.locked
        ring.show(x, y, lock); zoomBar.show(lock); showZoom(); if (lock) stage.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        camera.aim(at, lock) { if (!camera.auto) keepSlider("distance") }
        if (lock) say("Focus and exposure locked", 1800) else if (was) say("Lock released", 1500)
    }
    private fun keepSlider(k: String) = prefs.edit().putFloat(key(Settings.find(k)), Settings[k]).apply()
    /** Some sliders have to be passed on to the camera. */
    private fun passOn(k: String) { if (k == "ev") camera.expose() else if (k == "distance") camera.hold() }

    private fun open(k: String) {
        if (k == opened) return
        val before = opened; opened = k; choosing = false; sheet.scroll = null
        currentFocus?.let { it.clearFocus(); getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        sheet.animate().cancel()
        if (k.isEmpty()) { stage.cover = 0; sheet.visibility = View.GONE; sheet.translationY = 0f }
        else { fill(); sheet.visibility = View.VISIBLE; if (before.isEmpty()) { sheet.translationY = dp(40).toFloat(); sheet.alpha = 0f; sheet.animate().translationY(0f).alpha(1f).setDuration(180).start() } else { sheet.translationY = 0f; sheet.alpha = 1f } }
        paint()
    }
    /** One step back; false when there is nothing left to close. */
    private fun back(): Boolean {
        when { page.visibility == View.VISIBLE -> if (viewing) galleryPage() else if (picked != null) endMulti() else closePage(); choosing -> { choosing = false; fill() }; opened.isNotEmpty() -> open(""); heat != null -> heat?.finish("stopped by hand"); bringing != null -> stopBringing(); working -> clipButton(); editing -> leaveClip(); count > 0 -> stopCount(); stage.recorder != null -> stop(); else -> return false }
        return true
    }

    private fun bar(name: String) = SeekBar(this).apply {
        contentDescription = name; progressTintList = android.content.res.ColorStateList.valueOf(Style.accent); progressBackgroundTintList = android.content.res.ColorStateList.valueOf(-1); splitTrack = false
        thumb = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(-1); setStroke(dp(6), Style.accent); setSize(dp(25), dp(25)) }; thumbOffset = dp(12); setPadding(dp(14), 0, dp(14), 0) }

    private var rebuilding = false
    /** Rebuilds the open panel. */
    private fun fill() {
        if (opened.isEmpty() || !::sheet.isInitialized) return
        rebuilding = true; sheet.removeAllViews(); rebuilding = false; sheet.background = Style.box(Style.glass, dp(24).toFloat(), Color.argb(45, 255, 255, 255), dp(1)).let { (it as android.graphics.drawable.RippleDrawable).getDrawable(0) }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val place = opened + (tabs[opened] ?: panels[opened]?.keys?.first() ?: "") + (if (choosing) " pieces" else ""); val scroll = Roll(this, place, sheet.scroll?.spotFor(place) ?: 0).apply { addView(body) }; sheet.scroll = scroll; sheet.faint = false
        var foot = "" // stays below the list, however far it is scrolled
        fun close() = head.addView(iconButton(Icon.CLOSE, "Close") { open("") }, dp(40), dp(44))
        if (opened == "av") { head.addView(label("Avatars", 18f, 600).shadowed(), LinearLayout.LayoutParams(0, -2, 1f)); close(); avatarGrid(body); foot = "Hold an avatar to replace, copy, rename or remove" }
        else if (opened == "add") { if (avatars.isNotEmpty()) head.addView(iconButton(Icon.BACK, "Back to avatars") { open("av") }, dp(40), dp(44)); head.addView(label("Add an avatar", 18f, 600).shadowed().apply { setPadding(dp(6), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f)); close()
            fun line(vararg t: String) = body.addView(label("", 15f).shadowed().apply { setPadding(dp(6), dp(2), dp(6), dp(8)); text = android.text.SpannableStringBuilder().also { b -> t.forEachIndexed { i, x -> val from = b.length; b.append(x); if (i % 2 == 1) b.setSpan(android.text.style.ForegroundColorSpan(Color.rgb(255, 182, 141)), from, b.length, 0) } } })
            line("Choose an ", "FBX", " file (VRChat avatars) or a ", "VRM", " file (VTuber avatars)."); line("It needs ", "face tracking blendshapes", ", otherwise its face cannot move.")
            body.addView(pill("Choose file", true) { browse { pick.launch(arrayOf("*/*")) } }, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(dp(4), dp(2), dp(4), dp(6)) }) }
        else if (choosing) { val shape = tabs["style"] == "Shape"; head.addView(iconButton(Icon.BACK, if (shape) "Back to shape" else "Back to accessories") { choosing = false; fill() }, dp(40), dp(44)); head.addView(label("${if (shape) "Shapes" else "Pieces"} of ${activeName()}", 18f, 600).shadowed().apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(6), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f)); close(); options(if (shape) "Shapes" else "Pieces", body); foot = if (shape) "Face tracking and speech shapes are left out." else "Pieces not chosen stay as they are." }
        else {
            val kinds = panels.getValue(opened); val tab = tabs.getOrPut(opened) { kinds.keys.first() }; val keys = kinds.getValue(tab)
            val names = LinearLayout(this)
            for (t in kinds.keys) names.addView(label(t, if (opened == "style") 14f else 15f, 600).apply { gravity = Gravity.CENTER; val side = dp(if (opened == "style") 7 else 10); setPadding(side, 0, side, 0); isFocusable = true; isSelected = t == tab; if (t == tab) setTextColor(Style.dark) else shadowed(); asButton()
                background = Style.box(if (t == tab) -1 else Color.TRANSPARENT, dp(21).toFloat()); setOnClickListener { currentFocus?.clearFocus(); tabs[opened] = t; fill() } }, LinearLayout.LayoutParams(-2, dp(42)))
            head.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(names); post { names.getChildAt(kinds.keys.indexOf(tab))?.let { scrollTo(maxOf(0, it.right - width), 0) } } }, LinearLayout.LayoutParams(0, -2, 1f)) // on a narrow phone the open tab stays in view
            if (opened != "set" && keys.isNotEmpty()) head.addView(iconButton(Icon.RESET, "Reset ${tab.lowercase()}") { for (k in keys) { val s = Settings.find(k); Settings[k] = s.normal; keep(s); passOn(k) }; fill(); say("Back to normal", 1200) }, dp(40), dp(44))
            if (tab == "Shape" && this.head != null && stage.avatarOn) head.addView(iconButton(Icon.RESET, "Reset shape") { currentFocus?.clearFocus(); put(worn().copy(shapes = emptyMap())); fill(); say("Back to normal", 1200) }, dp(40), dp(44))
            close()
            if (opened == "cam") foot = if (tab == "Look") "For the whole picture, you and the avatar" else "For the camera. The avatar always stays sharp."
            if (opened == "set" || opened == "cam" || opened == "style") options(tab, body)
            for (k in keys) if (k == "room") body.addView(roomRow()) else body.addView(sliderRow(Settings.find(k), body), LinearLayout.LayoutParams(-1, dp(44)))
            avatars.find { it.id == active }?.let { a -> if (opened != "set" && opened != "cam") foot = if (tab == "Looks") "Hold a look to rename or remove it." else if (trial != null) "Only for this ${fileKind()}" else if (tab == "Skins" && closet().skins.isNotEmpty()) "Hold a skin to rename or remove it." else "Saved for ${a.name}" }
        }
        sheet.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) }); sheet.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (foot.isNotEmpty()) sheet.addView(label(foot, 13f, 400).shadowed().apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(dp(6), dp(3), dp(6), 0) }, LinearLayout.LayoutParams(-1, -2))
    }

    /** Three buttons that choose how the avatar takes on the light of the room, with a line on what the chosen one does. */
    private fun roomRow(): View {
        val s = Settings.find("room"); val on = Math.round(Settings[s.key])
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(4))
            addView(label(s.name, 15f).shadowed()); addView(label(arrayOf("The avatar's own colours", "One colour and brightness for the whole head", "Each side takes on the light it gets")[on], 13f, 400).shadowed())
            addView(LinearLayout(context).apply { setPadding(dp(3), dp(3), dp(3), dp(3)); background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.argb(38, 255, 255, 255)); cornerRadius = dp(22).toFloat() }
                for ((i, t) in listOf("Off", "Simple", "Dynamic").withIndex()) addView(label(t, 15f, 600).apply { gravity = Gravity.CENTER; maxLines = 1; isFocusable = true; isSelected = i == on; contentDescription = "${s.name}: $t"; asButton()
                    if (i == on) setTextColor(Style.dark) else shadowed(); background = Style.box(if (i == on) Style.accent else Color.TRANSPARENT, dp(19).toFloat())
                    setOnClickListener { currentFocus?.clearFocus(); Settings[s.key] = i.toFloat(); keep(s); fill() } }, LinearLayout.LayoutParams(0, -1, 1f)) }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) }) }
    }
    /** Up to 0.22 there was a switch for dynamic lighting, and "Match room" at 0 meant no room light. Runs once. */
    private fun moveRoomLight() {
        if (prefs.getBoolean("room-light", false)) return
        val room = Settings.find("room"); val match = Settings.find("match")
        prefs.edit().apply {
            for (id in avatars.map { it.id } + "") {
                val dynamic = key(room, id).removeSuffix("room") + "dynamic"
                if (prefs.getFloat(key(match, id), match.normal) < .5f) { putFloat(key(room, id), 0f); putFloat(key(match, id), match.normal) } else if (prefs.getFloat(dynamic, 0f) > .5f) putFloat(key(room, id), 2f)
                remove(dynamic)
            }
            putBoolean("room-light", true)
        }.apply()
    }

    /** `read`, `write` and `done` say where the value lives: normally in the settings, for a shape in what the avatar has on. */
    private fun sliderRow(s: Slider, body: LinearLayout, read: () -> Float = { Settings[s.key] }, write: (Float) -> Unit = { Settings[s.key] = it; passOn(s.key) }, done: () -> Unit = { keep(s) }): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), 0, dp(6), 0) }
        val b = bar(s.name).apply { max = ((s.to - s.from) / s.step).toInt() }
        val n = EditText(this).apply { textSize = 16f; setTextColor(-1); typeface = Style.letters(context, 500); gravity = Gravity.CENTER; setSingleLine(); setSelectAllOnFocus(true); setPadding(0, 0, 0, 0); contentDescription = "${s.name}, exact number"
            background = Style.box(Color.argb(38, 255, 255, 255), dp(10).toFloat(), Color.argb(60, 255, 255, 255), dp(1)); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or (if (s.from < 0) android.text.InputType.TYPE_NUMBER_FLAG_SIGNED else 0) or (if (s.step < 1) android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL else 0) }
        fun put() { val v = read(); b.progress = Math.round((v - s.from) / s.step); val r = Math.round(v * 10) / 10f; n.setText(if (r == Math.round(r).toFloat()) "${Math.round(r)}" else "$r") }
        fun fade(on: Boolean) { // while a slider moves, only that slider stays in view
            sheet.background.alpha = if (on) 18 else 255; sheet.faint = on
            for (i in 0 until sheet.childCount) { val v = sheet.getChildAt(i); if (v !== sheet.scroll) v.animate().alpha(if (on) .1f else 1f).setDuration(150).start() }
            for (i in 0 until body.childCount) { val v = body.getChildAt(i); if (v !== row) v.animate().alpha(if (on) .1f else 1f).setDuration(150).start() }
            row.background = if (on) android.graphics.drawable.GradientDrawable().apply { setColor(Color.argb(160, 24, 16, 20)); cornerRadius = dp(14).toFloat() } else null }
        b.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(x: SeekBar, p: Int, user: Boolean) { if (user) { write(s.from + p * s.step); put() } }
            override fun onStartTrackingTouch(x: SeekBar) { n.clearFocus(); fade(true) }
            override fun onStopTrackingTouch(x: SeekBar) { fade(false); done() } })
        fun typed() { val v = n.text.toString().replace(',', '.').toFloatOrNull(); if (v != null) { write(s.from + Math.round((v.coerceIn(s.from, s.to) - s.from) / s.step) * s.step); done() }; put() }
        n.setOnEditorActionListener { _, _, _ -> typed(); n.clearFocus(); getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(n.windowToken, 0); true }
        n.setOnFocusChangeListener { _, on -> if (!on && !rebuilding) typed() }
        if (s.key == "match" && Settings["room"] < .5f) { row.alpha = .38f; b.isEnabled = false; n.isEnabled = false } // nothing to set while the room light is off
        put(); row.addView(label(s.short, 15f).shadowed().apply { maxLines = 2 }, LinearLayout.LayoutParams(dp(108), -2)); row.addView(b, LinearLayout.LayoutParams(0, -1, 1f)); row.addView(n, LinearLayout.LayoutParams(dp(56), dp(36))); return row
    }

    // ---------- settings ----------
    private fun options(tab: String, body: LinearLayout) {
        fun row(name: String, note: String, end: View?, act: () -> Unit) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(52); setPadding(dp(6), dp(4), dp(8), dp(4)); isFocusable = true; background = Style.box(Color.TRANSPARENT, dp(12).toFloat()); setOnClickListener { act() }
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(label(name, 15f).shadowed()); if (note.isNotEmpty()) addView(label(note, 13f, 400).shadowed()) }, LinearLayout.LayoutParams(0, -2, 1f)); if (end != null) addView(end) }.also { body.addView(it) }
        fun toggle(name: String, note: String, on: Boolean, act: () -> Unit) { row(name, note, Knob(this, on).apply { layoutParams = LinearLayout.LayoutParams(dp(50), dp(30)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) { act(); fill() }.contentDescription = "$name, ${if (on) "on" else "off"}" }
        fun choice(name: String, note: String, now: String, act: () -> Unit) { row(name, note, label(now, 15f, 600).shadowed().apply { setTextColor(Color.rgb(255, 182, 141)) }) { act(); fill() } }
        when (tab) {
            "Video" -> {
                val kinds = arrayOf("Camera", "", "Natural"); val hd = if (prefs.getBoolean("hd", false)) "1080p" else "720p"
                if (stage.recorder != null) { // these two belong to the whole video
                    for ((name, now) in listOf("Quality" to hd, "Sound" to kinds[prefs.getInt("sound", 2)])) { val r = row(name, "Stays the same for the whole clip", label(now, 15f, 600).shadowed()) { say("Can be changed after this clip.", 2000) }; r.alpha = .45f }
                } else {
                    choice("Quality", "1080p looks sharper, 720p runs cooler", hd) { prefs.edit().putBoolean("hd", !prefs.getBoolean("hd", false)).apply(); if (!editing) { stage.forgetFrames(); startCamera() } }
                    choice("Sound", "", kinds[prefs.getInt("sound", 2)]) { prefs.edit().putInt("sound", 2 - prefs.getInt("sound", 2)).apply() }
                }
                toggle("Blur if my face is lost", "So nobody sees you by accident", stage.hideLost) { stage.hideLost = !stage.hideLost; prefs.edit().putBoolean("hide", stage.hideLost).apply(); clip?.markStills(stage.hideLost) }
            }
            "Tracking" -> {
                toggle("Learn my face", "Adjusts to you while you use the app", Face.learn) { Face.learn = !Face.learn; prefs.edit().putBoolean("learn", Face.learn).apply() }
                if (!editing) { row("Set relaxed face", "Look normally at the camera, then tap", null) { relax() }; if (stage.recorder == null) row("Calibrate step by step", "For expressions that are hard to trigger", null) { coach() } }
                row("Forget what it learned", "", null) { android.app.AlertDialog.Builder(this).setTitle("Start over?").setMessage("This forgets your learned range and your calibration. The app starts learning again straight away.").setNegativeButton("Cancel", null)
                    .setPositiveButton("Forget") { _, _ -> Face.habits.forget(); Face.calm = null; Face.most = emptyMap(); keep(); prefs.edit().remove("habits").apply(); say("Forgotten.", 1500) }.show() }
            }
            "Focus" -> {
                if (camera.canFocus) {
                    toggle("Automatic focus", "Follows what is in front of the camera", camera.auto) { camera.focusByItself(!camera.auto); keepSlider("distance") }
                    if (!camera.auto) body.addView(sliderRow(Settings.find("distance"), body), LinearLayout.LayoutParams(-1, dp(44)))
                }
                toggle("Lock focus and exposure", "Nothing shifts while you record", camera.locked) { ring.forget(); if (camera.locked) camera.letGo() else camera.freeze() }
            }
            "Looks", "Accessories", "Skins", "Shape", "Pieces", "Shapes" -> {
                val a = head; val c = closet(); val now = worn()
                if (a == null || !stage.avatarOn) body.addView(label(if (active.isNotEmpty() && a == null) "One moment, the avatar is still loading…" else "Choose an avatar first. Every avatar has its own style.", 15f, 400).shadowed().apply { setPadding(dp(6), dp(10), dp(6), dp(10)) })
                else when (tab) {
                    "Looks" -> { grid(body, c.looks.map { l -> Item(l.name, shot(active, l.worn), Icon.FACE, l.worn == now, { lookMenu(l) }) { put(l.worn) } } + Item("Save this", null, Icon.PLUS, false, null) { saveLook() }); shoot(active, c.looks.map { it.worn }) }
                    "Skins" -> { grid(body, listOf(Item("Original", shot(active, Worn()), Icon.FACE, now.skin.isEmpty(), null) { put(now.copy(skin = "")) }) + c.skins.map { s -> Item(s.name, shot(active, Worn(s.id)), Icon.FACE, s.id == now.skin, { skinMenu(s) }) { put(now.copy(skin = s.id)) } } + Item("Add", null, Icon.PLUS, false, null) { addSkin("") }); shoot(active, c.skins.map { Worn(it.id) }) }
                    "Accessories" -> {
                        for (p in offered(a)) toggle(plain(p), "", p !in now.off) { put(now.copy(off = if (p in now.off) now.off - p else now.off + p)) }
                        if (a.pieces.size > 1 && offered(a).isEmpty()) body.addView(label(if (c.chosen == null) "This avatar's file seems to have nothing to put on or take off." else "No pieces are chosen for this list.", 15f, 400).shadowed().apply { setPadding(dp(6), dp(10), dp(6), dp(4)) })
                        if (a.pieces.size > 1) row("Choose pieces", "What this list offers for ${activeName()}", label("${offered(a).size} of ${a.pieces.size}", 15f, 600).shadowed().apply { setTextColor(Color.rgb(255, 182, 141)) }) { choosing = true; fill() }
                        else body.addView(label("This avatar's file is all one piece, so there is nothing to take off.", 15f, 400).shadowed().apply { setPadding(dp(6), dp(10), dp(6), dp(10)) })
                    }
                    "Shape" -> {
                        val all = a.ownShapes; val on = sliders(a)
                        for (n in on) {
                            var at = now.shapes[n] ?: 0
                            body.addView(sliderRow(Slider("shape", plain(n), 0f, 100f, 0f), body, { at.toFloat() }, { at = Math.round(it); a.wear = wear(active, worn().shaped(n, at)); stage.requestRender() }) { hold(worn().shaped(n, at)); dress() }, LinearLayout.LayoutParams(-1, dp(44)))
                        }
                        if (on.isEmpty()) body.addView(label(if (all.isEmpty()) "This avatar's file has no shapes of its own besides those for face tracking and speech." else if (c.sliders == null) "This avatar's file seems to have only expressions. You can still choose some." else "No shapes are chosen for this list.", 15f, 400).shadowed().apply { setPadding(dp(6), dp(10), dp(6), dp(4)) })
                        if (all.isNotEmpty()) row("Choose shapes", "Which ones get a slider for ${activeName()}", label("${on.size} of ${all.size}", 15f, 600).shadowed().apply { setTextColor(Color.rgb(255, 182, 141)) }) { choosing = true; fill() }
                    }
                    "Shapes" -> { val on = sliders(a); for (n in a.ownShapes) toggle(plain(n), "", n in on) { c.sliders = if (n in on) on.toSet() - n else on.toSet() + n; keepCloset(active); if (n in on) put(worn().shaped(n, 0)) } }
                    else -> { val on = offered(a); for (p in a.pieces) toggle(plain(p), "$p in the file" + if (p in now.off) ", switched off" else "", p in on) { c.chosen = if (p in on) on.toSet() - p else on.toSet() + p; keepCloset(active) } }
                }
            }
            "Live" -> toggle("Live voice shapes", "Uses the microphone while you are not recording", prefs.getBoolean("ear", false)) { toggleEar() }
            "More" -> {
                toggle("Show debug info", "Small numbers at the top of the picture", prefs.getBoolean("debug", false)) { prefs.edit().putBoolean("debug", !prefs.getBoolean("debug", false)).apply() }
                row("Copy results", "To paste into a chat when something looks wrong", null) { copy() }
                if (!editing && stage.recorder == null) row("Heat test", "Takes about 9 minutes and finds out what warms up the phone", null) { heatTest(40) }
                row("Version ${packageManager.getPackageInfo(packageName, 0).versionName}", "Nothing leaves your phone: this app has no internet access", null) {}
            }
        }
    }

    // ---------- avatar pictures ----------
    private val faces = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>() // for the round buttons
    private val heads = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>() // whole, for the progress screen
    private fun faceFile(id: String) = File(File(filesDir, "avatars").apply { mkdirs() }, "$id-head.png")
    /** Runs on the file thread: reads the small picture of an avatar or draws it once. */
    private fun preview(id: String, a: Avatar?) {
        if (faces.containsKey(id)) return
        try {
            val f = faceFile(id); val b = (if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path) else null) ?: Portrait.of(a ?: Avatar(headFile(id).readBytes()))?.also { p -> f.outputStream().use { p.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } ?: return
            File(f.path.replace("-head.png", ".png")).delete() // up to 0.19 only the cut picture was kept
            heads[id] = b; faces[id] = Portrait.face(b); runOnUiThread { drawAvatars() }
        } catch (e: Throwable) { android.util.Log.w("AVATAR", "preview", e) }
    }
    private fun show(on: Boolean) { stage.avatarOn = on; prefs.edit().putBoolean("shown", on).apply(); drawAvatars() }
    private fun drawAvatars() {
        val a = avatars.find { it.id == active }; val on = stage.avatarOn && a != null
        for ((button, name) in listOf(avatarButton to avatarName, fileAvatar to fileAvatarName)) {
            button.face = if (on) shot(active, worn()) ?: faces[active] else null; button.icon = Icon(if (a == null) Icon.PLUS else Icon.CLOSE, 0); button.invalidate()
            name.text = if (a == null) "Add avatar" else if (on) a.name else "No avatar"; button.contentDescription = if (a == null) "Add avatar" else "Avatar: ${name.text}. Change"
        }
        if (opened == "av" || opened == "style" && tabs["style"] != "Shape") fill() // the Shape tab shows no pictures, and a new list would take a slider out of the hand
    }
    private fun avatarGrid(body: LinearLayout) {
        grid(body, avatars.map { a -> Item(a.name, shot(a.id, worn(a.id)) ?: faces[a.id], Icon.FACE, stage.avatarOn && a.id == active, { android.app.AlertDialog.Builder(this).setTitle(a.name).setItems(menu(a).map { it.first }.toTypedArray()) { _, i -> menu(a)[i].second() }.show() }) { if (a.id != active) switchTo(a.id) else show(true) } } +
            (if (editing) emptyList() else listOf(Item("None", null, Icon.CLOSE, !stage.avatarOn, null) { show(false) })) + Item("Add", null, Icon.PLUS, false, null) { open("add") })
        files.execute { avatars.toList().forEach { preview(it.id, null) } }
        for (a in avatars) shoot(a.id, listOf(worn(a.id)))
    }
    private class Item(val name: String, val face: android.graphics.Bitmap?, val icon: String, val on: Boolean, val hold: (() -> Unit)?, val act: () -> Unit)
    /** Round pictures with their names, four in a row. */
    private fun grid(body: LinearLayout, list: List<Item>) {
        for (four in list.chunked(4)) body.addView(LinearLayout(this).apply { for (i in 0..3) { val it = four.getOrNull(i)
            addView(if (it == null) View(context) else LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(3), dp(4), dp(3), dp(6))
                addView(AvatarButton(context, false).apply { face = it.face; icon = Icon(it.icon, 0); ring = it.on; contentDescription = it.name + if (it.on) ", in use" else ""; setOnClickListener { _ -> it.act() }; it.hold?.let { h -> setOnLongClickListener { _ -> h(); true } } }, LinearLayout.LayoutParams(dp(68), dp(68)))
                addView(label(it.name, 13f).shadowed().apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }) }, LinearLayout.LayoutParams(0, -2, 1f)) } })
    }

    // ---------- your gallery ----------
    private data class Film(val uri: Uri, val ms: Long, val picture: Boolean, val id: Long, val added: Long) { val length get() = if (picture) "" else String.format(Locale.US, "%d:%02d", (ms + 500) / 60_000, (ms + 500) / 1000 % 60) }
    private var viewing = false // one of them is open
    private var only = 0 // the filter: 0 shows everything, 1 videos, 2 pictures
    private var picked: LinkedHashSet<Uri>? = null // what is selected; null while Multi-select is off
    private var endMulti: () -> Unit = {}
    private var shelf: android.widget.GridView? = null
    private var spot = 0 to 0 // where the gallery was scrolled to
    private var films = emptyList<Film>()
    private val thumbs = Executors.newSingleThreadExecutor()
    private var player: android.media.MediaPlayer? = null
    private fun time(s: Long) = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    private fun thumb(f: Film, size: Int): android.graphics.Bitmap? = try { contentResolver.loadThumbnail(f.uri, android.util.Size(size, size * 2), null) } catch (_: Exception) { null }
    /** Looks up the videos and pictures this app has made and shows the newest one on the button. */
    private fun showGallery(then: () -> Unit = {}) { if (!thumbs.isShutdown) thumbs.execute {
        val old = films
        fun read(picture: Boolean): List<Film> = try {
            val m = if (picture) android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY) else android.provider.MediaStore.Video.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val out = ArrayList<Film>()
            contentResolver.query(m, if (picture) arrayOf("_id", "date_added") else arrayOf("_id", "date_added", "duration"), "relative_path LIKE ? AND is_pending = 0", arrayOf("DCIM/YipSnap%"), null)?.use { c ->
                while (c.moveToNext()) out += Film(android.content.ContentUris.withAppendedId(m, c.getLong(0)), if (picture) 0 else c.getLong(2), picture, c.getLong(0), c.getLong(1)) } ?: throw IllegalStateException("no answer")
            out
        } catch (e: Exception) { android.util.Log.w("VIDEOS", "could not be read, $e"); old.filter { it.picture == picture } } // better the list from before than none
        val found = (read(false) + read(true)).sortedWith(compareByDescending<Film> { it.added }.thenByDescending { it.id })
        val first = found.firstOrNull()?.let { thumb(it, dp(80)) }
        if (auto) android.util.Log.i("VIDEOS", "${found.count { !it.picture }} in the list, ${found.count { it.picture }} pictures")
        runOnUiThread { films = found; galleryButton.show(first, found.firstOrNull()?.length ?: ""); then() } } }
    /** Looks again while the list is open, in case a video came or went without the app noticing. */
    private fun refreshPage() { val old = films; showGallery { if (page.visibility == View.VISIBLE && !viewing && films != old) galleryPage() } }
    private fun closePage() { dropDraft(); viewing = false; only = 0; picked = null; endMulti = {}; shelf = null; spot = 0 to 0; player?.release(); player = null; page.removeAllViews(); page.visibility = View.GONE; if (!editing) startCamera(); listen() }
    private fun header(title: String, first: View?, extra: View? = null) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(if (first != null) 4 else 14), dp(8), dp(6), dp(8)); if (first != null) addView(first, dp(48), dp(48))
        addView(label(title, 24f, 700).apply { gravity = Gravity.CENTER_VERTICAL; maxLines = 1; setAutoSizeTextTypeUniformWithConfiguration(14, 24, 1, android.util.TypedValue.COMPLEX_UNIT_SP) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        if (extra != null) addView(extra, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(4) }); addView(iconButton(Icon.CLOSE, "Close") { closePage() }, dp(48), dp(48)) }
    private fun toGallery() = iconButton(Icon.BACK, "Back to the gallery") { galleryPage() }
    private fun noteSpot() { shelf?.let { if (it.isAttachedToWindow && it.childCount > 0) spot = it.firstVisiblePosition to it.getChildAt(0).top - it.paddingTop } }
    private fun disc(fill: Int, line: Int = 0) = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(fill); if (line != 0) setStroke(dp(2.5), line) }
    /** The gallery: a filter, and Multi-select. Off, a tap opens an item; on, a tap selects it, and a bar with Delete and Share floats over the grid, which never moves. */
    private fun galleryPage() {
        if (coaching || stage.recorder != null || starting || count > 0 || editing) return
        noteSpot(); shelf = null
        open(""); viewing = false; player?.release(); player = null; page.visibility = View.VISIBLE; camera.stop(); stage.forgetFrames(); deaf(); page.removeAllViews()
        fun wanted() = films.filter { only == 0 || it.picture == (only == 2) }
        var list = wanted(); picked?.retainAll(list.map { it.uri }.toSet())
        if (films.isEmpty()) {
            picked = null; endMulti = {}
            page.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(header("Your gallery", null))
                addView(label("Videos and pictures you make here will show up in this place. You also find them in your phone's own gallery.", 16f, 400).apply { setPadding(dp(14), dp(8), dp(14), 0) }) })
            return
        }
        /** Shows on one small picture whether it is selected. */
        fun mark(v: FrameLayout, i: Int) {
            val f = list.getOrNull(i) ?: return; val on = picked?.contains(f.uri) == true
            v.getChildAt(3).visibility = if (on) View.VISIBLE else View.GONE
            (v.getChildAt(4) as android.widget.ImageView).apply { visibility = if (picked != null) View.VISIBLE else View.GONE; background = disc(if (on) Style.accent else Color.argb(80, 0, 0, 0), -1); setImageDrawable(if (on) Icon(Icon.CHECK, dp(20), width = 3.4f).apply { setTint(Style.dark) } else null) }
            v.contentDescription = (if (f.picture) "${i + 1}, picture" else "${i + 1}, video, ${f.length}") + if (on) ", selected" else ""
        }
        val grid = android.widget.GridView(this).apply { numColumns = 3; horizontalSpacing = dp(8); verticalSpacing = dp(8); setPadding(dp(14), 0, dp(14), dp(136)); clipToPadding = false; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT) // the space below is always there, so the last row can move clear of the bar
            adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = list.size; override fun getItem(i: Int) = list[i]; override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, old: View?, g: android.view.ViewGroup): View {
                    val v = old as? FrameLayout ?: FrameLayout(context).apply { background = Style.box(Color.rgb(74, 52, 62), dp(14).toFloat())
                        addView(RoundImage(context, dp(14).toFloat()).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1))
                        addView(label("", 13f, 600).apply { background = Style.box(Color.argb(158, 0, 0, 0), dp(9).toFloat()); setPadding(dp(7), dp(1), dp(7), dp(1)) }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(7), dp(7), 0, 0) })
                        addView(android.widget.ImageView(context).apply { scaleType = android.widget.ImageView.ScaleType.CENTER; background = disc(Color.argb(158, 0, 0, 0)); setImageDrawable(Icon(Icon.PLAY, dp(18), true)) }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(7), dp(7)) })
                        addView(View(context).apply { background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(4), Style.accent) } }, FrameLayout.LayoutParams(-1, -1))
                        addView(android.widget.ImageView(context).apply { scaleType = android.widget.ImageView.ScaleType.CENTER }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) }) }
                    v.layoutParams = android.widget.AbsListView.LayoutParams(-1, (g.width - dp(44)) / 3 * 16 / 9); val f = list[i]; val p = v.getChildAt(0) as android.widget.ImageView
                    (v.getChildAt(1) as TextView).text = f.length; for (k in 1..2) v.getChildAt(k).visibility = if (f.picture) View.GONE else View.VISIBLE
                    v.getChildAt(4).apply { animate().cancel(); alpha = 1f }; mark(v, i)
                    if (p.tag != f.uri) { p.tag = f.uri; p.setImageDrawable(null); thumbs.execute { val b = thumb(f, dp(120)); runOnUiThread { if (p.tag == f.uri) p.setImageBitmap(b) } } }
                    return v } } }
        fun each(act: (FrameLayout, Int) -> Unit) { for (k in 0 until grid.childCount) act(grid.getChildAt(k) as FrameLayout, grid.firstVisiblePosition + k) }
        val none = label("", 16f, 400).apply { setPadding(dp(14), dp(8), dp(14), 0) }
        fun some() = films.filter { picked?.contains(it.uri) == true }
        // the bar that floats over the grid
        val number = label("", 15f, 600).apply { gravity = Gravity.CENTER_VERTICAL; ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) }
        val every = label("", 15f, 600).apply { gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0); paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG; isFocusable = true; asButton() }
        val delete = pill("Delete") { discard(some()) }; val share = pill("Share", true) { handOver(some()) }
        val far = dp(170).toFloat()
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isClickable = true; elevation = dp(8).toFloat(); setPadding(dp(12), dp(2), dp(12), dp(12)); visibility = if (picked != null) View.VISIBLE else View.GONE
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.argb(240, 24, 16, 20)); cornerRadius = dp(26).toFloat(); setStroke(dp(1), Color.argb(41, 255, 255, 255)) }
            addView(LinearLayout(context).apply { setPadding(dp(6), 0, 0, 0); addView(number, LinearLayout.LayoutParams(0, -1, 1f)); addView(every, LinearLayout.LayoutParams(-2, -1)) }, LinearLayout.LayoutParams(-1, dp(44)))
            addView(LinearLayout(context).apply { addView(delete, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(View(context), dp(10), 1); addView(share, LinearLayout.LayoutParams(0, dp(48), 1f)) }) }
        fun tell() {
            val n = picked?.size ?: return
            number.text = if (n == 0) "Tap to select" else "$n selected"; every.text = if (n > 0 && n == list.size) "Unselect all" else "Select all"; every.visibility = if (list.isEmpty()) View.INVISIBLE else View.VISIBLE
            for (v in arrayOf(delete, share)) { v.isEnabled = n > 0; v.alpha = if (n > 0) 1f else .4f }
        }
        lateinit var multi: TextView
        fun light() { val on = picked != null; multi.isSelected = on; multi.setTextColor(if (on) Style.dark else -1); multi.background = Style.box(if (on) Style.accent else Style.firm, dp(24).toFloat(), if (on) Style.accent else Color.argb(180, 255, 255, 255), dp(1.5)) }
        /** Turns Multi-select on or off. The bar glides and the circles fade; nothing else moves. */
        fun turn(on: Boolean, first: Uri? = null) {
            picked = if (on) LinkedHashSet<Uri>().apply { if (first != null) add(first) } else null; light(); bar.animate().cancel()
            if (on) { tell(); if (bar.visibility != View.VISIBLE) { bar.translationY = far; bar.visibility = View.VISIBLE }; bar.animate().translationY(0f).setDuration(240).withEndAction(null).start(); each { v, i -> mark(v, i); v.getChildAt(4).apply { animate().cancel(); alpha = 0f; animate().alpha(1f).setDuration(240).start() } } }
            else { bar.animate().translationY(far).setDuration(180).withEndAction { bar.visibility = View.GONE }.start(); each { v, i -> mark(v, i) } }
        }
        fun flick(i: Int) { val now = picked ?: return; val u = list[i].uri; if (!now.remove(u)) now.add(u); each { v, k -> if (k == i) mark(v, k) }; tell() }
        multi = pill("Multi-select") { turn(picked == null) }.apply { setPadding(dp(12), 0, dp(12), 0) }
        endMulti = { turn(false) }
        every.setOnClickListener { picked?.let { now -> if (now.size == list.size) now.clear() else now.addAll(list.map { it.uri }) }; each(::mark); tell() }
        grid.setOnItemClickListener { _, _, i, _ -> if (picked != null) flick(i) else if (list[i].picture) look(list[i]) else play(list[i]) }
        grid.setOnItemLongClickListener { _, _, i, _ -> if (picked != null) flick(i) else turn(true, list[i].uri); true }
        // the filter; what it hides is no longer selected, so nothing unseen can be deleted
        val filter = LinearLayout(this).apply { background = Style.box(Color.argb(26, 255, 255, 255), dp(22).toFloat()); setPadding(dp(3), dp(3), dp(3), dp(3)) }
        fun paintFilter() { for (i in 0 until filter.childCount) (filter.getChildAt(i) as TextView).apply { isSelected = i == only; setTextColor(if (i == only) Style.dark else -1); background = Style.box(if (i == only) Style.accent else Color.TRANSPARENT, dp(19).toFloat()) }
            none.text = if (only == 1) "No videos here yet." else "No pictures here yet."; none.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE }
        for ((i, t) in listOf("All", "Videos", "Pictures").withIndex()) filter.addView(label(t, 15f, 600).apply { gravity = Gravity.CENTER; maxLines = 1; isFocusable = true; asButton(); setOnClickListener {
            if (only == i) return@setOnClickListener
            only = i; list = wanted(); picked?.retainAll(list.map { it.uri }.toSet()); (grid.adapter as android.widget.BaseAdapter).notifyDataSetChanged(); grid.setSelection(0); paintFilter(); tell() } }, LinearLayout.LayoutParams(0, -1, 1f))
        light(); tell(); paintFilter()
        page.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(header("Your gallery", null, multi)); addView(filter, LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(dp(14), 0, dp(14), dp(12)) }); addView(none); addView(grid, LinearLayout.LayoutParams(-1, 0, 1f)) })
        page.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(10)) })
        shelf = grid; if (spot.first < list.size) grid.setSelectionFromTop(spot.first, spot.second)
    }
    /** Shows one picture. */
    private fun look(f: Film) {
        noteSpot(); page.removeAllViews(); viewing = true
        val view = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; contentDescription = "Your picture" }
        thumbs.execute { try {
            val b = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver, f.uri)) { d, i, _ -> val k = 2048f / maxOf(i.size.width, i.size.height); if (k < 1) d.setTargetSize((i.size.width * k).toInt(), (i.size.height * k).toInt()) }
            runOnUiThread { view.setImageBitmap(b) }
        } catch (e: Exception) { runOnUiThread { android.widget.Toast.makeText(this, "This picture cannot be shown: ${e.message}", android.widget.Toast.LENGTH_LONG).show() } } }
        page.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(header("", toGallery())); addView(view, LinearLayout.LayoutParams(-1, 0, 1f)); addView(deleteAndShare(f)) })
    }
    private fun play(f: Film) {
        noteSpot(); page.removeAllViews(); viewing = true; val mp = android.media.MediaPlayer(); player = mp; var ready = false
        val sign = android.widget.ImageView(this).apply { setImageDrawable(Icon(Icon.PLAY, dp(40), true)); scaleType = android.widget.ImageView.ScaleType.CENTER; background = Style.box(Color.argb(150, 0, 0, 0), dp(38).toFloat()); visibility = View.GONE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val view = android.view.TextureView(this); val at = bar("Position in the video"); val hold = FrameLayout(this)
        fun follow() { if (player !== mp) return; if (ready) at.progress = mp.currentPosition; at.postDelayed(::follow, 200) }
        fun flick() { if (!ready) return; if (mp.isPlaying) mp.pause() else mp.start(); sign.visibility = if (mp.isPlaying) View.GONE else View.VISIBLE }
        view.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: android.graphics.SurfaceTexture, w: Int, h: Int) { try { mp.setDataSource(this@MainActivity, f.uri); mp.setSurface(android.view.Surface(t)); mp.isLooping = true
                mp.setOnPreparedListener { val k = minOf(hold.width / mp.videoWidth.toFloat(), hold.height / mp.videoHeight.toFloat()); view.layoutParams = FrameLayout.LayoutParams((mp.videoWidth * k).toInt(), (mp.videoHeight * k).toInt(), Gravity.CENTER); at.max = mp.duration; ready = true; mp.start(); follow() }
                mp.prepareAsync() } catch (e: Exception) { android.widget.Toast.makeText(this@MainActivity, "This video cannot be played: ${e.message}", android.widget.Toast.LENGTH_LONG).show() } }
            override fun onSurfaceTextureSizeChanged(t: android.graphics.SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(t: android.graphics.SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(t: android.graphics.SurfaceTexture) {} }
        at.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) { if (user && ready) mp.seekTo(p.toLong(), android.media.MediaPlayer.SEEK_CLOSEST) }; override fun onStartTrackingTouch(b: SeekBar) {}; override fun onStopTrackingTouch(b: SeekBar) {} })
        hold.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)); hold.addView(sign, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER)); hold.contentDescription = "Video. Tap to pause or play"; hold.setOnClickListener { flick() }
        page.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(header("", toGallery())); addView(hold, LinearLayout.LayoutParams(-1, 0, 1f)); addView(at, LinearLayout.LayoutParams(-1, dp(48)).apply { marginStart = dp(10); marginEnd = dp(10) })
            addView(deleteAndShare(f)) })
    }
    private fun deleteAndShare(f: Film) = LinearLayout(this).apply { setPadding(dp(14), dp(4), dp(14), dp(14))
        addView(pill("Delete") { discard(listOf(f)) }, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(View(context), dp(10), 1); addView(pill("Share", true) { handOver(listOf(f)) }, LinearLayout.LayoutParams(0, dp(48), 1f)) }
    /** Asks once, then deletes all of these. */
    private fun discard(those: List<Film>) {
        if (those.isEmpty()) return
        val n = those.size; val videos = those.count { !it.picture }; val pictures = n - videos
        val what = listOf(videos to "video", pictures to "picture").filter { it.first > 0 }.joinToString(" and ") { (k, w) -> "$k $w" + if (k > 1) "s" else "" }
        android.app.AlertDialog.Builder(this).setTitle(if (n == 1) "Delete this ${if (pictures == 1) "picture" else "video"}?" else "Delete $n items?")
            .setMessage(if (n == 1) "It is removed from your phone and cannot be brought back." else "$what are removed from your phone and cannot be brought back.").setNegativeButton("Cancel", null)
            .setPositiveButton(if (n == 1) "Delete" else "Delete $n") { _, _ -> player?.release(); player = null
                if (!thumbs.isShutdown) thumbs.execute {
                    var left = 0; var why: String? = null
                    for (f in those) try { contentResolver.delete(f.uri, null, null) } catch (e: Exception) { left++; why = e.message }
                    runOnUiThread { if (left > 0) android.widget.Toast.makeText(this, (if (n == 1) "Could not delete it" else "$left of $n could not be deleted") + ": $why", android.widget.Toast.LENGTH_LONG).show()
                        showGallery { picked = null; if (page.visibility == View.VISIBLE) galleryPage() } } } }.show()
    }
    /** Hands these to another app. That app decides whether it takes several, or videos and pictures together. */
    private fun handOver(those: List<Film>) {
        if (those.isEmpty()) return
        val kind = if (those.all { it.picture }) "image/jpeg" else if (those.none { it.picture }) "video/mp4" else "*/*"
        val send = if (those.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, those[0].uri) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(those.map { it.uri }))
        try { startActivity(Intent.createChooser(send.setType(kind).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null)) } catch (e: Exception) { android.widget.Toast.makeText(this, "Could not share: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
    }

    private fun say(t: String, ms: Long = 0) { message.text = t; message.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE; quietUntil = SystemClock.uptimeMillis() + ms }
    private fun showClock() {
        val r = stage.recorder; clock.visibility = if (r == null) View.GONE else View.VISIBLE
        if (r != null) clock.text = (if (r.paused) "Paused  " else "●  ") + time(r.seconds) + if (stage.easeOff) "   phone is hot" else ""
    }
    private fun tick() {
        val s = stage.stats()
        val hot = getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        stage.easeOff = hot
        showClock()
        metrics.visibility = if (!editing && prefs.getBoolean("debug", false)) View.VISIBLE else View.GONE
        metrics.text = "${s.shown} pictures/s   ${s.tracked} updates/s   ${s.delay} ms delay   ${s.tracking} ms tracking" + if (hot) "   hot" else ""
        if (!coaching && SystemClock.uptimeMillis() > quietUntil) say(when {
            editing -> ""
            problem.isNotEmpty() -> problem
            avatars.isEmpty() -> "Tap the round button to add your avatar."
            page.visibility == View.VISIBLE -> ""
            stage.recorder != null && !paused && s.shown == 0 -> ""
            s.shown == 0 -> "Starting the camera…"
            !s.face -> if (stage.hideLost) "No face found, picture hidden" else "No face found"
            else -> "" })
        if (auto) android.util.Log.i("AVATAR", "${s.shown} shown ${s.tracked} tracked ${s.draw} draw ${camera.note()} video ${current?.note()} ear ${ear?.let { "${it.heard} ${it.problem}" }} voice ${stage.voice.at(SystemClock.elapsedRealtimeNanos() / 1000 - 200_000)?.let { "%.2f %.2f %.2f %.2f".format(Locale.US, it.round, it.wide, it.open, it.teeth) }} last $lastNote")
        main.postDelayed(::tick, 400)
    }

    // ---------- recording ----------
    private fun startCamera() { hideAim(); fresh = SystemClock.elapsedRealtimeNanos(); camera.letGo(); camera.start(prefs.getBoolean("front", true), prefs.getBoolean("hd", false)) }
    /** What the round button does: 0 records a video, 1 takes a picture, 2 opens a file. */
    private var mode = 0
    private fun choose(m: Int) {
        if (m == mode || snapping) return
        mode = m; if (m < 2) prefs.edit().putInt("mode", m).apply() // the app never starts in File
        say(""); paint()
    }
    private var count = 0 // seconds left until recording starts or the picture is taken
    private fun countDown(then: () -> Unit) {
        if (count <= 0) { big.text = ""; say(""); then(); return }
        big.text = "$count"; paint(); stage.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        main.postDelayed({ if (count > 0) { count--; countDown(then) } }, 1000)
    }
    private fun stopCount() { count = 0; big.text = ""; paint(); say("") }
    private fun ready(sound: Boolean) { open(""); count = prefs.getInt("wait", 3); countDown { begin(sound) } }
    private fun stop() {
        val r = current ?: return
        stage.stopRecording(); saving = true; paint(); say("Saving…", 12_000)
        main.postDelayed({ if (current === r) ended(r, null, "saving took too long") }, 12_000) // never leave the button stuck
    }
    /** The video being made is paused: everything can be adjusted, and it goes on in the same file. */
    private val paused get() = current != null && stage.recorder?.paused == true
    @Volatile private var newest = 0L; @Volatile private var newestFront = false // the latest picture: when it was taken, and by which camera
    private var fresh = 0L // when the camera was last started or its lens changed; older pictures come from before
    private fun pause() {
        val r = current ?: return; if (r.paused || stage.recorder !== r) return
        r.pause(); if (trial == null) trial = HashMap() // what is adjusted from here on counts for this video, until the user is asked
        say(""); showClock(); paint()
    }
    private fun wantMore() { if (!paused || starting || count > 0) return; open(""); count = prefs.getInt("wait", 3); countDown { goOn(SystemClock.uptimeMillis() + 8000) } }
    /** Goes on as soon as the chosen camera gives pictures and the chosen avatar is there, so that the video shows neither being changed. */
    private fun goOn(until: Long) {
        val r = current
        if (r == null || stage.recorder !== r) { starting = false; paint(); return }
        val now = SystemClock.elapsedRealtimeNanos()
        if (!changing && newest > fresh && newestFront == camera.front && now - newest < 700_000_000L) { r.resume(camera.front); starting = false; say(""); showClock(); paint(); return }
        if (SystemClock.uptimeMillis() > until) { starting = false; paint(); say("The camera is not ready yet. Your clip is still paused.", 3000); return }
        if (!starting) { starting = true; paint() }
        main.postDelayed({ goOn(until) }, 60)
    }
    /** Looking for a file leaves the app, which would end the video. */
    private fun browse(go: () -> Unit) { if (stage.recorder != null) say("Save your clip first, then choose a file.", 2500) else go() }
    private fun wantRecording() {
        if (coaching || editing) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) ready(true) else askMic.launch(Manifest.permission.RECORD_AUDIO)
    }
    private var rounds = 0 // for the automatic test: many short recordings in a row
    private var kept = 0
    private fun nextRound() { if (rounds-- > 0) begin(true) else android.util.Log.i("ROUNDS", "done, $kept saved") }
    private fun begin(sound: Boolean) {
        val s = stage.stats()
        if (s.w == 0 || stage.recorder != null) { paint(); say("The camera is not ready yet.", 1500); return }
        starting = true; paint(); val e = ear; ear = null
        files.execute {
            try {
                e?.close() // the recording uses the microphone itself and passes on what it hears
                val r = Recorder(applicationContext, s.w, s.h, sound, prefs.getBoolean("soft", false), prefs.getInt("sound", 2), camera.front, stage.voice) { me, uri, problem -> runOnUiThread { if (current === me) ended(me, uri, problem) else if (uri != null) showGallery() } }
                runOnUiThread { starting = false; current = r; before = intArrayOf(camera.came, camera.skipped, stage.dropped); stage.record(r); paint(); if (rounds >= 0 && intent.hasExtra("rounds")) main.postDelayed(::stop, 3000); if (!sound) say("Recording without sound, because the microphone is not allowed.", 3000) }
            } catch (e: Throwable) { runOnUiThread { starting = false; listen(); lastNote = "could not start, $e"; paint(); say("Could not start recording: ${e.message}", 5000) } }
        }
    }

    // ---------- taking a picture ----------
    private var snapping = false
    private fun wantPicture() { if (coaching || editing || snapping) return; open(""); count = prefs.getInt("wait", 3); countDown(::snap) }
    /** Takes a large picture and finds the face in it anew. If that does not work, the live picture of the same moment is used. */
    private fun snap() {
        if (stage.stats().w == 0) { paint(); say("The camera is not ready yet.", 1500); return }
        snapping = true; paint(); flash.alpha = .9f; flash.animate().alpha(0f).setDuration(350).start(); stage.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val live = CompletableFuture<Frame?>(); val large = CompletableFuture<Frame?>()
        stage.grab { live.complete(it) }; camera.shoot { large.complete(it) }
        val id = active; val on = stage.avatarOn; val hide = stage.hideLost; val wear = wear(id)
        clips.execute {
            var free = false
            fun release() { if (!free) { free = true; runOnUiThread { snapping = false; paint() } } }
            try {
                val quick = try { live.get(3, TimeUnit.SECONDS) } catch (_: java.util.concurrent.TimeoutException) { null }
                val still = try { large.get(6, TimeUnit.SECONDS) } catch (_: java.util.concurrent.TimeoutException) { null }
                if (still != null) { photos.study(still); if (demo && still.head == null) { still.head = quick?.head; still.raw = quick?.raw } }
                val f = (if (still?.head == null && quick?.head != null) quick else still ?: quick) ?: throw IllegalStateException("the camera gave no picture")
                if (f.head == null && hide) { release(); runOnUiThread { say("No face found, so no picture was taken.", 3000) }; return@execute }
                val uri = photos.make(f, if (id.isEmpty()) null else photos.avatar(headFile(id)).also { it.wear = wear }, on, "YipSnap_", graded = true); release()
                val listed = publish(contentResolver, uri)
                runOnUiThread { lastNote = "picture ${photos.note}, ${if (f === still) "large" else "live"}"; showGallery(); if (!editing) say(if (listed) "Saved to your gallery." else "Saved, but it may only show up in your phone's own gallery.", 2000) }
            } catch (e: Throwable) { release(); runOnUiThread { lastNote = "picture failed, $e"; say("The picture could not be saved: ${e.message}. Please tap Settings, More, Copy results.", 6000) } }
        }
    }

    private fun describe(u: Uri): String = try {
        val m = android.media.MediaMetadataRetriever(); m.setDataSource(this, u)
        val ms = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toFloat() ?: 0f; val n = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toFloat() ?: 0f
        val sound = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null; m.release()
        String.format(Locale.US, "%.1f s, %.1f pictures/s, %s", ms / 1000, n / (ms / 1000), if (sound) "with sound" else "no sound")
    } catch (e: Exception) { "saved" }
    private fun ended(r: Recorder, uri: Uri?, problem: String?) {
        stage.stopRecording(); current = null; saving = false; listen()
        val asks = avatars.map { it.id to adjusted(it.id) }.filter { it.second.isNotEmpty() }
        if (trial != null && !editing) { trial = null; readSliders() }
        // If this phone's own encoder stays silent, use Android's built-in one from now on.
        if (r.silent) prefs.edit().putBoolean("soft", true).apply()
        paint()
        lastNote = if (uri == null) "failed, $problem" else describe(uri) + (problem?.let { ", $it" } ?: "")
        lastNote += " [" + r.note() + ", camera gave ${camera.came - before[0]}, tracker missed ${camera.skipped - before[1]}, screen missed ${stage.dropped - before[2]}]"
        if (uri != null) showGallery()
        if (intent.hasExtra("rounds")) { if (uri != null) kept++; main.postDelayed(::nextRound, 500) }
        say(if (uri == null) "The video could not be saved${problem?.let { ": $it" } ?: ""}." + (if (r.silent) " Please record again: the app will now use a different encoder." else " Please tap Settings, More, Copy results.") else "Saved to your gallery${problem?.let { ", but $it" } ?: "."}", if (problem == null) 2000 else 6000)
        if (uri != null) askKeep(asks)
    }

    // ---------- live listening ----------
    private var ear: Ear? = null
    private var seenNow = false // never listens in the background
    private val askEar = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) { prefs.edit().putBoolean("ear", true).apply(); listen() } else say("The live voice shapes need the microphone. Recordings and clips are not affected.", 4000); fill() }
    private fun mic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun listen() { if (ear == null && current == null && !starting && !editing && prefs.getBoolean("ear", false) && mic() && seenNow) ear = Ear(stage.voice) }
    private fun deaf() { val e = ear ?: return; ear = null; files.execute { e.close() } }
    private fun toggleEar() {
        if (prefs.getBoolean("ear", false)) { prefs.edit().putBoolean("ear", false).apply(); deaf() }
        else if (mic()) { prefs.edit().putBoolean("ear", true).apply(); listen() } else { askEar.launch(Manifest.permission.RECORD_AUDIO); return }
        fill()
    }

    // ---------- finished clips ----------
    private var clip: Clip? = null
    private var photo: Photo? = null
    private val photos by lazy { Photos(applicationContext) } // only used by the clips thread
    /** A video or picture from the phone is open instead of the camera. */
    private val editing get() = clip != null || photo != null
    private fun wantFile() { if (avatars.isEmpty()) say("Add an avatar first.", 2000) else if (!coaching && !editing) pickFile.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    private fun fileKind() = if (photo != null) "picture" else "video"
    /** From here on, sliders count only for the open file. A file always gets an avatar, so "None" ends here. */
    private fun beginTrial() { trial = HashMap(); if (!stage.avatarOn) show(true) }
    private var working = false
    private val clips = Executors.newSingleThreadExecutor()
    private fun work(on: Boolean) {
        working = on; if (on) { open(""); say(""); circle.face = wholes[shotKey(active, worn())] ?: heads[active] }; cancel.isEnabled = true; cancel.visibility = View.VISIBLE; paint()
    }
    /** What the progress screen says. Without a part from 0 to 1 the ring just turns. */
    private fun step(n: Int, what: String, part: Float = -1f, left: String = "") {
        circle.part = part; circle.turning = working && part < 0; percent.text = if (part < 0) "" else "${Math.round(part * 100)}%"; percent.visibility = if (part < 0) View.GONE else View.VISIBLE
        doing.text = what; rest.text = left; dashes.contentDescription = "Step $n of 2"
        for (i in 0..1) dashes.getChildAt(i).background = Style.box(if (i < n) Style.accent else Color.argb(56, 255, 255, 255), dp(3).toFloat())
    }
    private fun left(began: Long, f: Float): String { val s = (SystemClock.elapsedRealtime() - began) / 1000f; if (f < .08f || s < 2) return ""; val n = maxOf(1, Math.round(s / f * (1 - f))); return "About $n second${if (n == 1) "" else "s"} left" }
    private fun openClip(uri: Uri) {
        val c = Clip(applicationContext, uri); clip = c; beginTrial(); deaf(); camera.stop(); stage.forgetFrames(); problem = ""; work(true); step(1, "Finding your face", 0f)
        val began = SystemClock.elapsedRealtime()
        clips.execute {
            try {
                c.study(if (demo) { t -> Found(M4.move(M4.id(), 0f, 0f, -45f), mapOf("jawOpen" to .3f), null) } else null) { f -> runOnUiThread { if (clip === c && !c.cancel) step(1, "Finding your face", f, left(began, f)) } }
                c.markStills(stage.hideLost)
                runOnUiThread { if (clip === c) { strip(c); place.max = c.stills.size - 1; place.progress = c.stills.size / 2; stage.showStill(c.stills[c.stills.size / 2]) { if (clip === c) { if (c.cancel) { closeClip(); say("Cancelled.", 1500); return@showStill }; work(false); lastNote = "clip ${c.note}"; say("Adjust the avatar, then tap Save video.", 2500)
                    if (auto) main.postDelayed(::clipButton, 6000) } } } }
            } catch (e: Throwable) { runOnUiThread { if (clip === c) { lastNote = "clip failed, $e"; closeClip(); say(if (e is Cancelled) "Cancelled." else "Could not use this clip: ${e.message}.", if (e is Cancelled) 1500 else 6000) } } }
        }
    }
    private fun openPhoto(uri: Uri) {
        val p = Photo(); photo = p; beginTrial(); deaf(); camera.stop(); stage.forgetFrames(); problem = ""; work(true); step(1, "Finding the face")
        clips.execute {
            try {
                val f = photos.open(uri); photos.study(f)
                if (demo && f.head == null) { f.head = M4.move(M4.id(), 0f, 0f, -45f); f.raw = mapOf("jawOpen" to .3f) }
                check(f.head != null) { "no face was found in it" }
                p.full = f; p.view = Frame(photos.small(f, 1280), 0, false, 0, 0).also { it.head = f.head; it.raw = f.raw; it.light = f.light }
                runOnUiThread { if (photo === p) stage.showStill(p.view) { if (photo === p) { work(false); lastNote = "photo ${f.w} × ${f.h}"; say("Adjust the avatar, then tap Save picture.", 2500)
                    if (auto) main.postDelayed(::clipButton, 6000) } } }
            } catch (e: Throwable) { runOnUiThread { if (photo === p) { lastNote = "photo failed, $e"; closeClip(); say("Could not use this picture: ${e.message}.", 6000) } } }
        }
    }
    private fun photoButton(p: Photo) {
        if (working) { if (cancel.isEnabled) { closeClip(); say("Cancelled.", 1500) }; return }
        val f = p.full ?: return; val id = active; val wear = wear(id)
        work(true); cancel.isEnabled = false; cancel.visibility = View.INVISIBLE; step(2, "Saving your picture")
        clips.execute {
            try {
                val uri = photos.make(f, photos.avatar(headFile(id)).also { it.wear = wear }, true, "YipSnap_photo_"); val listed = publish(contentResolver, uri)
                runOnUiThread { showGallery(); lastNote = "photo saved ${photos.note}"; if (photo === p) savedClip(if (listed) "Saved to your gallery." else "Saved, but it may only show up in your phone's own gallery.") }
            } catch (e: Throwable) { runOnUiThread { lastNote = "photo failed, $e"; work(false); say("The picture could not be saved: ${e.message}. Please tap Settings, More, Copy results.", 7000) } }
        }
    }
    private fun clipButton() {
        if (!working && editing && avatars.isEmpty()) { say("Add an avatar first.", 2000); return }
        if (!working && changing) { say("One moment, the avatar is still loading…", 1500); return }
        photo?.let { photoButton(it); return }
        val c = clip ?: return
        if (working) { c.cancel = true; cancel.isEnabled = false; rest.text = "Cancelling…"; return }
        c.cancel = false; work(true); step(2, "Adding your avatar", 0f); val began = SystemClock.elapsedRealtime(); val id = active; val wear = wear(id)
        clips.execute {
            try {
                c.make(Avatar(headFile(id).readBytes()).also { it.wear = wear }, prefs.getBoolean("soft", false), stage.hideLost) { f -> runOnUiThread { if (!c.cancel) step(2, "Adding your avatar", f, left(began, f)) } }
                runOnUiThread { showGallery(); lastNote = "clip ${c.note}"; if (clip === c) savedClip("Saved to your gallery.") }
            } catch (e: Throwable) { runOnUiThread { if (e !is Cancelled) lastNote = "clip failed, $e, ${c.note}"; work(false); say(if (e is Cancelled) "Cancelled." else "The video could not be made: ${e.message}. Please tap Settings, More, Copy results.", if (e is Cancelled) 1500 else 7000) } }
        }
    }
    private fun strip(c: Clip) { stills.removeAllViews(); for ((i, f) in c.stills.withIndex()) stills.addView(android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; setImageBitmap(f.picture); contentDescription = "Moment ${i + 1}"; setOnClickListener { place.progress = i } }, LinearLayout.LayoutParams(0, -1, 1f)) }
    private fun closeClip() { clip?.cancel = true; clip = null; photo?.cancel = true; photo = null; trial = null; readSliders(); work(false); stills.removeAllViews(); stage.showStill(null); say("", 0); startCamera(); listen() }

    /** Back to the camera without saving. What was changed for this file goes, and the user hears about it. */
    private fun leaveClip() { val lost = adjusted().isNotEmpty(); closeClip(); if (lost) say("Not saved. Your adjustments were dropped.", 2500) }
    /** The file is saved: closes the preview and, if sliders or the style were changed, asks whether the avatar should keep them. */
    private fun savedClip(note: String) { val moved = adjusted(); val kind = fileKind(); closeClip(); say(note, 2500); if (moved.isNotEmpty() && !isFinishing && !isDestroyed) wantKeep(active, moved, kind) }
    /** Asks for one avatar after the other, because a paused video can show several. */
    private fun askKeep(asks: List<Pair<String, List<Change>>>) { if (asks.isNotEmpty() && !isFinishing && !isDestroyed) wantKeep(asks[0].first, asks[0].second, "video") { askKeep(asks.drop(1)) } }
    private fun wantKeep(id: String, moved: List<Change>, kind: String, then: () -> Unit = {}) {
        val name = avatars.find { it.id == id }?.name ?: return then()
        val names = moved.map { it.name }.let { if (it.size > 3) it.take(2) + "${it.size - 2} more" else it }
        val what = if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
        val d = android.app.Dialog(this); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); d.setCanceledOnTouchOutside(false); d.setOnDismissListener { then() }
        d.setContentView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(22), dp(22), dp(22))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.rgb(61, 44, 52)); cornerRadius = dp(26).toFloat() }
            addView(label("${kind.replaceFirstChar { it.uppercase() }} saved", 21f, 700)); addView(label("Keep your adjustments for $name? You changed $what.", 15f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(20) })
            addView(pill("Keep for $name", true) { d.dismiss(); prefs.edit().apply { for (c in moved) c.keep(this) }.apply(); if (id == active) readSliders(); say("Kept for $name.", 1800) }.apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-1, dp(50)))
            addView(pill("Only this $kind") { d.dismiss() }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) }) })
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); d.show()
        d.window?.setLayout(minOf(dp(340), resources.displayMetrics.widthPixels - dp(48)), -2)
    }

    // ---------- avatars: each has its own head file and slider settings ----------
    private class Saved(val id: String, var name: String)
    private val avatars = ArrayList<Saved>()
    private var active = ""
    private fun headFile(id: String) = File(File(filesDir, "avatars").apply { mkdirs() }, "$id.glb")
    /** Smoothness and the camera tools belong to the phone, everything else to the avatar. */
    private fun key(s: Slider, id: String = active) = if (s.key in Settings.shared || id.isEmpty()) "s-${s.key}" else "s-$id-${s.key}"
    private fun readList() {
        avatars.clear(); prefs.getString("avatars", "")!!.lines().filter { "\t" in it }.forEach { avatars += Saved(it.substringBefore("\t"), it.substringAfter("\t")) }
        active = prefs.getString("active", "")!!.takeIf { a -> avatars.any { it.id == a } } ?: avatars.firstOrNull()?.id ?: ""
    }
    private fun keepList() = prefs.edit().putString("avatars", avatars.joinToString("\n") { it.id + "\t" + it.name }).putString("active", active).apply()
    /** What the sliders were moved to while a file is open or since a recording was paused, under the names they are saved with. It counts only for that file or video, unless the user keeps it after saving. Null otherwise. */
    private var trial: HashMap<String, Float>? = null; set(v) { field = v; tried.clear() }
    private val tried = HashMap<String, Worn>() // the same for what each avatar has on
    /** Something changed for one file or video, and how to keep it for the avatar. */
    private class Change(val name: String, val keep: SharedPreferences.Editor.() -> Unit)
    private fun stored(s: Slider, id: String = active) = prefs.getFloat(key(s, id), s.normal).coerceIn(s.from, s.to)
    /** Remembers where a slider is now. */
    private fun keep(s: Slider) { val t = trial; if (t != null && s.key !in Settings.shared) t[key(s)] = Settings[s.key] else prefs.edit().putFloat(key(s), Settings[s.key]).apply() }
    /** The sliders and the style of an avatar, normally the one in use, where they differ from what is saved for it. */
    private fun adjusted(id: String = active): List<Change> { val t = trial ?: return emptyList(); return listOfNotNull(tried[id]?.takeIf { it != savedWorn(id) }?.let { w -> Change("Style") { putString("worn-$id", w.json().toString()) } }) + Settings.groups.flatMap { it.second }.mapNotNull { s -> t[key(s, id)]?.takeIf { s.key !in Settings.shared && kotlin.math.abs(it - stored(s, id)) > s.step / 4 }?.let { v -> Change(s.name) { putFloat(key(s, id), v) } } } }
    private fun readSliders() { for ((_, g) in Settings.groups) for (s in g) Settings[s.key] = trial?.get(key(s)) ?: stored(s); dress(); fill() }
    private fun activeName() = avatars.find { it.id == active }?.name ?: "none"

    private var changing = false // another avatar is being loaded
    private fun use(id: String, a: Avatar?) { changing = false; active = id; head = a; keepList(); readSliders(); stage.setAvatar(a); drawAvatars() }
    private fun switchTo(id: String) {
        say("Changing avatar…", 20_000); show(true); changing = true
        files.execute {
            try { val a = Avatar(headFile(id).readBytes()); preview(id, a); runOnUiThread { changing = false; if (avatars.any { it.id == id }) use(id, a); say("") } }
            catch (e: Throwable) { runOnUiThread { changing = false; say("This avatar could not be read: ${e.message}", 5000) } }
        }
    }
    /** Runs on the file thread. */
    private fun add(b: ByteArray, name: String, then: () -> Unit = { say("$name added.", 1500) }) {
        val a = Avatar(b); val id = java.lang.Long.toString(System.currentTimeMillis(), 36)
        headFile(id).writeBytes(b); preview(id, a)
        runOnUiThread {
            // Fit starts fresh, but the light is the same room.
            prefs.edit().apply { for (s in Settings.groups[1].second) { putFloat(key(s, id), if (trial == null) Settings[s.key] else stored(s)); trial?.put(key(s, id), Settings[s.key]) } }.apply()
            avatars += Saved(id, name); show(true); use(id, a); then()
        }
    }
    /** What a chosen file is called. */
    private fun fileName(uri: Uri) = if (uri.scheme == "file") uri.lastPathSegment ?: "" else contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: ""
    private fun avatarName(file: String) = file.substringBeforeLast(".").replace(Regex("[\\t\\n]"), " ").replace(Regex("[-_ ]head$", RegexOption.IGNORE_CASE), "").replace('_', ' ').trim().take(24).ifEmpty { "Avatar" }

    // ---------- import: a whole avatar, FBX or VRM, becomes a head ----------
    private class Bringing { @Volatile var stop = false }
    private var bringing: Bringing? = null
    /** An avatar whose textures are still being chosen. `to` is the avatar whose file it replaces, or null for a new one. */
    private class Draft(val head: Head, val name: String, val to: String?, val plain: Avatar) { val got = java.util.TreeMap<Int, Pair<File, String>>() }
    private var draft: Draft? = null
    private var wanted: Int? = null // the part a single texture is being chosen for
    private var testTextures = false // the automatic test takes them from its own folder
    private fun workshop() = File(cacheDir, "import").apply { mkdirs() }
    private fun stopBringing() { bringing?.stop = true; cancel.isEnabled = false; doing.text = "Cancelling…" }
    private fun load(uri: Uri) = bring(uri, null)
    /** A newer version of the same avatar: only the file and the picture change, name and sliders stay. */
    private fun replace(id: String, uri: Uri) = bring(uri, id)
    private fun bring(uri: Uri, to: String?) {
        if (bringing != null || working || stage.recorder != null) return
        val job = Bringing(); bringing = job; if (page.visibility == View.VISIBLE) closePage(); work(true); circle.face = null; step(1, "Reading the file")
        files.execute {
            fun over(then: () -> Unit) = runOnUiThread { bringing = null; if (isFinishing || isDestroyed) return@runOnUiThread; work(false); then() }
            try {
                val name = avatarName(fileName(uri)); workshop().listFiles()?.forEach { it.delete() }
                val copy = File(workshop(), "whole.tmp")
                contentResolver.openInputStream(uri)!!.use { i -> copy.outputStream().use { o -> val b = ByteArray(1 shl 16); var n = 0L
                    while (true) { val k = i.read(b); if (k < 0) break; if (job.stop) throw Cancelled(); n += k; require(n < 500_000_000) { "it is larger than 500 MB" }; o.write(b, 0, k) } } }
                val data = java.io.RandomAccessFile(copy, "r").use { it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, it.length()) }
                if (!Import.whole(data)) { // only a head already, so it is used as it is
                    require(copy.length() < 60_000_000) { "it is ${copy.length() / 1_000_000} MB" }
                    val b = copy.readBytes(); if (to == null) add(b, name) else swapFile(to, b); over {}; return@execute
                }
                var told = 0L
                val head = Import.head(data, File(workshop(), "points.tmp")) { n, f -> if (job.stop) throw Cancelled(); val now = SystemClock.elapsedRealtime()
                    if (now - told > 80) { told = now; runOnUiThread { if (bringing === job && !job.stop) step(n, if (n == 1) "Reading the file" else "Taking the head", if (n == 1) -1f else f) } } }
                val bare = File(workshop(), "bare.glb"); head.save(bare); copy.delete()
                val d = Draft(head, name, to, Avatar(bare.readBytes())); if (job.stop) throw Cancelled()
                // An FBX names its textures but mostly does not hold them. A part without any texture is meant to be plain.
                val lacks = head.paints.any { it.own == null && it.file.isNotEmpty() } || head.paints.all { it.own == null }
                over { draft = d; if (lacks) texturePage() else bringIn() }
            } catch (e: Throwable) {
                workshop().listFiles()?.forEach { it.delete() }
                over { lastNote = "import failed, $e"; when (e) {
                    is Cancelled -> { if (to == null) open("add"); say("Cancelled.", 1500) }
                    is NoFaceTracking -> note("This avatar can't be used", "It has no face tracking blendshapes, so its face cannot move. Nothing was " + (if (to == null) "added." else "changed."), if (to == null) "Other file" else null) { browse { pick.launch(arrayOf("*/*")) } }
                    is OutOfMemoryError -> note("This avatar can't be used", "It is too large for this phone. Nothing was changed.")
                    is IllegalArgumentException, is java.io.IOException -> note("This file can't be used", "${e.message?.replaceFirstChar { it.uppercase() }}. Nothing was changed.")
                    else -> note("This file can't be used", "The app could not make sense of it. Nothing was changed. Settings, More, Copy results tells more.") } }
            }
        }
    }
    /** A message in the middle of the screen, with a second button if there is something to do next. */
    private fun note(title: String, text: String, more: String? = null, act: () -> Unit = {}) {
        val d = android.app.Dialog(this); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(22), dp(22), dp(22))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.rgb(61, 44, 52)); cornerRadius = dp(26).toFloat() }
            addView(label(title, 21f, 700)); addView(label(text, 15f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(20) })
            addView(LinearLayout(context).apply { addView(pill(if (more == null) "OK" else "Close", more == null) { d.dismiss() }, LinearLayout.LayoutParams(0, dp(50), 1f))
                if (more != null) { addView(View(context), dp(10), 1); addView(pill(more, true) { d.dismiss(); act() }, LinearLayout.LayoutParams(0, dp(50), 1f)) } }) })
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); d.show()
        d.window?.setLayout(minOf(dp(340), resources.displayMetrics.widthPixels - dp(48)), -2)
    }
    /** Shows the parts of the new head and which texture each one has. */
    private fun texturePage() {
        val d = draft ?: return; val paints = d.head.paints; val without = paints.indices.filter { it !in d.got && paints[it].own == null }
        open(""); viewing = false; page.visibility = View.VISIBLE; if (!editing) { camera.stop(); stage.forgetFrames(); deaf() }; page.removeAllViews()
        val face = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; contentDescription = "Preview of ${d.name}" }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        paints.forEachIndexed { i, p -> val got = d.got[i]?.second ?: if (p.own != null) "In the file" else null
            rows.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(62); isFocusable = true; background = Style.box(Color.TRANSPARENT, dp(12).toFloat()); asButton()
                contentDescription = "${plain(p.name)}, ${got ?: "no texture yet"}"; setOnClickListener { chooseTexture(i) }
                addView(FrameLayout(context).apply { background = Style.box(Color.argb(34, 255, 255, 255), dp(11).toFloat()); addView(if (got != null) android.widget.ImageView(context).apply { setImageDrawable(Icon(Icon.CHECK, dp(22))); scaleType = android.widget.ImageView.ScaleType.CENTER } else label("?", 15f, 600).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })
                addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(label(plain(p.name), 15f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    addView(label(got ?: if (p.file.isEmpty()) "No texture yet" else "No texture yet, was ${p.file}", 13f, 400).apply { alpha = .8f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(label(if (got != null) "Change" else "Choose", 15f, 600).apply { setTextColor(Color.rgb(255, 182, 141)); setPadding(dp(8), 0, 0, 0) }) }) }
        page.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(header("Textures for ${d.name}", null))
            addView(face, LinearLayout.LayoutParams(-1, minOf(dp(190), resources.displayMetrics.heightPixels / 4)))
            addView(label(if (without.isEmpty()) "All parts have their texture." else if (d.got.isEmpty() && without.size == paints.size) "This file has no textures inside. Choose them from the folder you got with the avatar." else "Some parts have no texture yet. They keep a plain colour.", 15f), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(10), dp(14), dp(6)) })
            addView(android.widget.ScrollView(context).apply { setPadding(dp(14), 0, dp(14), 0); addView(rows) }, LinearLayout.LayoutParams(-1, 0, 1f))
            val add = if (d.to == null) "Add" else "Replace"
            if (d.got.isEmpty()) addView(pill("Choose all textures at once", true) { chooseTexture(null) }, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(dp(14), dp(6), dp(14), 0) })
            addView(if (d.got.isEmpty()) label("$add without textures", 15f, 600).apply { gravity = Gravity.CENTER; paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG; isFocusable = true; asButton(); setOnClickListener { bringIn() } } else pill("$add avatar", true) { bringIn() }, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(dp(14), dp(6), dp(14), dp(14)) }) })
        val now = d.got.toMap()
        files.execute { try { if (draft === d) { d.plain.wear = Wear(pictures = now.entries.associate { (i, f) -> paints[i].name to f.first.path }); val b = Portrait.of(d.plain); runOnUiThread { face.setImageBitmap(b) } } } catch (e: Throwable) { android.util.Log.w("IMPORT", "no preview, $e") } }
    }
    private fun chooseTexture(part: Int?) {
        if (testTextures) { takeTextures(getExternalFilesDir(null)!!.listFiles()!!.filter { it.extension in listOf("png", "tga") && it.name.startsWith("Test_") }.map { Uri.fromFile(it) }, part); return }
        // Android does not count every texture file as a picture, so all files are shown.
        if (part == null) pickTextures.launch(arrayOf("*/*")) else { wanted = part; pickTexture.launch(arrayOf("*/*")) }
    }
    /** Copies a chosen texture into the workshop, as a file that Android can read. Runs on the file thread. */
    private fun takeTexture(uri: Uri): File {
        val raw = File(workshop(), "texture.tmp"); val f = File(workshop(), "texture-${System.nanoTime()}.img")
        try {
            contentResolver.openInputStream(uri)!!.use { i -> raw.outputStream().use { o -> val b = ByteArray(1 shl 16); var n = 0L
                while (true) { val k = i.read(b); if (k < 0) break; n += k; require(n < 300_000_000) { "it is larger than 300 MB" }; o.write(b, 0, k) } } }
            val start = raw.inputStream().use { val b = ByteArray(16); val n = it.read(b); b.copyOf(maxOf(0, n)) }
            if (isPicture(start)) { require(raw.length() < 60_000_000) { "it is larger than 60 MB" }; check(raw.renameTo(f)) { "no space to save it" }; return f }
            val data = java.io.RandomAccessFile(raw, "r").use { require(it.length() > 0) { "the file is empty" }; it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, it.length()) }
            require(Targa.isOne(data)) { "the app reads PNG, JPG, TGA and WebP" }
            f.outputStream().buffered(1 shl 16).use { Targa.png(data, it) }; return f
        } catch (e: Throwable) { f.delete(); throw e } finally { raw.delete() }
    }
    /** Takes over chosen textures: for one part, or for all parts whose names fit. */
    private fun takeTextures(uris: List<Uri>, part: Int?) {
        val d = draft ?: run { say("Please choose the avatar file again.", 3000); return }
        files.execute {
            if (uris.size > 1 || part == null) runOnUiThread { say("Reading the textures…", 60_000) }
            val good = LinkedHashMap<String, File>(); val bad = ArrayList<String>(); var big = false
            for (u in uris) { val name = try { fileName(u).ifEmpty { "Texture" } } catch (e: Exception) { "Texture" }
                try { good[name] = takeTexture(u) } catch (e: Throwable) { bad += name; if (e.message?.contains(" MB") == true) big = true } }
            val found = if (part != null) good.entries.firstOrNull()?.let { mapOf(part to it.key) } ?: emptyMap() else d.head.match(good.keys.toList())
            runOnUiThread {
                say(""); if (draft !== d) return@runOnUiThread
                for ((i, n) in found) d.got[i] = good.getValue(n) to n
                texturePage()
                if (bad.isNotEmpty()) note(if (bad.size == 1) "One texture can't be used" else "${bad.size} textures can't be used", bad.take(3).joinToString(", ") + (if (bad.size > 3) " and more" else "") + ". " + (if (big) "Each may have up to 60 MB, or 300 MB as TGA." else "The app reads PNG, JPG, TGA and WebP. Other kinds, such as PSD, have to be saved as PNG first."))
                else if (found.isEmpty()) note("No match found", "The names of these textures don't fit any part. Tap a part to choose its texture yourself.")
            }
        }
    }
    /** The new head is complete: writes it with its textures and puts it on. */
    private fun bringIn() {
        val d = draft ?: return; draft = null; if (page.visibility == View.VISIBLE) closePage()
        work(true); circle.face = null; cancel.visibility = View.INVISIBLE; step(2, "Adding the avatar")
        files.execute {
            fun over(then: () -> Unit) = runOnUiThread { if (isFinishing || isDestroyed) return@runOnUiThread; work(false); then() }
            try {
                val f = File(workshop(), "head.glb"); d.head.save(f, d.got.mapValues { it.value.first }); val b = f.readBytes()
                val lost = d.head.missing; val some = if (lost.isEmpty()) null else "Some face tracking blendshapes are missing. These will not move: ${lost.joinToString(", ")}."
                if (d.to == null) add(b, d.name) { work(false); open("fit"); say("${d.name} added. Set the size here.", 3500); if (some != null) note("${d.name} was added", some) }
                else { swapFile(d.to, b); over { if (some != null) note("The file was replaced", some) } }
            } catch (e: Throwable) { over { lastNote = "import failed, $e"; note("This avatar can't be used", if (e is OutOfMemoryError) "It is too large for this phone. Nothing was changed." else "It could not be saved: ${e.message}. Nothing was changed.") } }
            workshop().listFiles()?.forEach { it.delete() }
        }
    }
    private fun dropDraft() { if (draft == null) return; draft = null; files.execute { workshop().listFiles()?.forEach { it.delete() } } }

    private fun swapFile(id: String, b: ByteArray) {
        if (avatars.toList().none { it.id == id }) return
        val a = Avatar(b); val fresh = File(headFile(id).path + ".new") // the old file goes only after the new one is complete
        fresh.writeBytes(b); check(fresh.renameTo(headFile(id))) { "no space to save it" }
        faceFile(id).delete(); faces.remove(id); forgetShots(id); preview(id, a)
        runOnUiThread { val s = avatars.find { it.id == id } ?: return@runOnUiThread; if (id == active) use(id, a) else drawAvatars(); say("${s.name} has its new file. The settings stayed.", 2500) }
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
    /** What holding an avatar offers. */
    private fun menu(a: Saved) = listOfNotNull(
        "Replace file" to { browse { prefs.edit().putString("swap", a.id).apply(); pickNew.launch(arrayOf("*/*")) } },
        if (avatars.size > 1) "Copy settings from…" to { chooseSource(a) } else null,
        "Rename" to { rename(a) }, "Remove" to { remove(a) })
    private fun chooseSource(to: Saved) {
        val others = avatars.filter { it.id != to.id }
        android.app.AlertDialog.Builder(this).setTitle("Copy to ${to.name} from").setItems(others.map { it.name }.toTypedArray()) { _, i ->
            android.app.AlertDialog.Builder(this).setTitle("Replace the settings of ${to.name}?").setMessage("Its Fit, Face and Light sliders will be set like those of ${others[i].name}. The current values are lost.")
                .setNegativeButton("Cancel", null).setPositiveButton("Copy") { _, _ -> copySettings(others[i], to) }.show() }.show()
    }
    private fun copySettings(from: Saved, to: Saved) {
        prefs.edit().apply { for ((_, g) in Settings.groups) for (s in g) if (s.key !in Settings.shared) { if (prefs.contains(key(s, from.id))) putFloat(key(s, to.id), prefs.getFloat(key(s, from.id), s.normal)) else remove(key(s, to.id)); trial?.remove(key(s, to.id)) } }.apply()
        if (to.id == active) readSliders()
        say("${to.name} now has the settings of ${from.name}.", 2500)
    }
    private fun rename(a: Saved) = askName("Rename avatar", a.name) { a.name = it; keepList(); drawAvatars() }
    private fun askName(title: String, old: String, then: (String) -> Unit) {
        val box = android.widget.EditText(this).apply { setText(old); setSingleLine(); selectAll(); contentDescription = "New name" }
        android.app.AlertDialog.Builder(this).setTitle(title).setView(box).setNegativeButton("Cancel", null)
            .setPositiveButton("Rename") { _, _ -> val n = box.text.toString().replace(Regex("[\\t\\n]"), " ").trim().take(24); if (n.isNotEmpty()) then(n) }.show()
    }
    private fun remove(a: Saved) {
        android.app.AlertDialog.Builder(this).setTitle("Remove ${a.name}?").setMessage("This deletes its head file, settings, skins and looks from the app. The file you loaded it from stays where it is.").setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                avatars.remove(a); faces.remove(a.id); heads.remove(a.id); closets.remove(a.id); files.execute { forgetShots(a.id); headFile(a.id).delete(); File(filesDir, "avatars").listFiles()?.filter { it.name.startsWith("${a.id}-") }?.forEach { it.delete() } }
                prefs.edit().apply { for ((_, g) in Settings.groups) for (s in g) if (s.key !in Settings.shared) remove(key(s, a.id)); remove("wardrobe-${a.id}"); remove("worn-${a.id}") }.apply()
                if (a.id != active) { keepList(); drawAvatars(); return@setPositiveButton }
                val next = avatars.firstOrNull(); if (next != null) switchTo(next.id) else use("", null)
            }.show()
    }

    // ---------- style: what an avatar has on ----------
    private var head: Avatar? = null // the one in use, once it is loaded
    private var choosing = false // the list of pieces is open
    private val closets = HashMap<String, Wardrobe>()
    private fun closet(id: String = active) = closets.getOrPut(id) { Wardrobe(prefs.getString("wardrobe-$id", null)) }
    private fun keepCloset(id: String) = prefs.edit().putString("wardrobe-$id", closet(id).text()).apply()
    private fun savedWorn(id: String) = Worn.of(prefs.getString("worn-$id", null))
    private fun worn(id: String = active) = tried[id] ?: savedWorn(id)
    /** The same with the picture files looked up, for drawing. */
    private fun wear(id: String, w: Worn = worn(id)) = Wear(w.off, closet(id).skins.find { it.id == w.skin }?.pictures?.mapValues { File(File(filesDir, "avatars"), it.value).path } ?: emptyMap(), w.shapes.mapValues { it.value / 100f })
    /** Puts something on the avatar in use. Like the sliders, it counts only for the open file or paused video until the user keeps it. */
    private fun put(w: Worn) { hold(w); dress(); drawAvatars() }
    private fun hold(w: Worn) { if (trial != null) tried[active] = w else prefs.edit().putString("worn-$active", w.json().toString()).apply() }
    private fun dress() {
        val a = head ?: return
        a.wear = wear(active); stage.requestRender()
        main.removeCallbacks(redraw); main.postDelayed(redraw, 1500)
    }
    private fun offered(a: Avatar) = (closet().chosen ?: a.extras().toSet()).let { c -> a.pieces.filter { it in c } }
    /** The shapes that get a slider. */
    private fun sliders(a: Avatar) = (closet().sliders ?: a.likelyShapes().toSet()).let { c -> a.ownShapes.filter { it in c } }
    private fun plain(piece: String) = piece.replace('_', ' ').trim().ifEmpty { piece }
    private fun saveLook() {
        val c = closet(); val now = worn()
        c.looks.find { it.worn == now }?.let { say("Already saved as ${it.name}", 1800); return }
        val n = c.freeName(c.skinName(now.skin)); c.looks += SavedLook(n, now); keepCloset(active); fill(); say("Look saved as $n", 1800)
    }
    private fun choices(title: String, vararg list: Pair<String, () -> Unit>?) { val l = list.filterNotNull(); android.app.AlertDialog.Builder(this).setTitle(title).setItems(l.map { it.first }.toTypedArray()) { _, i -> l[i].second() }.show() }
    private fun lookMenu(l: SavedLook) { val id = active; choices(l.name, "Rename" to { askName("Rename look", l.name) { l.name = it; keepCloset(id); fill() } }, "Remove" to { closet(id).looks.remove(l); keepCloset(id); fill() }) }
    private fun skinMenu(s: Skin) { val id = active; choices(s.name,
        if ((head?.surfaces?.size ?: 0) > 1) "Add a texture for another piece" to { addSkin(s.id) } else null,
        "Rename" to { askName("Rename skin", s.name) { s.name = it; keepCloset(id); fill() } }, "Remove" to { removeSkin(id, s) }) }
    private fun removeSkin(id: String, s: Skin) {
        val n = closet(id).looks.count { it.worn.skin == s.id }
        android.app.AlertDialog.Builder(this).setTitle("Remove ${s.name}?").setMessage("This deletes the skin from the app" + (if (n == 0) "" else if (n == 1) ", and the look that uses it" else ", and the $n looks that use it") + ". The texture you loaded it from stays where it is.").setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                val c = closet(id); c.skins.remove(s); c.looks.removeAll { it.worn.skin == s.id }; keepCloset(id)
                savedWorn(id).let { if (it.skin == s.id) prefs.edit().putString("worn-$id", it.copy(skin = "").json().toString()).apply() }; tried[id]?.let { if (it.skin == s.id) tried[id] = it.copy(skin = "") }
                dress(); drawAvatars(); files.execute { s.pictures.values.forEach { File(File(filesDir, "avatars"), it).delete() } }
            }.show()
    }
    /** Asks the phone for a picture: for a new skin, or for one more piece of the skin with this id. */
    private fun addSkin(to: String) = browse { prefs.edit().putString("skinfor", "$active\t$to").apply(); pickSkin.launch(arrayOf("*/*")) }
    private fun loadSkin(id: String, to: String, uri: Uri) {
        say("Loading the texture…", 60_000)
        files.execute { try { val f = takeTexture(uri); val b = try { f.readBytes() } finally { f.delete() }; newSkin(id, to, b, avatarName(fileName(uri))) } catch (e: Throwable) { runOnUiThread { say("Could not use this texture: ${e.message}", 5000) } } }
    }
    /** Runs on the file thread. A skin can hold one picture for each material, so the user says what this one is for. */
    private fun newSkin(id: String, to: String, b: ByteArray, name: String) {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
        require(o.outWidth > 0 && o.outHeight > 0) { "the app reads PNG, JPG, TGA and WebP" }
        val a = Avatar(headFile(id).readBytes()); val list = a.surfaces; var at = a.surfaceFor(name)
        val file = File(File(filesDir, "avatars"), "$id-skin-${java.lang.Long.toString(System.currentTimeMillis(), 36)}.img"); file.writeBytes(b)
        runOnUiThread {
            say("", 0); if (isFinishing || isDestroyed || avatars.none { it.id == id }) { file.delete(); return@runOnUiThread }
            if (list.size < 2) { keepSkin(id, to, list[at].first, file, name); return@runOnUiThread }
            android.app.AlertDialog.Builder(this).setTitle("What is this texture for?").setSingleChoiceItems(list.map { (m, p) -> p.joinToString(", ", transform = ::plain) + " ($m)" }.toTypedArray(), at) { _, i -> at = i }
                .setNegativeButton("Cancel") { _, _ -> file.delete() }.setOnCancelListener { file.delete() }.setPositiveButton("Use") { _, _ -> keepSkin(id, to, list[at].first, file, name) }.show()
        }
    }
    private fun keepSkin(id: String, to: String, material: String, file: File, name: String) {
        val c = closet(id); val old = c.skins.find { it.id == to }
        if (old != null) { val gone = old.pictures[material]; old.pictures += material to file.name; files.execute { forgetShots(id); if (gone != null) File(file.parentFile, gone).delete(); runOnUiThread { drawAvatars() } } }
        val s = old ?: Skin(file.name.substringAfterLast("-").substringBefore("."), name, mapOf(material to file.name)).also { c.skins += it }
        keepCloset(id); if (id == active) put(worn().copy(skin = s.id)); say(if (old == null) "$name added." else "Texture added to ${s.name}.", 1800)
    }

    // Small round pictures of an avatar in a style, drawn once and kept as files.
    private val shots = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    private val wholes = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()
    private val asked = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun shotKey(id: String, w: Worn) = "$id\t${w.skin}\t${w.off.sorted().joinToString("\t")}" + w.shapes.toSortedMap().entries.joinToString("") { "\n${it.key}=${it.value}" }
    private fun shotFile(id: String, k: String) = File(File(filesDir, "avatars"), "$id-look-${java.util.UUID.nameUUIDFromBytes(k.toByteArray())}.png")
    private fun shot(id: String, w: Worn) = if (w == Worn()) faces[id] else shots[shotKey(id, w)]
    private val redraw = Runnable { if (active.isNotEmpty() && (current == null || paused)) { if (shot(active, worn()) != null) drawAvatars() else shoot(active, listOf(worn())); tidyShots(active) } }
    /** Every place of a slider has a picture of its own, so only those of saved looks, skins and what is on now are kept. */
    private fun tidyShots(id: String) {
        val keep = (closet(id).looks.map { it.worn } + closet(id).skins.map { Worn(it.id) } + worn(id) + savedWorn(id)).map { shotKey(id, it) }.toSet()
        files.execute {
            for (m in listOf(shots, wholes)) m.keys.removeAll { it.startsWith("$id\t") && it !in keep }
            synchronized(asked) { asked.removeAll { it.startsWith("$id\t") && it !in keep } }
            val names = keep.map { shotFile(id, it).name }.toSet(); File(filesDir, "avatars").listFiles()?.filter { it.name.startsWith("$id-look-") && it.name !in names }?.forEach { it.delete() }
        }
    }
    /** Draws the ones that are missing; the screen shows them once they are ready. */
    private fun shoot(id: String, wanted: List<Worn>) {
        val jobs = wanted.filter { it != Worn() && asked.add(shotKey(id, it)) }.map { shotKey(id, it) to wear(id, it) }
        if (jobs.isEmpty()) return
        files.execute {
            var a: Avatar? = null
            for ((k, w) in jobs) try {
                val f = shotFile(id, k)
                val b = (if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path) else null) ?: Portrait.of((a ?: Avatar(headFile(id).readBytes()).also { a = it }).also { it.wear = w })?.also { p -> f.outputStream().use { p.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } ?: continue
                wholes[k] = b; shots[k] = Portrait.face(b)
            } catch (e: Throwable) { android.util.Log.w("AVATAR", "look", e) }
            runOnUiThread { if (!isDestroyed) drawAvatars() }
        }
    }
    /** After an avatar or a skin got another file. Runs on the file thread. */
    private fun forgetShots(id: String) {
        for (m in listOf(shots, wholes)) m.keys.removeAll { it.startsWith("$id\t") }
        synchronized(asked) { asked.removeAll { it.startsWith("$id\t") } }
        File(filesDir, "avatars").listFiles()?.filter { it.name.startsWith("$id-look-") }?.forEach { it.delete() }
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
        if (coaching || editing) return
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

    private var heat: Heat? = null
    /** Runs the live picture with one part changed at a time, see Heat. The back button stops it. */
    private fun heatTest(seconds: Int) {
        if (coaching || editing || count > 0 || starting || saving || snapping || stage.recorder != null) return
        if (avatars.isEmpty()) { say("Add an avatar first.", 2000); return }
        if (!auto && getSystemService(android.os.BatteryManager::class.java).isCharging) { say("Please unplug the phone first. The test reads the battery.", 5000); return }
        if (!auto && getSystemService(PowerManager::class.java).isPowerSaveMode) { say("Please turn off power saving first.", 5000); return }
        coaching = true; open(""); paint()
        heat = Heat(this, stage, camera, seconds, prefs.getBoolean("soft", false), { say(it, 3000) }, { prefs.edit().putString("heat", it).apply() }) { why ->
            heat = null; coaching = false; paint(); startCamera()
            say(if (why == "finished") "Heat test done. Tap Settings, More, Copy results." else "Heat test $why. What it measured so far is in Copy results.", 30_000)
        }.also { it.start() }
    }

    private fun hdNote() = "Quality ${if (prefs.getBoolean("hd", false)) "1080p" else "720p"}, countdown ${prefs.getInt("wait", 3)} s, blur ${if (stage.hideLost) "on" else "off"}"
    private fun copy() { Thread {
        val l = lenses(applicationContext); android.util.Log.i("LENSES", l)
        // Names and sizes only, nothing of the avatar itself.
        val a = try { stage.avatar?.contents { val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }; android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size, o); "${o.outWidth} × ${o.outHeight}" } } catch (e: Throwable) { "Pieces: could not be read, $e" }
        a?.lines()?.forEach { android.util.Log.i("PIECES", it) }
        runOnUiThread { if (!isDestroyed) copy(listOfNotNull(l, a).joinToString("\n")) }
    }.start() }
    private fun copy(more: String) {
        val s = stage.stats(); val p = getSystemService(PowerManager::class.java)
        val heat = if (Build.VERSION.SDK_INT >= 29) listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrElse(p.currentThermalStatus) { "?" } else "unknown"
        val t = listOf("Native app ${packageManager.getPackageInfo(packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${if (camera.front) "front" else "back"} camera ${s.w} × ${s.h}",
            "Pictures/s: ${s.shown}, head updates/s: ${s.tracked}, delay ms: ${s.delay}, tracking ms: ${s.tracking}, draw ms: ${String.format(Locale.US, "%.1f", s.draw)}, power saving ${if (p.isPowerSaveMode) "ON" else "off"}, heat $heat",
            "Live voice: " + (if (prefs.getBoolean("ear", false)) "on" + (ear?.problem?.let { ", $it" } ?: "") else "off"),
            "Last video or picture: " + (current?.let { "still running [" + it.note() + "]" } ?: lastNote.ifEmpty { "none" }),
            "Avatar: ${activeName()}, ${avatars.size} saved. ${hdNote()}",
            "Sliders: " + Settings.groups.flatMap { it.second }.joinToString(", ") { "${it.key} ${Settings[it.key]}".removeSuffix(".0") },
            "Learned: " + (if (!Face.learn) "off" else listOf("jawOpen", "lipGap", "lipCorner", "mouthSmileLeft", "mouthFrownLeft", "mouthPucker", "mouthUpperUpLeft", "browInnerUp", "browDownLeft", "eyeBlinkLeft", "eyeWideLeft").mapNotNull { k -> Face.habits.ranges[k]?.let { "$k ${if (k == "lipCorner") "%.3f".format(Locale.US, it[0]) else "${Math.round(it[0] * 100)}-${Math.round(it[1] * 100)}"} (${Math.round(it[2] * 100)}/${Math.round(it[3] * 100)}%)" } }.joinToString(", ").ifEmpty { "nothing yet" }),
            "Calibrated: " + (Face.most.entries.joinToString(", ") { "${it.key} ${Math.round((Face.calm?.get(it.key) ?: 0f) * 100)}-${Math.round(it.value * 100)}" }.ifEmpty { "no" })).plus(more).plus(listOfNotNull(prefs.getString("heat", null))).joinToString("\n")
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("results", t)); say("Copied. Paste it into the chat.", 1500)
    }
}
