package com.flatcam.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.flatcam.app.sony.SonyA6400UsbController
import java.util.concurrent.ExecutorService

/**
 * "SONY MOVIE FORMAT": changes what the camera records to its card (4K or HD, frame rate, bit rate) without the
 * camera's own screen. Everything offered comes from the camera's own list, and every change is read back.
 */
object SonyMovieFormat {
    /**
     * @param busy true while something is recording
     * @param liveViewSize the size of the live-view pictures arriving now
     */
    fun show(activity: Activity, camera: SonyA6400UsbController?, io: ExecutorService,
             busy: () -> Boolean, liveViewSize: () -> String, onChanged: () -> Unit) {
        if (camera == null || !camera.connected) { toast(activity, "Connect the Sony camera first"); return }
        if (busy() || camera.movieRecording) { toast(activity, "Stop recording before changing the movie format"); return }
        try {
            io.execute {
                val fresh = try { camera.refreshSettings(); true } catch (_: Exception) { false }
                activity.runOnUiThread {
                    if (activity.isFinishing) return@runOnUiThread
                    if (!fresh) toast(activity, "Could not read the camera. Showing the last values it sent.")
                    panel(activity, camera, io, busy, liveViewSize, onChanged)
                }
            }
        } catch (_: Exception) { toast(activity, "Sony camera connection is no longer active") }
    }

    private fun panel(activity: Activity, camera: SonyA6400UsbController, io: ExecutorService,
                      busy: () -> Boolean, liveViewSize: () -> String, onChanged: () -> Unit) {
        fun line(title: String, code: Int): String {
            val setting = camera.setting(code) ?: return "$title: not offered over USB"
            val value = (setting.current as? Number)?.toLong() ?: return "$title: not reported"
            val locked = if (!setting.writable || !setting.enabled) " · locked" else ""
            return "$title: ${SonyMovieCodes.name(code, value)}$locked"
        }
        val items = arrayOf(
            line("File format", SonyMovieCodes.FILE_FORMAT),
            line("Frame rate and bit rate", SonyMovieCodes.RECORD_SETTING),
            line("USB live view quality", SonyMovieCodes.LIVE_VIEW_QUALITY) + "\nArriving now: ${liveViewSize()}",
            "Copy camera report",
            "Help",
        )
        AlertDialog.Builder(activity).setTitle("Sony movie format").setItems(items) { _, which ->
            val again = { show(activity, camera, io, busy, liveViewSize, onChanged) }
            when (which) {
                0 -> choose(activity, camera, io, busy, liveViewSize, onChanged, SonyMovieCodes.FILE_FORMAT, "File format", again)
                1 -> choose(activity, camera, io, busy, liveViewSize, onChanged, SonyMovieCodes.RECORD_SETTING, "Frame rate and bit rate", again)
                2 -> choose(activity, camera, io, busy, liveViewSize, onChanged, SonyMovieCodes.LIVE_VIEW_QUALITY, "USB live view quality", again)
                3 -> copyReport(activity, camera, liveViewSize())
                else -> message(activity, "About movie format",
                    "These change the files on the camera's memory card. Phone video is set separately in FilTarPro's settings.\n\n" +
                    "1. Choose the file format first. The camera then sends the frame rates that go with it.\n" +
                    "2. Choose the frame rate and bit rate.\n" +
                    "3. Names marked (unconfirmed) are expected, not proven. Record a few seconds to the card and check " +
                    "the clip's size and frame rate on a phone or computer.\n\n" +
                    "Sony's manual lists 4K on the a6400 at 24p, 25p or 30p only, with no 4K 50p or 60p. 24p needs the camera " +
                    "set to NTSC. 100M recording needs a fast card (UHS U3).")
            }
        }.setNegativeButton("Close", null).show()
    }

    private fun choose(activity: Activity, camera: SonyA6400UsbController, io: ExecutorService,
                       busy: () -> Boolean, liveViewSize: () -> String, onChanged: () -> Unit,
                       code: Int, title: String, again: () -> Unit) {
        val setting = camera.setting(code)
        val values = setting?.choices?.mapNotNull { (it as? Number)?.toLong() }.orEmpty()
        if (setting == null || !setting.writable || !setting.enabled || values.isEmpty()) {
            val why = when {
                setting == null -> "The camera did not include this setting in what it sends over USB."
                !setting.writable || !setting.enabled -> "The camera reports this setting as locked right now. Try with the mode dial on Movie and no HDMI cable connected."
                else -> "The camera did not send a list of choices for this setting."
            }
            val other = if (code == SonyMovieCodes.LIVE_VIEW_QUALITY) ""
                else "\n\nAnother way: connect the camera to a TV or monitor with a micro HDMI cable and use the camera's menu there."
            message(activity, title, "$why$other\n\nUse Copy camera report if you want this looked into.")
            return
        }
        val current = (setting.current as? Number)?.toLong()
        AlertDialog.Builder(activity).setTitle(title)
            .setSingleChoiceItems(values.map { SonyMovieCodes.name(code, it) }.toTypedArray(), values.indexOf(current)) { dialog, i ->
                dialog.dismiss()
                if (busy() || camera.movieRecording) { toast(activity, "Stop recording before changing the movie format"); return@setSingleChoiceItems }
                apply(activity, camera, io, liveViewSize, onChanged, code, title, values[i], again)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun apply(activity: Activity, camera: SonyA6400UsbController, io: ExecutorService, liveViewSize: () -> String,
                      onChanged: () -> Unit, code: Int, title: String, value: Long, again: () -> Unit) {
        toast(activity, "Asking the camera…")
        try {
            io.execute {
                val ok = try { camera.setVerified(code, value) } catch (_: Exception) { false }
                activity.runOnUiThread {
                    if (activity.isFinishing) return@runOnUiThread
                    onChanged()
                    val result = "$title: ${SonyMovieCodes.name(code, value)}\n" +
                        if (ok) "✓ The camera reports the new value" else "✗ The camera did not take it"
                    Toast.makeText(activity, result, Toast.LENGTH_LONG).show()
                    // a new live-view size shows up a moment after the change
                    Handler(Looper.getMainLooper()).postDelayed({ if (!activity.isFinishing) again() },
                        if (code == SonyMovieCodes.LIVE_VIEW_QUALITY) 2000L else 700L)
                }
            }
        } catch (_: Exception) { toast(activity, "Sony camera connection is no longer active") }
    }

    private fun copyReport(activity: Activity, camera: SonyA6400UsbController, liveView: String) {
        val text = "FilTarPro Sony report\nmodel=${camera.model}\nlive view=$liveView\n" +
            camera.properties.sortedBy { it.code }.joinToString("\n") {
                SonyMovieCodes.reportLine(it.code, it.dataType, it.writable, it.enabled, it.current, it.choices)
            }
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Sony camera report", text))
        toast(activity, "Camera report copied. Paste it into a message.")
    }

    private fun message(activity: Activity, title: String, text: String) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    private fun toast(activity: Activity, text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}
