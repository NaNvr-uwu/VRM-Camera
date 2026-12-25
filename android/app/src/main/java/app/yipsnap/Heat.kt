package app.yipsnap

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Size
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

/** What the heat test may change for a moment. Outside the test everything has its normal value. */
object Trial {
    /** Another picture size than the one from the settings. */
    @Volatile var size: Size? = null
    /** The stream for single large pictures. */
    @Volatile var stills = true
    @Volatile var tracking = true
    @Volatile var avatar = true
    /** The avatar's layer as large as the picture, as it was up to 0.29. */
    @Volatile var whole = false
    fun normal() { size = null; stills = true; tracking = true; avatar = true; whole = false }
}

/**
 * Finds out what warms up the phone: runs the live picture with one part changed at a time and notes the battery's power, the processor
 * time and the pictures per second. Runs on the main thread. Nothing it records is kept, and the results hold numbers only.
 */
class Heat(private val activity: Activity, private val stage: Stage, private val camera: Camera, private val seconds: Int, private val soft: Boolean, private val say: (String) -> Unit, private val keep: (String) -> Unit, private val done: (String) -> Unit) {
    private class Part(val name: String, val size: Size = FULL, val stills: Boolean = true, val tracking: Boolean = true, val avatar: Boolean = true, val calm: Boolean = false, val film: Boolean = false, val off: Boolean = false, val chip: Boolean = false, val threads: Int = 0, val whole: Boolean = false)
    // The normal picture comes back in between, because a warming phone changes all numbers a little.
    // What matters most runs twice, because single numbers can be off by a few tenths of a watt.
    private val parts = listOf(
        Part("normal 1080p"), Part("tracking on 2 threads", threads = 2), Part("tracking on 1 thread", threads = 1),
        Part("normal 1080p"), Part("avatar layer as large as the picture", whole = true),
        Part("normal 1080p"), Part("tracking on 2 threads", threads = 2), Part("tracking on 1 thread", threads = 1),
        Part("normal 1080p"), Part("avatar layer as large as the picture", whole = true),
        Part("720p", size = Size(1280, 720)), Part("recording 1080p", film = true), Part("camera off", off = true))
    private val main = Handler(Looper.getMainLooper())
    private val power = activity.getSystemService(PowerManager::class.java)
    private val battery = activity.getSystemService(BatteryManager::class.java)
    private val settle = (seconds * 3 / 8).coerceAtLeast(2)
    private val lines = ArrayList<String>()
    private var at = -1
    private var second = 0
    private var ended = false
    private var before: Part? = null

    private class Sample(val time: Long, val cpu: Long, val threads: Map<String, Long>, val came: Int, val skipped: Int, val dropped: Int, val warm: Float)
    private var from: Sample? = null
    private val amps = ArrayList<Float>(); private val volts = ArrayList<Float>(); private val shown = ArrayList<Int>(); private val tracked = ArrayList<Int>(); private val clocks = ArrayList<List<Float>>()
    private var faces = 0

    fun start() { lines += "Heat test, $seconds s per part, the first $settle s not counted, avatar with ${stage.avatar?.parts?.sumOf { it.count } ?: 0} points"; next() }

    private fun next() {
        if (++at >= parts.size) { finish("finished"); return }
        val p = parts[at]; val b = before; before = p; second = 0
        Trial.tracking = p.tracking; Trial.avatar = p.avatar; Trial.size = p.size; Trial.stills = p.stills; Trial.whole = p.whole
        screen(if (p.calm) 60f else 0f)
        if (p.chip != (b?.chip ?: false) || p.threads != (b?.threads ?: 0)) camera.engine(p.chip, p.threads)
        if (p.off) { camera.stop(); stage.forgetFrames() }
        else if (b == null || b.off || b.size != p.size || b.stills != p.stills) { stage.forgetFrames(); camera.start(camera.front, true) }
        // Kept before the part begins, so that the results survive even if the phone cannot do this part at all.
        keep((lines + "${at + 1} ${p.name}: did not finish").joinToString("\n"))
        tick()
    }

    private fun tick() {
        if (ended) return
        val p = parts[at]
        val left = (parts.size - at) * seconds - second
        say("Heat test ${at + 1} of ${parts.size}: ${p.name}\nKeep your face in view. ${left / 60}:${"%02d".format(Locale.US, left % 60)} left")
        if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL) { finish("stopped, the phone was too hot"); return }
        if (p.film && second == settle / 3) film()
        if (second == settle) { from = sample(); listOf(amps, volts, shown, tracked, clocks).forEach { it.clear() }; faces = 0 }
        if (second > settle) {
            amps += battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).toFloat(); volts += charge(BatteryManager.EXTRA_VOLTAGE) / 1000f
            val s = stage.stats(); shown += s.shown; tracked += s.tracked; if (s.face) faces++
            clocks += CORES.map { try { File("/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq").readText().trim().toFloat() / 1e6f } catch (_: Exception) { 0f } }
        }
        if (second++ >= seconds) { note(p); if (p.film) stage.stopRecording(); next(); return }
        main.postDelayed(::tick, 1000)
    }

    private fun charge(what: String) = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(what, 0) ?: 0
    private fun sample() = Sample(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime(), threads(), camera.came, camera.skipped, stage.dropped, charge(BatteryManager.EXTRA_TEMPERATURE) / 10f)

    /** Processor time of every kind of thread in this app so far, in hundredths of a second. */
    private fun threads(): Map<String, Long> {
        val sum = HashMap<String, Long>()
        for (t in File("/proc/self/task").listFiles() ?: emptyArray()) try {
            val s = File(t, "stat").readText(); val end = s.lastIndexOf(')')
            val f = s.substring(end + 2).split(' ') // f[11] and f[12] are the time in the app and in the system
            sum.merge(s.substring(s.indexOf('(') + 1, end).replace(Regex("[-_ ]*[0-9]+"), "").ifEmpty { "?" }, f[11].toLong() + f[12].toLong(), Long::plus)
        } catch (_: Exception) {} // the thread has just ended
        return sum
    }

    private fun note(p: Part) {
        val a = from ?: return; val b = sample(); val s = stage.stats(); val ms = (b.time - a.time).coerceAtLeast(1)
        // Most phones count in millionths of an ampere, some Samsung phones in thousandths.
        val raw = if (amps.isEmpty()) 0f else abs(amps.average().toFloat()); val ma = if (raw > 20_000) raw / 1000 else raw; val v = if (volts.isEmpty()) 0f else volts.average().toFloat()
        val busy = b.threads.mapValues { (it.value - (a.threads[it.key] ?: 0L)) * 1000f / ms }.entries.filter { it.value >= 1f }.sortedByDescending { it.value }.take(8)
        val room = if (Build.VERSION.SDK_INT >= 30) power.getThermalHeadroom(0) else Float.NaN
        fun mean(l: List<Int>) = if (l.isEmpty()) 0f else l.average().toFloat()
        lines += String.format(Locale.US, "%d %s: %.0f mW (%.0f mA), processor %.0f %%, shown %.1f/s, tracked %.1f/s, missed %d of %d + %d, tracking %d ms, draw %.1f ms, %.1f to %.1f °C, heat %d %.2f, screen %.0f Hz, face %d %%, clocks %s GHz, %s%s",
            at + 1, p.name, ma * v, ma, (b.cpu - a.cpu) * 100f / ms, mean(shown), mean(tracked), b.skipped - a.skipped, b.came - a.came, b.dropped - a.dropped, s.tracking, s.draw, a.warm, b.warm,
            power.currentThermalStatus, room, stage.display?.refreshRate ?: 0f, if (shown.isEmpty()) 0 else faces * 100 / shown.size,
            CORES.indices.joinToString("/") { i -> "%.1f".format(Locale.US, clocks.map { it[i] }.average()) }, busy.joinToString(", ") { "${it.key} ${Math.round(it.value)}" },
            (if (p.chip || p.threads > 0) camera.trouble?.let { ", not possible: $it" } else null) ?: "")
        android.util.Log.i("HEAT", lines.last())
        keep(lines.joinToString("\n"))
    }

    /** Records without sound into a video that is deleted again at the end of the part. */
    private fun film() {
        val s = stage.stats(); val app: Context = activity.applicationContext; if (s.w == 0) return
        thread(name = "film") {
            try {
                val r = Recorder(app, s.w, s.h, false, soft, 2, camera.front, null) { _, uri, _ -> if (uri != null) try { app.contentResolver.delete(uri, null, null) } catch (e: Exception) { android.util.Log.w("HEAT", "test video not deleted", e) } }
                main.post { if (!ended && parts[at].film) stage.record(r) else r.finish() }
            } catch (e: Throwable) { main.post { lines += "recording could not start: ${e.message}" } }
        }
    }

    private fun screen(rate: Float) { activity.window.attributes = activity.window.attributes.apply { preferredRefreshRate = rate } }

    /** Ends the test, puts everything back and keeps what was measured so far. */
    fun finish(why: String) {
        if (ended) return
        ended = true; main.removeCallbacksAndMessages(null)
        stage.stopRecording(); Trial.normal(); screen(0f)
        if (before?.chip == true || (before?.threads ?: 0) > 0) camera.engine(false)
        lines += "Heat test $why"
        android.util.Log.i("HEAT", lines.last())
        keep(lines.joinToString("\n")); done(why)
    }
    private companion object { val FULL = Size(1920, 1080); val CORES = intArrayOf(0, 4, 7) }
}
