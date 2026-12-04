package com.flatcam.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.flatcam.app.sony.ExternalCameraFeed
import com.flatcam.app.sony.SonyA6400UsbController
import java.util.concurrent.Executors

/** A dedicated PTP monitor/control surface for a USB-connected Sony a6400. */
class SonyUsbActivity : Activity() {
    private lateinit var camera: SonyA6400UsbController
    private lateinit var statusView: TextView
    private lateinit var preview: ImageView
    private lateinit var fpsView: TextView
    @Volatile private var latestPreview: Bitmap? = null
    @Volatile private var trackingEnabled = false
    @Volatile private var previewFlipped = false
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var permissionReceiverRegistered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != SonyA6400UsbController.ACTION_USB_PERMISSION) return
            val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && device != null) connect(device)
            else showStatus("USB permission was not granted")
        }
    }
    private val statusTick = object : Runnable {
        override fun run() {
            if (isFinishing) return
            statusView.text = camera.status
            fpsView.text = if (camera.liveViewFps > 0f) "USB live view · ${camera.liveViewFps.toInt()} fps" else "USB preview"
            refreshExposureLabels()
            if (++statusTicks % 3 == 0) refreshCameraState()
            updateRecButton()
            main.postDelayed(this, 750)
        }
    }
    private var statusTicks = 0
    private var recButton: Button? = null
    @Volatile private var moviePending = false
    private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val focusBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var focusStep = 0
    private val focusRepeat = object : Runnable {
        override fun run() {
            if (focusStep == 0 || !camera.connected) return
            nudgeFocus(focusStep)
            main.postDelayed(this, 130)
        }
    }

    /** Picks up changes made on the camera's dials, and the card-recording state. */
    private fun refreshCameraState() {
        if (!camera.connected || moviePending || !refreshing.compareAndSet(false, true)) return
        io.execute {
            try { camera.refreshSettings() } catch (_: Exception) {} finally { refreshing.set(false) }
        }
    }

    private fun updateRecButton() {
        val button = recButton ?: return
        val recording = camera.movieRecording
        button.text = if (moviePending) "…" else if (recording) "■ STOP" else "● REC"
        button.background = shape(if (recording) 0xFFE5342B.toInt() else 0xFF7A1F1B.toInt(), 10, 0xFFFF6B60.toInt())
    }

    private fun makeRecButton(): Button = button("● REC", 0xFF7A1F1B.toInt()) { toggleCardRecording() }.also {
        recButton = it
        updateRecButton()
    }

    /** The camera records to its own memory card; nothing is saved on the phone. */
    private fun toggleCardRecording() {
        if (moviePending) return
        if (!camera.connected) { Toast.makeText(this, "Connect the Sony camera first", Toast.LENGTH_SHORT).show(); return }
        val start = !camera.movieRecording
        moviePending = true
        updateRecButton()
        showStatus(if (start) "Starting recording on the camera card…" else "Stopping camera recording…")
        io.execute {
            val message = try {
                camera.setMovieRecording(start)
                if (start) "Recording on the camera's memory card" else "Recording stopped. The clip is on the camera's memory card."
            } catch (e: Exception) { e.message ?: "The camera rejected the record command" }
            moviePending = false
            runOnUiThread {
                if (!isFinishing) { updateRecButton(); Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun showWhiteBalance() {
        val setting = camera.setting(SonyA6400UsbController.PROP_WHITE_BALANCE)
        if (!camera.connected || setting == null || setting.choices.isEmpty()) {
            Toast.makeText(this, if (camera.connected) "The camera is not offering white balance choices in this mode" else "Connect the Sony camera first", Toast.LENGTH_LONG).show()
            return
        }
        chooseSetting(setting)
    }

    private fun toggleManualFocus() {
        val manual = (camera.setting(SonyA6400UsbController.PROP_FOCUS_MODE)?.current as? Number)?.toLong() == SonyA6400UsbController.FOCUS_MANUAL
        val target = if (manual) SonyA6400UsbController.FOCUS_CONTINUOUS else SonyA6400UsbController.FOCUS_MANUAL
        runCameraAction("Changing focus mode…") {
            val ok = camera.setVerified(SonyA6400UsbController.PROP_FOCUS_MODE, target)
            toastLater(if (!ok) "The camera did not change focus mode. Check the lens AF/MF switch." else if (manual) "Continuous AF" else "Manual focus")
        }
    }

    private fun nudgeFocus(step: Int) {
        if (!focusBusy.compareAndSet(false, true)) return
        io.execute {
            try {
                if (camera.ensureManualFocus()) toastLater("Switched the camera to manual focus")
                camera.driveFocus(step)
            } catch (e: Exception) {
                main.post { stopFocusDrive() }
                toastLater(e.message ?: "Focus move failed")
            } finally { focusBusy.set(false) }
        }
    }

    private fun stopFocusDrive() {
        focusStep = 0
        main.removeCallbacks(focusRepeat)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun focusButton(label: String, step: Int): Button {
        val b = button(label, 0xFF34363A.toInt()) { }
        b.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (camera.connected) { stopFocusDrive(); focusStep = step; focusRepeat.run() }
                    else Toast.makeText(this, "Connect the Sony camera first", Toast.LENGTH_SHORT).show()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopFocusDrive()
            }
            true
        }
        return b
    }

    private fun showTrackingSetup() = SonyTrackingSetup.show(this, camera, io)

    private fun toastLater(message: String) = runOnUiThread {
        if (!isFinishing) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun focusAtPoint(x: Int, y: Int) {
        val method = SonyTracking.method(this)
        val track = trackingEnabled
        SonyTracking.onLost = { toastLater("App follow lost the subject. Tap it again.") }
        runCameraAction(if (track) "Tracking selected subject…" else "Autofocus…") {
            if (track) toastLater(SonyTracking.start(camera, method, x, y))
            else camera.autofocusAt(x, y)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        camera = SonyA6400UsbController(this)
        ExternalCameraFeed.sonyController = camera
        registerUsbPermissionReceiver()
        buildUi()
        statusView.text = "Connect the a6400 with USB/OTG. Set Network → Ctrl w/ Smartphone to Off and USB Connection to PC Remote."
        main.post(statusTick)
    }

    private fun registerUsbPermissionReceiver() {
        val filter = IntentFilter(SonyA6400UsbController.ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(receiver, filter)
        permissionReceiverRegistered = true
    }

    private fun buildUi() {
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            buildLandscapeUi()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(9, 10, 12))
            setPadding(dp(10), dp(6), dp(10), dp(8))
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(button("‹  BACK", 0xFF34363A.toInt()) { finish() }, LinearLayout.LayoutParams(dp(82), dp(42)))
        header.addView(text("SONY USB MONITOR", 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.05f
        }, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(button("CONNECT", 0xFFE4B04B.toInt(), Color.BLACK) { onConnectPressed() }, LinearLayout.LayoutParams(dp(100), dp(42)))
        header.addView(button("FILTarPRO", 0xAA34363A.toInt()) { openFilTarProScreen() },
            LinearLayout.LayoutParams(dp(88), dp(42)).apply { marginStart = dp(4) })
        root.addView(header, LinearLayout.LayoutParams(-1, dp(48)))

        statusView = text("", 11f, 0xFFFFD27A.toInt(), false).apply {
            gravity = Gravity.CENTER_VERTICAL; maxLines = 2
        }
        root.addView(statusView, LinearLayout.LayoutParams(-1, dp(34)))

        val previewFrame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.MATRIX
            setBackgroundColor(Color.BLACK)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyPreviewTransform() }
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    val point = imagePoint(event.x, event.y)
                    if (point != null) focusAtPoint(point.first, point.second)
                    true
                } else true
            }
        }
        previewFrame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        val hint = text("Tap the picture to set the camera’s focus point", 11f, 0xCCFFFFFF.toInt(), false).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(10))
            setBackgroundColor(0x44000000)
        }
        previewFrame.addView(hint, FrameLayout.LayoutParams(-1, dp(36), Gravity.BOTTOM))
        root.addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        fpsView = text("USB preview", 10f, 0xFFB6B8BD.toInt(), false).apply { gravity = Gravity.CENTER }
        root.addView(fpsView, LinearLayout.LayoutParams(-1, dp(20)))
        root.addView(exposureControls(), LinearLayout.LayoutParams(-1, dp(76)))

        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) }
        val af = button("AF  HOLD", 0xFF34363A.toInt()) { }
        af.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { runCameraAction("Autofocus…") { camera.ensureAutoFocus(); camera.focusDown() }; true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { runCameraAction("") { camera.focusUp() }; true }
                else -> true
            }
        }
        bottom.addView(af, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(3) })
        bottom.addView(button(if (trackingEnabled) "TRACK ON" else "TRACK", 0xFF34363A.toInt()) { toggleTracking() },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        bottom.addView(button("SHUTTER", 0xFFE4B04B.toInt(), Color.BLACK) { runCameraAction("Releasing shutter…") { camera.takePhoto() } },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
        bottom.addView(button("SETTINGS", 0xFF34363A.toInt()) { showCameraSettings() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(3) })
        bottom.addView(button(if (previewFlipped) "FLIP ON" else "FLIP", 0xFF34363A.toInt()) { togglePreviewFlip() }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(3) })
        root.addView(bottom, LinearLayout.LayoutParams(-1, dp(52)))
        val second = LinearLayout(this).apply { gravity = Gravity.CENTER }
        listOf(
            makeRecButton(),
            button("WB", 0xFF34363A.toInt()) { showWhiteBalance() },
            button("AF / MF", 0xFF34363A.toInt()) { toggleManualFocus() },
            focusButton("◀ NEAR", -3),
            focusButton("FAR ▶", 3),
            button("TRACKING\nSETUP", 0xFF34363A.toInt()) { showTrackingSetup() }
        ).forEachIndexed { index, view ->
            second.addView(view, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (index > 0) marginStart = dp(4) })
        }
        root.addView(second, LinearLayout.LayoutParams(-1, dp(48)))
        setContentView(root)
        latestPreview?.let { preview.setImageBitmap(it) }
        preview.post { applyPreviewTransform() }
    }

    private fun buildLandscapeUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.MATRIX
            setBackgroundColor(Color.BLACK)
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyPreviewTransform() }
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    val point = imagePoint(event.x, event.y)
                    if (point != null) focusAtPoint(point.first, point.second)
                }
                true
            }
        }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.TOP
            setPadding(dp(8), dp(8), dp(8), dp(8)); background = shape(0x99090A0C.toInt(), 12)
        }
        left.addView(button("‹ BACK", 0xAA34363A.toInt()) { finish() }, LinearLayout.LayoutParams(dp(92), dp(40)))
        val afHold = button("AF HOLD", 0xAA34363A.toInt()) { }
        afHold.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { runCameraAction("Autofocus…") { camera.ensureAutoFocus(); camera.focusDown() }; true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { runCameraAction("") { camera.focusUp() }; true }
                else -> true
            }
        }
        left.addView(afHold, LinearLayout.LayoutParams(dp(92), dp(40)).apply { topMargin = dp(6) })
        left.addView(button(if (trackingEnabled) "TRACK ON" else "TRACK", 0xAA34363A.toInt()) { toggleTracking() },
            LinearLayout.LayoutParams(dp(92), dp(40)).apply { topMargin = dp(6) })
        for (view in listOf(button("AF / MF", 0xAA34363A.toInt()) { toggleManualFocus() },
                focusButton("◀ NEAR", -3), focusButton("FAR ▶", 3),
                button("TRACK SETUP", 0xAA34363A.toInt()) { showTrackingSetup() }))
            left.addView(view, LinearLayout.LayoutParams(dp(92), dp(40)).apply { topMargin = dp(6) })
        root.addView(ScrollView(this).apply { addView(left) }, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.TOP))

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.TOP
            setPadding(dp(8), dp(8), dp(8), dp(8)); background = shape(0x99090A0C.toInt(), 12)
        }
        right.addView(makeRecButton(), LinearLayout.LayoutParams(dp(110), dp(44)).apply { bottomMargin = dp(6) })
        right.addView(button("CONNECT", 0xDDE4B04B.toInt(), Color.BLACK) { onConnectPressed() }, LinearLayout.LayoutParams(dp(110), dp(40)))
        right.addView(button("WHITE BAL.", 0xAA34363A.toInt()) { showWhiteBalance() },
            LinearLayout.LayoutParams(dp(110), dp(40)).apply { topMargin = dp(6) })
        right.addView(button("CAM SETTINGS", 0xAA34363A.toInt()) { showCameraSettings() },
            LinearLayout.LayoutParams(dp(110), dp(40)).apply { topMargin = dp(6) })
        right.addView(button(if (previewFlipped) "FLIP ON" else "FLIP", 0xAA34363A.toInt()) { togglePreviewFlip() },
            LinearLayout.LayoutParams(dp(110), dp(40)).apply { topMargin = dp(6) })
        right.addView(button("FILTarPRO", 0xAA34363A.toInt()) { openFilTarProScreen() },
            LinearLayout.LayoutParams(dp(110), dp(40)).apply { topMargin = dp(6) })
        right.addView(button("SHUTTER", 0xDDE4B04B.toInt(), Color.BLACK) {
            runCameraAction("Releasing shutter…") { camera.takePhoto() }
        }, LinearLayout.LayoutParams(dp(110), dp(40)).apply { topMargin = dp(6) })
        root.addView(ScrollView(this).apply { addView(right) }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.TOP))

        statusView = text("", 11f, 0xFFFFD27A.toInt(), false).apply {
            gravity = Gravity.CENTER; maxLines = 2; setPadding(dp(8), dp(5), dp(8), dp(5))
            background = shape(0x99090A0C.toInt(), 10)
        }
        root.addView(statusView, FrameLayout.LayoutParams(-2, dp(38), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })
        fpsView = text("USB preview", 10f, Color.WHITE, false).apply {
            gravity = Gravity.CENTER; setPadding(dp(10), dp(4), dp(10), dp(4)); background = shape(0x99090A0C.toInt(), 10)
        }
        root.addView(fpsView, FrameLayout.LayoutParams(-2, dp(26), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        root.addView(exposureControls(), FrameLayout.LayoutParams(-1, dp(76), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = dp(124); rightMargin = dp(124); bottomMargin = dp(42)
        })
        setContentView(root)
        latestPreview?.let { preview.setImageBitmap(it) }
        preview.post { applyPreviewTransform() }
    }

    private fun toggleTracking() {
        trackingEnabled = !trackingEnabled
        if (!trackingEnabled) runCameraAction("") { SonyTracking.stop(camera) }
        Toast.makeText(this, if (trackingEnabled)
            "Tracking on: tap your subject. Use TRACKING SETUP if nothing follows."
        else "Tracking released", Toast.LENGTH_LONG).show()
        buildUi()
    }

    private fun togglePreviewFlip() {
        previewFlipped = !previewFlipped
        if (::preview.isInitialized) applyPreviewTransform()
        Toast.makeText(this, if (previewFlipped) "Preview flipped 180°" else "Preview orientation restored", Toast.LENGTH_SHORT).show()
        buildUi()
    }

    private fun openFilTarProScreen() {
        if (!camera.connected) {
            Toast.makeText(this, "Connect the Sony camera first", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SONY_USB_FEED, true)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        buildUi()
        statusView.text = camera.status
        refreshExposureLabels()
        preview.post { applyPreviewTransform() }
    }

    private fun exposureControls(): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf(
            Triple("SHUTTER", SonyA6400UsbController.PROP_SHUTTER, "1/100"),
            Triple("APERTURE", SonyA6400UsbController.PROP_APERTURE, "f/4.0"),
            Triple("ISO", SonyA6400UsbController.PROP_ISO, "ISO —"),
            Triple("EV", SonyA6400UsbController.PROP_EXPOSURE_COMP, "0.0 EV")
        ).forEachIndexed { index, control ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = shape(0xFF17191D.toInt(), 10, 0xFF33363A.toInt())
                setPadding(dp(3), dp(3), dp(3), dp(2))
            }
            card.addView(text(control.first, 9f, 0xFFB8BBC0.toInt(), true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, dp(16)))
            val value = text(control.third, 11f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; tag = "exposure:${control.second}"; maxLines = 1
            }
            card.addView(value, LinearLayout.LayoutParams(-1, dp(20)))
            val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
            actions.addView(button("−", 0xFF292C30.toInt()) { runCameraAction("") { camera.stepExposure(control.second, -1) } }, LinearLayout.LayoutParams(0, dp(28), 1f))
            actions.addView(button("+", 0xFF292C30.toInt()) { runCameraAction("") { camera.stepExposure(control.second, 1) } }, LinearLayout.LayoutParams(0, dp(28), 1f))
            card.addView(actions, LinearLayout.LayoutParams(-1, dp(28)))
            row.addView(card, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (index > 0) marginStart = dp(4)
            })
        }
        return row
    }

    private fun refreshExposureLabels() {
        val labels = listOf(
            SonyA6400UsbController.PROP_SHUTTER,
            SonyA6400UsbController.PROP_APERTURE,
            SonyA6400UsbController.PROP_ISO,
            SonyA6400UsbController.PROP_EXPOSURE_COMP
        )
        labels.forEach { code ->
            val value = camera.properties.firstOrNull { it.code == code }?.current ?: return@forEach
            val label = camera.formatSetting(code, value)
            val view = findExposureValue(code)
            view?.text = label
        }
    }

    private fun findExposureValue(code: Int): TextView? {
        fun search(v: View?): TextView? {
            if (v == null) return null
            if (v is TextView && v.tag == "exposure:$code") return v
            if (v is ViewGroup) for (i in 0 until v.childCount) search(v.getChildAt(i))?.let { return it }
            return null
        }
        return search(window.decorView)
    }

    private fun onConnectPressed() {
        val device = camera.sonyDevice()
        if (device == null) {
            showStatus("No Sony camera found. Connect the camera using a USB host/OTG cable.")
            return
        }
        if (camera.hasPermission(device)) connect(device) else {
            showStatus("Waiting for Android USB permission…")
            val intent = Intent(SonyA6400UsbController.ACTION_USB_PERMISSION).setPackage(packageName)
            val pending = PendingIntent.getBroadcast(this, 6410, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            camera.requestPermission(device, pending)
        }
    }

    private fun connect(device: UsbDevice) {
        showStatus("Connecting to Sony over USB…")
        io.execute {
            try {
                camera.connect(device) { jpeg ->
                    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                    if (bitmap != null) {
                        latestPreview = bitmap
                        SonyTracking.onFrame(bitmap)
                        ExternalCameraFeed.publish(bitmap)
                        runOnUiThread {
                            if (!isFinishing) {
                                preview.setImageBitmap(bitmap)
                                applyPreviewTransform()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing) {
                        showStatus(e.message ?: "Could not connect to Sony camera")
                        Toast.makeText(this, e.message ?: "Sony USB connection failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showCameraSettings() {
        if (!camera.connected) {
            Toast.makeText(this, "Connect the Sony camera first", Toast.LENGTH_SHORT).show()
            return
        }
        val editable = camera.properties.filter {
            (it.writable || it.code == 0x500A || it.code == 0xD22C || it.code in SonyA6400UsbController.STEPPED) &&
                it.choices.isNotEmpty() && it.dataType != 0xFFFF
        }
            .filterNot { it.code in listOf(0xD213, 0xD215, 0xD217, 0xD218, 0xD221, 0xD232, 0xD285) }
        if (editable.isEmpty()) {
            Toast.makeText(this, "The camera did not report selectable settings. Refresh after checking PC Remote mode.", Toast.LENGTH_LONG).show()
            return
        }
        val grid = GridLayout(this).apply { columnCount = 2; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        editable.forEachIndexed { index, setting ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = shape(0xFF191B1F.toInt(), 12, 0xFF3A3D42.toInt())
                setPadding(dp(7), dp(8), dp(7), dp(8))
                isClickable = true; isFocusable = true
                setOnClickListener { chooseSetting(setting) }
            }
            cell.addView(text(camera.settingName(setting.code), 11f, 0xFFBFC2C7.toInt(), true).apply { gravity = Gravity.CENTER; maxLines = 2 })
            cell.addView(text(camera.formatSetting(setting.code, setting.current), 13f, Color.WHITE, true).apply { gravity = Gravity.CENTER; maxLines = 1 })
            val lp = GridLayout.LayoutParams(GridLayout.spec(index / 2), GridLayout.spec(index % 2, 1f)).apply {
                width = 0; height = dp(64); setMargins(dp(4), dp(4), dp(4), dp(4))
            }
            grid.addView(cell, lp)
        }
        val scroll = ScrollView(this).apply { addView(grid) }
        AlertDialog.Builder(this)
            .setTitle("Sony camera settings")
            .setView(scroll)
            .setNeutralButton("Refresh") { _, _ -> runCameraAction("Refreshing camera settings…") { camera.refreshSettings() } }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun chooseSetting(setting: SonyA6400UsbController.Setting) {
        val options = setting.choices
        val labels = options.map { camera.formatSetting(setting.code, it) }
        AlertDialog.Builder(this)
            .setTitle(camera.settingName(setting.code))
            .setItems(labels.toTypedArray()) { _, index ->
                camera.supersedeStepping()
                runCameraAction("Setting ${camera.settingName(setting.code)}…") { camera.setSetting(setting, options[index]) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun imagePoint(x: Float, y: Float): Pair<Int, Int>? {
        val bmp = preview.drawable ?: return null
        val bw = bmp.intrinsicWidth.toFloat(); val bh = bmp.intrinsicHeight.toFloat()
        if (bw <= 0 || bh <= 0 || preview.width <= 0 || preview.height <= 0) return null
        val inverse = Matrix()
        if (!preview.imageMatrix.invert(inverse)) return null
        val source = floatArrayOf(x, y)
        inverse.mapPoints(source)
        val nx = source[0] / bw; val ny = source[1] / bh
        if (nx !in 0f..1f || ny !in 0f..1f) return null
        return (nx * 639f).toInt() to (ny * 426f).toInt()
    }

    private fun applyPreviewTransform() {
        if (!::preview.isInitialized || preview.width <= 0 || preview.height <= 0) return
        val drawable = preview.drawable ?: return
        val bw = drawable.intrinsicWidth.toFloat()
        val bh = drawable.intrinsicHeight.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val matrix = Matrix()
        val rotation = (when (windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_0 -> 270f
            Surface.ROTATION_90 -> 180f
            Surface.ROTATION_180 -> 90f
            else -> 0f
        } + if (previewFlipped) 180f else 0f) % 360f
        matrix.setRotate(rotation, bw / 2f, bh / 2f)
        val bounds = RectF(0f, 0f, bw, bh)
        matrix.mapRect(bounds)
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val scale = if (portrait) {
            maxOf(preview.width / bounds.width(), preview.height / bounds.height())
        } else {
            minOf(preview.width / bounds.width(), preview.height / bounds.height())
        }
        matrix.postTranslate(-bounds.left, -bounds.top)
        matrix.postScale(scale, scale)
        matrix.postTranslate((preview.width - bounds.width() * scale) / 2f,
            (preview.height - bounds.height() * scale) / 2f)
        preview.imageMatrix = matrix
    }

    private fun runCameraAction(progress: String, action: () -> Unit) {
        if (!camera.connected) {
            if (progress.isNotEmpty()) Toast.makeText(this, "Connect the Sony camera first", Toast.LENGTH_SHORT).show()
            return
        }
        if (progress.isNotEmpty()) showStatus(progress)
        io.execute {
            try { action() }
            catch (e: Exception) {
                runOnUiThread { if (!isFinishing) Toast.makeText(this, e.message ?: "Camera command failed", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun showStatus(value: String) {
        if (::statusView.isInitialized) statusView.text = value
    }

    private fun button(label: String, color: Int, textColor: Int = Color.WHITE, action: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 11f; setTextColor(textColor); typeface = Typeface.DEFAULT_BOLD
        isAllCaps = false; minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(4), 0, dp(4), 0); background = shape(color, 10, if (color == 0xFFE4B04B.toInt()) 0 else 0xFF44474C.toInt())
        setOnClickListener { action() }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun shape(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        main.removeCallbacks(statusTick)
        stopFocusDrive()
        SonyTracking.reset()
        SonyTracking.onLost = null
        try { if (permissionReceiverRegistered) unregisterReceiver(receiver) } catch (_: Exception) {}
        if (ExternalCameraFeed.sonyController === camera) ExternalCameraFeed.sonyController = null
        try { io.execute { camera.close() } } catch (_: Exception) {}
        io.shutdown()
        super.onDestroy()
    }
}
