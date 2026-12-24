package app.yipsnap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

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
class Camera(private val context: Context, private val owner: LifecycleOwner, private val onFrame: (Frame) -> Unit, private val onProblem: (String) -> Unit) {
    private val copier = Executors.newSingleThreadExecutor()
    private val follower = Executors.newSingleThreadExecutor()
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
    fun note() = "camera $came skipped $skipped queued ${queued.get()} made $made spare ${spare.size}"
    @Volatile private var closed = false
    @Volatile var front = true; private set
    @Volatile private var session = 0

    init { follower.execute { open() } }

    private fun open() = try { tracker = Follower(context) } catch (e: Throwable) { onProblem("Face tracking could not start: ${e.message}") }

    /** Takes single large pictures; only there in picture mode. */
    private var stills: ImageCapture? = null

    /** `photos` also gets the camera ready for large single pictures. */
    @OptIn(ExperimentalCamera2Interop::class)
    fun start(useFront: Boolean, large: Boolean, photos: Boolean = false) {
        front = useFront; val id = ++session
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (closed || id != session) return@addListener
            try {
                val provider = future.get()
                val choice = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                val builder = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy(if (large) Size(1920, 1080) else Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                // Keep 30 pictures a second in dim light where the camera offers it.
                if (provider.getCameraInfo(choice).supportedFrameRateRanges.contains(Range(30, 30)))
                    Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                val analysis = builder.build()
                analysis.setAnalyzer(copier) { take(it, useFront) }
                provider.unbindAll(); stills = null
                if (photos) try {
                    val c = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setFlashMode(ImageCapture.FLASH_MODE_OFF)
                        .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(ResolutionStrategy(Size(3840, 2160), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build()
                    provider.bindToLifecycle(owner, choice, analysis, c); stills = c; return@addListener
                } catch (_: Exception) { provider.unbindAll() } // this phone cannot do both at once: pictures then come from the live view
                provider.bindToLifecycle(owner, choice, analysis)
            } catch (e: Exception) { onProblem("The camera could not start: ${e.message}") }
        }, ContextCompat.getMainExecutor(context))
    }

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
        val k = 640f / maxOf(f.w, f.h); val w = (f.w * k).toInt(); val h = (f.h * k).toInt()
        val s = small?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { small = it }
        Canvas(s).drawBitmap(f.picture, Matrix().apply {
            postTranslate(-f.picture.width / 2f, -f.picture.height / 2f); postRotate(f.turn.toFloat()); postScale(k, k); postTranslate(w / 2f, h / 2f)
        }, paint)
        val t = System.nanoTime()
        stamp = maxOf(stamp + 1, f.taken / 1_000_000)
        val r = tracker?.follow(s, stamp, count++ % 12 == 0)
        f.tracking = (System.nanoTime() - t) / 1e6f
        f.head = r?.head; f.raw = r?.raw; f.light = r?.light
        f.ready = SystemClock.elapsedRealtimeNanos()
        onFrame(f)
    }

    fun close() {
        closed = true; copier.shutdown()
        follower.execute { tracker?.close(); tracker = null }; follower.shutdown()
    }
}
