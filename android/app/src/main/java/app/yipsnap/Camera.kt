package app.yipsnap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.sqrt

/** One camera picture together with the face found in exactly that picture. */
class Frame(val picture: Bitmap, val turn: Int, val mirror: Boolean, val taken: Long, val born: Long) {
    var head: FloatArray? = null
    var raw: Map<String, Float>? = null
    var light: Light? = null
    /** Finished expressions, for pictures out of a clip whose neighbours and sound are known. */
    var shapes: (() -> Map<String, Float>?)? = null
    var ready = 0L
    var tracking = 0f
    var hide = false
    /** Width and height once upright. */
    val w get() = if (turn % 180 == 0) picture.width else picture.height
    val h get() = if (turn % 180 == 0) picture.height else picture.width
}

/** Camera to tracker. One thread copies pictures so the camera never waits, a second one follows the face. */
class Camera(private val context: Context, private val owner: LifecycleOwner, private val onFrame: (Frame) -> Unit, private val onZoom: (Boolean) -> Unit, private val onProblem: (String) -> Unit) {
    private val copier = Executors.newSingleThreadExecutor { Thread(it, "copy") }
    private val follower = Executors.newSingleThreadExecutor { Thread(it, "track") }
    private val queued = AtomicInteger(0)
    private val spare = ConcurrentLinkedQueue<Bitmap>()
    private var made = 0
    private var tight: ByteBuffer? = null
    private var tracker: Follower? = null
    private var small: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var stamp = 0L
    private var count = 0
    @Volatile var came = 0; private set
    @Volatile var skipped = 0; private set
    fun note() = "camera $came starts $session skipped $skipped queued ${queued.get()} made $made spare ${spare.size} zoom ${"%.2f".format(Locale.US, now)} of ${"%.2f".format(Locale.US, zoom)}${if (wide) " wide" else ""} exposure $exposure focus ${if (auto) "auto" else "by hand"}${if (locked) " locked" else ""} lens $lens of $nearest aimed $result"
    @Volatile private var closed = false
    @Volatile var front = true; private set
    @Volatile private var session = 0

    init { follower.execute { open() } }

    private fun open() = try { tracker = Follower(context) } catch (e: Throwable) { onProblem("Face tracking could not start: ${e.message}") }

    /** Why the way of tracking asked for did not work; null if it could. */
    @Volatile var trouble: String? = null; private set
    /** For the heat test: follows the face on the graphics chip, on this many parts of the processor or, as usual, as the library decides. */
    fun engine(chip: Boolean, threads: Int = 0) { trouble = null; follower.execute {
        if (closed) return@execute
        tracker?.close(); tracker = null
        if (chip || threads > 0) try { tracker = Follower(context, chip = chip, threads = threads) } catch (e: Throwable) { trouble = e.message?.replace('\n', ' ')?.take(120) ?: "$e" }
        if (tracker == null) open()
    } }
    private var lastFound: Found? = null

    /** Takes single large pictures. Always there, so that changing between video and picture does not restart the camera. */
    private var stills: ImageCapture? = null

    @OptIn(ExperimentalCamera2Interop::class)
    fun start(useFront: Boolean, large: Boolean) {
        if (useFront != front) { zoom = 1f; now = 1f; wide = false; live = null }
        front = useFront; big = large; val id = ++session; main.removeCallbacks(change)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (closed || id != session) return@addListener
            try {
                val provider = future.get()
                if (!useFront && other == null) other = findWidest()
                val choice = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else if (wide) CameraSelector.Builder().requireLensFacing(CameraSelector.LENS_FACING_BACK)
                    .addCameraFilter { l -> l.filter { Camera2CameraInfo.from(it).cameraId == other?.id } }.build() else CameraSelector.DEFAULT_BACK_CAMERA
                val builder = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy(Trial.size ?: if (large) Size(1920, 1080) else Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                val more = Camera2Interop.Extender(builder)
                more.setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(s: CameraCaptureSession, q: CaptureRequest, r: TotalCaptureResult) { r.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { lens = it } } })
                // Keep 30 pictures a second in dim light where the camera offers it.
                if (provider.getCameraInfo(choice).supportedFrameRateRanges.contains(Range(30, 30)))
                    more.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                val analysis = builder.build()
                analysis.setAnalyzer(copier) { take(it, useFront) }
                provider.unbindAll(); stills = null; if (useFront != side) { auto = true; side = useFront }; letGo(); live = null; lens = -1f
                if (Trial.stills) try {
                    val c = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setFlashMode(ImageCapture.FLASH_MODE_OFF)
                        .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(ResolutionStrategy(Size(3840, 2160), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build()
                    ready(provider.bindToLifecycle(owner, choice, analysis, c), analysis); stills = c; return@addListener
                } catch (_: Exception) { provider.unbindAll() } // this phone cannot do both at once: pictures then come from the live view
                ready(provider.bindToLifecycle(owner, choice, analysis), analysis)
            } catch (e: Exception) {
                if (wide) { other = Lens("", 1f); wide = false; zoom = 1f; now = 1f; start(useFront, large); onZoom(true) } // the wide lens cannot be used on this phone
                else onProblem("The camera could not start: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    // ---------- focus and exposure; all of this runs on the main thread ----------
    private val main = Handler(Looper.getMainLooper())
    private var live: androidx.camera.core.Camera? = null
    private var eye: ImageAnalysis? = null
    private var side = true
    /** The camera focuses by itself; otherwise the Distance slider does it. */
    var auto = true; private set
    /** Focus and exposure stay as they are. */
    var locked = false; private set
    private var frozen = false // the lock has reached the camera
    private var kept = -1f // where the lens stood when it was locked without a tap
    private var aims = 0
    // The lens counts in dioptres: 0 is far away, `nearest` the closest it can do. A lens that cannot move has 0 there.
    @Volatile private var lens = -1f
    private var nearest = 0f
    private var exposure = "none"; private var result = "never"
    val canFocus get() = nearest > 0

    // Android forgets exposure and focus whenever the camera closes, so they are set again each time it opens.
    private val opening = Observer<CameraState> { if (it.type == CameraState.Type.OPEN) { expose(); hold(); magnify() } }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun ready(c: androidx.camera.core.Camera, a: ImageAnalysis) {
        live = c; eye = a
        nearest = try { Camera2CameraInfo.from(c.cameraInfo).getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f } catch (_: Exception) { 0f }
        c.cameraInfo.cameraState.removeObserver(opening); c.cameraInfo.cameraState.observe(owner, opening)
        c.cameraInfo.zoomState.value?.let { low = it.minZoomRatio; high = it.maxZoomRatio }
        now = reach(); expose(); hold(); magnify(); onZoom(false); if (!lensFits()) zoomTo(zoom)
    }

    // ---------- zoom; all of this runs on the main thread ----------
    /** A lens at the back that sees more than the normal one. `size` is how large things look through it, compared with the normal lens. */
    private class Lens(val id: String, val size: Float)
    private var other: Lens? = null
    private var big = false
    private var wide = false // the wide lens is in use
    private var low = 1f; private var high = 1f // what the lens in use can do by itself
    /** What is wanted. The camera glides there, so that a video does not jump. */
    var zoom = 1f; private set
    private var now = 1f
    private var last = 0L
    /** A recording keeps its lens, because changing it stops the picture for a moment. */
    var recording = false; set(v) {
        if (field == v) return
        field = v; main.removeCallbacks(change); if (!v && live != null) zoomTo(zoom)
    }
    private val unit get() = if (wide) other?.size ?: 1f else 1f
    private val widestView get() = if (front) 1f else other?.size ?: 1f
    private val least get() = if (wide || !recording) minOf(low * unit, widestView) else low
    private val most get() = if (wide && !recording) MOST else minOf(MOST, high * unit)
    fun allows(z: Float) = z > least - .01f && z < most + .01f
    /** Where the slider has marks: the widest view, then 1, 2, 3 and 4. Fewer than two mean that this camera cannot zoom. */
    fun marks(): List<Float> { val w = minOf(low * unit, widestView); return (if (w < .95f) listOf(w) else emptyList()) + (1..MOST.toInt()).map { it.toFloat() }.filter { it < most + .01f } }
    /** The nearest the lens in use can come to what is wanted. */
    private fun reach() = zoom.coerceIn(low * unit, maxOf(low, high) * unit)

    fun zoomTo(z: Float) {
        zoom = z.coerceIn(least, maxOf(least, most))
        if (live == null) return
        // Below 1 the wide lens takes over, but only after a moment, so that passing by does not switch to and fro.
        if (!lensFits()) { if (!main.hasCallbacks(change)) main.postDelayed(change, 150) } else main.removeCallbacks(change)
        main.removeCallbacks(glide); glide.run()
    }
    private fun lensFits() = front || recording || widestView > .95f || wide == zoom < .995f
    private val change = Runnable { if (!closed && !lensFits()) { wide = !wide; onZoom(true); live = null; start(front, big) } }
    private val glide = object : Runnable {
        override fun run() {
            if (closed || live == null) return
            val t = SystemClock.uptimeMillis(); val wait = last + 33 - t
            if (wait > 0) { main.postDelayed(this, wait); return }
            last = t; val to = reach(); val left = to / now
            if (left in .995f..1.005f) now = to else { now *= left.pow(.35f); main.postDelayed(this, 33) }
            magnify()
        }
    }
    private fun magnify() { live?.cameraControl?.setZoomRatio((now / unit).coerceIn(low, maxOf(low, high))) }

    /** Compares how much the lenses at the back see. */
    private fun findWidest(): Lens {
        val m = context.getSystemService(CameraManager::class.java)
        fun view(id: String): Float? = try {
            val c = m.getCameraCharacteristics(id); val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull(); val s = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK || f == null || s == null) null else s.width / f
        } catch (_: Exception) { null }
        val all = try { m.cameraIdList.mapNotNull { id -> view(id)?.let { id to it } } } catch (_: Exception) { emptyList() }
        val normal = all.firstOrNull() ?: return Lens("", 1f); val w = all.maxBy { it.second }; val size = normal.second / w.second
        return if (size < .85f) Lens(w.first, size) else Lens("", 1f)
    }

    /** Passes the Exposure slider on. */
    fun expose() {
        val c = live ?: return; val s = c.cameraInfo.exposureState
        if (!s.isExposureCompensationSupported) { exposure = "fixed"; return }
        val r = s.exposureCompensationRange; val i = Math.round(Settings["ev"] / s.exposureCompensationStep.toFloat()).coerceIn(r.lower, r.upper)
        exposure = "$i of ${r.lower} to ${r.upper}"; c.cameraControl.setExposureCompensationIndex(i)
    }

    /** Passes the Distance slider and the lock on. `free` lets the camera focus by itself for a moment. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun hold(free: Boolean = false) {
        val c = live ?: return; val b = CaptureRequestOptions.Builder(); val far = 1 - Settings["distance"] / 100
        val at = if (!canFocus || free) -1f else if (!auto) nearest * far * far else if (frozen) kept else -1f
        if (at >= 0) { b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF); b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, at) }
        if (frozen) { b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true); b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true) }
        Camera2CameraControl.from(c.cameraControl).setCaptureRequestOptions(b.build())
    }
    /** Moves the Distance slider to where the lens stands now. */
    private fun read() { if (canFocus && lens >= 0) Settings["distance"] = Math.round(100 * (1 - sqrt((lens / nearest).coerceIn(0f, 1f)))).toFloat() }

    /** Focuses and measures the light at this place of the camera's own picture, and keeps both if `lock` is set. */
    fun aim(at: FloatArray, lock: Boolean, done: () -> Unit) {
        val c = live ?: return; val id = ++aims; locked = lock; frozen = false; kept = -1f; hold(free = true); result = "running"
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f, eye!!).createPoint(at[0], at[1])
        val f = c.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).disableAutoCancel().build())
        f.addListener({
            if (id != aims || closed) return@addListener
            result = try { if (f.get().isFocusSuccessful) "sharp" else "not sharp" } catch (e: Exception) { "refused" }
            // The light needs a moment longer than the lens.
            main.postDelayed({ if (id == aims && !closed) { if (!auto) read(); frozen = lock; hold(); done() } }, 500)
        }, ContextCompat.getMainExecutor(context))
    }
    /** Back to normal after a tap or a lock. */
    fun letGo() { aims++; locked = false; frozen = false; kept = -1f; live?.cameraControl?.cancelFocusAndMetering(); hold() }
    /** Keeps focus and exposure just as they are now. */
    fun freeze() { aims++; locked = true; frozen = true; kept = lens; hold() }
    fun focusByItself(on: Boolean) { auto = on; if (!on) read(); hold() }

    fun stop() {
        val id = ++session; val future = ProcessCameraProvider.getInstance(context)
        future.addListener({ if (id == session) try { future.get().unbindAll() } catch (_: Exception) {} }, ContextCompat.getMainExecutor(context))
    }
    /** Takes one large picture. Gives null if the camera cannot. */
    fun shoot(done: (Frame?) -> Unit) {
        val s = stills; if (s == null || closed) { done(null); return }; val mirror = front
        s.takePicture(copier, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) = done(try { image.use { val b = it.toBitmap(); val now = SystemClock.elapsedRealtimeNanos()
                Frame(if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false), it.imageInfo.rotationDegrees, mirror, now, now) } } catch (_: Throwable) { null })
            override fun onError(e: ImageCaptureException) = done(null)
        })
    }
    fun giveBack(b: Bitmap) { spare += b }

    private fun take(image: ImageProxy, mirror: Boolean) {
        val now = SystemClock.elapsedRealtimeNanos(); came++
        val frame = image.use {
            // Three pictures may wait for the tracker; beyond that it is better to skip one than to fall behind.
            if (closed || queued.get() >= 3) { skipped++; return }
            var b = spare.poll()
            while (b != null && (b.width != it.width || b.height != it.height)) { b.recycle(); made--; b = spare.poll() }
            if (b == null) { if (made >= if (it.width * it.height > 1_500_000) 11 else 16) { skipped++; return }; b = Bitmap.createBitmap(it.width, it.height, Bitmap.Config.ARGB_8888); made++ }
            val plane = it.planes[0]; val row = it.width * 4
            if (plane.rowStride == row) { plane.buffer.rewind(); b!!.copyPixelsFromBuffer(plane.buffer) }
            else {
                val t = tight?.takeIf { t -> t.capacity() == row * it.height } ?: ByteBuffer.allocateDirect(row * it.height).also { t -> tight = t }
                t.clear(); val from = plane.buffer.duplicate()
                for (y in 0 until it.height) { from.limit(y * plane.rowStride + row); from.position(y * plane.rowStride); t.put(from) }
                t.rewind(); b!!.copyPixelsFromBuffer(t)
            }
            // Phones stamp pictures with one of two clocks; take the one that gives a believable age.
            val stamp = it.imageInfo.timestamp; val other = System.nanoTime()
            val taken = when { now - stamp in 0..1_000_000_000L -> stamp; other - stamp in 0..1_000_000_000L -> now - (other - stamp); else -> now }
            Frame(b, it.imageInfo.rotationDegrees, mirror, taken, now)
        }
        queued.incrementAndGet()
        follower.execute { try { follow(frame) } catch (e: Throwable) { onProblem("Tracking stopped: ${e.message}") } finally { queued.decrementAndGet() } }
    }

    private fun follow(f: Frame) {
        if (closed) return
        val old = lastFound
        if (!Trial.tracking && old != null) { f.head = old.head; f.raw = old.raw; f.ready = SystemClock.elapsedRealtimeNanos(); onFrame(f); return }
        val k = 640f / maxOf(f.w, f.h); val w = (f.w * k).toInt(); val h = (f.h * k).toInt()
        val s = small?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { small = it }
        Canvas(s).drawBitmap(f.picture, Matrix().apply {
            postTranslate(-f.picture.width / 2f, -f.picture.height / 2f); postRotate(f.turn.toFloat()); postScale(k, k); postTranslate(w / 2f, h / 2f)
        }, paint)
        val t = System.nanoTime()
        stamp = maxOf(stamp + 1, f.taken / 1_000_000)
        val r = tracker?.follow(s, stamp, count++ % 12 == 0)
        f.tracking = (System.nanoTime() - t) / 1e6f
        if (r?.head != null || lastFound == null) lastFound = r
        f.head = r?.head; f.raw = r?.raw; f.light = r?.light
        f.ready = SystemClock.elapsedRealtimeNanos()
        onFrame(f)
    }

    fun close() {
        closed = true; copier.shutdown()
        follower.execute { tracker?.close(); tracker = null }; follower.shutdown()
    }
}

/** The closest that zooming goes. Beyond this the picture would be too soft. */
private const val MOST = 4f

/** Every lens this phone shows to other apps, for "Copy results". Some phones leave lenses out of their own list, so other numbers are asked for as well. */
fun lenses(context: Context): String {
    val m = context.getSystemService(CameraManager::class.java)
    val open = try { m.cameraIdList.toList() } catch (e: Exception) { return "Lenses: not readable, $e" }
    fun view(c: CameraCharacteristics): String {
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS); val s = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        return f?.joinToString("/") { n -> "%.1f mm".format(Locale.US, n) + if (s == null) "" else " (%.0f°)".format(Locale.US, 2 * atan(s.width / 2.0 / n) * 180 / PI) } ?: "?"
    }
    val found = (open + (0..99).map { "$it" }).distinct().mapNotNull { id ->
        try {
            val c = m.getCameraCharacteristics(id)
            val side = when (c.get(CameraCharacteristics.LENS_FACING)) { CameraCharacteristics.LENS_FACING_FRONT -> "front"; CameraCharacteristics.LENS_FACING_BACK -> "back"; else -> "other" }
            val zoom = if (Build.VERSION.SDK_INT >= 30) c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { "${it.lower} to ${it.upper}" } else null
            val parts = c.physicalCameraIds.joinToString("+")
            val a = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            "$id${if (id in open) "" else " unlisted"} $side ${view(c)} ${a?.width()} × ${a?.height()} zoom ${zoom ?: "?"}, digital ${c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)}${if (parts.isEmpty()) "" else ", made of $parts"}"
        } catch (_: Exception) { null }
    }
    return "Lenses: " + found.joinToString("; ")
}
