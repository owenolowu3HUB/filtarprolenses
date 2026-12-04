package com.flatcam.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.flatcam.app.sony.ExternalCameraFeed
import com.flatcam.app.sony.SonyA6400UsbController
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Saved lens calibration for the a6400, and the positional focus control that uses it. */
object SonyLens {
    private const val PREFS = "filtarpro"
    private const val KEY = "sonyLensProfile_"
    private const val PROP_ZOOM = 0xD214

    private var session: Session? = null

    /** Calibration holds only for the zoom setting it was measured at. */
    private fun zoomOf(camera: SonyA6400UsbController): Long = (camera.setting(PROP_ZOOM)?.current as? Number)?.toLong() ?: 0L

    private fun isManual(camera: SonyA6400UsbController): Boolean =
        (camera.setting(SonyA6400UsbController.PROP_FOCUS_MODE)?.current as? Number)?.toLong() == SonyA6400UsbController.FOCUS_MANUAL

    fun profile(context: Context, camera: SonyA6400UsbController): LensProfile? =
        LensProfile.decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY + zoomOf(camera), null))

    private fun save(context: Context, zoom: Long, profile: LensProfile?) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (profile == null) edit.remove(KEY + zoom) else edit.putString(KEY + zoom, profile.encode())
        edit.apply()
        session?.close()
        session = null
    }

    /** The positional control for the connected camera at its present zoom, or null if it is not calibrated. */
    fun session(context: Context, camera: SonyA6400UsbController?): Session? {
        if (camera == null || !camera.connected) return null
        val zoom = zoomOf(camera)
        val current = session
        if (current != null && current.camera === camera && current.zoom == zoom) return current
        current?.close()
        session = profile(context, camera)?.let { Session(camera, zoom, it) }
        return session
    }

    fun status(context: Context, camera: SonyA6400UsbController?): String {
        if (camera == null || !camera.connected) return "Connect the a6400 to calibrate."
        val p = profile(context, camera) ?: return "Not calibrated at this zoom setting."
        return "Calibrated at this zoom setting. Largest error in its final check: ${"%.1f".format(p.errorPercent)}% of focus travel."
    }

    /**
     * Moves the lens to a slider position. The camera reports no focus position, so the position is counted from a
     * stop: [sync] first. Autofocus, a mode change, other focus buttons or a zoom change make the count invalid.
     */
    class Session(val camera: SonyA6400UsbController, val zoom: Long, val profile: LensProfile) {
        private val drive = LensDrive(profile)       // used only on [worker]
        private val worker = Executors.newSingleThreadExecutor()
        private val moving = AtomicBoolean(false)
        @Volatile private var counted = false
        @Volatile private var epoch = -1
        @Volatile private var closed = false
        @Volatile var syncing = false
            private set
        /** Where the slider wants the lens, 0 = near stop, 1 = far stop. */
        @Volatile var target = 0.0
            private set
        @Volatile var onError: ((String) -> Unit)? = null

        val synced: Boolean
            get() = !closed && counted && camera.connected && camera.focusEpoch == epoch && zoomOf(camera) == zoom && isManual(camera)

        /** Pushes the lens into one end, which gives the count a known starting point. */
        fun sync(far: Boolean, done: () -> Unit) {
            if (syncing || closed) return
            syncing = true
            counted = false
            worker.execute {
                try {
                    camera.ensureManualFocus()
                    val start = camera.focusEpoch
                    val count = ceil(profile.travel / min(profile.nearGain, 1.0) * 1.3).toInt() + 8
                    repeat(count) {
                        if (closed || camera.focusEpoch != start) return@execute
                        camera.driveFocus(if (far) profile.large else -profile.large, tracked = true)
                        Thread.sleep(max(profile.intervalMs, 70L))
                    }
                    if (far) drive.zeroFar() else drive.zeroNear()
                    target = if (far) 1.0 else 0.0
                    epoch = start
                    counted = true
                } catch (e: Exception) {
                    onError?.invoke(e.message ?: "Lens sync failed")
                } finally {
                    syncing = false
                    done()
                }
            }
        }

        /** The newest target always wins: nothing queues up behind the finger. */
        fun moveTo(fraction: Double) {
            if (!synced) return
            target = fraction.coerceIn(0.0, 1.0)
            kick()
        }

        /** One fine or one large step, for the NEAR / FAR buttons. */
        fun stepBy(direction: Int, large: Boolean) {
            val units = if (large || profile.fineRatio <= 0) 1.0 else 1.0 / profile.fineRatio
            moveTo(target + direction * units / profile.travel)
        }

        private fun kick() {
            if (closed || !moving.compareAndSet(false, true)) return
            worker.execute {
                try {
                    while (synced) {
                        val nudge = drive.next(target * profile.travel)
                        if (nudge == 0) break
                        camera.driveFocus(nudge, tracked = true)
                        drive.sent(nudge)
                        Thread.sleep(max(profile.intervalMs, 40L))
                    }
                } catch (e: Exception) {
                    counted = false
                    onError?.invoke(e.message ?: "Focus move failed")
                } finally { moving.set(false) }
                // a target that arrived just as the loop ended still gets served
                if (synced && drive.next(target * profile.travel) != 0) kick()
            }
        }

        fun close() {
            closed = true
            counted = false
            worker.shutdown()
        }
    }

    // ---- calibration ---------------------------------------------------------------

    private class LivePort(
        private val camera: SonyA6400UsbController,
        private val stop: AtomicBoolean,
        private val report: (Int, String) -> Unit,
    ) : LensPort {
        private var last: Bitmap? = null
        private var pixels = IntArray(0)
        private var gray = IntArray(0)

        override val cancelled: Boolean get() = stop.get()
        override fun nudge(step: Int) {
            if (!camera.connected) throw LensCalibrationException("The camera disconnected")
            camera.driveFocus(step, tracked = true)
        }
        override fun now(): Long = SystemClock.elapsedRealtime()
        override fun sleep(ms: Long) { Thread.sleep(ms) }
        override fun progress(percent: Int, message: String) = report(percent, message)

        override fun nextFrame(): Pair<Long, Double> {
            val deadline = now() + 5000
            while (true) {
                val frame = ExternalCameraFeed.latestFrame
                if (frame != null && frame !== last) {
                    val arrived = now()
                    last = frame
                    return arrived to sharpness(frame)
                }
                if (stop.get()) throw LensCalibrationException("Calibration cancelled")
                if (now() > deadline) throw LensCalibrationException("The live view stopped. Check the USB connection and try again.")
                Thread.sleep(4)
            }
        }

        /** Fine contrast in the middle of the picture, adjusted so that brightness changes cancel out. */
        private fun sharpness(frame: Bitmap): Double {
            val w = frame.width / 2
            val h = frame.height / 2
            if (w < 16 || h < 16) return 0.0
            if (pixels.size < w * h) { pixels = IntArray(w * h); gray = IntArray(w * h) }
            frame.getPixels(pixels, 0, w, frame.width / 4, frame.height / 4, w, h)
            var total = 0L
            for (i in 0 until w * h) {
                val c = pixels[i]
                val v = (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
                gray[i] = v
                total += v
            }
            var energy = 0.0
            for (y in 0 until h - 2) for (x in 0 until w - 2) {
                val i = y * w + x
                val dx = gray[i + 2] - gray[i]
                val dy = gray[i + 2 * w] - gray[i]
                energy += (dx * dx + dy * dy).toDouble()
            }
            val mean = total.toDouble() / (w * h) + 8.0
            return 1000.0 * energy / ((w - 2) * (h - 2)) / (mean * mean)
        }
    }

    @Volatile private var running: AtomicBoolean? = null
    val calibrating: Boolean get() = running != null

    fun cancelCalibration() { running?.set(true) }

    /** The settings entry: explains what is needed, then runs the calibration with progress and Cancel. */
    fun showCalibration(activity: Activity, camera: SonyA6400UsbController?, onChanged: () -> Unit) {
        if (camera == null || !camera.connected) {
            Toast.makeText(activity, "Connect the Sony camera first", Toast.LENGTH_SHORT).show()
            return
        }
        if (calibrating) return
        val builder = AlertDialog.Builder(activity).setTitle("Sony lens calibration").setMessage(
            "${status(activity, camera)}\n\n" +
            "Before you start:\n" +
            "• Camera on a tripod, lens switch (if any) allowing focus control.\n" +
            "• Aim at a still, detailed subject (a page of print is ideal) about 1 m away, filling the middle of the picture.\n" +
            "• Good steady light. Fixed ISO and shutter, and a low F number, work best.\n" +
            "• Do not touch the camera, focus ring or zoom while it runs.\n\n" +
            "The lens will travel back and forth many times. Allow about 5 to 15 minutes. Do not leave this screen."
        ).setPositiveButton("Start") { _, _ -> start(activity, camera, onChanged) }
            .setNegativeButton("Close", null)
        if (profile(activity, camera) != null) builder.setNeutralButton("Delete saved") { _, _ ->
            save(activity, zoomOf(camera), null)
            onChanged()
        }
        builder.show()
    }

    private fun start(activity: Activity, camera: SonyA6400UsbController, onChanged: () -> Unit) {
        if (camera.movieRecording) {
            Toast.makeText(activity, "Stop recording before calibrating", Toast.LENGTH_LONG).show()
            return
        }
        val stop = AtomicBoolean(false)
        running = stop
        session?.close()
        session = null
        SonyTracking.reset()
        val main = Handler(Looper.getMainLooper())
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val text = TextView(activity).apply { setPadding(0, 0, 0, pad / 2); textSize = 14f }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, 0); addView(text); addView(bar)
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Calibrating lens…").setView(box).setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> stop.set(true) }.create()
        dialog.show()
        val began = SystemClock.elapsedRealtime()
        Thread({
            var message: String
            try {
                camera.ensureManualFocus()
                camera.refreshSettings()
                val zoom = zoomOf(camera)
                val profile = LensCalibrator(LivePort(camera, stop) { percent, step ->
                    main.post {
                        val seconds = (SystemClock.elapsedRealtime() - began) / 1000
                        bar.progress = percent
                        text.text = "$step\n${seconds / 60}:${"%02d".format(seconds % 60)}"
                    }
                }).run()
                camera.refreshSettings()
                if (zoomOf(camera) != zoom || !isManual(camera))
                    throw LensCalibrationException("The zoom or focus mode changed during calibration. Nothing was saved.")
                main.post { save(activity, zoom, profile); onChanged() }
                message = "Calibration saved.\n\nLargest error in the final check: ${"%.1f".format(profile.errorPercent)}% of focus travel " +
                    "(0% would be perfect; the camera reports no lens position, so no result can promise 100%).\n" +
                    "Focus travel: ${"%.0f".format(profile.travel)} large steps · command spacing ${profile.intervalMs} ms · " +
                    "picture delay about ${profile.latencyMs} ms.\n\n" +
                    "To use it: open FOCUS, tap SYNC NEAR or SYNC FAR, then drag the slider. Sliding fully to either end re-syncs. " +
                    "Sync again after autofocus or after turning the focus ring. Recalibrate if you change lens."
            } catch (e: Exception) {
                message = e.message ?: "Calibration failed"
            } finally {
                camera.focusMoved()
                running = null
            }
            main.post {
                try { dialog.dismiss() } catch (_: Exception) {}
                if (!activity.isFinishing && !activity.isDestroyed)
                    AlertDialog.Builder(activity).setTitle("Lens calibration").setMessage(message).setPositiveButton("OK", null).show()
                onChanged()
            }
        }, "sony-lens-calibration").start()
    }
}
