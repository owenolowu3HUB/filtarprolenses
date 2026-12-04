package com.flatcam.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.flatcam.app.sony.SonyA6400UsbController
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Subject tracking for the a6400, shared by the Sony monitor and the FilTarPro window.
 *
 * "Camera" uses the camera's own remote-touch tracking. "App follow" has the phone follow the subject in the
 * live view and keep moving the camera's Flexible Spot onto it, for when the camera's tracking is unavailable.
 */
object SonyTracking {
    enum class Method(val title: String) {
        AUTO("Auto (camera first, then app follow)"), CAMERA("Camera touch tracking"), APP("App follow (Flexible Spot)")
    }

    private const val KEY = "sonyTrackMethod"
    private val worker = Executors.newSingleThreadExecutor()
    private val frameBusy = AtomicBoolean(false)
    private val tracker = BitmapTracker()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var following: SonyA6400UsbController? = null
    @Volatile private var seed: Pair<Float, Float>? = null
    private var sentU = -1f
    private var sentV = -1f
    private var sentAt = 0L
    private var lostSince = 0L
    @Volatile var onLost: (() -> Unit)? = null

    fun method(context: Context): Method {
        val saved = context.getSharedPreferences("filtarpro", Context.MODE_PRIVATE).getString(KEY, null)
        return Method.values().firstOrNull { it.name == saved } ?: Method.AUTO
    }

    fun setMethod(context: Context, method: Method) {
        context.getSharedPreferences("filtarpro", Context.MODE_PRIVATE).edit().putString(KEY, method.name).apply()
    }

    /** Camera I/O: call from a worker thread. x is 0..639, y is 0..426. Returns a message for the user. */
    fun start(camera: SonyA6400UsbController, method: Method, x: Int, y: Int): String {
        following = null
        camera.ensureAutoFocus()
        if (method != Method.APP) {
            try {
                camera.setTrackingAt(x, y, true)
                return "Camera tracking requested. If the box does not follow, choose App follow in TRACKING SETUP."
            } catch (e: Exception) {
                if (method == Method.CAMERA) throw e
            }
        }
        if (!camera.isSpotArea((camera.setting(SonyA6400UsbController.PROP_FOCUS_AREA)?.current as? Number)?.toLong()))
            camera.setVerified(SonyA6400UsbController.PROP_FOCUS_AREA, SonyA6400UsbController.AREA_FLEXIBLE_SPOT_M)
        val continuous = camera.setVerified(SonyA6400UsbController.PROP_FOCUS_MODE, SonyA6400UsbController.FOCUS_CONTINUOUS)
        if (!camera.pointFocus(x, y))
            throw java.io.IOException("The camera would not move its focus spot. Open TRACKING SETUP and choose Flexible Spot M.")
        camera.holdFocus()
        sentU = x / 639f; sentV = y / 426f; sentAt = SystemClock.elapsedRealtime(); lostSince = 0L
        seed = sentU to sentV
        following = camera
        return if (continuous) "App follow started" else "App follow started, but the camera did not confirm Continuous AF"
    }

    /** Camera I/O: call from a worker thread. */
    fun stop(camera: SonyA6400UsbController) {
        following = null
        seed = null
        camera.setTrackingAt(0, 0, false)
    }

    /** Every live-view frame is offered here; it is ignored unless App follow is running. */
    fun onFrame(frame: Bitmap) {
        if (following == null || !frameBusy.compareAndSet(false, true)) return
        worker.execute {
            try {
                val camera = following ?: return@execute
                val start = seed
                if (start != null) seed = null
                val result = tracker.process(frame, start)
                val now = SystemClock.elapsedRealtime()
                if (result.lost) {
                    if (lostSince == 0L) lostSince = now
                    if (now - lostSince > 2500) {
                        stop(camera)
                        main.post { onLost?.invoke() }
                    }
                    return@execute
                }
                lostSince = 0L
                if (!result.trackable || now - sentAt < 150) return@execute
                if (abs(result.u - sentU) < 0.02f && abs(result.v - sentV) < 0.02f) return@execute
                if (following === camera && camera.pointFocus((result.u * 639).roundToInt(), (result.v * 426).roundToInt())) {
                    sentU = result.u; sentV = result.v; sentAt = now
                }
            } catch (_: Exception) {
            } finally { frameBusy.set(false) }
        }
    }

    fun reset() { following = null; seed = null }
}

/** "TRACKING SETUP": sets from the phone what would otherwise need the camera's own screen. */
object SonyTrackingSetup {
    fun show(activity: Activity, camera: SonyA6400UsbController?, io: ExecutorService, onChanged: () -> Unit = {}) {
        if (camera == null || !camera.connected) {
            Toast.makeText(activity, "Connect the Sony camera first", Toast.LENGTH_SHORT).show()
            return
        }
        val mode = camera.setting(SonyA6400UsbController.PROP_FOCUS_MODE)
        val area = camera.setting(SonyA6400UsbController.PROP_FOCUS_AREA)
        fun shown(code: Int, value: Any?) = if (value == null) "not reported" else camera.formatSetting(code, value)
        val items = arrayOf(
            "Preset: AF-C + Tracking Flexible Spot M (stills)",
            "Preset: AF-C + Flexible Spot M (video / App follow)",
            "Focus mode: ${shown(SonyA6400UsbController.PROP_FOCUS_MODE, mode?.current)}",
            "Focus area: ${shown(SonyA6400UsbController.PROP_FOCUS_AREA, area?.current)}",
            "Tracking method: ${SonyTracking.method(activity).title}",
            "Help"
        )
        AlertDialog.Builder(activity).setTitle("Sony tracking setup").setItems(items) { _, which ->
            when (which) {
                0 -> apply(activity, camera, io, onChanged,
                    SonyA6400UsbController.PROP_FOCUS_MODE to SonyA6400UsbController.FOCUS_CONTINUOUS,
                    SonyA6400UsbController.PROP_FOCUS_AREA to SonyA6400UsbController.AREA_TRACKING_SPOT_M)
                1 -> apply(activity, camera, io, onChanged,
                    SonyA6400UsbController.PROP_FOCUS_MODE to SonyA6400UsbController.FOCUS_CONTINUOUS,
                    SonyA6400UsbController.PROP_FOCUS_AREA to SonyA6400UsbController.AREA_FLEXIBLE_SPOT_M)
                2 -> choose(activity, camera, io, onChanged, SonyA6400UsbController.PROP_FOCUS_MODE, SonyA6400UsbController.STANDARD_FOCUS_MODES)
                3 -> choose(activity, camera, io, onChanged, SonyA6400UsbController.PROP_FOCUS_AREA, SonyA6400UsbController.STANDARD_FOCUS_AREAS)
                4 -> {
                    val methods = SonyTracking.Method.values()
                    AlertDialog.Builder(activity).setTitle("Tracking method")
                        .setItems(methods.map { it.title }.toTypedArray()) { _, i -> SonyTracking.setMethod(activity, methods[i]); onChanged() }
                        .show()
                }
                else -> AlertDialog.Builder(activity).setTitle("About a6400 tracking").setMessage(
                    "1. Apply a preset above. The app reads the camera back and tells you if it accepted it.\n" +
                    "2. Turn TRACK on, then tap your subject.\n\n" +
                    "Sony's manual says the [Tracking] focus areas work for still photos in AF-C. For video, use App follow.\n\n" +
                    "The camera's own \"Touch Tracking\" menu switch cannot be set from this app. If camera tracking does nothing, choose App follow."
                ).setPositiveButton("OK", null).show()
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun choose(activity: Activity, camera: SonyA6400UsbController, io: ExecutorService, onChanged: () -> Unit, code: Int, standard: List<Long>) {
        val reported = camera.setting(code)?.choices?.mapNotNull { (it as? Number)?.toLong() }.orEmpty()
        val values = reported.ifEmpty { standard }
        AlertDialog.Builder(activity).setTitle(camera.settingName(code))
            .setItems(values.map { camera.formatSetting(code, it) }.toTypedArray()) { _, i ->
                apply(activity, camera, io, onChanged, code to values[i])
            }.setNegativeButton("Cancel", null).show()
    }

    private fun apply(activity: Activity, camera: SonyA6400UsbController, io: ExecutorService, onChanged: () -> Unit, vararg changes: Pair<Int, Long>) {
        io.execute {
            val report = changes.joinToString("\n") { (code, value) ->
                val ok = try { camera.setVerified(code, value) } catch (_: Exception) { false }
                "${camera.settingName(code)}: ${camera.formatSetting(code, value)} " + if (ok) "✓ confirmed by camera" else "✗ not accepted"
            }
            activity.runOnUiThread {
                if (!activity.isFinishing) {
                    Toast.makeText(activity, report, Toast.LENGTH_LONG).show()
                    onChanged()
                }
            }
        }
    }
}
