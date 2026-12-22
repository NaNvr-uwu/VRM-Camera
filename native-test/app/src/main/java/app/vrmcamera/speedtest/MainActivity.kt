package app.vrmcamera.speedtest

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.util.Locale
import java.util.concurrent.Executors

/** One way of running the tracker. `free` ignores the camera's speed limit and reuses the last picture. */
private class Setup(val name: String, val delegate: Delegate, val shapes: Boolean, val free: Boolean)

/** Measures how fast MediaPipe follows a face natively. Pictures are shown together with their own dots, so what you see is the real delay. */
class MainActivity : ComponentActivity() {
    private val setups = listOf(
        Setup("GPU, live camera", Delegate.GPU, true, false),
        Setup("CPU, live camera", Delegate.CPU, true, false),
        Setup("GPU, top speed", Delegate.GPU, true, true),
        Setup("CPU, top speed", Delegate.CPU, true, true),
        Setup("GPU, top speed, no expressions", Delegate.GPU, false, true),
        Setup("CPU, top speed, no expressions", Delegate.CPU, false, true),
    )
    // The tracker must be created, used and closed on one thread.
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var face: FaceView
    private lateinit var status: TextView
    private lateinit var results: TextView
    private lateinit var run: Button
    private var permissionThen: () -> Unit = {}
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) permissionThen() else status.text = "The test needs the camera. Allow it in Android settings, then try again."
    }

    // Used on the worker thread only.
    private var tracker: FaceLandmarker? = null
    private var setup = setups[0]
    private var index = -1
    private var startedAt = 0L
    private var stamp = 0L
    private var testing = false
    private val prepare = ArrayList<Double>()
    private val track = ArrayList<Double>()
    private val age = ArrayList<Double>()
    private var found = 0
    private var cameraFrames = 0
    private val lines = ArrayList<String>()
    @Volatile private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pad = (16 * resources.displayMetrics.density).toInt()
        face = FaceView(this)
        status = TextView(this).apply { textSize = 18f; text = "Turn off power saving, let the phone cool down, then tap Run test and keep your face in view for about 45 seconds." }
        results = TextView(this).apply { textSize = 15f; setTextIsSelectable(true) }
        run = Button(this).apply { text = "Run test"; setOnClickListener { withCamera { begin() } } }
        val copy = Button(this).apply {
            text = "Copy results"
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("results", results.text))
                status.text = if (results.text.isEmpty()) "Run the test first." else "Copied. Paste it into the chat."
            }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad * 3)
            addView(face, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * .5).toInt()))
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pad })
            addView(LinearLayout(context).apply { addView(run); addView(copy) })
            addView(results)
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun withCamera(then: () -> Unit) {
        permissionThen = then
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) then() else ask.launch(Manifest.permission.CAMERA)
    }

    private var cameraOn = false
    private fun begin() {
        run.isEnabled = false
        results.text = ""
        worker.execute { lines.clear(); lines += header(); index = -1; testing = true; next() }
        if (cameraOn) return
        cameraOn = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                val analysis = ImageAnalysis.Builder().setResolutionSelector(size)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(worker, ::onPicture)
                future.get().unbindAll()
                future.get().bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
            } catch (e: Exception) {
                cameraOn = false; run.isEnabled = true
                status.text = "The camera could not start: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun header(): String {
        val power = getSystemService(PowerManager::class.java)
        return "Native speed test 1, ${Build.MANUFACTURER} ${Build.MODEL} (${Build.HARDWARE}), Android ${Build.VERSION.RELEASE}, power saving ${if (power.isPowerSaveMode) "ON" else "off"}, ${heat()}"
    }
    private fun heat(): String {
        if (Build.VERSION.SDK_INT < 29) return "heat unknown"
        val s = getSystemService(PowerManager::class.java).currentThermalStatus
        return "heat " + (listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrNull(s) ?: "$s")
    }

    /** Closes the finished setup and opens the next one that works. */
    private fun next() {
        tracker?.close(); tracker = null
        while (++index < setups.size) {
            setup = setups[index]
            show("Test ${index + 1} of ${setups.size}: ${setup.name}")
            try {
                val base = BaseOptions.builder().setModelAssetPath("face_landmarker.task").setDelegate(setup.delegate).build()
                tracker = FaceLandmarker.createFromOptions(this, FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(base).setRunningMode(RunningMode.VIDEO).setNumFaces(1)
                    .setOutputFaceBlendshapes(setup.shapes).setOutputFacialTransformationMatrixes(true).build())
                reset(); startedAt = SystemClock.elapsedRealtime()
                return
            } catch (e: Throwable) { lines += "${setup.name}: failed, ${e.message?.take(120)}" }
        }
        testing = false
        lines += "At the end: ${heat()}"
        val text = lines.joinToString("\n")
        runOnUiThread { results.text = text; status.text = "Done. Tap Copy results."; run.isEnabled = true }
    }
    private fun reset() { prepare.clear(); track.clear(); age.clear(); found = 0; cameraFrames = 0 }

    private fun onPicture(image: ImageProxy) {
        val taken = image.imageInfo.timestamp
        val a = System.nanoTime()
        val upright: Bitmap
        image.use {
            if (!testing || closed || tracker == null) return
            val raw = it.toBitmap()
            upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }, true)
        }
        cameraFrames++
        val prepared = ms(a)
        try {
            if (setup.free) {
                // Run flat out on this picture for a moment, then let the camera deliver a newer one.
                val until = SystemClock.elapsedRealtime() + 400
                var last: FaceLandmarkerResult? = null
                while (SystemClock.elapsedRealtime() < until && !closed) last = measure(upright, 0.0)
                last?.let { face.show(upright, it) }
            } else {
                val r = measure(upright, prepared)
                // Camera clocks differ between phones; only a believable age is counted.
                val old = (SystemClock.elapsedRealtimeNanos() - taken) / 1e6
                val old2 = (System.nanoTime() - taken) / 1e6
                listOf(old, old2).firstOrNull { it in 0.0..1000.0 }?.let { age += it }
                face.show(upright, r)
            }
        } catch (e: Throwable) {
            lines += "${setup.name}: stopped, ${e.message?.take(120)}"
            next(); return
        }
        val spent = SystemClock.elapsedRealtime() - startedAt
        if (!warm && spent > WARM) { warm = true; reset(); startedAt = SystemClock.elapsedRealtime() }
        else if (warm && spent > MEASURE) { finish(spent); warm = false; next() }
    }
    private var warm = false

    private fun measure(b: Bitmap, prepared: Double): FaceLandmarkerResult {
        stamp = maxOf(stamp + 1, SystemClock.uptimeMillis())
        val t = System.nanoTime()
        val r = tracker!!.detectForVideo(BitmapImageBuilder(b).build(), stamp)
        track += ms(t); prepare += prepared
        if (r.faceLandmarks().isNotEmpty()) found++
        return r
    }

    private fun finish(spent: Long) {
        val n = track.size
        val rate = if (setup.free) 1000.0 / (track.sum() / n) else n * 1000.0 / spent
        lines += String.format(Locale.US, "%s: %.1f updates/s, tracking %.1f ms (slowest 10%%: %.1f)%s, face in %d of %d%s",
            setup.name, rate, mid(track, .5), mid(track, .9),
            if (setup.free) "" else String.format(Locale.US, ", preparing %.1f ms, delay from camera %s", mid(prepare, .5), if (age.isEmpty()) "unknown" else String.format(Locale.US, "%.0f ms", mid(age, .5))),
            found, n, if (setup.free) "" else ", " + heat())
        val text = lines.joinToString("\n")
        runOnUiThread { results.text = text }
    }
    private fun mid(a: List<Double>, q: Double) = if (a.isEmpty()) 0.0 else a.sorted()[((a.size - 1) * q).toInt()]
    private fun ms(from: Long) = (System.nanoTime() - from) / 1e6
    private fun show(t: String) = runOnUiThread { status.text = t }

    override fun onDestroy() {
        closed = true
        worker.execute { tracker?.close(); tracker = null }
        worker.shutdown()
        super.onDestroy()
    }

    private companion object { const val WARM = 1500L; const val MEASURE = 5000L }
}

/** Shows a picture, mirrored like a selfie, with the dots found in that same picture. */
private class FaceView(context: Context) : View(context) {
    private class Shot(val picture: Bitmap, val dots: FloatArray)
    @Volatile private var shot: Shot? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dot = Paint().apply { color = Color.rgb(255, 106, 61); strokeWidth = 5f; strokeCap = Paint.Cap.ROUND }

    fun show(b: Bitmap, r: FaceLandmarkerResult) {
        val p = r.faceLandmarks().firstOrNull()
        shot = Shot(b, FloatArray((p?.size ?: 0) * 2) { i -> p!![i / 2].let { if (i % 2 == 0) it.x() else it.y() } })
        postInvalidateOnAnimation()
    }
    override fun onDraw(canvas: Canvas) {
        val s = shot ?: return
        val k = minOf(width / s.picture.width.toFloat(), height / s.picture.height.toFloat())
        val w = s.picture.width * k; val h = s.picture.height * k; val x = (width - w) / 2; val y = (height - h) / 2
        canvas.save(); canvas.scale(-1f, 1f, width / 2f, 0f)
        canvas.drawBitmap(s.picture, null, RectF(x, y, x + w, y + h), paint)
        canvas.drawPoints(FloatArray(s.dots.size) { i -> if (i % 2 == 0) x + s.dots[i] * w else y + s.dots[i] * h }, dot)
        canvas.restore()
    }
}
