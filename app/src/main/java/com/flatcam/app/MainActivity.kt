package com.flatcam.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraAccessException
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.text.TextUtils
import android.util.Rational
import android.view.InputDevice
import android.view.KeyEvent
import android.view.ViewGroup
import kotlin.math.exp
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.flatcam.app.sony.ExternalCameraFeed
import com.flatcam.app.sony.SonyA6400UsbController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * FilTarPro by filmtarget - a manual / flat-profile cinema camera built on the public Camera2 API.
 * It only talks to the camera through this app's own session, so it cannot change the
 * phone's native camera app or any system setting.
 */
class MainActivity : Activity() {

    companion object {
        const val EXTRA_SONY_USB_FEED = "com.flatcam.app.extra.SONY_USB_FEED"
    }

    data class PhotoOpt(val size: Size, val maxRes: Boolean)
    private data class RecCfg(val size: Size, val fps: Int, val hevc: Boolean, val tenBit: Boolean = false, val hevcLevel: Int = 0)
    private class Pill(val box: LinearLayout, val value: TextView)

    // ---------------------------------------------------------------- colours
    private val amber = Color.parseColor("#FFB300")
    private val red = Color.parseColor("#FF3B30")
    private val glass = 0x70000000
    private val hair = 0x33FFFFFF
    private val ui = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- views
    private lateinit var cm: CameraManager
    private lateinit var tv: TextureView
    private lateinit var sonyPreview: ImageView
    private var sonyFeedMode = false
    @Volatile private var sonyRecording = false
    private var sonyMovieCommandPending = false
    private var sonyPreviewFlipped = false
    private var sonyTracking = false
    private var latestSonyFrame: Bitmap? = null
    private var sonyPixelBuffer = IntArray(0)
    private var sonyLutPixelBuffer = IntArray(0)
    private val sonyLutBuffers = arrayOfNulls<Bitmap>(3)
    private var sonyLutBufferIndex = 0
    private val sonyFrameBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sonyFrameWorker = Executors.newSingleThreadExecutor()
    private val sonyCommandWorker = Executors.newSingleThreadExecutor()
    private var pendingSonySettingCode = -1
    private var pendingSonySettingIndex = -1
    private val sonySettingCommit = Runnable { commitSonySliderSetting() }
    private lateinit var overlay: OverlayView
    private lateinit var gridView: ThirdsGrid
    private lateinit var hist: HistogramView
    private lateinit var recBtn: RecordButton
    private lateinit var timerTv: TextView
    private lateinit var fmtChip: TextView
    private lateinit var afChip: TextView
    private lateinit var segVideo: TextView
    private lateinit var segPhoto: TextView
    private lateinit var nightBtn: TextView
    private lateinit var lensBtn: TextView
    private lateinit var flashView: View
    private lateinit var strip: LinearLayout
    private lateinit var stripLabel: TextView
    private lateinit var stripSeek: SeekBar
    private lateinit var stripMode: TextView
    private lateinit var stripFocusRow: LinearLayout
    private lateinit var settings: ScrollView
    private lateinit var settingsLayer: FrameLayout
    private lateinit var settingsHost: LinearLayout
    private var gridLayer: FrameLayout? = null
    private var gridOpen = false
    private lateinit var aspectBox: LinearLayout
    private lateinit var aspectVal: TextView
    private var pendingZoom = 0f
    private lateinit var rawSwitch: Switch
    private lateinit var lowBoostRow: View
    private lateinit var videoChip: TextView
    private lateinit var photoChip: TextView
    private lateinit var fpsChip: TextView
    private lateinit var vu: VuView
    private lateinit var meterBtn: TextView
    private lateinit var audioChip: TextView
    private lateinit var audioRowChip: TextView
    private lateinit var thumbView: ImageView
    private lateinit var presetScroll: HorizontalScrollView
    private lateinit var presetRow: LinearLayout
    private lateinit var stripLock: TextView
    private lateinit var meterCard: LinearLayout
    private lateinit var meterText: TextView
    private lateinit var rackChip: TextView
    private val markChips = arrayOfNulls<TextView>(3)
    private val pills = HashMap<Int, Pill>()
    private lateinit var ctl: FrameLayout
    private lateinit var flipBtn: TextView
    private lateinit var settingsBtn: TextView
    private lateinit var padChip: TextView
    private lateinit var timerCol: LinearLayout
    private lateinit var segBox: LinearLayout
    private lateinit var stripBox: LinearLayout
    private lateinit var stripTop: LinearLayout
    private lateinit var stripChips: LinearLayout
    private var portraitUi: Boolean? = null

    // ---------------------------------------------------------------- threading
    private var bgThread: HandlerThread? = null
    private lateinit var bg: Handler
    private var frameThread: HandlerThread? = null
    private var frameH: Handler? = null
    private val executor = Executor { r -> bg.post(r) }

    // ---------------------------------------------------------------- camera objects
    private var ids: List<String> = emptyList()
    private var backIds: List<String> = emptyList()
    private var frontIds: List<String> = emptyList()
    private var curFacing = 0          // 0 back, 1 front
    private var idIdx = 0
    private var openedId: String? = null
    private var switching = false
    private var mirrorPreview = true
    private lateinit var chars: CameraCharacteristics
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var previewSize = Size(1280, 720)
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var maxReader: ImageReader? = null
    private var monitorReader: ImageReader? = null
    private var recorder: MediaRecorder? = null
    private var recorderSurface: Surface? = null
    private var recPfd: ParcelFileDescriptor? = null
    private var recUri: Uri? = null

    // ---------------------------------------------------------------- discovered options
    private var videoSizes: List<Size> = emptyList()
    private var photoOpts: List<PhotoOpt> = emptyList()
    private var rawSize: Size? = null
    private var hlg10Available = false
    private var eightBitLogAvailable = false
    private var maxAfRegions = 0
    private var faceMode = 0
    private var zoomMin = 1f
    private var zoomMax = 1f
    private var hasLowBoost = false
    private val fpsOpts = intArrayOf(24, 30, 60)
    private val nightFrames = intArrayOf(6, 8, 12)

    // ---------------------------------------------------------------- user state
    private var videoMode = true
    private var recording = false
    private var videoIdx = 0
    private var photoIdx = 0
    private var fpsIdx = 1
    private var rawOn = false
    private var compat264 = false   // "H.264 only"; see also forceHevc
    private var expMode = 0            // 0 auto, 1 cine auto-ISO, 2 manual
    private var manualFocus = false
    private var manualWb = false
    private var isoP = 0
    private var shutP = 500
    private var focusP = 0
    private var kelvinP = 437
    private var evP = 500
    private var profile = 1            // 0 standard, 1 flat, 2 log-like, 3 10-bit HDR video, 4 stronger 8-bit log
    private var edgeLvl = 0
    private var nrLvl = 0
    private var ois = true
    private var eis = false
    private var lowBoost = false
    private var nightOn = false
    private var nightIdx = 1
    private var faceAf = true
    private var showGrid = false
    private var showHist = true
    private var zoom = 1f
    private var selected = 0
    private var retried = false
    private var curRec: RecCfg? = null
    private var recStartMs = 0L

    // ---- locks, focus marks, tap-focus, meter, audio
    private var lockExp = false
    private var lockWb = false
    private var lockEv = false
    private var lockFocus = false
    private val marks = intArrayOf(-1, -1, -1)
    private val markPts = arrayOfNulls<PointF>(3)     // sensor coordinates of the subject a mark was set on
    private var markNext = 0
    private var markHoldIndex = -1
    private var markHoldDownX = 0f
    private var markHoldDownY = 0f
    private var markHoldFired = false
    private val removeHeldMark = Runnable {
        val i = markHoldIndex
        if (i in 0..2 && marks[i] >= 0) {
            removeMark(i)
            markHoldFired = true
        }
        markHoldIndex = -1
    }
    private var tappedSensor: PointF? = null

    // ---- manual focus marks 1-4: lens positions chosen with the focus slider
    private val manualMarks = IntArray(4) { -1 }
    private var manualRowOpen = false
    private lateinit var manualRow: LinearLayout
    private val manualChips = arrayOfNulls<TextView>(4)

    // ---- tap-and-hold (2 s) to mark a spot
    private var pendingMarkPoint: PointF? = null      // sensor point being focused before it is stored as A/B/C
    private var spotHoldArmed = false
    private val spotHoldAction = Runnable {
        if (spotHoldArmed) {
            spotHoldArmed = false
            markHoldFired = true
            overlay.endHold()
            overlay.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            if (sonyFeedMode) releaseLock() else markSpot(markHoldDownX, markHoldDownY)
        }
    }

    // ---- following the tapped subject (the tracker itself runs on the frame thread)
    private class TrackSeed(val u: Float, val v: Float, val generation: Int)
    private val bitmapTracker = BitmapTracker()
    @Volatile private var trackingOn = false
    @Volatile private var trackGeneration = 0
    @Volatile private var trackSeed: TrackSeed? = null
    @Volatile private var trackResult: Pair<Int, SubjectTracker.Result>? = null
    private var trackerSeededGeneration = -1
    private var trackLostSince = 0L
    private var trackRotation = 0
    private val rackOpts = intArrayOf(300, 700, 1500, 3000, 5000, 8000)
    private var rackIdx = 2
    private var rackCurve = 1                          // 0 soft, 1 cine, 2 linear
    private val satOpts = floatArrayOf(1f, 0.8f, 0.6f, 0.45f)
    private var satIdx = 2
    private var wbAutoHold = false
    private var awbSince = 0L
    private var rackAnim: ValueAnimator? = null
    private var flickerHz = 50
    private var afScan = false
    private var scanStart = 0L
    private var waitSettle = false
    private var settledSince = 0L
    private var tapTime = 0L
    private var pointRect: RectF? = null
    @Volatile private var lastFocusDist = 0f
    @Volatile private var lastAperture = 0f
    private var maxAeRegions = 0
    private var aeCompOk = false
    private var analogMax = 0
    private var meterArmed = false
    @Volatile private var meterPhase = 0       // 0 idle, 1 metering, 2 finishing
    private var meterRegion: Rect? = null
    private var meterFace = false
    private var meterStart = 0L
    @Volatile private var meterConv = 0
    private var meterIso = 100
    private var meterNs = 16_000_000L
    private var facesSensor: List<Rect> = emptyList()
    private var prevEff = 0
    private var audioSel = -1                  // -1 auto, 0 phone mic, else device id
    private var usedAudioMode = 1
    private var scoOn = false
    private val audioMgr by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // ---------------------------------------------------------------- live camera readouts
    @Volatile private var lastIso = 100
    @Volatile private var lastExpNs = 10_000_000L
    @Volatile private var lastFrameNs = 0L
    @Volatile private var lastBoost: Int? = null
    @Volatile private var lastTonemapMode: Int? = null
    @Volatile private var havePreviewExposure = false
    @Volatile private var faceRects: List<Rect> = emptyList()
    @Volatile private var lastGains: RggbChannelVector? = null
    @Volatile private var lastTransform: ColorSpaceTransform? = null
    private var wbBase: RggbChannelVector? = null

    // ---------------------------------------------------------------- cine auto-ISO state
    private var autoE = 0.0
    private var cineIso = 100
    private var cineShutNs = 16_000_000L
    private var wide = false

    // ---------------------------------------------------------------- focus / tracking state
    @Volatile private var afRegion: MeteringRectangle? = null
    private var appliedRegion: Rect? = null
    private var lastAfUpdate = 0L
    private var afMode = 0             // 0 auto face, 1 face lock, 2 object lock
    private var lockCenter: PointF? = null
    private var primaryCenter: PointF? = null
    private var lastLockRegion: Rect? = null
    private var lockRect: RectF? = null
    private var lostTicks = 0
    private var faceViewRects: List<RectF> = emptyList()
    private val imgRect = RectF()
    private var gbmp: Bitmap? = null
    private var gpx = IntArray(0)
    private var gray = IntArray(0)
    private var gw = 0
    private var gh = 0
    private var tickN = 0

    // ---------------------------------------------------------------- still capture state
    private var pendingRaw: Image? = null
    private var pendingResult: TotalCaptureResult? = null
    private var awaitingRaw = false
    private var burstExpected = 0
    private val burstFrames = ArrayList<ByteArray>()
    private var burstOrient = 0

    private val fps get() = if (recording) (curRec?.fps ?: fpsOpts[fpsIdx]) else fpsOpts[fpsIdx]

    // =====================================================================
    // Lifecycle
    // =====================================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sonyFeedMode = intent.getBooleanExtra(EXTRA_SONY_USB_FEED, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        fun facing(id: String) = try { cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) } catch (_: Exception) { null }
        backIds = cm.cameraIdList.filter { facing(it) == CameraCharacteristics.LENS_FACING_BACK }
        frontIds = cm.cameraIdList.filter { facing(it) == CameraCharacteristics.LENS_FACING_FRONT }
        if (backIds.isEmpty() && frontIds.isEmpty()) { toast("No camera found"); finish(); return }
        curFacing = if (backIds.isNotEmpty()) 0 else 1
        ids = if (curFacing == 0) backIds else frontIds
        buildUi()
        if (sonyFeedMode) {
            ExternalCameraFeed.filTarProSink = { frame -> onSonyPreviewFrame(frame) }
            ExternalCameraFeed.latestFrame?.let { onSonyPreviewFrame(it) }
        }
        var pin = prefs.getString("pin", null)
        if (pin == null) { pin = "%04d".format((Math.random() * 10000).toInt()); prefs.edit().putString("pin", pin).apply() }
        remote = RemoteServer(this, pin, { c -> onRemote(c) }, { ui.post { lastState = ""; updateMonChip(); updateRepeating() } },
            { monitorEncodeWorker.execute { monitorVideoEncoder?.requestSyncFrame() } },
            { monitorEncodeWorker.execute { monitorVideoEncoder?.notifyNetworkCongestion() } })
        remote.start()
        ExternalCameraFeed.frameSink = { frame ->
            if (::remote.isInitialized && remote.canSendH264() && !monitorEncoderUnavailable) {
                if (monitorEncoding.compareAndSet(false, true)) {
                    try {
                        monitorEncodeWorker.execute {
                            try {
                                val old = monitorVideoEncoder
                                val replace = old == null || externalEncoderSourceWidth != frame.width || externalEncoderSourceHeight != frame.height
                                val encoder = if (replace) {
                                    val next = MonitorH264Encoder(frame.width, frame.height, monitorQualityLevel,
                                        onFormat = { w, h, csd0, csd1 -> remote.sendH264Config(w, h, csd0, csd1) },
                                        onFrame = { bytes, key, pts -> remote.sendH264Frame(bytes, key, pts) })
                                    monitorVideoEncoder = next
                                    externalEncoderSourceWidth = frame.width
                                    externalEncoderSourceHeight = frame.height
                                    try { old?.close() } catch (_: Exception) {}
                                    next
                                } else old!!
                                encoder.encode(frame)
                            } catch (_: Exception) {
                                try { monitorVideoEncoder?.close() } catch (_: Exception) {}
                                monitorVideoEncoder = null
                                monitorEncoderUnavailable = true
                                remote.disableH264ForCurrentClient()
                                if (remote.canSendFrame()) remote.sendFrame(frame, 0, frame.width, frame.height)
                            } finally { monitorEncoding.set(false) }
                        }
                    } catch (_: Exception) { monitorEncoding.set(false) }
                }
            } else if (::remote.isInitialized && remote.canSendFrame()) {
                remote.sendFrame(frame, 0, frame.width, frame.height)
            }
        }
        applyMonitorSettings()
    }

    override fun onDestroy() {
        ExternalCameraFeed.frameSink = null
        if (sonyFeedMode) ExternalCameraFeed.filTarProSink = null
        try { sonyFrameWorker.shutdownNow() } catch (_: Exception) {}
        try { sonyCommandWorker.shutdownNow() } catch (_: Exception) {}
        try { remote.close() } catch (_: Exception) {}
        try { monitorVideoEncoder?.close() } catch (_: Exception) {}
        monitorVideoEncoder = null
        try { monitorEncodeWorker.shutdownNow() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SONY_USB_FEED, false) && !sonyFeedMode) {
            sonyFeedMode = true
            buildUi()
            ExternalCameraFeed.filTarProSink = { frame -> onSonyPreviewFrame(frame) }
            ExternalCameraFeed.latestFrame?.let { onSonyPreviewFrame(it) }
            applyMonitorSettings()
        }
    }

    override fun onResume() {
        super.onResume()
        registerCardWatcher()
        if (sonyFeedMode && ExternalCameraFeed.sonyController?.connected != true) {
            sonyFeedMode = false
            sonyRecording = false
            ExternalCameraFeed.filTarProSink = null
            buildUi()
            applyMonitorSettings()
        }
        bgThread = HandlerThread("cam").also { it.start() }
        bg = Handler(bgThread!!.looper)
        frameThread = HandlerThread("camera-frames").also { it.start() }
        frameH = Handler(frameThread!!.looper)
        ui.post(tick)
        monThread = HandlerThread("mon").also { it.start() }
        monH = Handler(monThread!!.looper)
        monBusy.set(false)
        ui.post(monLoop)
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(levelL, it, SensorManager.SENSOR_DELAY_UI) }
        try { dispMgr.registerDisplayListener(dispListener, ui) } catch (_: Exception) {}
        try { inputMgr.registerInputDeviceListener(inputListener, ui) } catch (_: Exception) {}
        refreshPad()
        ui.post {
            if (!sonyFeedMode) onRotationChanged()
            else {
                val p = isPortrait()
                if (p != portraitUi) applyLayout(p)
                sonyPreview.post { applySonyPreviewTransform() }
                applyAspect()
            }
        }
        Thread { MediaRepo.query(this, false).firstOrNull()?.let { loadThumb(it.uri) } }.start()
        if (!sonyFeedMode) openIfReady()
    }

    override fun onPause() {
        // finish the phone file while the screen and the microphone are still ours
        stopSonyPhoneRecording("Recording ended because you left the FilTarPro screen")
        unregisterCardWatcher()
        ui.removeCallbacks(sonySettingCommit)
        stopSonyJog(); sonyDragging = false
        SonyLens.cancelCalibration()
        ui.removeCallbacks(tick)
        ui.removeCallbacks(monLoop)
        ui.removeCallbacks(removeHeldMark)
        markHoldIndex = -1
        markHoldFired = false
        cancelSpotHold()
        if (!sonyFeedMode) { rackAnim?.cancel(); clearFocusTarget() }
        try { sm.unregisterListener(levelL) } catch (_: Exception) {}
        monThread?.quitSafely(); monThread = null; monH = null
        try { dispMgr.unregisterDisplayListener(dispListener) } catch (_: Exception) {}
        try { inputMgr.unregisterInputDeviceListener(inputListener) } catch (_: Exception) {}
        rackAnim?.cancel()
        if (recording) stopRecordingQuiet()
        closeCamera()
        frameThread?.quitSafely(); frameThread = null; frameH = null
        bgThread?.quitSafely()
        bgThread = null
        super.onPause()
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (sonyFeedMode) {
            val p = isPortrait()
            if (p != portraitUi) applyLayout(p)
            sonyPreview.post { applySonyPreviewTransform() }
            applyAspect()
        } else onRotationChanged()
    }

    private val dispMgr by lazy { getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    private val dispListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { onRotationChanged() }
    }

    @Suppress("DEPRECATION")
    private fun displayRot(): Int = windowManager.defaultDisplay.rotation

    private fun isPortrait(): Boolean {
        val pt = android.graphics.Point()
        @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealSize(pt)
        return pt.y > pt.x
    }

    /** Phone turned: re-arrange every control for portrait or landscape and re-fit the preview. */
    private fun onRotationChanged() {
        if (!::ctl.isInitialized) return
        val p = isPortrait()
        if (p != portraitUi) applyLayout(p)
        if (::overlay.isInitialized) {
            overlay.lutBmp = null
            overlay.focusBmp = null
            overlay.invalidate()
        }
        // Wait for the new layout pass before calculating the preview crop.
        tv.post {
            tv.surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
            configureTransform()
            applyAspect()
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (code == 2) {
            if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) toast(if (remote.startBluetooth()) "Bluetooth link on" else "Turn Bluetooth on first")
            else toast("Bluetooth permission is needed for the Bluetooth link")
            return
        }
        if (res.isNotEmpty() && res.all { it == PackageManager.PERMISSION_GRANTED }) openIfReady()
        else toast("Camera and microphone permission are needed")
    }

    private fun openIfReady() {
        if (sonyFeedMode || !::tv.isInitialized || !tv.isAvailable || device != null || bgThread == null) return
        val need = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), 1); return }
        openCamera()
    }

    // =====================================================================
    // UI construction
    // =====================================================================
    private fun round(color: Int, r: Int = 12, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun label(text: String, size: Float = 12f, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun chip(text: String, onClick: (TextView) -> Unit) = label(text, 11f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = round(glass, 14, hair)
        setOnClickListener { onClick(this) }
    }

    private fun lp(w: Int, h: Int, g: Int = Gravity.NO_GRAVITY) = FrameLayout.LayoutParams(w, h, g)

    private fun ll(w: Int, h: Int, wt: Float = 0f) = LinearLayout.LayoutParams(w, h, wt)

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        tv = TextureView(this)
        tv.visibility = if (sonyFeedMode) View.GONE else View.VISIBLE
        root.addView(tv, lp(-1, -1))
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) = openIfReady()
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) {
                // TextureView resets its default SurfaceTexture buffer size to its view size on rotation.
                // Restore the camera stream size before capturing monitor frames.
                if (device != null) s.setDefaultBufferSize(previewSize.width, previewSize.height)
                tv.post { configureTransform(); applyAspect() }
            }
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {}
        }
        tv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!sonyFeedMode) {
                if (device != null) tv.surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
                configureTransform()
                applyAspect()
            }
        }
        sonyPreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.MATRIX
            setBackgroundColor(Color.BLACK)
            visibility = if (sonyFeedMode) View.VISIBLE else View.GONE
            contentDescription = "Sony a6400 USB live view"
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applySonyPreviewTransform() }
        }
        root.addView(sonyPreview, lp(-1, -1))
        gridView = ThirdsGrid(this).apply { visibility = View.GONE }
        root.addView(gridView, lp(-1, -1))
        overlay = OverlayView(this)
        root.addView(overlay, lp(-1, -1))
        setupGestures()
        flashView = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f }
        root.addView(flashView, lp(-1, -1))
        ctl = FrameLayout(this)
        root.addView(ctl, lp(-1, -1))

        makeWidgets()
        setContentView(root)
        applyLayout(isPortrait())
        selectParam(0)
        updateMarkChips()
        if (sonyFeedMode) {
            sonyRecording = ExternalCameraFeed.sonyController?.movieRecording == true
            fmtChip.text = "SONY a6400 · USB PREVIEW"
            afChip.text = if (sonyTracking) "TRACK ON" else "TOUCH AF"
            recBtn.photo = !videoMode
            updateSonyRecButton()
            updateSonyDestinationChip()
        }
    }

    private fun onSonyPreviewFrame(frame: Bitmap) {
        if (!sonyFeedMode || isFinishing || isDestroyed) return
        // a recording without the look takes every picture, even while the screen is still busy with the last one
        if (!sonyPhoneUsesLook) sonyPhone?.submit(frame)
        if (!sonyFrameBusy.compareAndSet(false, true)) return
        latestSonyFrame = frame
        try {
            sonyFrameWorker.execute {
                try {
                    val lut = monitor.lut
                    val shown = if (lut == null || frame.isRecycled) frame else {
                        val n = frame.width * frame.height
                        if (sonyPixelBuffer.size < n) sonyPixelBuffer = IntArray(n)
                        frame.getPixels(sonyPixelBuffer, 0, frame.width, 0, 0, frame.width, frame.height)
                        if (sonyLutPixelBuffer.size < n) sonyLutPixelBuffer = IntArray(n)
                        lut.apply(sonyPixelBuffer, sonyLutPixelBuffer, n)
                        val idx = sonyLutBufferIndex++ % sonyLutBuffers.size
                        var bitmap = sonyLutBuffers[idx]
                        if (bitmap == null || bitmap.width != frame.width || bitmap.height != frame.height) {
                            bitmap = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
                            sonyLutBuffers[idx] = bitmap
                        }
                        bitmap!!.setPixels(sonyLutPixelBuffer, 0, frame.width, 0, 0, frame.width, frame.height)
                        bitmap
                    }
                    if (sonyPhoneUsesLook) shown?.let { sonyPhone?.submit(it) }
                    runOnUiThread {
                        if (sonyFeedMode && !isFinishing && ::sonyPreview.isInitialized) {
                            sonyPreview.setImageBitmap(shown)
                            applySonyPreviewTransform()
                        }
                    }
                } catch (_: Throwable) {
                } finally { sonyFrameBusy.set(false) }
            }
        } catch (_: Exception) { sonyFrameBusy.set(false) }
    }

    /** Every control is created once; applyLayout() only decides where it sits. */
    private fun makeWidgets() {
        timerTv = label("", 13f, red, true).apply { typeface = Typeface.MONOSPACE }
        vu = VuView(this)
        spaceTv = label("", 10f, Color.WHITE, true).apply {
            typeface = Typeface.MONOSPACE; maxLines = 1
            setOnClickListener { showSpaceInfo() }
        }
        timerCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(timerTv)
            addView(vu, ll(dp(72), dp(6)).apply { topMargin = dp(2) })
            addView(spaceTv, ll(-2, -2).apply { topMargin = dp(2) })
        }
        segVideo = label("VIDEO", 11f, Color.BLACK, true).apply { gravity = Gravity.CENTER; setPadding(dp(14), dp(6), dp(14), dp(6)); setOnClickListener { setMode(true) } }
        segPhoto = label("PHOTO", 11f, Color.WHITE, true).apply { gravity = Gravity.CENTER; setPadding(dp(14), dp(6), dp(14), dp(6)); setOnClickListener { setMode(false) } }
        segBox = LinearLayout(this).apply { background = round(glass, 16, hair); addView(segVideo); addView(segPhoto) }
        fmtChip = label("", 10f, Color.WHITE, true).apply { setPadding(dp(10), 0, dp(6), 0); typeface = Typeface.MONOSPACE; maxLines = 1 }
        afChip = chip("AF") { _ ->
            if (sonyFeedMode) sonyToggleTracking()
            else if (afMode != 0 || lockFocus || manualFocus || pendingMarkPoint != null) releaseLock()
            else toast("Tap a person or object to focus and follow it. Hold 2 seconds to mark a spot for rack focus.")
        }
        // the light meter reads the phone's camera, so in Sony mode this button chooses where recordings go
        meterBtn = chip("METER") { toggleMeter() }.also { b -> b.setOnLongClickListener { if (sonyFeedMode) { showSonyDestinations(); true } else false } }
        audioChip = chip("MIC") { cycleAudio() }
        padChip = chip("PAD") { showPadHelp() }.apply { visibility = View.GONE }
        for (c in listOf(afChip, meterBtn, audioChip, padChip)) { c.maxLines = 1; c.ellipsize = TextUtils.TruncateAt.END }
        hist = HistogramView(this)
        monChip = chip("MON") { showMonitorDialog() }
        markTv = label("FilTarpro by filmtarget", 9f, Color.WHITE, false).apply { alpha = 0.38f; letterSpacing = 0.08f }
        styleSeg()

        for ((id, name) in listOf(1 to "ISO", 2 to "SHUTTER", 3 to "FOCUS", 4 to "WB", 5 to "EV", 7 to "APERTURE", 6 to "LUT", 9 to "LENS MM")) pills[id] = makePill(id, name)
        aspectBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5)); background = round(glass, 10, hair)
            setOnClickListener { showAspectPanel() }
        }
        aspectBox.addView(label("ASPECT", 9f, 0xFFB0B0B0.toInt()).apply { letterSpacing = 0.12f })
        aspectVal = label("FULL", 13f, Color.WHITE, true).apply { typeface = Typeface.MONOSPACE; maxLines = 1 }
        aspectBox.addView(aspectVal)

        nightBtn = chip("NIGHT") { b ->
            nightOn = !nightOn
            if (nightOn && photoOpts.getOrNull(photoIdx)?.maxRes == true) {
                photoIdx = photoOpts.indexOfFirst { !it.maxRes }.coerceAtLeast(0)
                startPreviewSession()
            }
            b.background = round(if (nightOn) amber else glass, 14, hair)
            b.setTextColor(if (nightOn) Color.BLACK else Color.WHITE)
            if (nightOn) toast("Night stack on: hold still for about 1 second")
        }
        nightBtn.visibility = View.GONE
        recBtn = RecordButton(this).apply { setOnClickListener { onShutter() } }
        lensBtn = chip("LENS 1") { _ -> showLensPanel() }
        flipBtn = chip("FRONT") { _ -> if (sonyFeedMode) toggleSonyPreviewFlip() else flipCamera() }
        if (backIds.isEmpty() || frontIds.isEmpty()) flipBtn.visibility = View.GONE
        settingsBtn = chip("SETTINGS") { _ -> setSettingsOpen(settingsLayer.visibility != View.VISIBLE) }
        for (c in listOf(lensBtn, flipBtn, settingsBtn, nightBtn)) c.gravity = Gravity.CENTER

        thumbView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = round(glass, 10, 0x88FFFFFF.toInt())
            clipToOutline = true
            setOnClickListener { startActivity(Intent(this@MainActivity, GalleryActivity::class.java)) }
        }

        // bottom: presets + slider strip
        presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(presetRow); visibility = View.GONE }
        strip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8)); background = round(glass, 18, hair); visibility = View.GONE
        }
        stripLabel = label("", 12f, Color.WHITE, true).apply { typeface = Typeface.MONOSPACE }
        stripSeek = SeekBar(this).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(amber)
            thumbTintList = ColorStateList.valueOf(amber)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onSliderChanged(p) }
                override fun onStartTrackingTouch(sb: SeekBar) { if (sonyFeedMode) sonyDragging = true }
                override fun onStopTrackingTouch(sb: SeekBar) { onSliderReleased() }
            })
        }
        stripTop = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(stripLabel, ll(dp(100), -2))
            addView(stripSeek, ll(0, -2, 1f))
        }
        stripFocusRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        for (i in 0..2) {
            val c = chip("ABC"[i].toString()) { _ -> markTap(i) }
            c.setPadding(dp(8), dp(6), dp(8), dp(6))
            holdToRemove(c, { marks[i] >= 0 }) { removeMark(i) }
            markChips[i] = c
            stripFocusRow.addView(c, ll(-2, -2).apply { leftMargin = dp(3) })
        }
        rackChip = chip(rackText()) { _ -> rackIdx = (rackIdx + 1) % rackOpts.size; updateRackUi() }
        rackChip.setPadding(dp(8), dp(6), dp(8), dp(6))
        stripFocusRow.addView(rackChip, ll(-2, -2).apply { leftMargin = dp(3) })
        stripLock = chip("LOCK") { onLockClick() }
        stripMode = chip("AUTO") { onStripMode() }
        stripChips = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(stripFocusRow)
            addView(stripLock, ll(-2, -2).apply { leftMargin = dp(6) })
            addView(stripMode, ll(-2, -2).apply { leftMargin = dp(4) })
        }
        manualRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER; visibility = View.GONE
            setPadding(dp(8), dp(5), dp(8), dp(5)); background = round(glass, 16, hair)
        }
        for (i in 0..3) {
            val c = chip("SET ${i + 1}") { _ -> manualTap(i) }
            c.gravity = Gravity.CENTER; c.maxLines = 1
            c.setPadding(dp(4), dp(7), dp(4), dp(7))
            holdToRemove(c, { manualMarks[i] >= 0 }) { removeManualMark(i) }
            manualChips[i] = c
            manualRow.addView(c, ll(0, -2, 1f).apply { leftMargin = dp(3); rightMargin = dp(3) })
        }
        stripBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        stripBox.addView(presetScroll, ll(-1, -2).apply { bottomMargin = dp(6) })
        stripBox.addView(manualRow, ll(-1, -2).apply { bottomMargin = dp(6) })
        stripBox.addView(strip, ll(-1, -2))

        meterCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10))
            background = round(0xDD101114.toInt(), 16, 0x66FFFFFF); visibility = View.GONE
        }
        meterText = label("", 12f, Color.WHITE, true).apply { typeface = Typeface.MONOSPACE }
        meterCard.addView(meterText)
        val mrow = LinearLayout(this)
        mrow.addView(chip("APPLY") { applyMeter(false) }.also { meterApplyChip = it })
        mrow.addView(chip("APPLY + LOCK") { applyMeter(true) }.also { meterLockChip = it }, ll(-2, -2).apply { leftMargin = dp(6) })
        mrow.addView(chip("CLOSE") { closeMeter() }, ll(-2, -2).apply { leftMargin = dp(6) })
        meterCard.addView(mrow, ll(-2, -2).apply { topMargin = dp(8) })

        buildSettings()
    }

    private fun detach(vararg vs: View) { for (v in vs) (v.parent as? ViewGroup)?.removeView(v) }

    private fun applyLayout(portrait: Boolean) {
        portraitUi = portrait
        val all = ArrayList<View>()
        all.addAll(listOf(timerCol, segBox, fmtChip, afChip, meterBtn, audioChip, padChip, hist, nightBtn, recBtn,
            lensBtn, flipBtn, settingsBtn, thumbView, stripBox, meterCard, settingsLayer, stripTop, stripChips, monChip, markTv, aspectBox))
        gridLayer?.let { all.add(it) }
        for (p in pills.values) all.add(p.box)
        detach(*all.toTypedArray())
        ctl.removeAllViews()
        // slider strip: one row in landscape, two rows in portrait
        strip.removeAllViews()
        if (portrait) {
            strip.orientation = LinearLayout.VERTICAL
            strip.addView(stripTop, ll(-1, -2))
            strip.addView(stripChips, ll(-1, -2).apply { topMargin = dp(6) })
        } else {
            strip.orientation = LinearLayout.HORIZONTAL
            strip.addView(stripTop, ll(0, -2, 1f))
            strip.addView(stripChips, ll(-2, -2).apply { leftMargin = dp(8) })
        }
        if (portrait) layoutPortrait() else layoutLandscape()
        gridLayer?.let { if (gridOpen) ctl.addView(it, lp(-1, -1)) }
        refreshFlipUi()
    }

    private fun topGradient() = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xAA000000.toInt(), 0x00000000))

    private fun layoutLandscape() {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(16)); background = topGradient()
        }
        top.addView(timerCol, ll(dp(84), -2))
        top.addView(segBox)
        top.addView(monChip, ll(-2, -2).apply { leftMargin = dp(8) })
        top.addView(fmtChip, ll(0, -2, 1f))
        for (c in listOf(afChip, meterBtn, audioChip, padChip)) top.addView(c, ll(-2, -2).apply { leftMargin = dp(6) })
        top.addView(hist, ll(dp(90), dp(34)).apply { leftMargin = dp(10) })
        ctl.addView(top, lp(-1, -2, Gravity.TOP))

        val left = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val colA = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val colB = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (id in listOf(1, 3, 5, 6, 9)) colA.addView(pills[id]!!.box, ll(dp(74), -2).apply { bottomMargin = dp(4) })
        for (id in listOf(2, 4, 7)) colB.addView(pills[id]!!.box, ll(dp(74), -2).apply { bottomMargin = dp(4) })
        colB.addView(aspectBox, ll(dp(74), -2).apply { bottomMargin = dp(4) })
        left.addView(colA)
        left.addView(colB, ll(-2, -2).apply { leftMargin = dp(6) })
        ctl.addView(left, lp(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(12); topMargin = dp(26) })

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        right.addView(nightBtn, ll(dp(76), -2).apply { bottomMargin = dp(8) })
        right.addView(recBtn, ll(dp(74), dp(74)))
        right.addView(flipBtn, ll(dp(76), -2).apply { topMargin = dp(10) })
        right.addView(lensBtn, ll(dp(76), -2).apply { topMargin = dp(6) })
        right.addView(settingsBtn, ll(dp(76), -2).apply { topMargin = dp(6) })
        ctl.addView(right, lp(-2, -2, Gravity.END or Gravity.TOP).apply { rightMargin = dp(14); topMargin = dp(44) })

        ctl.addView(thumbView, lp(dp(50), dp(50), Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(27); bottomMargin = dp(8) })
        val sw = resources.displayMetrics.widthPixels
        ctl.addView(stripBox, lp(min(dp(620), sw - dp(250)), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
        ctl.addView(markTv, lp(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = dp(14); bottomMargin = dp(8) })
        ctl.addView(meterCard, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(70) })
        ctl.addView(settingsLayer, lp(-1, -1)); settingsHost.layoutParams = FrameLayout.LayoutParams(min(dp(380), resources.displayMetrics.widthPixels - dp(40)), -1, Gravity.END).apply { rightMargin = dp(16); topMargin = dp(12); bottomMargin = dp(12) }
    }

    private fun layoutPortrait() {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(16)); background = topGradient()
        }
        val r1 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        r1.addView(timerCol, ll(dp(84), -2))
        r1.addView(segBox)
        r1.addView(View(this), ll(0, 1, 1f))
        r1.addView(monChip)
        r1.addView(View(this), ll(0, 1, 1f))
        r1.addView(hist, ll(dp(84), dp(32)))
        val r2 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        r2.addView(afChip, ll(0, -2, 1.5f))
        r2.addView(meterBtn, ll(0, -2, 1f).apply { leftMargin = dp(5) })
        r2.addView(audioChip, ll(0, -2, 1.3f).apply { leftMargin = dp(5) })
        r2.addView(padChip, ll(0, -2, 0.8f).apply { leftMargin = dp(5) })
        top.addView(r1, ll(-1, -2))
        top.addView(r2, ll(-1, -2).apply { topMargin = dp(8) })
        top.addView(fmtChip, ll(-1, -2).apply { topMargin = dp(6) })
        top.addView(markTv, ll(-2, -2).apply { topMargin = dp(2); leftMargin = dp(10) })
        ctl.addView(top, lp(-1, -2, Gravity.TOP))

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(10), dp(12)) }
        val pr = LinearLayout(this)
        for (id in listOf(1, 2, 3, 4, 5)) pr.addView(pills[id]!!.box, ll(0, -2, 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
        val pr2 = LinearLayout(this)
        for (id in listOf(7, 6, 9)) pr2.addView(pills[id]!!.box, ll(0, -2, 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
        pr2.addView(aspectBox, ll(0, -2, 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
        bottom.addView(pr, ll(-1, -2).apply { bottomMargin = dp(6) })
        bottom.addView(pr2, ll(-1, -2).apply { bottomMargin = dp(8) })
        bottom.addView(stripBox, ll(-1, -2))
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(thumbView, ll(dp(54), dp(54)))
        row.addView(View(this), ll(0, 1, 1f))
        row.addView(recBtn, ll(dp(74), dp(74)))
        row.addView(View(this), ll(0, 1, 1f))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(flipBtn, ll(dp(76), -2))
        col.addView(lensBtn, ll(dp(76), -2).apply { topMargin = dp(6) })
        row.addView(col)
        bottom.addView(row, ll(-1, -2).apply { topMargin = dp(10) })
        val row2 = LinearLayout(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
        row2.addView(nightBtn, ll(dp(90), -2))
        row2.addView(settingsBtn, ll(dp(110), -2).apply { leftMargin = dp(8) })
        bottom.addView(row2, ll(-1, -2).apply { topMargin = dp(8) })
        ctl.addView(bottom, lp(-1, -2, Gravity.BOTTOM))

        ctl.addView(meterCard, lp(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(124) })
        ctl.addView(settingsLayer, lp(-1, -1)); settingsHost.layoutParams = FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(10); rightMargin = dp(10); topMargin = dp(40); bottomMargin = dp(20) }
    }

    // ---- modal helpers ------------------------------------------------------
    private fun modalOpen() = (::settingsLayer.isInitialized && settingsLayer.visibility == View.VISIBLE) || gridOpen

    private fun setSettingsOpen(open: Boolean) {
        if (open) closeGrid()
        settingsLayer.visibility = if (open) View.VISIBLE else View.GONE
        if (open) { settingsLayer.bringToFront(); settings.scrollTo(0, 0) }
    }

    private fun closeGrid() {
        gridOpen = false
        gridLayer?.let { (it.parent as? ViewGroup)?.removeView(it) }
        gridLayer = null
    }

    /** A pick-from-a-grid panel that sits above everything and swallows touches until BACK is pressed. */
    private fun showGridPanel(title: String, cells: List<View>, cols: Int, extra: View? = null) {
        closeGrid()
        val layer = FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt()); isClickable = true; isFocusable = true }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(0xF0101114.toInt(), 18, hair); setPadding(dp(14), dp(10), dp(14), dp(14))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(chip("‹  BACK") { closeGrid() }.apply { setPadding(dp(14), dp(8), dp(14), dp(8)); setTextColor(Color.BLACK); background = round(amber, 14) })
        head.addView(label(title, 13f, Color.WHITE, true).apply { letterSpacing = 0.15f; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(head, LinearLayout.LayoutParams(-1, -2))
        extra?.let { card.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, 0) }
        var row: LinearLayout? = null
        for ((i, c) in cells.withIndex()) {
            if (i % cols == 0) { row = LinearLayout(this); col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }) }
            row!!.addView(c, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) })
        }
        val rem = cells.size % cols
        if (rem != 0) repeat(cols - rem) { row!!.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) }) }
        val sv = ScrollView(this).apply { addView(col) }
        card.addView(sv, LinearLayout.LayoutParams(-1, -2))
        val w = min(dp(560), resources.displayMetrics.widthPixels - dp(32))
        layer.addView(card, FrameLayout.LayoutParams(w, -2, Gravity.CENTER).apply { topMargin = dp(16); bottomMargin = dp(16) })
        gridLayer = layer; gridOpen = true
        ctl.addView(layer, lp(-1, -1))
    }

    private fun cellBox(selected: Boolean): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setPadding(dp(6), dp(8), dp(6), dp(8))
        background = round(if (selected) 0x44FFB300 else 0x22FFFFFF, 12, if (selected) amber else hair)
    }

    private fun pickRatio(i: Int) {
        if (ratioLocked()) return
        ratioIdx = i.coerceIn(0, ratioVals.size - 1)
        applyAspect()
        if (ratioIdx == ratioVals.size - 1) promptCustomRatio()
    }

    /** The video file's frame size is fixed when recording starts. */
    private fun ratioLocked(): Boolean {
        if (!recording && sonyPhone == null) return false
        toast("Stop recording to change the aspect ratio")
        return true
    }

    private fun showAspectPanel() {
        if (ratioLocked()) return
        val port = portraitUi == true
        val screenAr = max(imgRect.width(), 1f).let { if (imgRect.height() > 0f) imgRect.width() / imgRect.height() else 1.78f }
        val cells = ratioNames.indices.map { i ->
            val r0 = if (i == ratioVals.size - 1) customRatio else ratioVals[i]
            val shown = if (r0 <= 0f) screenAr else if (port) 1f / r0 else r0
            val b = cellBox(i == ratioIdx)
            b.addView(RatioThumb(this, shown, i == ratioIdx), LinearLayout.LayoutParams(dp(64), dp(44)))
            b.addView(label(ratioNames[i], 10f, if (i == ratioIdx) amber else Color.WHITE, true).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(0, dp(4), 0, 0) })
            b.setOnClickListener { closeGrid(); pickRatio(i) }
            b
        }
        val ex = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ex.addView(label("Black bar visibility", 11f, 0xFFB0B0B0.toInt()))
        val sb = SeekBar(this).apply {
            max = barOpts.size - 1; progress = barIdx
            progressTintList = android.content.res.ColorStateList.valueOf(amber); thumbTintList = android.content.res.ColorStateList.valueOf(amber)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) { if (u) { barIdx = p; applyAspect() } }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        ex.addView(sb)
        val lab = LinearLayout(this)
        lab.addView(label("Solid black", 10f, 0xFFB0B0B0.toInt()), LinearLayout.LayoutParams(0, -2, 1f))
        lab.addView(label("Faint", 10f, 0xFFB0B0B0.toInt()))
        ex.addView(lab)
        showGridPanel("ASPECT RATIO", cells, if (port) 3 else 4, ex)
    }

    // ---- lenses --------------------------------------------------------------
    private class LensItem(val title: String, val sub: String, val idx: Int, val zoomTo: Float)
    private data class LensFocal(val actual: Float?, val equivalent: Float?)

    private fun lensFocal(id: String): LensFocal = try {
        val c = cm.getCameraCharacteristics(id)
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.takeIf { it > 0f }
        val sz = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val eq = if (f == null || sz == null || sz.width <= 0f || sz.height <= 0f) null
                 else f * 43.27f / kotlin.math.hypot(sz.width, sz.height)
        LensFocal(f, eq)
    } catch (_: Exception) { LensFocal(null, null) }

    private fun lensName(eq: Float) = when { eq < 18f -> "Ultra-wide"; eq <= 40f -> "Main"; else -> "Telephoto" }

    private fun lensTitle(info: LensFocal, relativeZoom: Float?, index: Int): String {
        info.equivalent?.let { return lensName(it) }
        return when {
            relativeZoom == null -> "Lens ${index + 1}"
            relativeZoom < 0.75f -> "Ultra-wide"
            relativeZoom <= 1.35f -> "Main"
            else -> "Telephoto"
        }
    }

    private fun lensSubtitle(info: LensFocal, relativeZoom: Float?): String {
        val focal = when {
            info.actual != null && info.equivalent != null -> "%.1fmm actual · %dmm eq".format(info.actual, info.equivalent.roundToInt())
            info.equivalent != null -> "${info.equivalent.roundToInt()}mm eq"
            info.actual != null -> "%.1fmm focal".format(info.actual)
            else -> "Focal length unavailable"
        }
        val zoom = relativeZoom?.takeIf { it > 0f && it.isFinite() }?.let { "%.1f×".format(it) } ?: "Zoom unavailable"
        return "$focal · $zoom"
    }

    private fun lensItems(): List<LensItem> {
        val out = ArrayList<LensItem>()
        if (ids.isEmpty() || !::chars.isInitialized) return out
        val infos = ids.map { lensFocal(it) }
        val knownEq = infos.mapNotNull { it.equivalent }
        val refEq = knownEq.minByOrNull { abs(it - 26f) }
        val knownActual = infos.mapNotNull { it.actual }.sorted()
        val refActual = knownActual.getOrNull(knownActual.size / 2)
        fun displayZoom(info: LensFocal): Float? = when {
            info.equivalent != null && refEq != null -> info.equivalent / refEq
            refEq == null && info.actual != null && refActual != null -> info.actual / refActual
            else -> null
        }
        if (curFacing == 1) {
            infos.forEachIndexed { i, info ->
                out.add(LensItem(if (ids.size > 1) "Front ${i + 1}" else "Front", lensSubtitle(info, displayZoom(info)), i, 1f))
            }
            return out
        }
        infos.forEachIndexed { i, info ->
            val relative = displayZoom(info)
            out.add(LensItem(lensTitle(info, relative, i), lensSubtitle(info, relative), i, 1f))
        }
        val base = infos.getOrNull(idIdx)
        if (base != null) {
            val phys = if (Build.VERSION.SDK_INT >= 28) chars.physicalCameraIds else emptySet<String>()
            for (pid in phys) {
                if (pid in ids) continue
                val info = lensFocal(pid)
                val zr = when {
                    base.equivalent != null && info.equivalent != null -> info.equivalent / base.equivalent
                    base.equivalent == null && info.equivalent == null && base.actual != null && info.actual != null -> info.actual / base.actual
                    else -> continue
                }
                if (zr < zoomMin - 0.01f || zr > zoomMax + 0.01f || abs(zr - 1f) < 0.08f) continue
                if (out.any { it.idx == idIdx && abs(it.zoomTo - zr) < 0.12f }) continue
                val relative = displayZoom(info) ?: zr
                out.add(LensItem(lensTitle(info, relative, out.size), lensSubtitle(info, relative), idIdx, zr.coerceIn(zoomMin, zoomMax)))
            }
            if (phys.isEmpty() && zoomMin < 0.95f && out.none { it.title == "Ultra-wide" }) {
                val relative = refEq?.let { zoomMin } ?: zoomMin
                out.add(LensItem("Ultra-wide", "Focal length unavailable · %.1f×".format(relative), idIdx, zoomMin))
            }
        }
        out.sortBy { it.sub.substringAfterLast("·").trim().removeSuffix("×").toFloatOrNull() ?: Float.MAX_VALUE }
        return out
    }

    private fun lensActive(li: List<LensItem>): Int {
        var best = 0; var bd = Float.MAX_VALUE
        li.forEachIndexed { i, it ->
            if (it.idx != idIdx) return@forEachIndexed
            val d = abs(it.zoomTo - zoom)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    private fun pickLens(n: Int) {
        val li = lensItems()
        val it = li.getOrNull(n) ?: return
        if (it.idx != idIdx) { pendingZoom = it.zoomTo; switchCamera(curFacing, it.idx) }
        else { zoom = it.zoomTo.coerceIn(zoomMin, zoomMax); updateRepeating(); refreshInfo(); refreshFlipUi() }
    }

    private fun showLensPanel() {
        val li = lensItems()
        if (li.isEmpty()) { toast("Lens information is not available"); return }
        val act = lensActive(li)
        val cells = li.mapIndexed { i, it ->
            val b = cellBox(i == act)
            b.addView(label(it.title, 12f, if (i == act) amber else Color.WHITE, true).apply { gravity = Gravity.CENTER; maxLines = 1 })
            b.addView(label(it.sub, 9f, 0xFFB0B0B0.toInt()).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            b.setOnClickListener { closeGrid(); pickLens(i) }
            b
        }
        showGridPanel("${li.size} LENSES  ·  ${if (curFacing == 0) "REAR" else "FRONT"}", cells, if (portraitUi == true) 2 else min(li.size, 4))
    }

    private fun refreshFlipUi() {
        if (!::flipBtn.isInitialized) return
        if (sonyFeedMode) {
            flipBtn.text = if (sonyPreviewFlipped) "FLIP ON" else "FLIP"
            lensBtn.text = "USB"
            flipBtn.isEnabled = true
            lensBtn.isEnabled = false
            lensBtn.visibility = View.VISIBLE
            return
        }
        flipBtn.isEnabled = true
        lensBtn.isEnabled = true
        flipBtn.text = if (curFacing == 0) "FRONT" else "REAR"
        val li = lensItems()
        lensBtn.text = "LENS ${lensActive(li) + 1}/${li.size}"
        lensBtn.visibility = if (li.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun flipCamera() {
        if (sonyFeedMode) { toast("The Sony a6400 is the active camera source"); return }
        val target = 1 - curFacing
        if ((if (target == 0) backIds else frontIds).isEmpty()) { toast("No ${if (target == 0) "rear" else "front"} camera"); return }
        switchCamera(target, 0)
    }

    private fun toggleSonyPreviewFlip() {
        sonyPreviewFlipped = !sonyPreviewFlipped
        if (::sonyPreview.isInitialized) applySonyPreviewTransform()
        if (::flipBtn.isInitialized) flipBtn.text = if (sonyPreviewFlipped) "FLIP ON" else "FLIP"
        toast(if (sonyPreviewFlipped) "Sony preview flipped 180°" else "Sony preview orientation restored")
    }

    private fun switchCamera(facing: Int, idx: Int) {
        if (recording) { toast("Stop recording before switching camera"); return }
        if (switching) return
        switching = true
        curFacing = facing
        ids = if (facing == 0) backIds else frontIds
        idIdx = idx.coerceIn(0, max(ids.size - 1, 0))
        rackAnim?.cancel()
        closeCamera()
        refreshFlipUi()
        bg.postDelayed({ switching = false; openCamera() }, 350)
    }

    private fun makePill(id: Int, name: String): Pill {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5)); background = round(glass, 10, hair)
            setOnClickListener {
                if (id == 9 && sonyFeedMode) {
                    toast("Digital lens crops the phone camera. In Sony mode, choose the lens on the Sony.")
                } else if (id == 7 && !sonyFeedMode) {
                    toast(if (lastAperture > 0f) "Lens aperture f/${"%.1f".format(lastAperture)}. This phone's lens aperture is fixed." else "This phone does not report its lens aperture.")
                } else selectParam(if (selected == id) 0 else id)
            }
        }
        box.addView(label(name, 9f, 0xFFB0B0B0.toInt()).apply { letterSpacing = 0.12f })
        val v = label("-", 13f, Color.WHITE, true).apply { typeface = Typeface.MONOSPACE }
        box.addView(v)
        return Pill(box, v)
    }

    private fun styleSeg() {
        segVideo.setTextColor(if (videoMode) Color.BLACK else Color.WHITE)
        segVideo.background = if (videoMode) round(amber, 16) else null
        segPhoto.setTextColor(if (!videoMode) Color.BLACK else Color.WHITE)
        segPhoto.background = if (!videoMode) round(amber, 16) else null
    }

    private fun setMode(video: Boolean) {
        if (recording || sonyRecording || sonyPhone != null || videoMode == video) return
        videoMode = video
        styleSeg()
        recBtn.photo = !video
        nightBtn.visibility = if (video) View.GONE else View.VISIBLE
        if (sonyFeedMode) { refreshInfo(); return }
        startPreviewSession()
        refreshInfo()
    }

    private fun onShutter() {
        if (sonyFeedMode) {
            if (videoMode) toggleSonyRecording() else sonyStill()
            return
        }
        if (videoMode) { if (recording) stopRecording() else startRecording(0) } else capture()
    }

    // ---- Sony mode: where recordings go, and recording the live view on the phone -------
    @Volatile private var sonyPhone: SonyPhoneRecorder? = null   // the live-view thread hands it pictures
    @Volatile private var sonyPhoneUsesLook = false
    private var sonyPhoneUri: Uri? = null
    private var sonyPhoneFile: ParcelFileDescriptor? = null
    private var sonyPhoneSize = ""

    private val sonyDestinationNames = arrayOf("Camera memory card", "Phone storage", "Both: phone + camera card")

    /** 0 camera card, 1 phone, 2 both. */
    private var sonyDestination: Int
        get() = prefs.getInt("sonyRecordTo", 0).coerceIn(0, 2)
        set(value) { prefs.edit().putInt("sonyRecordTo", value).apply() }
    private val sonyToPhone get() = sonyDestination != 0
    private val sonyToCard get() = sonyDestination != 1
    private val sonyBusyRecording get() = sonyRecording || sonyPhone != null

    private fun updateSonyDestinationChip() {
        if (sonyFeedMode && ::fmtChip.isInitialized) fmtChip.text = sonyStatusText()
    }

    private fun showSonyDestinations() {
        if (sonyBusyRecording || sonyMovieCommandPending) { toast("Stop recording to change where it is saved"); return }
        AlertDialog.Builder(this).setTitle("Record and capture to")
            .setSingleChoiceItems(sonyDestinationNames, sonyDestination) { dialog, which ->
                sonyDestination = which
                updateSonyDestinationChip()
                dialog.dismiss()
                toast(when (which) {
                    0 -> "Camera card: the camera's full quality files"
                    1 -> "${if (videoToCard()) "External card" else "Phone"}: a proxy made from the camera's small USB live view"
                    else -> "Full quality on the camera card, with a proxy on the phone"
                })
            }.setNegativeButton("Cancel", null).show()
    }

    /** 0 = 1080p, 1 = 720p, 2 = the size that arrives. */
    private var sonyPhoneSizeChoice: Int
        get() = prefs.getInt("sonyRecordSize", 0).coerceIn(0, 2)
        set(value) { prefs.edit().putInt("sonyRecordSize", value).apply() }

    private fun showSonyMovieFormat() {
        stopSonyJog()
        SonyMovieFormat.show(this, ExternalCameraFeed.sonyController, sonyCommandWorker,
            { sonyBusyRecording || sonyMovieCommandPending || SonyLens.calibrating },
            { latestSonyFrame?.let { "${it.width}×${it.height}" } ?: "no picture yet" }) {
            if (!isFinishing) { buildPresets(); refreshStrip(true); updatePills() }
        }
    }

    private fun sonyStatusText(): String {
        val phone = sonyPhone != null
        return when {
            phone && sonyRecording -> "REC ${phoneSideName()} $sonyPhoneSize + CARD"
            phone -> "REC ${phoneSideName()} $sonyPhoneSize"
            sonyRecording -> "REC CAMERA CARD"
            else -> "SONY a6400 · TO " + when (sonyDestination) { 0 -> "CAMERA CARD"; 1 -> phoneSideName(); else -> "BOTH" } + " · LONG-PRESS METER"
        }
    }

    private fun updateSonyRecButton() {
        if (!sonyFeedMode || !::recBtn.isInitialized) return
        recBtn.recording = videoMode && sonyBusyRecording
        fmtChip.text = sonyStatusText()
    }

    /** REC stops what is running for the chosen destination; otherwise it starts that destination. */
    private fun toggleSonyRecording() {
        if (sonyMovieCommandPending) return
        val stopping = sonyPhone != null || (sonyRecording && sonyToCard)
        if (stopping) {
            if (sonyPhone != null) stopSonyPhoneRecording(null)
            if (sonyRecording && sonyToCard) setSonyCardRecording(false)
            return
        }
        // the phone starts first, so it also covers the moment the camera takes to begin
        val phoneStarted = sonyToPhone && startSonyPhoneRecording()
        if (sonyToCard) setSonyCardRecording(true)
        else if (phoneStarted) toast("Recording on the phone")
    }

    /** The crop and orientation that give a file matching the frame on screen. */
    private fun sonyOutputCrop(frame: Bitmap): FrameMath.Crop {
        val turned = (displayRot() == Surface.ROTATION_0 || displayRot() == Surface.ROTATION_180)
        return FrameMath.externalCrop(frame.width.toFloat() / frame.height, imgRect.width(), imgRect.height(), turned, frameRatioEff())
    }

    private fun phoneSpaceLeft(): Long {
        val open = sonyPhoneFile
        if (sonyPhoneOnCard && open != null) return ExternalCard.freeBytes(open.fileDescriptor) ?: Long.MAX_VALUE
        return try { android.os.StatFs(Environment.getExternalStorageDirectory().path).availableBytes } catch (_: Exception) { Long.MAX_VALUE }
    }

    private fun startSonyPhoneRecording(): Boolean {
        val frame = latestSonyFrame
        if (frame == null || ExternalCameraFeed.sonyController?.connected != true) {
            toast("No Sony live view yet. Connect the a6400 in the Sony USB Monitor.")
            return false
        }
        if (!videoToCard() && phoneSpaceLeft() < 500L * 1024 * 1024) {
            toast("The phone has less than 500 MB free. Free some space before recording.")
            return false
        }
        val crop = sonyOutputCrop(frame)
        val microphone = chosenAudio()
        val allowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val modes = when {
            !allowed -> intArrayOf(0)
            microphone != null -> intArrayOf(2, 3, 1, 0)
            else -> intArrayOf(1, 0)
        }
        if (allowed && microphone != null && microphone.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && !scoOn) {
            @Suppress("DEPRECATION") audioMgr.startBluetoothSco()
            scoOn = true
            Thread.sleep(800)
        }
        var lastError: String? = null
        // The chosen size first, then smaller ones if this phone's encoder refuses it.
        // Within a size: exact shape first, as some encoders only take sizes in steps of 16.
        val wanted = sonyPhoneSizeChoice
        val attempts = (wanted..2).flatMap { level -> listOf(level to 2, level to 16) }
        for ((level, align) in attempts) {
            val size = if (level == 2) FrameMath.encodeSize(frame.width, frame.height, crop, align, align)
                else FrameMath.enlargedSize(frame.width * crop.fx, frame.height * crop.fy,
                    if (level == 0) 1920 else 1280, if (level == 0) 1080 else 720, align)
            val shape = size.first.toFloat() / size.second
            var w = frame.width * crop.fx
            var h = frame.height * crop.fy
            if (w / h > shape) w = h * shape else h = w / shape
            val trimmed = FrameMath.Crop(w / frame.width, h / frame.height)
            for (mode in modes) {
                var uri: Uri? = null
                var file: ParcelFileDescriptor? = null
                try {
                    val out = openVideoOutput("FilTarPro_SONY_PROXY_${stamp()}${ratioTag()}.mp4")
                    uri = out.first; file = out.second
                    val onCard = videoOutputOnCard
                    var created: SonyPhoneRecorder? = null
                    val phone = SonyPhoneRecorder(SonyPhoneRecorder.Setup(size.first, size.second, trimmed,
                        prefs.getBoolean("sonyRecordUpsideDown", false),
                        SonyPhoneRecorder.bitRate(size.first, size.second, prefs.getBoolean("sonyRecordSmall", false)),
                        mode, if (mode >= 2) microphone else null,
                        forceHevc && !compat264 && encoderCaps("video/hevc").isNotEmpty(),
                        if (onCard && cardNeedsSplit()) 4_000_000_000L else 0L)) { problem ->
                        ui.post { if (sonyPhone != null && sonyPhone === created) stopSonyPhoneRecording(problem) }
                    }
                    created = phone
                    val useLook = prefs.getBoolean("sonyRecordLook", true) && monitor.lut != null
                    // with the look on, the first picture must carry it too
                    val first = if (useLook) withLook(frame) else frame
                    phone.start(file.fileDescriptor, first)
                    sonyPhoneUsesLook = useLook
                    sonyPhoneUri = uri
                    sonyPhoneFile = file
                    sonyPhoneOnCard = onCard
                    sonyPhoneSize = "${size.first}×${size.second}"
                    sonyPhone = phone
                    if (!sonyRecording) recStartMs = SystemClock.elapsedRealtime()
                    // the saved frame is fixed now, so keep the screen from turning
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
                    if (level != wanted) toast("This phone could not record that size. Recording ${size.first}×${size.second}.")
                    if (mode == 0) toast("Recording without sound")
                    else if (microphone != null && mode < 2) toast("External mic could not be used. Recording with the phone mic.")
                    updateSonyRecButton()
                    return true
                } catch (e: Exception) {
                    lastError = e.message
                    try { file?.close() } catch (_: Exception) {}
                    uri?.let { deleteMedia(it) }
                }
            }
        }
        releaseBluetoothMic()
        toast("The phone could not start recording" + (lastError?.let { ": $it" } ?: ""))
        return false
    }

    private fun releaseBluetoothMic() {
        if (scoOn) { try { @Suppress("DEPRECATION") audioMgr.stopBluetoothSco() } catch (_: Exception) {}; scoOn = false }
    }

    /** [problem] is set when the recording is being ended for the user. The file so far is kept if it can be. */
    private fun stopSonyPhoneRecording(problem: String?) {
        val phone = sonyPhone ?: return
        sonyPhone = null
        sonyPhoneUsesLook = false
        val saved = phone.stop()
        try { sonyPhoneFile?.close() } catch (_: Exception) {}
        sonyPhoneFile = null
        val onCard = sonyPhoneOnCard
        sonyPhoneOnCard = false
        val uri = sonyPhoneUri
        sonyPhoneUri = null
        if (uri != null) {
            try { if (saved) finishMedia(uri) else deleteMedia(uri) } catch (_: Exception) {}
        }
        releaseBluetoothMic()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        val result = if (saved) (if (onCard) "Video saved on the external card" else "Phone video saved in Movies/FilTarPro") else "The phone video could not be saved"
        toast(if (problem == null) result else "$problem. $result" + if (sonyRecording) ". The camera card may still be recording." else "")
        updateSonyRecButton()
    }

    /** A copy of the live-view picture with the on-screen look applied. */
    private fun withLook(frame: Bitmap): Bitmap {
        val lut = monitor.lut ?: return frame
        val n = frame.width * frame.height
        val source = IntArray(n)
        val result = IntArray(n)
        frame.getPixels(source, 0, frame.width, 0, 0, frame.width, frame.height)
        lut.apply(source, result, n)
        return Bitmap.createBitmap(result, frame.width, frame.height, Bitmap.Config.ARGB_8888)
    }

    private fun sonyStill() {
        if (sonyToPhone) saveSonyFrame()
        if (sonyToCard) sendSonyCommand("Capturing on Sony…") { it.takePhoto() }
        if (!sonyToPhone) toast("Taking the photo on the camera. It is saved to the camera card, not the phone.")
    }

    private fun saveSonyFrame() {
        val frame = latestSonyFrame
        if (frame == null) { toast("No Sony live view yet"); return }
        val crop = sonyOutputCrop(frame)
        val upsideDown = prefs.getBoolean("sonyRecordUpsideDown", false)
        val look = prefs.getBoolean("sonyRecordLook", true)
        val name = "FilTarPro_SONY_PROXY_${stamp()}${ratioTag()}.jpg"
        flash()
        monitorEncodeWorker.execute {
            try {
                val source = if (look) withLook(frame) else frame
                val (w, h) = FrameMath.pixels(source.width, source.height, crop)
                val turn = Matrix().apply { if (upsideDown) postRotate(180f) }
                val picture = Bitmap.createBitmap(source, (source.width - w) / 2, (source.height - h) / 2, w, h, turn, false)
                val bytes = java.io.ByteArrayOutputStream()
                picture.compress(Bitmap.CompressFormat.JPEG, 96, bytes)
                savePhoto(name, StillRenderer.Output(bytes.toByteArray(), picture.width, picture.height, false, null))
                toast("Saved to phone: ${picture.width}×${picture.height} live-view picture")
            } catch (e: Exception) {
                toast("The picture could not be saved on the phone")
            }
        }
    }

    private fun setSonyCardRecording(start: Boolean) {
        if (sonyMovieCommandPending) return
        val controller = ExternalCameraFeed.sonyController
        if (controller == null || !controller.connected) {
            toast("Return to Sony USB Monitor and reconnect the a6400")
            return
        }
        sonyMovieCommandPending = true
        fmtChip.text = if (start) "STARTING CAMERA RECORDING…" else "STOPPING CAMERA RECORDING…"
        try {
            sonyCommandWorker.execute {
                try {
                    controller.setMovieRecording(start)
                    sonyRecording = start
                    if (start && sonyPhone == null) recStartMs = SystemClock.elapsedRealtime()
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        sonyMovieCommandPending = false
                        updateSonyRecButton()
                        toast(if (!start) "Camera recording stopped · saved to the memory card"
                            else if (sonyPhone != null) "Recording on the phone and the camera card"
                            else "Recording on the a6400 memory card")
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        sonyMovieCommandPending = false
                        updateSonyRecButton()
                        toast((e.message ?: "The a6400 rejected the movie recording command") +
                            if (sonyPhone != null) " The phone is still recording." else "")
                    }
                }
            }
        } catch (_: Exception) {
            sonyMovieCommandPending = false
            updateSonyRecButton()
            toast("Sony camera connection is no longer active")
        }
    }

    private fun sonyCodeForSelection(id: Int): Int? = when (id) {
        1 -> SonyA6400UsbController.PROP_ISO
        2 -> SonyA6400UsbController.PROP_SHUTTER
        4 -> SonyA6400UsbController.PROP_WHITE_BALANCE
        5 -> SonyA6400UsbController.PROP_EXPOSURE_COMP
        7 -> SonyA6400UsbController.PROP_APERTURE
        else -> null
    }

    private fun sonySelectedSetting(): SonyA6400UsbController.Setting? {
        val code = sonyCodeForSelection(selected) ?: return null
        val controller = ExternalCameraFeed.sonyController ?: return null
        return controller.properties.firstOrNull { it.code == code }
    }

    // ---- Sony focus: NEAR / FAR jog, mode and live refresh ------------------------
    private var sonyDragging = false
    private var sonyJog = 0
    private var sonyTicks = 0
    private val sonyFocusBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sonyRefreshBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val sonyJogRepeat = object : Runnable {
        override fun run() {
            if (sonyJog == 0 || !sonyDragging) return
            sonyNudgeFocus(sonyJog)
            ui.postDelayed(this, 130L)
        }
    }

    private fun sonyFocusMode(): Long? =
        (ExternalCameraFeed.sonyController?.setting(SonyA6400UsbController.PROP_FOCUS_MODE)?.current as? Number)?.toLong()

    private fun sonyNudgeFocus(step: Int) {
        val controller = ExternalCameraFeed.sonyController
        if (controller == null || !controller.connected) { toast("Return to Sony USB Monitor and connect the a6400"); return }
        val lens = sonyLens()
        if (lens?.syncing == true) return
        if (lens != null && lens.synced) {
            lens.stepBy(Integer.signum(step), abs(step) >= 5)
            refreshStrip(true)
            return
        }
        if (!sonyFocusBusy.compareAndSet(false, true)) return
        try {
            sonyCommandWorker.execute {
                try {
                    if (controller.ensureManualFocus()) toast("Switched the camera to manual focus")
                    controller.driveFocus(step)
                } catch (e: Exception) {
                    ui.post { stopSonyJog() }
                    toast(e.message ?: "Focus move failed")
                } finally { sonyFocusBusy.set(false) }
            }
        } catch (_: Exception) { sonyFocusBusy.set(false) }
    }

    /** The calibrated focus control, if this lens and zoom setting have been calibrated. */
    private fun sonyLens(): SonyLens.Session? =
        SonyLens.session(this, ExternalCameraFeed.sonyController)?.also { session ->
            session.onError = { message -> toast(message) }
        }

    private fun sonySyncLens(far: Boolean) {
        val lens = sonyLens() ?: return
        if (sonyBusyRecording) { toast("Syncing sweeps the whole focus range. Stop recording first."); return }
        stopSonyJog()
        toast("Syncing the lens…")
        lens.sync(far) { ui.post { if (!isFinishing) { if (lens.synced) toast("Lens synced. The slider now sets the focus position."); refreshStrip(true) } } }
        refreshStrip(true)
    }

    private fun stopSonyJog() {
        sonyJog = 0
        ui.removeCallbacks(sonyJogRepeat)
    }

    /** The finger left the slider: stop the focus motor, or take the single step a jog slider asked for. */
    private fun onSliderReleased() {
        if (!sonyFeedMode) return
        val moved = stripSeek.progress - 500
        sonyDragging = false
        if (selected == 3) {
            stopSonyJog()
            if (sonyLens()?.synced != true) stripSeek.progress = 500
            return
        }
        val setting = sonySelectedSetting() ?: return
        if (setting.choices.size < 2 && setting.code in SonyA6400UsbController.STEPPED) {
            if (abs(moved) > 40) sendSonyCommand("Adjusting ${sonySettingName(setting.code)}…") { it.stepExposure(setting.code, if (moved > 0) 1 else -1) }
            stripSeek.progress = 500
        }
    }

    private fun sonyToggleTracking() {
        sonyTracking = !sonyTracking
        if (!sonyTracking) sendSonyCommand("") { SonyTracking.stop(it) }
        afChip.text = if (sonyTracking) "TRACK ON" else "TOUCH AF"
        refreshStrip(true)
        toast(if (sonyTracking) "Tracking on: tap your subject. If nothing follows, open TRACKING SETUP." else "Tracking released")
    }

    private fun showSonyTrackingSetup() =
        SonyTrackingSetup.show(this, ExternalCameraFeed.sonyController, sonyCommandWorker) { refreshStrip(true); updatePills() }

    /** Every couple of seconds: pick up changes made on the camera's dials and the card-recording state. */
    private fun sonyLiveTick() {
        val controller = ExternalCameraFeed.sonyController ?: return
        if (++sonyTicks % 14 != 0 || sonyDragging || sonyMovieCommandPending || SonyLens.calibrating || !controller.connected) return
        if (!sonyRefreshBusy.compareAndSet(false, true)) return
        try {
            sonyCommandWorker.execute {
                try { controller.refreshSettings() } catch (_: Exception) {} finally { sonyRefreshBusy.set(false) }
                ui.post {
                    if (!isFinishing && !sonyMovieCommandPending && sonyRecording != controller.movieRecording) {
                        sonyRecording = controller.movieRecording
                        if (sonyRecording && sonyPhone == null) recStartMs = SystemClock.elapsedRealtime()
                        updateSonyRecButton()
                    }
                }
            }
        } catch (_: Exception) { sonyRefreshBusy.set(false) }
    }

    private fun sonySettingName(code: Int): String = when (code) {
        SonyA6400UsbController.PROP_ISO -> "ISO"
        SonyA6400UsbController.PROP_SHUTTER -> "SHUTTER"
        SonyA6400UsbController.PROP_APERTURE -> "APERTURE"
        SonyA6400UsbController.PROP_EXPOSURE_COMP -> "EXPOSURE COMPENSATION"
        0x5005 -> "WHITE BALANCE"
        else -> ExternalCameraFeed.sonyController?.settingName(code) ?: "CAMERA SETTING"
    }

    private fun sendSonyCommand(progress: String, action: (SonyA6400UsbController) -> Unit) {
        val controller = ExternalCameraFeed.sonyController
        if (controller == null || !controller.connected) {
            if (progress.isNotEmpty()) toast("Return to Sony USB Monitor and connect the a6400")
            return
        }
        if (progress.isNotEmpty()) fmtChip.text = progress
        try {
            sonyCommandWorker.execute {
                try {
                    action(controller)
                    controller.refreshSettings()
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        refreshStrip(true)
                        updatePills()
                        fmtChip.text = "SONY a6400 · USB PREVIEW"
                    }
                } catch (e: Exception) {
                    runOnUiThread { if (!isFinishing) toast(e.message ?: "Sony camera command failed") }
                }
            }
        } catch (_: Exception) { toast("Sony camera connection is no longer active") }
    }

    private fun commitSonySliderSetting() {
        val code = pendingSonySettingCode
        val index = pendingSonySettingIndex
        pendingSonySettingCode = -1
        pendingSonySettingIndex = -1
        val setting = ExternalCameraFeed.sonyController?.properties?.firstOrNull { it.code == code } ?: return
        val value = setting.choices.getOrNull(index) ?: return
        ExternalCameraFeed.sonyController?.supersedeStepping()
        sendSonyCommand("Changing ${sonySettingName(code)}…") { it.setSetting(setting, value) }
    }

    private fun showSonyCameraSettings(code: Int? = null) {
        val controller = ExternalCameraFeed.sonyController
        if (controller == null || !controller.connected) { toast("Sony camera is disconnected"); return }
        val editable = controller.properties.filter {
            (it.writable || it.code == 0x500A || it.code == 0xD22C || it.code in SonyA6400UsbController.STEPPED) &&
                it.choices.isNotEmpty() && it.dataType != 0xFFFF
        }.filterNot { it.code in listOf(0xD213, 0xD215, 0xD217, 0xD218, 0xD221, 0xD232, 0xD285) }
            .let { list -> if (code == null) list else list.filter { it.code == code } }
        if (editable.isEmpty()) { toast("No selectable Sony camera settings were reported over USB"); return }
        val grid = GridLayout(this).apply { columnCount = 2; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        editable.forEachIndexed { index, setting ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = round(0xFF191B1F.toInt(), 12, 0xFF3A3D42.toInt())
                setPadding(dp(6), dp(8), dp(6), dp(8)); isClickable = true; isFocusable = true
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity).setTitle(sonySettingName(setting.code))
                        .setItems(setting.choices.map { controller.formatSetting(setting.code, it) }.toTypedArray()) { _, choice ->
                            val selectedValue = setting.choices[choice]
                            controller.supersedeStepping()
                            sendSonyCommand("Setting ${sonySettingName(setting.code)}…") { it.setSetting(setting, selectedValue) }
                        }.setNegativeButton("Cancel", null).show()
                }
            }
            cell.addView(label(sonySettingName(setting.code), 10f, 0xFFBFC2C7.toInt(), true).apply { gravity = Gravity.CENTER; maxLines = 2 })
            cell.addView(label(controller.formatSetting(setting.code, setting.current), 12f, Color.WHITE, true).apply { gravity = Gravity.CENTER; maxLines = 1 })
            grid.addView(cell, GridLayout.LayoutParams(GridLayout.spec(index / 2), GridLayout.spec(index % 2, 1f)).apply {
                width = 0; height = dp(62); setMargins(dp(3), dp(3), dp(3), dp(3))
            })
        }
        AlertDialog.Builder(this).setTitle(if (code == null) "Sony camera control settings" else sonySettingName(code))
            .setView(ScrollView(this).apply { addView(grid) }).setPositiveButton("Done", null).show()
    }

    private fun sonyImagePoint(x: Float, y: Float): Pair<Int, Int>? {
        val frame = latestSonyFrame ?: return null
        if (!::sonyPreview.isInitialized || frame.width <= 0 || frame.height <= 0 || sonyPreview.width <= 0 || sonyPreview.height <= 0) return null
        val inverse = Matrix()
        if (!sonyPreview.imageMatrix.invert(inverse)) return null
        val source = floatArrayOf(x, y)
        inverse.mapPoints(source)
        val nx = source[0] / frame.width
        val ny = source[1] / frame.height
        if (nx !in 0f..1f || ny !in 0f..1f) return null
        return (nx * 639).roundToInt() to (ny * 426).roundToInt()
    }

    private fun applySonyPreviewTransform() {
        if (!::sonyPreview.isInitialized || sonyPreview.width <= 0 || sonyPreview.height <= 0) return
        val drawable = sonyPreview.drawable ?: return
        val bw = drawable.intrinsicWidth.toFloat()
        val bh = drawable.intrinsicHeight.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val matrix = Matrix()
        val rotation = (when (displayRot()) {
            Surface.ROTATION_0 -> 270f
            Surface.ROTATION_90 -> 180f
            Surface.ROTATION_180 -> 90f
            else -> 0f
        } + if (sonyPreviewFlipped) 180f else 0f) % 360f
        matrix.setRotate(rotation, bw / 2f, bh / 2f)
        val bounds = RectF(0f, 0f, bw, bh)
        matrix.mapRect(bounds)
        val scale = if (isPortrait()) {
            max(sonyPreview.width / bounds.width(), sonyPreview.height / bounds.height())
        } else {
            min(sonyPreview.width / bounds.width(), sonyPreview.height / bounds.height())
        }
        matrix.postTranslate(-bounds.left, -bounds.top)
        matrix.postScale(scale, scale)
        matrix.postTranslate((sonyPreview.width - bounds.width() * scale) / 2f,
            (sonyPreview.height - bounds.height() * scale) / 2f)
        sonyPreview.imageMatrix = matrix
        // tell the overlay where the picture is, so the aspect frame lines up with it
        if (!::overlay.isInitialized) return
        val picture = RectF(0f, 0f, bw, bh)
        matrix.mapRect(picture)
        if (!picture.intersect(0f, 0f, sonyPreview.width.toFloat(), sonyPreview.height.toFloat())) return
        picture.offset(sonyPreview.left.toFloat(), sonyPreview.top.toFloat())
        if (imgRect != picture) {
            imgRect.set(picture)
            overlay.img.set(picture)
            overlay.invalidate()
        }
    }

    // ---- settings panel ----------------------------------------------------
    private class Row(val kind: Int, val title: String, val opts: () -> List<String>, val idx: () -> Int, val set: (Int) -> Unit)
    private val rows = ArrayList<Row>()
    private var profileChip: TextView? = null

    private fun section(p: LinearLayout, t: String) {
        rows.add(Row(0, t, { emptyList() }, { 0 }, { }))
        p.addView(label(t, 11f, amber, true).apply { letterSpacing = 0.15f; setPadding(0, dp(14), 0, dp(4)) })
    }

    private fun cycleRow(p: LinearLayout, title: String, opts: () -> List<String>, idx: () -> Int, onSet: (Int) -> Unit): TextView {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
        row.addView(label(title, 12f), LinearLayout.LayoutParams(0, -2, 1f))
        val c = chip(opts().getOrNull(idx()) ?: "-") { b ->
            val o = opts(); if (o.isEmpty()) return@chip
            onSet((idx() + 1) % o.size)
            b.text = opts().getOrNull(idx()) ?: "-"
        }
        row.addView(c)
        p.addView(row)
        rows.add(Row(1, title, opts, idx) { i -> onSet(i); c.text = opts().getOrNull(idx()) ?: "-" })
        return c
    }

    private fun toggleRow(p: LinearLayout, title: String, init: Boolean, cb: (Boolean) -> Unit): Switch {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
        row.addView(label(title, 12f), LinearLayout.LayoutParams(0, -2, 1f))
        val s = Switch(this).apply { isChecked = init; setOnCheckedChangeListener { _, c -> cb(c) } }
        row.addView(s)
        p.addView(row)
        rows.add(Row(2, title, { listOf("Off", "On") }, { if (s.isChecked) 1 else 0 }) { i -> s.isChecked = i == 1 })
        return s
    }

    private fun rackText() = "%.1fs".format(rackOpts[rackIdx] / 1000f)
    private val rackRowChips = ArrayList<TextView>()
    private fun updateRackUi() {
        if (::rackChip.isInitialized) rackChip.text = rackText()
        for (c in rackRowChips) c.text = rackText()
    }

    private fun satText(i: Int) = if (satOpts[i] >= 0.99f) "Full colour" else "Flat ${(satOpts[i] * 100).roundToInt()}%"

    private fun profileName(i: Int) = when (i) {
        0 -> "Standard"
        1 -> "Flat"
        2 -> "Log-like"
        3 -> "10-bit HDR"
        4 -> "8-bit Log"
        else -> "Standard"
    }

    private fun profileEnabled(i: Int) = when (i) {
        0, 1, 2 -> true
        3 -> hlg10Available && !compat264
        4 -> eightBitLogAvailable
        else -> false
    }

    private fun profileUnavailableReason(i: Int) = when (i) {
        3 -> if (compat264 && hlg10Available) "Turn off H.264 only" else "Not supported by this camera/encoder"
        4 -> "No compatible 8-bit log path"
        else -> "Unavailable"
    }

    /** IDs match the profile state values so remote settings remain compatible. */
    private fun profileOptions() = (0..4).map { i ->
        when {
            profileEnabled(i) && i == 3 -> "10-bit HDR (HLG10)"
            !profileEnabled(i) -> "${profileName(i)} (${profileUnavailableReason(i)})"
            else -> profileName(i)
        }
    }

    private fun profileChipText() = "${profileName(profile)}  ▦"

    private fun profileGridRow(p: LinearLayout): TextView {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
        row.addView(label("Profile", 12f), LinearLayout.LayoutParams(0, -2, 1f))
        val c = chip(profileChipText()) { openProfileStrip() }
        profileChip = c
        row.addView(c)
        p.addView(row)
        rows.add(Row(1, "Profile", { profileOptions() }, { profile }) { i ->
            if (applyProfileChoice(i)) c.text = profileChipText()
        })
        return c
    }

    private fun applyProfileChoice(i: Int): Boolean {
        if (i !in 0..4) return false
        if (!profileEnabled(i)) {
            toast(profileUnavailableReason(i))
            return false
        }
        if (recording && (profile == 3 || i == 3) && profile != i) {
            toast("Stop recording before switching between SDR and 10-bit HDR.")
            return false
        }
        profile = i
        profileChip?.text = profileChipText()
        if (i in 1..2) toast("${if (i == 1) "Flat" else "Log-like"}: sharpening forced OFF, colour ${satText(satIdx).lowercase()}")
        if (i == 3) toast("10-bit HDR video selected (HLG10 / HEVC Main10).")
        if (i == 4) toast("8-bit Log selected. Actual highlight and shadow range depends on the camera sensor and exposure.")
        wbAutoHold = false
        awbSince = SystemClock.elapsedRealtime()
        updateRepeating()
        return true
    }

    private fun buildSettings() {
        rows.clear()
        val ll = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        settings = ScrollView(this).apply { addView(ll) }
        settingsHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(0xF0101114.toInt(), 18, hair) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(14), dp(6)) }
        head.addView(chip("‹  BACK") { setSettingsOpen(false) }.apply { setPadding(dp(14), dp(8), dp(14), dp(8)); setTextColor(Color.BLACK); background = round(amber, 14) })
        head.addView(label("SETTINGS", 13f, Color.WHITE, true).apply { letterSpacing = 0.15f; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f))
        settingsHost.addView(head, LinearLayout.LayoutParams(-1, -2))
        settingsHost.addView(settings, LinearLayout.LayoutParams(-1, 0, 1f))
        // full-screen layer: swallows every touch so nothing behind the settings reacts until BACK is pressed
        settingsLayer = FrameLayout(this).apply {
            setBackgroundColor(0x66000000); isClickable = true; isFocusable = true; visibility = View.GONE
            addView(settingsHost, lp(-1, -1))
        }
        val note = 0xFFB0B0B0.toInt()

        section(ll, "LOOK")
        profileChip = profileGridRow(ll)
        cycleRow(ll, "Colour saturation (Flat / Log)", { satOpts.indices.map { satText(it) } }, { satIdx }) {
            satIdx = it; wbAutoHold = false; awbSince = SystemClock.elapsedRealtime(); updateRepeating()
        }
        ll.addView(label("8-bit Log uses a stronger camera tone curve to fit more of the sensor-captured scene into standard 8-bit video. It cannot guarantee 12 stops or create dynamic range beyond this camera’s sensor; heavy grading can reveal banding. 10-bit HDR is HLG10 / HEVC Main10 and is selectable only when supported. RAW DNG remains still-photo RAW.", 10f, note))
        cycleRow(ll, "Sharpening (Standard profile only)", { listOf("Off", "Low", "Full") }, { edgeLvl }) { edgeLvl = it; updateRepeating() }
        cycleRow(ll, "Noise reduction", { listOf("Off", "Minimal", "Normal") }, { nrLvl }) { nrLvl = it; updateRepeating() }

        section(ll, "EXPOSURE TOOLS")
        ll.addView(label("METER (top bar): tap a face or object to read its exposure. ISO and SHUTTER strips have base presets. Use LOCK on any strip to freeze a value.", 10f, note))
        cycleRow(ll, "Mains frequency (flicker-safe shutters)", { listOf("50 Hz", "60 Hz") }, { if (flickerHz == 50) 0 else 1 }) { flickerHz = if (it == 0) 50 else 60; buildPresets() }

        section(ll, "LOW LIGHT")
        ll.addView(label("Tap ISO, then the mode button, and choose CINE for locked-shutter smart ISO. In PHOTO mode use NIGHT for multi-frame stacking.", 10f, note))
        cycleRow(ll, "Night stack frames", { nightFrames.map { "$it" } }, { nightIdx }) { nightIdx = it }
        val boostSw = toggleRow(ll, "Native low-light boost (AUTO)", false) { lowBoost = it; updateRepeating() }
        lowBoostRow = boostSw.parent as View
        lowBoostRow.visibility = View.GONE

        section(ll, "FOCUS")
        toggleRow(ll, "Face detection and tracking AF", true) { faceAf = it; if (!it) { afRegion = null; appliedRegion = null }; updateRepeating() }
        rackRowChips.add(cycleRow(ll, "Rack focus speed (time for one pull)", { rackOpts.indices.map { "%.1fs".format(rackOpts[it] / 1000f) } }, { rackIdx }) { rackIdx = it; updateRackUi() })
        cycleRow(ll, "Rack curve", { listOf("Soft ease", "Cine ease", "Linear") }, { rackCurve }) { rackCurve = it }
        ll.addView(label("TAP a person or object: the lens focuses and follows it in auto focus. No mark is made. Tap AF (top bar) to go back to normal auto focus.\nTAP AND HOLD 2 seconds: marks that spot as A, B or C. Tap the mark or its letter to rack focus to it.\nMANUAL MARKS: drag the FOCUS slider, then tap SET 1 to 4 to save that lens position, even if it is out of focus. Tap the number to rack to it.\nHold any mark (on screen or its button) for 3 seconds to remove it, or use REMOVE ALL.", 10f, note))
        cycleRow(ll, "Focus marks", { listOf("Remove all") }, { 0 }) { clearMarks(); toast("All focus marks removed") }

        section(ll, "MONITOR TOOLS")
        cycleRow(ll, "Focus assist", { listOf("Off", "Isolate (subtle)", "Peaking (classic)") }, { focusMode }) { focusMode = it; applyMonitorSettings() }
        ll.addView(label("ISOLATE gently dims everything that is out of focus, so the sharp zone just stays bright: no coloured lines. PEAKING paints coloured dots on sharp edges. A small meter with a hold marker shows when focus is at its best.", 10f, note))
        cycleRow(ll, "Focus assist sensitivity", { listOf("Low", "Medium", "High") }, { peakSens }) { peakSens = it; applyMonitorSettings() }
        cycleRow(ll, "Peaking colour", { listOf("Red", "Green", "Yellow", "White", "Cyan") }, { peakColIdx }) { peakColIdx = it; applyMonitorSettings() }
        lutRowChip = cycleRow(ll, "LUT look (also on the main screen: LUT)", { lutNames() }, { lutIdx }) { setLut(it) }
        cycleRow(ll, "Import .cube LUT file", { listOf("Choose file") }, { 0 }) { pickLut() }
        ll.addView(label("Built-in LUT looks are hardware-baked into SDR preview and recordings. 10-bit HDR keeps the camera's native HLG curve, so LUTs and Flat/Log curves are not baked into HDR video. Imported .cube looks remain monitor overlays.", 10f, note))
        ll.addView(label("ASPECT ratio: use the ASPECT button next to ISO / SHUTTER / FOCUS on the main screen.", 10f, note))
        cycleRow(ll, "Frame bars opacity", { barOpts.map { "${(it * 100).roundToInt()}%" } }, { barIdx }) { barIdx = it; applyAspect() }
        ll.addView(label("The frame turns with the phone (2.39:1 becomes a tall frame when vertical). Photos and video are saved cropped to exactly this frame, and the ratio is added to the file name. Choose Full frame to keep the whole picture. The ratio is locked while recording. A 10-bit HDR clip that needs cropping is recorded in 8-bit. RAW (DNG) files stay uncropped.", 10f, note))
        toggleRow(ll, "Level meter (roll and tilt)", true) { levelOn = it; applyMonitorSettings() }

        section(ll, "CAMERA")
        toggleRow(ll, "Mirror the front camera preview", true) { mirrorPreview = it; configureTransform() }
        ll.addView(label("FRONT / REAR button switches cameras. Every control works on both; features the front lens lacks (manual focus, RAW, OIS) are skipped automatically. Saved files are never mirrored.", 10f, note))

        section(ll, "MIRRORLESS CAMERA")
        ll.addView(label(if (sonyFeedMode)
            "Sony live view is active over USB PC Remote. ISO, SHUTTER, WB and EV change the camera; FOCUS has a NEAR / FAR slider (manual focus). Tap the picture for autofocus, or turn TRACK on first. The TO CARD / TO PHONE / TO BOTH button chooses where recordings and photos go. Phone files are cropped to the aspect frame; camera card files keep the camera's own aspect setting."
            else "Connect a Sony a6400 by USB/OTG. Set Network → Ctrl w/ Smartphone to Off and USB Connection to PC Remote, then open its live view and camera controls here. The live view is also forwarded to a connected FilTarView monitor.", 10f, note))
        if (sonyFeedMode) {
            ll.addView(chip("SONY CAMERA CONTROL SETTINGS") { _ -> showSonyCameraSettings() }
                .apply { setPadding(dp(12), dp(11), dp(12), dp(11)); background = round(amber, 12); setTextColor(Color.BLACK) },
                LinearLayout.LayoutParams(-1, dp(48)))
        }
        if (sonyFeedMode) {
            cycleRow(ll, "Record and capture to", { sonyDestinationNames.toList() }, { sonyDestination }) {
                if (sonyBusyRecording || sonyMovieCommandPending) toast("Stop recording to change where it is saved")
                else { sonyDestination = it; updateSonyDestinationChip() }
            }
            cycleRow(ll, "Phone video size", { listOf("1080p (enlarged)", "720p (enlarged)", "As received") },
                { sonyPhoneSizeChoice }) {
                if (sonyBusyRecording) toast("Stop recording to change the phone video size")
                else sonyPhoneSizeChoice = it
            }
            cycleRow(ll, "Phone video quality", { listOf("High", "Small (about half the file size)") },
                { if (prefs.getBoolean("sonyRecordSmall", false)) 1 else 0 }) { prefs.edit().putBoolean("sonyRecordSmall", it == 1).apply() }
            ll.addView(label("High, per minute: about 120 MB at 1080p, 100 MB at 720p, 75 MB as received. Tighter frame shapes use less. 1080p and 720p enlarge the camera's small USB picture: the file has more pixels, not more real detail.", 10f, note))
            toggleRow(ll, "Save the FilTarPro look into phone files", prefs.getBoolean("sonyRecordLook", true)) {
                prefs.edit().putBoolean("sonyRecordLook", it).apply()
            }
            toggleRow(ll, "Turn phone files upside down (inverted camera)", prefs.getBoolean("sonyRecordUpsideDown", false)) {
                prefs.edit().putBoolean("sonyRecordUpsideDown", it).apply()
            }
            ll.addView(label("Phone files are proxies made from the picture the a6400 sends over USB (about 1024 × 680 at most, 8-bit), so they are not the camera's full quality. Sound comes from the phone's microphone or one connected to the phone, not the camera's. They are saved upright as the camera sees them; FLIP only changes the screen. Choose Both to keep full quality on the card as well. Leaving this screen ends the phone recording.", 10f, note))
            ll.addView(chip("SONY MOVIE FORMAT (4K / HD)") { _ ->
                setSettingsOpen(false)
                showSonyMovieFormat()
            }.apply { setPadding(dp(12), dp(11), dp(12), dp(11)); background = round(amber, 12); setTextColor(Color.BLACK) },
                LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(6) })
            ll.addView(label("Sets what the camera records to its memory card: file format, frame rate and bit rate, using only the choices the camera reports over USB.", 10f, note))
            ll.addView(chip("SONY LENS CALIBRATION") { _ ->
                if (sonyBusyRecording) toast("Stop recording before calibrating")
                else {
                    stopSonyJog(); sonyTracking = false; afChip.text = "TOUCH AF"
                    setSettingsOpen(false)
                    SonyLens.showCalibration(this, ExternalCameraFeed.sonyController) {
                        if (!isFinishing) { buildPresets(); refreshStrip(true); updatePills() }
                    }
                }
            }.apply { setPadding(dp(12), dp(11), dp(12), dp(11)); background = round(amber, 12); setTextColor(Color.BLACK) },
                LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(6) })
            ll.addView(label("Measures how this lens answers the manual focus commands, using the live view, so the FOCUS slider can set a focus position. Calibrate once per lens and zoom setting. After calibrating: FOCUS → SYNC NEAR or SYNC FAR.", 10f, note))
        }
        ll.addView(chip("SONY TRACKING SETUP") { _ -> showSonyTrackingSetup() }
            .apply { setPadding(dp(12), dp(11), dp(12), dp(11)) }, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(6) })
        ll.addView(chip("OPEN SONY USB MONITOR") { _ -> startActivity(Intent(this, SonyUsbActivity::class.java)) }
            .apply { setPadding(dp(12), dp(11), dp(12), dp(11)); background = round(amber, 12); setTextColor(Color.BLACK) },
            LinearLayout.LayoutParams(-1, dp(48)))

        section(ll, "VIDEO STORAGE")
        cycleRow(ll, "Save videos to", { listOf("Phone storage", "External card") }, { if (videoToCard()) 1 else 0 }) {
            if (recording || sonyBusyRecording) toast("Stop recording to change where videos are saved")
            else if (it == 0) { prefs.edit().putInt("videoTarget", 0).apply(); refreshInfo() }
            else {
                val card = ExternalCard.find(this)
                if (card == null) toast("No external card found. Plug a memory card or USB drive into the phone's USB-C port. While the Sony camera is connected, use a USB-C hub for both.")
                else chooseCard(card)
            }
        }
        ll.addView(label("Applies to phone camera videos and to the Sony proxy videos saved on the phone. The first time, you pick a folder on the card. Do not unplug the card while recording. Videos on the card do not appear in FilTarPro's gallery; open them with the Files app.", 10f, note))
        ll.addView(chip("NOISE CHECK (GRAIN READER)") { _ -> setSettingsOpen(false); ui.postDelayed({ noiseCheck() }, 350) }
            .apply { setPadding(dp(12), dp(11), dp(12), dp(11)); background = round(amber, 12); setTextColor(Color.BLACK) },
            LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(6) })
        ll.addView(label("Measures the grain in the picture and suggests settings that reduce it. Works best on a still scene with the camera held steady.", 10f, note))

        section(ll, "AUDIO")
        audioRowChip = cycleRow(ll, "Input", { audioOptions().map { it.second } }, { audioOptions().indexOfFirst { it.first == audioSel }.coerceAtLeast(0) }) { audioSel = audioOptions()[it].first; updateAudioChip() }
        ll.addView(label("Plug a USB-C receiver (Hollyland, Rode Wireless, etc.) or wired mic, then pick it here. Auto uses it automatically.", 10f, note))

        section(ll, "STABILISATION")
        toggleRow(ll, "Optical (OIS)", true) { ois = it; updateRepeating() }
        toggleRow(ll, "Electronic (EIS), video", false) { eis = it; updateRepeating() }

        section(ll, "FORMAT")
        videoChip = cycleRow(ll, "Video size", { videoSizes.map { "${it.width}x${it.height}" } }, { videoIdx }) { videoIdx = it; refreshInfo(); startPreviewSession() }
        fpsChip = cycleRow(ll, "Frame rate", { fpsOpts.map { "$it" } }, { fpsIdx }) { fpsIdx = it; refreshInfo(); buildPresets(); updateRepeating() }
        photoChip = cycleRow(ll, "Photo size", { photoOpts.map { "${it.size.width}x${it.size.height}" + if (it.maxRes) " MAX" else "" } }, { photoIdx }) { photoIdx = it; refreshInfo(); startPreviewSession() }
        rawSwitch = toggleRow(ll, "Also save RAW DNG", false) { rawOn = it && rawSize != null; startPreviewSession() }
        cycleRow(ll, "Video codec", { listOf("H.265 (HEVC)", "Auto", "H.264 only") }, { if (compat264) 2 else if (forceHevc) 0 else 1 }) { i ->
            if (recording) { toast("Stop recording before changing the video codec."); return@cycleRow }
            compat264 = i == 2
            forceHevc = i == 0
            if (compat264 && profile == 3) { profile = 1; profileChip?.text = profileChipText(); toast("Switched back to Flat because 10-bit HDR requires HEVC.") }
            if (i == 0 && encoderCaps("video/hevc").isEmpty()) toast("This phone has no H.265 recorder. H.264 will be used.")
            refreshInfo()
        }
        ll.addView(label("H.265 makes files about half the size at the same quality. If a size or frame rate is not available in H.265 the app falls back to H.264 for it. Some older editors cannot open H.265: choose H.264 only for them. The Sony phone proxy follows this setting.", 10f, note))
        ll.addView(label("Turn the phone upright for vertical 9:16 video; the controls re-arrange themselves. The orientation locks while recording so the file is always the right way up.", 10f, note))

        section(ll, "OVERLAYS")
        toggleRow(ll, "Grid", false) { showGrid = it; gridView.visibility = if (it) View.VISIBLE else View.GONE }
        toggleRow(ll, "Histogram", true) { showHist = it; hist.visibility = if (it) View.VISIBLE else View.INVISIBLE }

        section(ll, "BLUETOOTH CONTROLLER")
        ll.addView(label(PAD_HELP, 10f, note))
    }

    // ---- gestures ------------------------------------------------------------
    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (e.eventTime - e.downTime < 600) handleTap(e.x, e.y)   // an abandoned hold is not a tap
                return true
            }
        })
        gd.setIsLongpressEnabled(false)
        val sg = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (zoomMax <= zoomMin) return true
                zoom = (zoom * d.scaleFactor).coerceIn(zoomMin, zoomMax)
                updateRepeating(); refreshInfo()
                return true
            }
        })
        overlay.setOnTouchListener { _, e ->
            sg.onTouchEvent(e)
            val heldMarkHandled = trackMarkHold(e)
            if (!sg.isInProgress && !heldMarkHandled) gd.onTouchEvent(e)
            true
        }
    }

    private fun cancelSpotHold() {
        ui.removeCallbacks(spotHoldAction)
        spotHoldArmed = false
        if (::overlay.isInitialized) overlay.endHold()
    }

    /** A steady 3 s press on a visible mark removes it; a steady 2 s press anywhere else marks that spot. */
    private fun trackMarkHold(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                markHoldFired = false
                markHoldDownX = e.x; markHoldDownY = e.y
                markHoldIndex = if (!modalOpen() && !meterArmed && imgRect.contains(e.x, e.y)) nearestMark(e.x, e.y) else -1
                if (markHoldIndex >= 0) ui.postDelayed(removeHeldMark, 3000L)
                else if (!modalOpen() && !meterArmed && imgRect.contains(e.x, e.y)) {
                    spotHoldArmed = true
                    ui.postDelayed(spotHoldAction, 2000L)
                    if (!sonyFeedMode) overlay.startHold(e.x, e.y, 2000L)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (spotHoldArmed) {
                    val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop * 1.5f
                    if (e.pointerCount != 1 || hypot((e.x - markHoldDownX).toDouble(), (e.y - markHoldDownY).toDouble()) > slop) cancelSpotHold()
                }
                if (markHoldIndex >= 0) {
                    val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop * 1.5f
                    val moved = hypot((e.x - markHoldDownX).toDouble(), (e.y - markHoldDownY).toDouble()) > slop
                    if (e.pointerCount != 1 || moved || nearestMark(e.x, e.y) != markHoldIndex) {
                        ui.removeCallbacks(removeHeldMark)
                        markHoldIndex = -1
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelSpotHold()
                ui.removeCallbacks(removeHeldMark)
                markHoldIndex = -1
            }
            MotionEvent.ACTION_UP -> {
                val handled = markHoldFired
                cancelSpotHold()
                ui.removeCallbacks(removeHeldMark)
                markHoldIndex = -1
                markHoldFired = false
                return handled
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelSpotHold()
                ui.removeCallbacks(removeHeldMark)
                markHoldIndex = -1
                markHoldFired = false
            }
        }
        return markHoldFired
    }

    // ---- strip: sliders, presets, locks -------------------------------------------
    private fun isLocked(sel: Int) = when (sel) { 1, 2 -> lockExp; 3 -> lockFocus; 4 -> lockWb; 5 -> lockEv; else -> false }

    private fun selectParam(id: Int) {
        if (id == 8 && sonyFeedMode) { toast("Recording profiles belong to the phone camera"); return }
        if (id == 9 && sonyFeedMode) { toast("Digital lens crops the phone camera. In Sony mode, choose the lens on the Sony."); return }
        selected = id
        padPresetIdx = -1
        strip.visibility = if (id == 0 || id == 6 || id == 8 || id == 9 || (id == 7 && !sonyFeedMode)) View.GONE else View.VISIBLE
        buildPresets()
        refreshStrip(true)
        stylePills()
    }

    private fun stylePills() {
        for ((k, p) in pills) {
            val c = when { isLocked(k) -> red; k == selected -> amber; else -> hair }
            p.box.background = round(glass, 10, c)
        }
    }

    private fun addPreset(label: String, dim: Boolean = false, onClick: () -> Unit) {
        val c = chip(label) { _ -> if (isLocked(selected)) { toast("Locked. Tap LOCKED to unlock."); return@chip }; onClick(); refreshStrip(true); updatePills(); updateRepeating() }
        if (dim) c.setTextColor(0xFFB0B0B0.toInt())
        presetRow.addView(c, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) })
    }

    private fun goManual() { if (expMode != 2) { seedManualFromLive(); expMode = 2 } }

    private fun buildPresets() {
        if (!::presetRow.isInitialized) return
        presetRow.removeAllViews()
        choiceChips.clear()
        if (selected == 6) { buildLutChoices(); return }
        if (selected == 8) { buildProfileChoices(); return }
        if (selected == 9) { buildFocalChoices(); return }
        if (sonyFeedMode) {
            if (selected == 3) {
                if (sonyLens() != null) {
                    addPreset("SYNC NEAR") { sonySyncLens(false) }
                    addPreset("SYNC FAR ∞") { sonySyncLens(true) }
                }
                addPreset("◀◀ NEAR") { sonyNudgeFocus(-5) }
                addPreset("◀ NEAR") { sonyNudgeFocus(-1) }
                addPreset("FAR ▶") { sonyNudgeFocus(1) }
                addPreset("FAR ▶▶") { sonyNudgeFocus(5) }
                addPreset("AF PRESS") { sendSonyCommand("Autofocus…") { c -> c.ensureAutoFocus(); c.focusDown(); Thread.sleep(900); c.focusUp() } }
                addPreset("TRACKING SETUP") { showSonyTrackingSetup() }
                presetScroll.visibility = View.VISIBLE
                return
            }
            val setting = sonySelectedSetting()
            if (setting != null && setting.choices.isNotEmpty()) {
                setting.choices.forEach { choice ->
                    val label = ExternalCameraFeed.sonyController?.formatSetting(setting.code, choice) ?: choice.toString()
                    addPreset(label) { sendSonyCommand("Changing ${sonySettingName(setting.code)}…") { c -> c.setSetting(setting, choice) } }
                }
                presetScroll.visibility = if (selected != 0) View.VISIBLE else View.GONE
            } else presetScroll.visibility = View.GONE
            return
        }
        if (!::chars.isInitialized) { presetScroll.visibility = View.GONE; return }
        when (selected) {
            1 -> {
                val r = isoRange()
                val analog = analogMax
                addPreset("BASE ${r.lower}") { goManual(); isoP = pFromIso(r.lower) }
                for (v in intArrayOf(200, 400, 800, 1600, 3200, 6400)) {
                    if (v <= r.lower || v > r.upper) continue
                    addPreset("$v", analog > 0 && v > analog) { goManual(); isoP = pFromIso(v) }
                }
                if (analog > r.lower && analog <= r.upper) addPreset("CLEAN MAX $analog") { goManual(); isoP = pFromIso(analog) }
            }
            2 -> {
                val f = fps.toDouble()
                val list = ArrayList<Pair<String, Double>>()
                list.add("360° 1/${f.roundToInt()}" to 1e9 / f)
                list.add("180° 1/${(f * 2).roundToInt()}" to 1e9 / (f * 2))
                list.add("90° 1/${(f * 4).roundToInt()}" to 1e9 / (f * 4))
                val hz = flickerHz.toDouble()
                list.add("1/${flickerHz} flicker-safe" to 1e9 / hz)
                list.add("1/${flickerHz * 2} flicker-safe" to 1e9 / (hz * 2))
                for (d in intArrayOf(250, 500, 1000, 2000)) list.add("1/$d" to 1e9 / d)
                val e = expRange()
                for ((lab, ns) in list) {
                    if (ns < e.lower || ns > shutterHi() * 1.02) continue
                    addPreset(lab) { goManual(); shutP = pFromShutter(ns.toLong()) }
                }
            }
            4 -> {
                for ((lab, k) in listOf("TUNGSTEN 3200K" to 3200, "FLUORESCENT 4000K" to 4000, "DAYLIGHT 5600K" to 5600, "CLOUDY 6500K" to 6500, "SHADE 7500K" to 7500)) {
                    addPreset(lab) { if (manualWb || enterManualWb()) kelvinP = ((k - 2000) / 8).coerceIn(0, 1000) }
                }
            }
        }
        presetScroll.visibility = if (presetRow.childCount > 0 && selected != 0) View.VISIBLE else View.GONE
    }

    private fun currentProgress(): Int {
        if (sonyFeedMode) {
            if (selected == 3) {
                val lens = sonyLens()
                return if (lens != null && lens.synced) (lens.target * 1000).roundToInt() else 500
            }
            val setting = sonySelectedSetting() ?: return 0
            val choices = setting.choices
            if (choices.size < 2) return 500
            val index = choices.indexOfFirst { it == setting.current }.coerceAtLeast(0)
            return index * 1000 / (choices.size - 1)
        }
        return when (selected) {
        1 -> if (expMode == 2) isoP else pFromIso(if (expMode == 1) cineIso else lastIso)
        2 -> if (expMode == 2) shutP else pFromShutter(if (expMode == 1) cineShutNs else lastExpNs)
        3 -> if (manualFocus) focusP else pFromDist(lastFocusDist)
        4 -> kelvinP
        5 -> evP
        else -> 0
        }
    }

    private fun lensLabel(progress: Int) = "MF %.1f%%".format(progress / 10f)

    private fun refreshStrip(setSeek: Boolean) {
        updateManualRow()
        if (selected == 0 || selected == 6 || selected == 8 || selected == 9 || !::stripSeek.isInitialized) return
        val p = currentProgress()
        if (setSeek && !(sonyFeedMode && sonyDragging)) stripSeek.progress = p
        if (sonyFeedMode) {
            stripFocusRow.visibility = View.GONE   // A-C and 1-4 are positions of the phone's lens
            if (selected == 3) {
                val manual = sonyFocusMode() == SonyA6400UsbController.FOCUS_MANUAL
                val lens = sonyLens()
                val positional = lens != null && lens.synced
                if (!sonyDragging) stripSeek.progress = if (positional) (lens!!.target * 1000).roundToInt() else 500
                stripSeek.isEnabled = lens?.syncing != true
                stripLabel.text = when {
                    lens?.syncing == true -> "SYNCING…"
                    positional -> lensLabel((lens!!.target * 1000).roundToInt())
                    lens != null -> "JOG · tap SYNC"
                    manual -> "◀ NEAR · FAR ▶"
                    else -> "AF · drag = MF"
                }
                stripMode.text = if (manual) "MF" else "AF"
                stripLock.text = if (sonyTracking) "TRACK ON" else "TRACK"
                return
            }
            val setting = sonySelectedSetting()
            val camera = ExternalCameraFeed.sonyController
            stripLabel.text = if (setting == null || camera == null) "SONY CONTROL UNAVAILABLE"
                else "${sonySettingName(setting.code)}  ${camera.formatSetting(setting.code, setting.current)}" +
                    if (setting.enabled) "" else " ⓘ"
            stripMode.text = "OPTIONS"
            stripSeek.isEnabled = setting != null && (setting.choices.size > 1 || setting.code in SonyA6400UsbController.STEPPED)
            stripLock.text = "LOCK"
            return
        }
        val modes = arrayOf("AUTO", "CINE", "MANUAL")
        val mm = effectiveManual()
        when (selected) {
            1 -> { stripLabel.text = "ISO ${if (expMode == 2) mm.first else if (expMode == 1) cineIso else lastIso}"; stripMode.text = modes[expMode] }
            2 -> {
                val ns = if (expMode == 2) mm.second else if (expMode == 1) cineShutNs else lastExpNs
                stripLabel.text = shutterText(ns) + " " + shutterAngle(ns); stripMode.text = modes[expMode]
            }
            3 -> { stripLabel.text = if (manualFocus) "FOCUS %.0f%%".format(focusP / 10f) else "FOCUS AF"; stripMode.text = if (manualFocus) "MF" else "AF" }
            4 -> {
                stripLabel.text = if (manualWb) "${kelvinFromP(kelvinP).roundToInt()}K" else if (wbAutoHold && flatActive()) "WB HOLD" else "WB AUTO"
                stripMode.text = if (manualWb) "MANUAL" else if (flatActive()) "RE-MEASURE" else "AUTO"
            }
            5 -> {
                stripLabel.text = "EV %+.1f".format(ev())
                stripMode.text = "RESET"
            }
        }
        val locked = isLocked(selected)
        stripSeek.isEnabled = !locked
        stripLock.text = if (locked) "LOCKED" else "LOCK"
        stripLock.background = round(if (locked) red else glass, 14, hair)
        stripFocusRow.visibility = if (selected == 3) View.VISIBLE else View.GONE
    }

    private fun onLockClick() {
        if (sonyFeedMode) {
            if (selected == 3) sonyToggleTracking()
            else toast("Use the Sony settings options for camera exposure controls")
            return
        }
        when (selected) {
            1, 2 -> if (!lockExp) { goManual(); lockExp = true } else lockExp = false
            3 -> if (!lockFocus) {
                if (minFocus() <= 0f) { toast("This lens has fixed focus"); return }
                if (!manualFocus) { focusP = pFromDist(lastFocusDist); manualFocus = true }
                rackAnim?.cancel()
                clearFocusTarget()
                lockFocus = true
            } else lockFocus = false
            4 -> if (!lockWb) { if (!manualWb && !enterManualWb()) return; lockWb = true } else lockWb = false
            5 -> lockEv = !lockEv
        }
        refreshStrip(true); stylePills(); updatePills(); updateRepeating()
    }

    private fun onStripMode() {
        if (sonyFeedMode) {
            if (selected == 3) {
                val manual = sonyFocusMode() == SonyA6400UsbController.FOCUS_MANUAL
                val target = if (manual) SonyA6400UsbController.FOCUS_CONTINUOUS else SonyA6400UsbController.FOCUS_MANUAL
                sendSonyCommand("Changing focus mode…") {
                    if (!it.setVerified(SonyA6400UsbController.PROP_FOCUS_MODE, target))
                        toast("The camera did not change focus mode. Check the lens AF/MF switch.")
                }
                return
            }
            val setting = sonySelectedSetting()
            if (setting == null) toast("The camera has not reported this setting yet")
            else {
                if (!setting.enabled) toast("The camera says this is not adjustable in its current mode. Try mode dial M.")
                showSonyCameraSettings(setting.code)
            }
            return
        }
        if (isLocked(selected)) { toast("Locked. Tap LOCKED to unlock."); return }
        when (selected) {
            1, 2 -> {
                val next = (expMode + 1) % 3
                if (next == 2) seedManualFromLive()
                if (next == 1) { autoE = lastIso.toDouble() * lastExpNs; wide = false }
                expMode = next
            }
            3 -> {
                val toManual = !manualFocus && minFocus() > 0f
                if (toManual) focusP = pFromDist(lastFocusDist)
                rackAnim?.cancel()
                clearFocusTarget()
                manualFocus = toManual
            }
            4 -> if (manualWb) { manualWb = false; wbAutoHold = false; awbSince = SystemClock.elapsedRealtime() }
                 else if (flatActive()) { wbAutoHold = false; awbSince = SystemClock.elapsedRealtime(); toast("Measuring white balance, then holding it") }
                 else enterManualWb()
            5 -> evP = 500
        }
        refreshStrip(true); updatePills()
        updateRepeating()
    }

    private fun onSliderChanged(p: Int) {
        if (sonyFeedMode) {
            if (selected == 3) {
                val lens = sonyLens()
                if (lens != null && (lens.synced || lens.syncing)) {   // calibrated: the slider is the focus position
                    if (lens.synced) {
                        stopSonyJog()
                        lens.moveTo(p / 1000.0)
                        stripLabel.text = lensLabel(p)
                    }
                    return
                }
                val offset = p - 500
                var step = (offset * 7 / 500f).roundToInt().coerceIn(-7, 7)
                if (!sonyDragging) {   // remote or game pad: one nudge per move
                    if (offset != 0) sonyNudgeFocus(if (step == 0) Integer.signum(offset) else step)
                    stripSeek.progress = 500
                    return
                }
                if (abs(offset) < 40) step = 0 else if (step == 0) step = Integer.signum(offset)
                val wasIdle = sonyJog == 0
                sonyJog = step
                if (wasIdle && step != 0) { ui.removeCallbacks(sonyJogRepeat); sonyJogRepeat.run() }
                return
            }
            val setting = sonySelectedSetting() ?: return
            if (setting.choices.size < 2) {
                if (!sonyDragging && p != 500 && setting.code in SonyA6400UsbController.STEPPED)
                    sendSonyCommand("Adjusting ${sonySettingName(setting.code)}…") { it.stepExposure(setting.code, if (p > 500) 1 else -1) }
                return
            }
            val index = ((p.coerceIn(0, 1000) * (setting.choices.size - 1)) / 1000f).roundToInt()
            pendingSonySettingCode = setting.code
            pendingSonySettingIndex = index
            val value = setting.choices[index]
            stripLabel.text = "${sonySettingName(setting.code)}  ${ExternalCameraFeed.sonyController?.formatSetting(setting.code, value) ?: value}"
            ui.removeCallbacks(sonySettingCommit)
            ui.postDelayed(sonySettingCommit, 140L)
            return
        }
        if (isLocked(selected)) return
        when (selected) {
            1 -> { goManual(); isoP = p }
            2 -> { goManual(); shutP = p }
            3 -> {
                if (minFocus() <= 0f) { toast("This lens has fixed focus"); return }
                rackAnim?.cancel()
                clearFocusTarget()
                manualFocus = true; focusP = p
                manualRowOpen = true
            }
            4 -> { if (!manualWb && !enterManualWb()) return; kelvinP = p }
            5 -> evP = p
        }
        refreshStrip(false)
        updatePills()
        updateRepeating()
    }

    private fun seedManualFromLive() {
        val iso = if (expMode == 1) cineIso else lastIso
        val ns = if (expMode == 1) cineShutNs else lastExpNs
        isoP = pFromIso(iso); shutP = pFromShutter(ns)
    }

    private fun enterManualWb(): Boolean {
        if (!hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)) { toast("Manual white balance not supported on this phone"); return false }
        if (lastGains == null || lastTransform == null) { toast("Camera still starting, try again"); return false }
        wbBase = lastGains
        kelvinP = 437
        manualWb = true
        return true
    }

    private fun updatePills() {
        if (sonyFeedMode) {
            val camera = ExternalCameraFeed.sonyController
            for ((id, code) in listOf(
                1 to SonyA6400UsbController.PROP_ISO,
                2 to SonyA6400UsbController.PROP_SHUTTER,
                4 to 0x5005,
                5 to SonyA6400UsbController.PROP_EXPOSURE_COMP,
                7 to SonyA6400UsbController.PROP_APERTURE
            )) {
                val setting = camera?.properties?.firstOrNull { it.code == code }
                pills[id]?.value?.text = setting?.let { camera.formatSetting(code, it.current) } ?: "—"
            }
            pills[3]?.value?.text = if (sonyFocusMode() == SonyA6400UsbController.FOCUS_MANUAL) "MF" else if (sonyTracking) "TRACK" else "TOUCH AF"
            pills[6]?.value?.text = lutShort()
            pills[9]?.value?.text = "-"
            stylePills()
            if (selected != 0) refreshStrip(false)
            return
        }
        val m = arrayOf("A", "C", "M")[expMode]
        val mm = effectiveManual()
        val lx = if (lockExp) "L " else "$m "
        pills[1]?.value?.text = lx + (if (expMode == 2) mm.first else if (expMode == 1) cineIso else lastIso)
        val ns = if (expMode == 2) mm.second else if (expMode == 1) cineShutNs else lastExpNs
        pills[2]?.value?.text = (if (lockExp) "L " else "") + shutterText(ns)
        pills[3]?.value?.text = if (lockFocus) "LOCKED" else if (manualFocus) "MF %.0f%%".format(focusP / 10f) else when (afMode) { 1 -> "FACE"; 2 -> "TRACK"; else -> "AF" }
        pills[4]?.value?.text = (if (lockWb) "L " else "") + if (manualWb) "${kelvinFromP(kelvinP).roundToInt()}K" else if (wbAutoHold && flatActive()) "HOLD" else "AUTO"
        pills[5]?.value?.text = (if (lockEv) "L " else "") + "%+.1f".format(ev())
        pills[7]?.value?.text = if (lastAperture > 0f) "f/" + "%.1f".format(lastAperture) else "—"
        pills[9]?.value?.text = focalPillText()
        pills[6]?.value?.text = lutShort()
        stylePills()
        if (selected != 0) refreshStrip(false)
    }

    // ---- focus marks and rack -----------------------------------------------------
    private fun updateMarkChips() {
        for (i in 0..2) markChips[i]?.text = "ABC"[i].toString() + if (marks[i] >= 0) "•" else ""
    }

    private fun clearMarks() {
        ui.removeCallbacks(removeHeldMark)
        markHoldIndex = -1
        markHoldFired = false
        for (i in 0..2) { marks[i] = -1; markPts[i] = null }
        markNext = 0
        manualMarks.fill(-1)
        manualRowOpen = false
        pendingMarkPoint = null
        updateMarkChips()
        updateManualRow()
    }

    /** Pressing a mark button steadily for 3 seconds removes that mark. A shorter tap works as usual. */
    @SuppressLint("ClickableViewAccessibility")
    private fun holdToRemove(button: TextView, isSet: () -> Boolean, remove: () -> Unit) {
        var fired = false
        val task = Runnable {
            fired = true
            button.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            remove()
        }
        button.setOnTouchListener { v, e ->
            var consumed = fired
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fired = false; consumed = false
                    ui.removeCallbacks(task)
                    if (isSet()) ui.postDelayed(task, 3000L)
                }
                MotionEvent.ACTION_MOVE -> if (e.x < 0 || e.y < 0 || e.x > v.width || e.y > v.height) ui.removeCallbacks(task)
                MotionEvent.ACTION_UP -> {
                    ui.removeCallbacks(task)
                    // an abandoned hold on a stored mark must not start a focus pull
                    consumed = fired || (isSet() && e.eventTime - e.downTime > 700)
                    if (consumed) v.isPressed = false
                    fired = false
                }
                MotionEvent.ACTION_CANCEL -> { ui.removeCallbacks(task); fired = false }
            }
            consumed
        }
    }

    private fun updateManualRow() {
        if (!::manualRow.isInitialized) return
        val show = selected == 3 && !sonyFeedMode && (manualRowOpen || manualMarks.any { it >= 0 })
        val wanted = if (show) View.VISIBLE else View.GONE
        if (manualRow.visibility != wanted) manualRow.visibility = wanted
        if (!show) return
        for (i in 0..3) {
            val chip = manualChips[i] ?: continue
            val p = manualMarks[i]
            val text = if (p < 0) "SET ${i + 1}" else "${i + 1} ● ${(p / 10f).roundToInt()}%"
            if (chip.text.toString() != text) chip.text = text
            val active = p >= 0 && manualFocus && abs(focusP - p) <= 3
            chip.setTextColor(if (active) Color.parseColor("#4CD964") else if (p >= 0) amber else Color.WHITE)
        }
    }

    private fun manualTap(i: Int) {
        if (minFocus() <= 0f) { toast("This lens has fixed focus"); return }
        if (manualMarks[i] >= 0) { rackTo(manualMarks[i]); return }
        manualMarks[i] = curFocusP()
        updateManualRow()
        toast("Focus ${i + 1} set. Tap ${i + 1} to rack there; hold 3 seconds to remove.")
    }

    private fun removeManualMark(i: Int) {
        if (manualMarks[i] < 0) return
        rackAnim?.cancel()
        manualMarks[i] = -1
        updateManualRow()
        toast("Focus ${i + 1} removed")
    }

    private fun removeMark(i: Int) {
        if (i !in 0..2 || marks[i] < 0) return
        rackAnim?.cancel()
        marks[i] = -1
        markPts[i] = null
        markNext = i
        updateMarkChips()
        toast("Focus mark ${"ABC"[i]} removed")
    }

    private fun curFocusP() = if (manualFocus) focusP else pFromDist(lastFocusDist)

    private fun markSet(i: Int) {
        if (minFocus() <= 0f) { toast("This lens has fixed focus"); return }
        marks[i] = curFocusP()
        val following = pointRect
        markPts[i] = if (afMode == 2 && following != null) viewToSensor(following.centerX(), following.centerY()) else null
        updateMarkChips()
        toast("Mark ${"ABC"[i]} stored. Tap it to rack focus there.")
    }

    /** Stores a held spot once it has been focused. Returns the mark used: 0, 1 or 2. */
    private fun storeSpotMark(p: Int, pt: PointF): Int {
        // the same spot again updates its mark; otherwise use a free one, then replace the oldest
        var slot = (0..2).firstOrNull { i ->
            val old = markPts[i]
            old != null && marks[i] >= 0 && hypot((old.x - pt.x).toDouble(), (old.y - pt.y).toDouble()) < 0.06 * visibleRect().width()
        } ?: (0..2).firstOrNull { marks[it] < 0 } ?: -1
        if (slot < 0) { slot = markNext; markNext = (markNext + 1) % 3 }
        marks[slot] = p; markPts[slot] = pt
        updateMarkChips()
        return slot
    }

    private fun markTap(i: Int) { if (marks[i] < 0) markSet(i) else rackTo(marks[i]) }

    private fun nearestMark(x: Float, y: Float): Int {
        var best = -1
        var bd = max(dp(46).toFloat(), 0.09f * imgRect.width())
        for (i in 0..2) {
            val pt = markPts[i] ?: continue
            if (marks[i] < 0) continue
            val v = sensorToView(pt.x, pt.y)
            val d = hypot(v.x - x, v.y - y)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    private fun ease(t: Float): Float = when (rackCurve) {
        0 -> 0.5f - 0.5f * kotlin.math.cos(Math.PI.toFloat() * t)
        1 -> t * t * t * (t * (6f * t - 15f) + 10f)          // smootherstep: very gentle start and landing
        else -> t
    }

    /** Smooth focus pull from the current focus to a stored mark, at the chosen speed and curve. */
    private fun rackTo(target: Int) {
        if (minFocus() <= 0f) { toast("This lens has fixed focus"); return }
        if (lockFocus) { toast("Focus is locked. Unlock it first."); return }
        val from = curFocusP()
        rackAnim?.cancel()
        clearFocusTarget()
        manualFocus = true
        if (abs(target - from) < 3) { focusP = target; updateRepeating(); refreshStrip(true); return }
        focusP = from
        val dur = rackOpts[rackIdx].toLong()
        val t0 = SystemClock.elapsedRealtime()
        rackAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            interpolator = android.view.animation.LinearInterpolator()
            var last = -1
            addUpdateListener {
                val e = ease(it.animatedValue as Float)
                val p = (from + (target - from) * e).roundToInt().coerceIn(0, 1000)
                if (p != last) {
                    last = p; focusP = p
                    if (selected == 3) { stripSeek.progress = p; refreshStrip(false) }
                    updateRepeating()
                }
            }
            start()
        }
    }

    // ---- audio input --------------------------------------------------------------
    private val externalTypes = intArrayOf(
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET */
    )

    private fun externalInputs(): List<AudioDeviceInfo> = try {
        audioMgr.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in externalTypes }
    } catch (_: Exception) { emptyList() }

    private fun typeShort(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED"
        else -> "BLUETOOTH"
    }

    private fun audioOptions(): List<Pair<Int, String>> {
        val l = ArrayList<Pair<Int, String>>()
        l.add(-1 to "Auto (best available)")
        l.add(0 to "Phone mic")
        for (d in externalInputs()) l.add(d.id to "${typeShort(d.type)}: ${d.productName}")
        return l
    }

    /** The external microphone to record from, or null for the phone's own mic. */
    private fun chosenAudio(): AudioDeviceInfo? {
        val ext = externalInputs()
        return when (audioSel) {
            0 -> null
            -1 -> ext.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
                ?: ext.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET } ?: ext.firstOrNull()
            else -> ext.firstOrNull { it.id == audioSel }
        }
    }

    private fun cycleAudio() {
        if (recording || sonyPhone != null) { toast("Stop recording to change the microphone"); return }
        val o = audioOptions()
        val i = o.indexOfFirst { it.first == audioSel }.coerceAtLeast(0)
        audioSel = o[(i + 1) % o.size].first
        updateAudioChip()
        toast("Audio: " + o[(i + 1) % o.size].second)
    }

    private fun updateAudioChip() {
        val d = chosenAudio()
        audioChip.text = if (d == null) "MIC PHONE" else "MIC ${typeShort(d.type)}"
        audioChip.setTextColor(if (d != null) Color.parseColor("#4CD964") else Color.WHITE)
        if (::audioRowChip.isInitialized) audioRowChip.text = audioOptions().firstOrNull { it.first == audioSel }?.second ?: "Auto (best available)"
    }

    // =====================================================================
    // Monitor tools: focus assist, LUT, aspect frame, level, FilTarView link
    // =====================================================================
    private val monitor = Monitor()
    private val monitorEncodeWorker = Executors.newSingleThreadExecutor()
    private val monitorEncoding = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var monitorVideoEncoder: MonitorH264Encoder? = null
    @Volatile private var externalEncoderSourceWidth = 0
    @Volatile private var externalEncoderSourceHeight = 0
    @Volatile private var monitorEncoderUnavailable = false
    @Volatile private var monitorQualityLevel = 0
    private var monThread: HandlerThread? = null
    private var monH: Handler? = null
    private var monBmp: Bitmap? = null
    private val monBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val analysisBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var monScale = 1f
    private val monCrop = Rect()
    private val monFrameRect = RectF()
    private var monFramePortrait = true
    private var monFrameRotation = Surface.ROTATION_0
    private var monFrameViewWidth = 0
    private var monFrameViewHeight = 0
    @Volatile private var previewTransformEpoch = 0L
    private var monFrameTransformEpoch = 0L
    private var monPx = IntArray(0)
    private var streamBmp: Bitmap? = null
    @Volatile private var latestCameraFrame: Bitmap? = null
    @Volatile private var latestCameraFrameEpoch = -1L
    @Volatile private var latestCameraFrameSequence = 0L
    private var monFrameSourceSequence = 0L
    @Volatile private var lastRemoteSourceSequence = -1L
    @Volatile private var analysisRotationDegrees = 0
    @Volatile private var analysisMirror = false
    @Volatile private var analysisAspect = 16f / 9f
    @Volatile private var discardFramesUntilMs = 0L
    @Volatile private var lastAnalysisFrameMs = 0L
    private var focusMode = 0
    private var peakSens = 1
    private var peakColIdx = 0
    private val peakCols = intArrayOf(0xFFFF3B30.toInt(), 0xFF4CD964.toInt(), 0xFFFFD60A.toInt(), 0xFFFFFFFF.toInt(), 0xFF40E0FF.toInt())
    private var lutIdx = 0
    private val customLuts = ArrayList<Pair<String, Lut3D>>().apply { for (s in LogLooks.list) add(s.name to LogLooks.build(s)) }
    private var lutKey = ""
    private var hardwareLookKey = ""
    private var hardwareLookCurves: Array<FloatArray>? = null
    private val ratioNames = listOf("Full frame", "16:9", "2.39:1 Scope", "2.35:1", "2:1 Univisium", "1.85:1", "21:9", "3:2", "4:3", "5:4", "1:1", "Custom")
    private val ratioVals = floatArrayOf(0f, 16f / 9f, 2.39f, 2.35f, 2f, 1.85f, 21f / 9f, 1.5f, 4f / 3f, 1.25f, 1f, 0f)
    private val ratioShort = listOf("FULL", "16:9", "2.39", "2.35", "2:1", "1.85", "21:9", "3:2", "4:3", "5:4", "1:1", "CUSTOM")
    private var ratioIdx = 0
    private var customRatio = 2.2f
    private val barOpts = floatArrayOf(1f, 0.85f, 0.65f, 0.45f, 0.25f)
    private var barIdx = 1
    private var levelOn = true
    private var scoreHold = 0f
    private var holdT = 0L
    private lateinit var remote: RemoteServer
    private lateinit var monChip: TextView
    private lateinit var markTv: TextView
    private var lastState = ""
    private var remoteAxisT = 0L
    private var lastJpegOrient = 0
    @Volatile private var stillSpec: StillRenderer.Spec? = null
    private var cropper: FrameCropper? = null
    private val prefs by lazy { getSharedPreferences("filtarpro", Context.MODE_PRIVATE) }

    private fun lutNames(): List<String> = listOf("Off (flat)") + Looks.list.map { it.name } +
        customLuts.mapIndexed { i, c -> if (i < LogLooks.list.size) c.first else "LUT: ${c.first}" }

    /** Wanted frame width/height as shown (turns with the phone), 0 = full frame. */
    private fun frameRatioEff(): Float {
        val r = if (ratioIdx == ratioVals.size - 1) customRatio else ratioVals[ratioIdx]
        if (r <= 0f) return 0f
        return if (portraitUi == true) 1f / r else r
    }

    private fun applyAspect() {
        if (!::overlay.isInitialized) return
        overlay.frameRatio = frameRatioEff()
        overlay.barAlpha = barOpts[barIdx]
        overlay.invalidate()
        if (::aspectVal.isInitialized) {
            aspectVal.text = if (ratioIdx == ratioVals.size - 1) "%.2f".format(customRatio) else ratioShort[ratioIdx]
            aspectVal.setTextColor(if (ratioIdx == 0) Color.WHITE else amber)
        }
    }

    private fun applyMonitorSettings() {
        monitor.mode = focusMode; monitor.sens = peakSens; monitor.peakColor = peakCols[peakColIdx]
        overlay.showScore = focusMode != 0
        overlay.showLevel = levelOn
        refreshLut()
        applyAspect()
    }

    private fun refreshLut() {
        val flatLogProfile = profile in 1..2 || profile == 4
        val useCurve = !sonyFeedMode && ::chars.isInitialized && avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
        val useGamma = !sonyFeedMode && ::chars.isInitialized && !useCurve && avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE)
        val key = "$lutIdx|$profile|$useCurve|$useGamma|$sonyFeedMode"
        if (key == lutKey) return
        lutKey = key
        val lk = if (flatLogProfile && useCurve) when (profile) { 1 -> 6f; 4 -> 48f; else -> 24f } else 0f
        val lg = if (flatLogProfile && useGamma) when (profile) { 1 -> 1.6f; 4 -> 1.2f; else -> 1.3f } else 0f
        monitor.lut = when {
            lutIdx <= 0 -> null
            lutIdx <= Looks.list.size && hasCameraLookOutput() -> null
            lutIdx <= Looks.list.size -> Looks.build(Looks.list[lutIdx - 1], lk, lg)
            else -> customLuts.getOrNull(lutIdx - Looks.list.size - 1)?.second
        }
        if (lutIdx <= Looks.list.size) hardwareLookKey = ""
    }

    /** Sample each built-in 3D look along neutral ramps for Camera2's per-channel tone curves. */
    private fun cameraLookCurves(): Array<FloatArray> {
        val points = (chars.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 33).coerceIn(2, 33)
        val key = "$lutIdx|$profile|$points"
        if (key == hardwareLookKey) hardwareLookCurves?.let { return it }
        val look = Looks.list.getOrNull(lutIdx - 1) ?: return Array(3) { floatArrayOf(0f, 0f, 1f, 1f) }
        val decode = when (profile) { 1 -> 6f; 2 -> 24f; 4 -> 48f; else -> 0f }
        val lut = Looks.build(look, decode)
        val src = IntArray(points)
        for (i in 0 until points) {
            val v = (i * 255f / (points - 1)).roundToInt().coerceIn(0, 255)
            src[i] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
        }
        val dst = IntArray(points)
        lut.apply(src, dst, points)
        val shifts = intArrayOf(16, 8, 0)
        val curves = Array(3) { channel ->
            val curve = FloatArray(points * 2)
            var previous = 0f
            for (i in 0 until points) {
                curve[i * 2] = i / (points - 1f)
                val y = ((dst[i] shr shifts[channel]) and 0xff) / 255f
                curve[i * 2 + 1] = if (i == 0) y else max(previous, y)
                previous = curve[i * 2 + 1]
            }
            curve
        }
        hardwareLookKey = key
        hardwareLookCurves = curves
        return curves
    }

    private fun setCustomRatio(a: Float, b: Float) {
        if (a <= 0f || b <= 0f || ratioLocked()) return
        customRatio = max(a, b) / min(a, b)
        ratioIdx = ratioVals.size - 1
        applyAspect()
        toast("Frame %.2f:1".format(customRatio))
    }

    private fun promptCustomRatio() {
        val et = android.widget.EditText(this).apply { hint = "e.g. 2.2 or 11:5"; setSingleLine(true) }
        try {
            AlertDialog.Builder(this).setTitle("Custom aspect ratio").setView(et)
                .setPositiveButton("OK") { _, _ ->
                    val t = et.text.toString().trim().replace(',', '.')
                    val p = t.split(':', 'x', '/')
                    val a = p.getOrNull(0)?.toFloatOrNull(); val b = if (p.size > 1) p[1].toFloatOrNull() else 1f
                    if (a != null && b != null) setCustomRatio(a, b) else toast("Could not read that ratio")
                }.setNegativeButton("Cancel", null).show()
        } catch (_: Exception) {}
    }

    private fun pickLut() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
            startActivityForResult(i, 77)
        } catch (_: Exception) { toast("No file picker available") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 78) { cardFolderChosen(res, data); return }
        if (req == 77 && res == RESULT_OK) {
            val u = data?.data ?: return
            Thread {
                try {
                    val txt = contentResolver.openInputStream(u)?.bufferedReader()?.use { it.readText() } ?: ""
                    val lut = Lut3D.parseCube(txt)
                    val name = (u.lastPathSegment ?: "custom").substringAfterLast('/').substringBeforeLast('.').take(24)
                    runOnUiThread {
                        if (lut == null) toast("That file is not a 3D .cube LUT")
                        else { customLuts.add(name to lut); lutIdx = Looks.list.size + customLuts.size; lutKey = ""; applyMonitorSettings(); toast("LUT loaded: $name") }
                    }
                } catch (_: Exception) { toast("Could not read that LUT file") }
            }.start()
        }
    }

    // ---- monitor loop: grabs the preview, analyses it off the UI thread, feeds the overlay and the remote stream
    private fun hasCameraLookOutput() = !sonyFeedMode && !(profile == 3 && videoMode) && lutIdx in 1..Looks.list.size && ::chars.isInitialized &&
        (avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE) ||
            avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE))

    private fun monNeeded() = focusMode != 0 || (lutIdx != 0 && !hasCameraLookOutput()) ||
        (::remote.isInitialized && remote.hasClient())

    private val monLoop = object : Runnable {
        override fun run() {
            try { monTick() } catch (_: Throwable) { monBusy.set(false) }
            val delay = if (::remote.isInitialized && remote.hasWifiClient()) {
                (1_000L / MonitorH264Encoder.PROFILES[monitorQualityLevel.coerceIn(0, MonitorH264Encoder.PROFILES.lastIndex)].fps).coerceAtLeast(1L)
            } else if (monNeeded()) 50L else 300L
            ui.postDelayed(this, delay)
        }
    }

    private fun monTick() {
        if (!::tv.isInitialized) return
        if (!monNeeded()) {
            if (overlay.lutBmp != null || overlay.focusBmp != null) { overlay.lutBmp = null; overlay.focusBmp = null; overlay.invalidate() }
            return
        }
        if (!tv.isAvailable || imgRect.width() <= 0f || device == null || monBusy.get()) return
        refreshLut()
        val source = latestCameraFrame ?: return
        val epoch = latestCameraFrameEpoch
        if (epoch != previewTransformEpoch) return
        val frameRect = RectF(imgRect)
        monFrameSourceSequence = latestCameraFrameSequence
        // Camera YUV conversion is capped to the active stream profile before RGB
        // pixels are created, so remote frames keep their selected profile size.
        val budget = if (::remote.isInitialized && remote.hasWifiClient()) source.width.toFloat() * source.height else 120_000f
        val s = min(1f, kotlin.math.sqrt(budget / (source.width.toFloat() * source.height)))
        val bw = (source.width * s).roundToInt().coerceAtLeast(64)
        val bh = (source.height * s).roundToInt().coerceAtLeast(64)
        var b = monBmp
        if (b == null || b.width != bw || b.height != bh) { b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888); monBmp = b }
        Canvas(b).drawBitmap(source, null, RectF(0f, 0f, bw.toFloat(), bh.toFloat()), null)
        monScale = bw / frameRect.width()
        monFrameRect.set(frameRect)
        monFramePortrait = portraitUi ?: isPortrait()
        monFrameRotation = displayRot()
        monFrameViewWidth = tv.width
        monFrameViewHeight = tv.height
        monFrameTransformEpoch = epoch
        monCrop.set(0, 0, bw, bh)
        val h = monH ?: return
        monBusy.set(true)
        h.post {
            try {
                if (monPx.size < bw * bh) monPx = IntArray(bw * bh)
                b.getPixels(monPx, 0, bw, 0, 0, bw, bh)
                monitor.process(monPx, bw, bh)
                ui.post { onMonDone() }
            } catch (_: Throwable) { ui.post { monBusy.set(false) } }
        }
    }

    private fun onMonDone() {
        try {
            // Monitor work is asynchronous. Discard a result captured before a rotation or
            // preview relayout so portrait pixels are never painted into landscape bounds.
            val boundsMatch = kotlin.math.abs(monFrameRect.left - imgRect.left) < 2f &&
                kotlin.math.abs(monFrameRect.top - imgRect.top) < 2f &&
                kotlin.math.abs(monFrameRect.right - imgRect.right) < 2f &&
                kotlin.math.abs(monFrameRect.bottom - imgRect.bottom) < 2f
            val captureStillCurrent = monFrameViewWidth == tv.width && monFrameViewHeight == tv.height &&
                monFrameRotation == displayRot() && monFramePortrait == (portraitUi ?: isPortrait()) &&
                monFrameTransformEpoch == previewTransformEpoch && boundsMatch
            if (!captureStillCurrent) return
            overlay.monitorImg.set(monFrameRect)
            overlay.lutBmp = monitor.lutBmp
            overlay.focusBmp = monitor.focusBmp
            val now = SystemClock.elapsedRealtime()
            val sc = monitor.score
            overlay.score = sc
            if (sc >= scoreHold) { scoreHold = sc; holdT = now } else if (now - holdT > 2500) scoreHold = max(sc, scoreHold * 0.97f)
            overlay.hold = scoreHold
            overlay.invalidate()
            val h264Ready = ::remote.isInitialized && remote.canSendH264() && !monitorEncoderUnavailable
            if (::remote.isInitialized && (h264Ready || remote.canSendFrame()) && monFramePortrait == (portraitUi ?: isPortrait())) {
                val sourceSequence = monFrameSourceSequence
                if (sourceSequence == lastRemoteSourceSequence) return
                // This frame came from the dedicated YUV camera output and has already been
                // rotated into the active display orientation before it reaches this point.
                val useH264 = h264Ready
                if (useH264 && !monitorEncoding.compareAndSet(false, true)) return
                val source = monBmp ?: run { if (useH264) monitorEncoding.set(false); return }
                val w = source.width; val h = source.height
                var sb = streamBmp
                if (sb == null || sb.width != w || sb.height != h) { sb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); streamBmp = sb }
                val c = Canvas(sb)
                c.drawBitmap(source, 0f, 0f, null)
                c.save()
                c.scale(w / monFrameRect.width(), h / monFrameRect.height())
                c.translate(-monFrameRect.left, -monFrameRect.top)
                overlay.draw(c)
                c.restore()
                if (useH264) {
                    val frame = sb
                    val frameRotation = when (monFrameRotation) {
                        Surface.ROTATION_90 -> 90
                        Surface.ROTATION_180 -> 180
                        Surface.ROTATION_270 -> 270
                        else -> 0
                    }
                    val frameDisplayWidth = monFrameViewWidth
                    val frameDisplayHeight = monFrameViewHeight
                    try {
                        monitorEncodeWorker.execute {
                            try {
                                val old = monitorVideoEncoder
                                val selectedQuality = monitorQualityLevel
                                val outputChanged = old != null && (old.width != frame.width || old.height != frame.height)
                                val encoder = if (old == null || outputChanged) {
                                    val replacement = MonitorH264Encoder(frame.width, frame.height,
                                        selectedQuality,
                                        onFormat = { fw, fh, csd0, csd1 -> remote.sendH264Config(fw, fh, csd0, csd1) },
                                        onFrame = { bytes, key, pts -> remote.sendH264Frame(bytes, key, pts) })
                                    monitorVideoEncoder = replacement
                                    try { old?.close() } catch (_: Exception) {}
                                    if (replacement.effectiveQualityLevel > monitorQualityLevel) {
                                        ui.post {
                                            if (monitorVideoEncoder === replacement) {
                                                setMonitorQuality(maxOf(monitorQualityLevel, replacement.effectiveQualityLevel))
                                            }
                                        }
                                    }
                                    replacement
                                } else old
                                encoder.encode(frame)
                                lastRemoteSourceSequence = sourceSequence
                            } catch (_: Exception) {
                                try { monitorVideoEncoder?.close() } catch (_: Exception) {}
                                monitorVideoEncoder = null
                                monitorEncoderUnavailable = true
                                remote.disableH264ForCurrentClient()
                                remote.sendFrame(frame, frameRotation, frameDisplayWidth, frameDisplayHeight)
                                lastRemoteSourceSequence = sourceSequence
                            } finally { monitorEncoding.set(false) }
                        }
                    } catch (_: Exception) { monitorEncoding.set(false) }
                } else {
                    val rotationDegrees = when (monFrameRotation) {
                        Surface.ROTATION_90 -> 90
                        Surface.ROTATION_180 -> 180
                        Surface.ROTATION_270 -> 270
                        else -> 0
                    }
                    remote.sendFrame(sb, rotationDegrees, monFrameViewWidth, monFrameViewHeight)
                    lastRemoteSourceSequence = sourceSequence
                }
            }
        } finally { monBusy.set(false) }
    }

    // ---- level meter
    private val sm by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private var gx = 0f; private var gy = 0f; private var gz = 9.8f
    private val levelL = object : SensorEventListener {
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        override fun onSensorChanged(e: SensorEvent) {
            val k = 0.18f
            gx += (e.values[0] - gx) * k; gy += (e.values[1] - gy) * k; gz += (e.values[2] - gz) * k
            val n = kotlin.math.sqrt(gx * gx + gy * gy + gz * gz)
            if (n < 1f) return
            val ux = gx / n; val uy = gy / n; val uz = gz / n
            val sx: Float; val sy: Float
            when (displayRot()) {
                Surface.ROTATION_90 -> { sx = -uy; sy = ux }
                Surface.ROTATION_180 -> { sx = -ux; sy = -uy }
                Surface.ROTATION_270 -> { sx = uy; sy = -ux }
                else -> { sx = ux; sy = uy }
            }
            val r = if (kotlin.math.sqrt(sx * sx + sy * sy) < 0.3f) 0f else Math.toDegrees(kotlin.math.atan2(sx.toDouble(), sy.toDouble())).toFloat()
            val dir = if (curFacing == 0) -uz else uz
            val el = Math.toDegrees(kotlin.math.asin(dir.coerceIn(-1f, 1f).toDouble())).toFloat()
            overlay.roll = r; overlay.pitch = el
            if (levelOn) overlay.invalidate()
        }
    }

    // ---- remote link
    private fun updateMonChip() {
        if (!::monChip.isInitialized) return
        val on = remote.hasClient()
        monChip.text = if (on) "● MON" else "MON"
        monChip.setTextColor(if (on) Color.parseColor("#4CD964") else Color.WHITE)
    }

    private fun showMonitorDialog() {
        val ips = RemoteServer.localIps()
        val msg = "Open FilTarView on the other phone or tablet.\n\n" +
            "Wi-Fi or hotspot address: " + (if (ips.isEmpty()) "no network yet" else ips.joinToString("  ")) + "  (port ${Proto.PORT})\n" +
            "PIN: ${remote.pin}\n\n" +
            "Video streams over Wi-Fi or hotspot. FilTarView selects its best supported profile and reduces it if playback falls behind. Bluetooth is for controls only.\n" +
            "Bluetooth link: ${if (remote.btOn) "ON" else "off"} (pair both devices in Android Bluetooth settings first)\n" +
            (remote.clientDesc?.let { "\nConnected: $it" } ?: "\nNot connected")
        try {
            val b = AlertDialog.Builder(this).setTitle("FilTarView monitor").setMessage(msg).setPositiveButton("OK", null)
                .setNeutralButton(if (remote.btOn) "Bluetooth off" else "Bluetooth on") { _, _ -> toggleBt() }
            if (remote.hasClient()) b.setNegativeButton("Disconnect") { _, _ -> remote.disconnect() }
            b.show()
        } catch (_: Exception) {}
    }

    private fun toggleBt() {
        if (remote.btOn) { remote.stopBluetooth(); toast("Bluetooth link off"); return }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 2); return
        }
        toast(if (remote.startBluetooth()) "Bluetooth link on" else "Turn Bluetooth on first")
    }

    private fun buildState(): String {
        val sb = StringBuilder()
        fun kv(k: String, v: String) { sb.append(k).append('=').append(v.replace('\n', ' ')).append('\n') }
        kv("rec", if (recording || (sonyFeedMode && sonyBusyRecording)) "1" else "0"); kv("time", timerTv.text.toString()); kv("vid", if (videoMode) "1" else "0")
        kv("fmt", fmtChip.text.toString()); kv("af", afChip.text.toString()); kv("mic", audioChip.text.toString())
        kv("pad", if (padName != null) "1" else "0"); kv("sel", selected.toString())
        for (i in 1..5) kv("p$i", pills[i]?.value?.text?.toString() ?: "-")
        kv("pl", (1..5).joinToString("") { if (isLocked(it)) "1" else "0" })
        kv("sl", stripLabel.text.toString()); kv("sp", stripSeek.progress.toString()); kv("sm", stripMode.text.toString())
        kv("sk", if (isLocked(selected)) "1" else "0")
        kv("pre", (0 until presetRow.childCount).joinToString("\u0001") { (presetRow.getChildAt(it) as? TextView)?.text?.toString() ?: "" })
        kv("marks", markChips.joinToString("\u0001") { it?.text?.toString() ?: "" }); kv("rack", rackChip.text.toString())
        kv("flip", if (flipBtn.visibility == View.VISIBLE) flipBtn.text.toString() else "")
        kv("lens", if (lensBtn.visibility == View.VISIBLE) lensBtn.text.toString() else "")
        kv("land", if (isPortrait()) "0" else "1")
        kv("mq", monitorQualityLevel.toString())
        val lis = lensItems()
        kv("lenses", lis.joinToString("\u0001") { it.title + "\u0002" + it.sub }); kv("lensi", lensActive(lis).toString())
        kv("ratios", ratioNames.joinToString("\u0001")); kv("ratioi", ratioIdx.toString()); kv("barsi", barIdx.toString())
        kv("rcur", if (ratioIdx == ratioVals.size - 1) "%.2f".format(customRatio) else ratioShort[ratioIdx])
        kv("night", if (videoMode) "-1" else if (nightOn) "1" else "0")
        kv("meter", if (meterCard.visibility == View.VISIBLE) meterText.text.toString() else ""); kv("marm", if (meterArmed) "1" else "0")
        kv("nrows", rows.size.toString())
        rows.forEachIndexed { i, r -> kv("r$i", "${r.kind}\t${r.title}\t${if (r.kind == 0) 0 else r.idx()}\t${if (r.kind == 0) "" else r.opts().joinToString("\u0001")}") }
        return sb.toString()
    }

    private fun remoteTick(now: Long) {
        if (!::remote.isInitialized) return
        if (remote.hasClient() && tickN % 2 == 0) {
            val s = buildState()
            if (s != lastState) { lastState = s; remote.sendState(s) }
        }
        if (remoteAxisT != 0L && now - remoteAxisT > 600) { padRX = 0f; padRY = 0f; padLT = 0f; padRT = 0f; remoteAxisT = 0L }
    }

    private fun setMonitorQuality(level: Int) {
        val requested = level.coerceIn(0, MonitorH264Encoder.PROFILES.lastIndex)
        val cameraMaxFps = if (::chars.isInitialized) {
            chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.maxOfOrNull { it.upper } ?: fps
        } else MonitorH264Encoder.PROFILES.first().fps
        val captureMaxFps = if (recording) fps else cameraMaxFps
        val next = (requested until MonitorH264Encoder.PROFILES.size).firstOrNull {
            MonitorH264Encoder.PROFILES[it].fps <= captureMaxFps
        } ?: MonitorH264Encoder.PROFILES.lastIndex
        if (next == monitorQualityLevel) return
        monitorQualityLevel = next
        try {
            monitorEncodeWorker.execute {
                monitorVideoEncoder?.setQualityLevel(next)
            }
        } catch (_: Exception) {}
        updateRepeating()
    }

    private fun onRemote(cmd: String) {
        ui.post {
            try {
                val t = cmd.trim().split(' ')
                fun f(i: Int) = t.getOrNull(i)?.toFloatOrNull() ?: 0f
                val now = SystemClock.elapsedRealtime()
                if (modalOpen() && t[0] !in setOf("set", "ratio", "ratioidx", "bars", "back", "lensidx", "state", "markremove", "quality")) return@post
                when (t[0]) {
                    "state" -> lastState = ""
                    "shutter" -> onShutter()
                    "mode" -> setMode(t.getOrNull(1) == "v")
                    "sel" -> selectParam(f(1).toInt().coerceIn(0, 5))
                    "slider" -> { val p = f(1).toInt().coerceIn(0, 1000); stripSeek.progress = p; onSliderChanged(p) }
                    "smode" -> onStripMode()
                    "lock" -> onLockClick()
                    "preset" -> presetRow.getChildAt(f(1).toInt())?.performClick()
                    "tap" -> handleTap(imgRect.left + f(1) * imgRect.width(), imgRect.top + f(2) * imgRect.height())
                    "release" -> releaseLock()
                    "flip" -> flipCamera()
                    "lensidx" -> pickLens(f(1).toInt())
                    "ratioidx" -> pickRatio(f(1).toInt())
                    "bars" -> { barIdx = f(1).toInt().coerceIn(0, barOpts.size - 1); applyAspect() }
                    "meter" -> toggleMeter()
                    "apply" -> applyMeter(t.getOrNull(1) == "1")
                    "closemeter" -> closeMeter()
                    "mark" -> markTap(f(1).toInt().coerceIn(0, 2))
                    "markset" -> markSet(f(1).toInt().coerceIn(0, 2))
                    "markremove" -> removeMark(f(1).toInt().coerceIn(0, 2))
                    "quality" -> setMonitorQuality(f(1).toInt())
                    "rack" -> rackChip.performClick()
                    "set" -> rows.getOrNull(f(1).toInt())?.set?.invoke(f(2).toInt())
                    "ratio" -> setCustomRatio(f(1), f(2))
                    "zoomf" -> if (zoomMax > zoomMin) { zoom = (zoom * f(1)).coerceIn(zoomMin, zoomMax); updateRepeating(); refreshInfo() }
                    "adj" -> { padRX = f(1); remoteAxisT = now; padKick() }
                    "pull" -> { val v = f(1); padRT = max(v, 0f); padLT = max(-v, 0f); remoteAxisT = now; padKick() }
                    "zv" -> { padRY = f(1); remoteAxisT = now; padKick() }
                    "vert" -> padVertical(f(1).toInt())
                    "back" -> padBack()
                }
            } catch (_: Exception) {}
        }
    }

    /** Width / height of the sensor's active area once turned upright for [rotation]. */
    private fun sensorAspect(rotation: Int): Float {
        val a = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val landscape = if (a != null && a.height() > 0) a.width().toFloat() / a.height() else 4f / 3f
        return if (rotation % 180 != 0) 1f / landscape else landscape
    }

    /** Remembers what is on screen at the moment the shutter is pressed. */
    private fun makeStillSpec(): StillRenderer.Spec {
        val rotation = mediaRotation()
        val preview = if (imgRect.width() > 0f && imgRect.height() > 0f) imgRect.width() / imgRect.height() else {
            val a = previewSize.width.toFloat() / previewSize.height
            if (portraitUi == true) 1f / a else a
        }
        // A look the camera hardware cannot apply is only drawn on the monitor, so it is added to the saved photo.
        val monitorLook = if (lutIdx > 0) monitor.lut else null
        return StillRenderer.Spec(frameRatioEff(), preview, sensorAspect(rotation), monitorLook)
    }

    private fun savePhoto(name: String, photo: StillRenderer.Output) {
        val uri = createMedia(name, "image/jpeg", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES + "/FilTarPro")
        try {
            val stream = contentResolver.openOutputStream(uri) ?: throw java.io.IOException("Storage is not available")
            stream.use { it.write(photo.bytes) }
            if (photo.exif != null) {
                try { contentResolver.openFileDescriptor(uri, "rw")?.use { StillRenderer.writeExif(it.fileDescriptor, photo) } } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            throw e
        }
        finishMedia(uri)
    }

    private fun ratioTag(r: Float = frameRatioEff()): String { return if (r <= 0f) "" else "_AR%.2f".format(if (r < 1f) 1f / r else r) }

    // =====================================================================
    // Bluetooth gamepad (PS4 / PS5 / Xbox style) and volume-key shutter
    // =====================================================================
    private val PAD_HELP = "Pair the controller in Android Bluetooth settings first.\n" +
        "Cross / A: record or shoot\n" +
        "Circle / B: back (close panel, release focus lock)\n" +
        "Square / X: light meter on/off\n" +
        "Triangle / Y: video / photo\n" +
        "L1 / R1: previous / next control (ISO, SHUTTER, FOCUS, WB, EV)\n" +
        "Right stick left-right (or D-pad left-right): change the selected value\n" +
        "D-pad up / down: next / previous preset, or next / previous focus mark (A-C and 1-4)\n" +
        "L2 / R2 (analog): manual focus pull near / far, speed follows pressure\n" +
        "Left stick: move the on-screen cursor. L3 press: tap there (focus, rack, meter)\n" +
        "Right stick up-down: zoom. R3 press: lock the selected control\n" +
        "Options / Start: settings. Share / Select: flip front and rear camera\n" +
        "Volume keys on the phone also work as the shutter."

    private val inputMgr by lazy { getSystemService(Context.INPUT_SERVICE) as InputManager }
    private val inputListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) { refreshPad() }
        override fun onInputDeviceChanged(id: Int) { refreshPad() }
        override fun onInputDeviceRemoved(id: Int) { refreshPad() }
    }
    private var padName: String? = null
    private var padLX = 0f; private var padLY = 0f; private var padRX = 0f; private var padRY = 0f
    private var padLT = 0f; private var padRT = 0f
    private var padL2Key = false; private var padR2Key = false
    private var padHatX = 0; private var padHatY = 0
    private var padCursor: PointF? = null
    private var padCursorT = 0L
    private var padRunning = false
    private var padLastT = 0L
    private var padApplyT = 0L
    private var padAcc = 0f
    private var padFocusAcc = 0f
    private var padPresetIdx = -1
    private var padInfoT = 0L

    private fun isPadSource(src: Int) =
        (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD || (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

    private fun refreshPad() {
        runOnUiThread {
            if (!::padChip.isInitialized) return@runOnUiThread
            var name: String? = null
            for (id in InputDevice.getDeviceIds()) {
                val d = InputDevice.getDevice(id) ?: continue
                if (isPadSource(d.sources)) { name = d.name; break }
            }
            if (name != padName) {
                padName = name
                if (name != null) toast("Controller connected: $name") else overlay.cursor = null
            }
            padChip.visibility = if (name != null) View.VISIBLE else View.GONE
            padChip.setTextColor(Color.parseColor("#4CD964"))
        }
    }

    private fun showPadHelp() {
        try { AlertDialog.Builder(this).setTitle("Controller").setMessage(PAD_HELP).setPositiveButton("OK", null).show() } catch (_: Exception) {}
    }

    private fun dead(v: Float): Float { val a = abs(v); return if (a < 0.14f) 0f else Math.signum(v) * (a - 0.14f) / 0.86f }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) onShutter()
            return true
        }
        val fromPad = isPadSource(e.source) || KeyEvent.isGamepadButton(code)
        if (!fromPad) return super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { padHatX = if (down) -1 else if (padHatX == -1) 0 else padHatX; padKick(); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { padHatX = if (down) 1 else if (padHatX == 1) 0 else padHatX; padKick(); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (down && e.repeatCount == 0) padVertical(1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down && e.repeatCount == 0) padVertical(-1); return true }
            KeyEvent.KEYCODE_BUTTON_L2 -> { padL2Key = down; padKick(); return true }
            KeyEvent.KEYCODE_BUTTON_R2 -> { padR2Key = down; padKick(); return true }
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT -> {
                if (down && e.repeatCount == 0) padButton(code)
                return true
            }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (isPadSource(ev.source) && ev.action == MotionEvent.ACTION_MOVE) { readPad(ev); padKick(); return true }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun readPad(ev: MotionEvent) {
        val d = ev.device
        fun has(a: Int) = d?.getMotionRange(a) != null
        fun trig(v: Float, a: Int): Float {
            val lo = d?.getMotionRange(a)?.min ?: 0f
            val n = if (lo < -0.5f) (v + 1f) / 2f else v
            return if (n < 0.05f) 0f else n.coerceAtMost(1f)
        }
        padLX = dead(ev.getAxisValue(MotionEvent.AXIS_X)); padLY = dead(ev.getAxisValue(MotionEvent.AXIS_Y))
        val zrz = has(MotionEvent.AXIS_Z) && has(MotionEvent.AXIS_RZ)
        val rxry = has(MotionEvent.AXIS_RX) && has(MotionEvent.AXIS_RY)
        val stdTrig = has(MotionEvent.AXIS_LTRIGGER) || has(MotionEvent.AXIS_BRAKE)
        if (stdTrig) {
            padLT = trig(max(ev.getAxisValue(MotionEvent.AXIS_LTRIGGER), ev.getAxisValue(MotionEvent.AXIS_BRAKE)), MotionEvent.AXIS_LTRIGGER)
            padRT = trig(max(ev.getAxisValue(MotionEvent.AXIS_RTRIGGER), ev.getAxisValue(MotionEvent.AXIS_GAS)), MotionEvent.AXIS_RTRIGGER)
            if (zrz) { padRX = dead(ev.getAxisValue(MotionEvent.AXIS_Z)); padRY = dead(ev.getAxisValue(MotionEvent.AXIS_RZ)) }
            else if (rxry) { padRX = dead(ev.getAxisValue(MotionEvent.AXIS_RX)); padRY = dead(ev.getAxisValue(MotionEvent.AXIS_RY)) }
        } else if (zrz && rxry) {
            padRX = dead(ev.getAxisValue(MotionEvent.AXIS_Z)); padRY = dead(ev.getAxisValue(MotionEvent.AXIS_RZ))
            padLT = trig(ev.getAxisValue(MotionEvent.AXIS_RX), MotionEvent.AXIS_RX); padRT = trig(ev.getAxisValue(MotionEvent.AXIS_RY), MotionEvent.AXIS_RY)
        } else if (rxry) {
            padRX = dead(ev.getAxisValue(MotionEvent.AXIS_RX)); padRY = dead(ev.getAxisValue(MotionEvent.AXIS_RY))
        }
        if (padL2Key) padLT = 1f
        if (padR2Key) padRT = 1f
        val hx = Math.round(ev.getAxisValue(MotionEvent.AXIS_HAT_X))
        val hy = Math.round(ev.getAxisValue(MotionEvent.AXIS_HAT_Y))
        if (hx != padHatX && (hx != 0 || has(MotionEvent.AXIS_HAT_X))) padHatX = hx
        if (hy != padHatY) { padHatY = hy; if (hy != 0) padVertical(if (hy < 0) 1 else -1) }
    }

    private fun padKick() {
        val now = SystemClock.elapsedRealtime()
        if (!padRunning) { padRunning = true; padLastT = now; ui.post(padLoop) }
    }

    private val padLoop = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val dt = ((now - padLastT) / 1000f).coerceIn(0.001f, 0.1f)
            padLastT = now
            val busy = try { padStep(dt, now) } catch (_: Throwable) { false }
            if (busy) ui.postDelayed(this, 12) else padRunning = false
        }
    }

    /** Runs about 80 times a second while a stick, trigger or D-pad direction is held. Returns false once everything is centred. */
    private fun padStep(dt: Float, now: Long): Boolean {
        if (modalOpen()) return false
        var busy = false
        var dirty = false
        // cursor
        if (padLX != 0f || padLY != 0f) {
            busy = true
            val c = padCursor ?: PointF(imgRect.centerX(), imgRect.centerY()).also { padCursor = it }
            val sp = 0.9f * min(imgRect.width(), imgRect.height())
            c.x = (c.x + padLX * sp * dt).coerceIn(imgRect.left, imgRect.right)
            c.y = (c.y + padLY * sp * dt).coerceIn(imgRect.top, imgRect.bottom)
            overlay.cursor = c; padCursorT = now; overlay.invalidate()
        }
        // selected value
        val rate = if (padRX != 0f) padRX * abs(padRX) * 450f else padHatX * 90f
        if (rate != 0f) {
            busy = true
            if (selected != 0 && !isLocked(selected)) {
                padAcc += rate * dt
                val st = padAcc.toInt()
                if (st != 0 && now - padApplyT >= 28) {
                    padAcc -= st
                    val p = (currentProgress() + st).coerceIn(0, 1000)
                    stripSeek.progress = p
                    onSliderChanged(p)
                    padApplyT = now
                }
            }
        } else padAcc = 0f
        // focus pull with the triggers: R2 far, L2 near
        val pull = padRT - padLT
        if (pull != 0f) {
            busy = true
            if (minFocus() > 0f && !lockFocus) {
                if (!manualFocus || rackAnim?.isRunning == true) {
                    val at = curFocusP()
                    rackAnim?.cancel(); clearFocusTarget(); focusP = at; manualFocus = true
                    manualRowOpen = true
                }
                padFocusAcc += -pull * abs(pull) * 420f * dt
                val st = padFocusAcc.toInt()
                if (st != 0) {
                    padFocusAcc -= st
                    focusP = (focusP + st).coerceIn(0, 1000)
                    dirty = true
                }
            }
        } else padFocusAcc = 0f
        // zoom
        if (padRY != 0f && zoomMax > zoomMin) {
            busy = true
            zoom = (zoom * exp(-padRY * 1.1f * dt)).coerceIn(zoomMin, zoomMax)
            dirty = true
            if (now - padInfoT > 120) { padInfoT = now; refreshInfo() }
        }
        if (padHatX != 0 || padLT != 0f || padRT != 0f) busy = true
        if (dirty && now - padApplyT >= 28) {
            padApplyT = now
            if (selected == 3) { stripSeek.progress = focusP; refreshStrip(false) }
            updateRepeating()
        }
        return busy
    }

    private fun padVertical(dir: Int) {
        if (selected == 3) {
            val set = (marks.toList() + manualMarks.toList()).filter { it >= 0 }.sorted()
            if (set.isEmpty()) { toast("No focus marks yet. Hold a spot for 2 seconds, or set 1 to 4 with the slider."); return }
            val cur = curFocusP()
            val ci = set.indices.minByOrNull { abs(set[it] - cur) } ?: 0
            val ni = (ci + dir).coerceIn(0, set.size - 1)
            val m = if (abs(set[ci] - cur) > 25 && ((dir > 0 && set[ci] > cur) || (dir < 0 && set[ci] < cur))) ci else ni
            rackTo(set[m])
            return
        }
        if (presetRow.childCount == 0) return
        padPresetIdx = (padPresetIdx + dir).coerceIn(0, presetRow.childCount - 1)
        presetRow.getChildAt(padPresetIdx)?.performClick()
    }

    private fun padButton(code: Int) {
        if (modalOpen() && code != KeyEvent.KEYCODE_BUTTON_B && code != KeyEvent.KEYCODE_BUTTON_START) return
        when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> onShutter()
            KeyEvent.KEYCODE_BUTTON_B -> padBack()
            KeyEvent.KEYCODE_BUTTON_X -> toggleMeter()
            KeyEvent.KEYCODE_BUTTON_Y -> setMode(!videoMode)
            KeyEvent.KEYCODE_BUTTON_L1 -> selectParam((selected + 5) % 6)
            KeyEvent.KEYCODE_BUTTON_R1 -> selectParam((selected + 1) % 6)
            KeyEvent.KEYCODE_BUTTON_THUMBL -> {
                val c = padCursor ?: PointF(imgRect.centerX(), imgRect.centerY()).also { padCursor = it }
                overlay.cursor = c; padCursorT = SystemClock.elapsedRealtime()
                handleTap(c.x, c.y)
            }
            KeyEvent.KEYCODE_BUTTON_THUMBR -> if (selected != 0) onLockClick() else toast("Pick a control with L1 / R1 first")
            KeyEvent.KEYCODE_BUTTON_START -> settingsBtn.performClick()
            KeyEvent.KEYCODE_BUTTON_SELECT -> flipCamera()
        }
    }

    private fun padBack() {
        when {
            gridOpen -> closeGrid()
            settingsLayer.visibility == View.VISIBLE -> setSettingsOpen(false)
            meterArmed || meterCard.visibility == View.VISIBLE -> closeMeter()
            afMode != 0 || lockFocus || manualFocus || pendingMarkPoint != null -> releaseLock()
            selected != 0 -> selectParam(0)
        }
    }

    // =====================================================================
    // Camera open / options
    // =====================================================================
    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (device != null) return
        try {
            chars = cm.getCameraCharacteristics(ids[idIdx])
            computeOptions()
            cm.openCamera(ids[idIdx], object : CameraDevice.StateCallback() {
                override fun onOpened(c: CameraDevice) { device = c; startPreviewSession() }
                override fun onDisconnected(c: CameraDevice) { c.close(); device = null }
                override fun onError(c: CameraDevice, e: Int) { c.close(); device = null; toast("Camera error $e") }
            }, bg)
        } catch (e: Exception) { toast("Open failed: ${e.message}") }
    }

    private fun closeCamera() {
        closeSession(); closeReaders()
        try { device?.close() } catch (_: Exception) {}
        device = null
    }

    private fun closeSession() { try { session?.close() } catch (_: Exception) {}; session = null }
    private fun closeReaders() {
        try { jpegReader?.close(); rawReader?.close(); maxReader?.close(); monitorReader?.close() } catch (_: Exception) {}
        jpegReader = null; rawReader = null; maxReader = null; monitorReader = null
        latestCameraFrame = null
        latestCameraFrameEpoch = -1L
    }

    // ---- encoder capability helpers (this is what fixes "prepare failed") ----
    private fun encoderCaps(mime: String): List<MediaCodecInfo.VideoCapabilities> = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { ci -> ci.isEncoder && ci.supportedTypes.any { it.equals(mime, true) } }
            .mapNotNull { ci -> try { ci.getCapabilitiesForType(mime).videoCapabilities } catch (_: Exception) { null } }
    } catch (_: Exception) { emptyList() }

    private fun sizeOk(mime: String, w: Int, h: Int, f: Int): Boolean =
        encoderCaps(mime).any { c ->
            try { c.isSizeSupported(w, h) && c.areSizeAndRateSupported(w, h, f.toDouble()) } catch (_: Exception) { false }
        }

    private fun maxBitrate(mime: String): Int = encoderCaps(mime).maxOfOrNull { it.bitrateRange.upper } ?: 20_000_000

    /** Return a HEVC level actually advertised for a 10-bit encoder at this size/rate. */
    private fun hevcMain10Level(w: Int, h: Int, fps: Int): Int? {
        if (Build.VERSION.SDK_INT < 26) return null
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .asSequence()
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals("video/hevc", true) } }
                .mapNotNull { info ->
                    val caps = try { info.getCapabilitiesForType("video/hevc") } catch (_: Exception) { null } ?: return@mapNotNull null
                    val video = caps.videoCapabilities ?: return@mapNotNull null
                    val supportsSize = try { video.isSizeSupported(w, h) && video.areSizeAndRateSupported(w, h, fps.toDouble()) }
                        catch (_: Exception) { false }
                    if (!supportsSize) return@mapNotNull null
                    caps.profileLevels.firstOrNull { it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 }?.level
                }
                .firstOrNull()
        } catch (_: Exception) { null }
    }

    /** Require an advertised 10-bit camera, HLG10, a mixed SDR/HDR session, and a Main10 encoder. */
    private fun cameraAndEncoderSupportHlg10(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val tenBit = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT) == true
        if (!tenBit) return false
        val ranges = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES) ?: return false
        val supported = ranges.supportedProfiles
        if (!supported.contains(DynamicRangeProfiles.HLG10)) return false
        val standardConstraints = ranges.getProfileCaptureRequestConstraints(DynamicRangeProfiles.STANDARD)
        val hlgConstraints = ranges.getProfileCaptureRequestConstraints(DynamicRangeProfiles.HLG10)
        val mixedAllowed = (standardConstraints.isEmpty() || standardConstraints.contains(DynamicRangeProfiles.HLG10)) &&
            (hlgConstraints.isEmpty() || hlgConstraints.contains(DynamicRangeProfiles.STANDARD))
        if (!mixedAllowed) return false
        return videoSizes.any { size -> hevcMain10Level(size.width, size.height, 24) != null || hevcMain10Level(size.width, size.height, 30) != null }
    }

    /**
     * 8-bit Log is an SDR H.264 recording with a stronger Camera2 tone curve. It is
     * offered only when both a camera tone-map path and a matching 8-bit encoder exist.
     */
    private fun cameraAndEncoderSupportEightBitLog(): Boolean {
        if (!::chars.isInitialized) return false
        val toneModes = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: return false
        val points = chars.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 0
        if (!toneModes.contains(CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE) || points < 16) return false
        return videoSizes.any { size ->
            sizeOk("video/avc", size.width, size.height, 24) || sizeOk("video/avc", size.width, size.height, 30)
        }
    }

    private fun computeOptions() {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val all = (map.getOutputSizes(MediaRecorder::class.java) ?: emptyArray())
            .filter { it.width >= 1280 }.sortedByDescending { it.width.toLong() * it.height }.distinct()
        // keep only sizes this phone's video encoder can really record
        val ok = all.filter { sizeOk("video/avc", it.width, it.height, 24) || sizeOk("video/hevc", it.width, it.height, 24) }
        videoSizes = (ok.ifEmpty { all }).take(8)
        hlg10Available = cameraAndEncoderSupportHlg10()
        eightBitLogAvailable = cameraAndEncoderSupportEightBitLog()
        val hdrModeDropped = profile == 3 && !hlg10Available
        val log8ModeDropped = profile == 4 && !eightBitLogAvailable
        if (hdrModeDropped) profile = 1 else if (log8ModeDropped) profile = 2
        videoIdx = 0
        planKey = ""
        val opts = ArrayList<PhotoOpt>()
        if (Build.VERSION.SDK_INT >= 31) {
            val mr = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            val big = mr?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            if (big != null) opts.add(PhotoOpt(big, true))
        }
        val jpgs = (map.getOutputSizes(ImageFormat.JPEG) ?: emptyArray()).sortedByDescending { it.width.toLong() * it.height }
        jpgs.take(3).forEach { opts.add(PhotoOpt(it, false)) }
        // a 16:9 size too, so vertical photos can be true 9:16
        jpgs.firstOrNull { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.02f && opts.none { o -> o.size == it } }?.let { opts.add(PhotoOpt(it, false)) }
        photoOpts = opts
        photoIdx = 0
        rawSize = if (hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW))
            map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height } else null
        maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val fm = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: IntArray(0)
        faceMode = if (fm.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL)) CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
        else if (fm.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE)) CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE else 0
        zoom = 1f; zoomMin = 1f; zoomMax = 1f
        if (Build.VERSION.SDK_INT >= 30) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { zoomMin = it.lower; zoomMax = min(it.upper, 10f); zoom = max(1f, zoomMin) }
        }
        if (pendingZoom > 0f) { zoom = pendingZoom.coerceIn(zoomMin, zoomMax); pendingZoom = 0f }
        hasLowBoost = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.contains(6) == true
        afMode = 0; afRegion = null; appliedRegion = null; afScan = false; waitSettle = false
        trackingOn = false; trackGeneration++; trackSeed = null; trackResult = null; pointRect = null; pendingMarkPoint = null
        havePreviewExposure = false; lastBoost = null; lastTonemapMode = null; lastFrameNs = 0L
        maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        analogMax = chars.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY) ?: 0
        val cs = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        val cr = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        aeCompOk = cs > 0f && cr != null && cr.upper > 0
        val newCam = openedId != ids[idIdx]
        openedId = ids[idIdx]
        if (newCam) {
            // a different physical camera: everything tied to the old lens is stale
            manualFocus = false; lockFocus = false; manualWb = false; lockWb = false; wbAutoHold = false; wbBase = null
            lastGains = null; lastTransform = null; lastFocusDist = 0f
            rackAnim?.cancel()
            for (i in 0..2) { marks[i] = -1; markPts[i] = null }
            markNext = 0
            manualMarks.fill(-1)
            manualRowOpen = false
            if (!hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) { expMode = 0; lockExp = false }
        }
        awbSince = SystemClock.elapsedRealtime()
        runOnUiThread {
            profileChip?.text = profileChipText()
            if (hdrModeDropped) toast("10-bit HDR is unavailable on this camera. Switched back to Flat.")
            if (log8ModeDropped) toast("8-bit Log is unavailable on this camera/encoder. Switched back to Log-like.")
            if (newCam) { updateMarkChips(); stylePills(); refreshStrip(true) }
            if (!warnedOnce) {
                warnedOnce = true
                val tm = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
                if (!tm.contains(CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE) && !tm.contains(CameraMetadata.TONEMAP_MODE_GAMMA_VALUE))
                    toast("This phone does not allow custom tone curves: Flat/Log will be only partly flat. RAW DNG photos stay fully unprocessed.")
                else if (!avail(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CameraMetadata.EDGE_MODE_OFF))
                    toast("This phone's hardware may still apply some sharpening that apps cannot switch off.")
            }
            rawSwitch.isEnabled = rawSize != null
            lowBoostRow.visibility = if (hasLowBoost) View.VISIBLE else View.GONE
            refreshFlipUi()
            buildPresets(); updateAudioChip()
        }
        refreshInfo()
    }

    private var warnedOnce = false
    private var planKey = ""
    private var planCfg: RecCfg? = null
    private fun plannedCfg(): RecCfg? {
        val key = "$idIdx|$videoIdx|$fpsIdx|$compat264|$forceHevc|$profile|$hlg10Available"
        if (key != planKey) { planKey = key; planCfg = buildCandidates().firstOrNull() }
        return planCfg
    }

    private fun refreshInfo() = runOnUiThread {
        if (sonyFeedMode) {
            fmtChip.text = sonyStatusText()
            return@runOnUiThread
        }
        if (!::chars.isInitialized) return@runOnUiThread
        val z = if (zoom > 1.01f) "  x%.1f".format(zoom) else ""
        if (videoMode) {
            val cfg = curRec ?: plannedCfg()
            fmtChip.text = if (cfg != null) "${cfg.size.width}x${cfg.size.height}  ${cfg.fps}p  ${if (cfg.hevc) "HEVC" else "H.264"}$z" else "-"
        } else {
            val o = photoOpts.getOrNull(photoIdx)
            fmtChip.text = if (o != null) "%.1fMP  ".format(o.size.width.toLong() * o.size.height / 1e6) + (if (o.maxRes) "MAX  " else "") + (if (rawOn) "JPG+DNG" else "JPG") + z else "-"
        }
        videoChip.text = videoSizes.getOrNull(videoIdx)?.let { "${it.width}x${it.height}" } ?: "-"
        photoChip.text = photoOpts.getOrNull(photoIdx)?.let { "${it.size.width}x${it.size.height}" + if (it.maxRes) " MAX" else "" } ?: "-"
        fpsChip.text = "${fpsOpts[fpsIdx]}"
    }

    // =====================================================================
    // Sessions
    // =====================================================================
    private fun choosePreview(target: Size): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val all = map.getOutputSizes(SurfaceTexture::class.java).filter { it.width <= 1920 }
        val same = all.filter { it.width.toLong() * target.height == it.height.toLong() * target.width }
        return (same.ifEmpty { all }).maxByOrNull { it.width.toLong() * it.height } ?: Size(1280, 720)
    }

    /** A second Camera2 output is the source for LUT processing and remote frames. */
    private fun chooseMonitorSize(target: Size): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return target
        val supported = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        if (supported.isEmpty()) return target
        val targetRatio = target.width.toFloat() / target.height
        val hd = supported.filter { minOf(it.width, it.height) >= 720 && maxOf(it.width, it.height) <= 1920 }
        if (hd.isEmpty()) {
            val capped = supported.filter { maxOf(it.width, it.height) <= 1920 }.ifEmpty { supported }
            return capped.maxByOrNull { it.width.toLong() * it.height } ?: target
        }
        return hd.minWithOrNull(compareBy<Size> {
            kotlin.math.abs(it.width.toFloat() / it.height - targetRatio)
        }.thenBy {
            it.width.toLong() * it.height
        }) ?: target
    }

    private fun relativeRotationDegrees(): Int {
        val sensor = if (::chars.isInitialized) chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90 else 90
        val display = displayRot() * 90
        val sign = if (curFacing == 1) 1 else -1
        return ((sensor - display * sign) % 360 + 360) % 360
    }

    private val monitorImageListener = ImageReader.OnImageAvailableListener { reader ->
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return@OnImageAvailableListener
        val now = SystemClock.elapsedRealtime()
        val streaming = ::remote.isInitialized && remote.hasWifiClient()
        val profile = MonitorH264Encoder.PROFILES[monitorQualityLevel.coerceIn(0, MonitorH264Encoder.PROFILES.lastIndex)]
        val forMonitor = monNeeded()
        val minFrameInterval = if (streaming) (1_000L / profile.fps).coerceAtLeast(1L) else if (forMonitor) 55L else 66L
        val outputLongEdge = if (streaming) profile.maxLongEdge else if (forMonitor) 1280 else 320
        if (now < discardFramesUntilMs || !(forMonitor || trackingOn) || now - lastAnalysisFrameMs < minFrameInterval || !analysisBusy.compareAndSet(false, true)) {
            image.close(); return@OnImageAvailableListener
        }
        lastAnalysisFrameMs = now
        val epoch = previewTransformEpoch
        val rotation = analysisRotationDegrees
        val mirror = analysisMirror
        val aspect = analysisAspect
        val worker = frameH
        if (worker == null) { image.close(); analysisBusy.set(false); return@OnImageAvailableListener }
        worker.post {
            try {
                if (SystemClock.elapsedRealtime() < discardFramesUntilMs) return@post
                val frame = yuvImageToBitmap(image, rotation, mirror, aspect, outputLongEdge)
                if (epoch == previewTransformEpoch && SystemClock.elapsedRealtime() >= discardFramesUntilMs) {
                    if (forMonitor) {
                        latestCameraFrame = frame
                        latestCameraFrameEpoch = epoch
                        latestCameraFrameSequence++
                    }
                    if (trackingOn) runTracker(frame)
                }
            } catch (_: Throwable) {
            } finally { image.close(); analysisBusy.set(false) }
        }
    }

    /** Frame thread only. */
    private fun runTracker(frame: Bitmap) {
        val generation = trackGeneration
        val seed = trackSeed
        val result = if (seed != null && seed.generation == generation) {
            if (trackSeed === seed) trackSeed = null
            trackerSeededGeneration = generation
            bitmapTracker.process(frame, seed.u to seed.v)
        } else if (trackerSeededGeneration == generation) bitmapTracker.process(frame, null)
        else return
        trackResult = generation to result
    }

    /** Convert, orient, and center-crop YUV in one pass; avoid allocating rotated full-size bitmaps. */
    private fun yuvImageToBitmap(image: Image, rotationDegrees: Int, mirror: Boolean, targetAspect: Float, maxLongEdge: Int): Bitmap {
        val crop = image.cropRect
        val srcW = crop.width().coerceAtLeast(2); val srcH = crop.height().coerceAtLeast(2)
        val rotation = ((rotationDegrees % 360) + 360) % 360
        val rotatedW = if (rotation == 90 || rotation == 270) srcH else srcW
        val rotatedH = if (rotation == 90 || rotation == 270) srcW else srcH
        var outW = rotatedW; var outH = rotatedH; var cropX = 0; var cropY = 0
        if (targetAspect > 0f) {
            val rotatedAspect = rotatedW.toFloat() / rotatedH
            if (rotatedAspect > targetAspect) {
                outW = (rotatedH * targetAspect).roundToInt().coerceIn(2, rotatedW)
                cropX = (rotatedW - outW) / 2
            } else if (rotatedAspect < targetAspect) {
                outH = (rotatedW / targetAspect).roundToInt().coerceIn(2, rotatedH)
                cropY = (rotatedH - outH) / 2
            }
        }
        val outputScale = min(1f, maxLongEdge.toFloat() / max(outW, outH).coerceAtLeast(2))
        val roundedW = (outW * outputScale).roundToInt().coerceAtLeast(2)
        val roundedH = (outH * outputScale).roundToInt().coerceAtLeast(2)
        val dstW = if (roundedW % 2 == 0) roundedW else roundedW - 1
        val dstH = if (roundedH % 2 == 0) roundedH else roundedH - 1
        val yp = image.planes[0]; val up = image.planes[1]; val vp = image.planes[2]
        val yb = yp.buffer.duplicate(); val ub = up.buffer.duplicate(); val vb = vp.buffer.duplicate()
        val yBase = yb.position(); val uBase = ub.position(); val vBase = vb.position()
        val out = IntArray(dstW * dstH)
        var dst = 0
        for (y in 0 until dstH) {
            val sampleY = (((y + 0.5f) * outH) / dstH).toInt().coerceIn(0, outH - 1)
            val ry = cropY + sampleY
            for (x in 0 until dstW) {
                val sampleX = (((x + 0.5f) * outW) / dstW).toInt().coerceIn(0, outW - 1)
                val rx = cropX + if (mirror) outW - 1 - sampleX else sampleX
                val sx0: Int; val sy0: Int
                when (rotation) {
                    90 -> { sx0 = ry; sy0 = srcH - 1 - rx }
                    180 -> { sx0 = srcW - 1 - rx; sy0 = srcH - 1 - ry }
                    270 -> { sx0 = srcW - 1 - ry; sy0 = rx }
                    else -> { sx0 = rx; sy0 = ry }
                }
                val sx = crop.left + sx0
                val sy = crop.top + sy0
                val yy = (yb.get(yBase + sy * yp.rowStride + sx * yp.pixelStride).toInt() and 0xff) - 16
                val uvIndex = (sy shr 1) * up.rowStride + (sx shr 1) * up.pixelStride
                val u = (ub.get(uBase + uvIndex).toInt() and 0xff) - 128
                val v = (vb.get(vBase + (sy shr 1) * vp.rowStride + (sx shr 1) * vp.pixelStride).toInt() and 0xff) - 128
                val c = max(0, yy)
                val r = ((298 * c + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((298 * c - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((298 * c + 516 * u + 128) shr 8).coerceIn(0, 255)
                out[dst++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(out, dstW, dstH, Bitmap.Config.ARGB_8888)
    }

    private fun mirrorOn() = curFacing == 1 && mirrorPreview

    private fun configureTransform() {
        if (!::tv.isInitialized) return
        val vw = tv.width.toFloat(); val vh = tv.height.toFloat()
        if (vw == 0f || vh == 0f) return
        val rotation = relativeRotationDegrees()
        // TextureView's transform is in view coordinates, not raw camera-buffer
        // coordinates. Build it around the view's center and let TextureView keep
        // its normal sensor correction; the previous buffer-sized matrix placed
        // part of the preview outside the view on several devices.
        val viewRect = RectF(0f, 0f, vw, vh)
        val cx = viewRect.centerX(); val cy = viewRect.centerY()
        val m = Matrix()
        val iw: Float
        val ih: Float
        if (displayRot() == Surface.ROTATION_90 || displayRot() == Surface.ROTATION_270) {
            val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
            bufferRect.offset(cx - bufferRect.centerX(), cy - bufferRect.centerY())
            m.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = min(vh / previewSize.height, vw / previewSize.width)
            m.postScale(scale, scale, cx, cy)
            m.postRotate(90f * (displayRot() - 2), cx, cy)
            iw = previewSize.width * scale
            ih = previewSize.height * scale
        } else {
            val portraitAspect = previewSize.height.toFloat() / previewSize.width
            val frameW = min(vw, vh * portraitAspect)
            val frameH = frameW / portraitAspect
            val destination = RectF(cx - frameW / 2f, cy - frameH / 2f, cx + frameW / 2f, cy + frameH / 2f)
            m.setRectToRect(viewRect, destination, Matrix.ScaleToFit.FILL)
            if (displayRot() == Surface.ROTATION_180) m.postRotate(180f, cx, cy)
            iw = frameW
            ih = frameH
        }
        if (mirrorOn()) m.postScale(-1f, 1f, cx, cy)
        tv.setTransform(m)
        previewTransformEpoch++
        imgRect.set(cx - iw / 2f, cy - ih / 2f, cx + iw / 2f, cy + ih / 2f)
        // The landscape YUV output is already aligned to the displayed preview on
        // devices whose HAL applies the orientation to ImageReader buffers. A
        // second 180-degree turn leaves the aspect unchanged but inverts the scene.
        val landscapeDisplay = displayRot() == Surface.ROTATION_90 || displayRot() == Surface.ROTATION_270
        analysisRotationDegrees = if (landscapeDisplay && rotation == 180) 0 else rotation
        analysisMirror = mirrorOn()
        analysisAspect = iw / ih
        discardFramesUntilMs = SystemClock.elapsedRealtime() + 180L
        latestCameraFrame = null
        latestCameraFrameEpoch = -1L
        overlay.img.set(imgRect)
        overlay.monitorImg.set(imgRect)
        overlay.invalidate()
    }

    private fun startPreviewSession() {
        val d = device ?: return
        if (!::chars.isInitialized) return
        closeSession(); closeReaders()
        val st = tv.surfaceTexture ?: return
        val target = if (videoMode) videoSizes.getOrNull(videoIdx) ?: Size(1920, 1080)
                     else photoOpts.getOrNull(photoIdx)?.size ?: Size(4000, 3000)
        previewSize = choosePreview(target)
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val ps = Surface(st)
        previewSurface = ps
        tv.post { configureTransform(); applyAspect() }

        val outs = ArrayList<OutputConfiguration>()
        outs.add(OutputConfiguration(ps))
        val monitorSize = chooseMonitorSize(previewSize)
        monitorReader = ImageReader.newInstance(monitorSize.width, monitorSize.height, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener(monitorImageListener, bg)
        }
        outs.add(OutputConfiguration(monitorReader!!.surface))
        if (!videoMode) {
            val opt = photoOpts.getOrNull(photoIdx)
            if (opt != null && opt.maxRes) {
                val r = ImageReader.newInstance(opt.size.width, opt.size.height, ImageFormat.JPEG, 1)
                r.setOnImageAvailableListener(jpegListener, bg)
                maxReader = r
                val oc = OutputConfiguration(r.surface)
                if (Build.VERSION.SDK_INT >= 31) oc.addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                outs.add(oc)
            } else if (opt != null) {
                val r = ImageReader.newInstance(opt.size.width, opt.size.height, ImageFormat.JPEG, 4)
                r.setOnImageAvailableListener(jpegListener, bg)
                jpegReader = r
                outs.add(OutputConfiguration(r.surface))
                val rs = rawSize
                if (rawOn && rs != null) {
                    val rr = ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, 2)
                    rr.setOnImageAvailableListener({ x ->
                        val img = x.acquireNextImage()
                        if (img != null) { pendingRaw?.close(); pendingRaw = img; trySaveRaw() }
                    }, bg)
                    rawReader = rr
                    outs.add(OutputConfiguration(rr.surface))
                }
            }
        }
        createSession(d, outs)
    }

    private fun createSession(d: CameraDevice, outs: List<OutputConfiguration>) {
        try {
            val sc = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) { session = s; retried = false; awbSince = SystemClock.elapsedRealtime(); updateRepeating() }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        toast("Camera session failed for this combination")
                        if (!videoMode && !retried) {
                            retried = true
                            rawOn = false
                            runOnUiThread { rawSwitch.isChecked = false }
                            if (photoOpts.getOrNull(photoIdx)?.maxRes == true && photoOpts.size > 1) photoIdx = 1
                            startPreviewSession()
                        }
                    }
                })
            d.createCaptureSession(sc)
        } catch (e: Exception) { toast("Session error: ${e.message}") }
    }

    private val previewCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
            val now = SystemClock.elapsedRealtime()
            res.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
            res.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExpNs = it; havePreviewExposure = true }
            res.get(CaptureResult.SENSOR_FRAME_DURATION)?.let { lastFrameNs = it }
            if (Build.VERSION.SDK_INT >= 24) lastBoost = res.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
            lastTonemapMode = res.get(CaptureResult.TONEMAP_MODE)
            res.get(CaptureResult.LENS_APERTURE)?.let { lastAperture = it }
            val fd = res.get(CaptureResult.LENS_FOCUS_DISTANCE)
            if (fd != null) lastFocusDist = fd
            if (!manualWb && res.get(CaptureResult.CONTROL_AWB_MODE) == CameraMetadata.CONTROL_AWB_MODE_AUTO) {
                res.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { lastGains = it }
                res.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { lastTransform = it }
            }
            val fs = res.get(CaptureResult.STATISTICS_FACES)
            faceRects = if (fs == null) emptyList() else fs.filter { it.score >= 40 }.map { Rect(it.bounds) }

            // tap-to-focus: wait for the phone to finish focusing, then freeze the lens there
            val af = res.get(CaptureResult.CONTROL_AF_STATE)
            if (af != null) {
                val remotePassiveFocusReady = ::remote.isInitialized && remote.hasWifiClient() &&
                    af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED && now - scanStart > 700
                if (afScan && now - scanStart > 350 &&
                    (af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                        af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED || remotePassiveFocusReady)) {
                    afScan = false
                    val ok = af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED || remotePassiveFocusReady
                    ui.post { finishScan(fd, ok) }
                } else if (waitSettle) {
                    if (af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) {
                        if (settledSince == 0L) settledSince = now
                        if (now - settledSince > 800 && now - tapTime > 700) { waitSettle = false; ui.post { finishScan(fd, true) } }
                    } else settledSince = 0L
                }
            }

            // light meter: the phone's exposure engine has been pointed at the chosen spot
            if (meterPhase == 1) {
                val ae = res.get(CaptureResult.CONTROL_AE_STATE)
                val i = res.get(CaptureResult.SENSOR_SENSITIVITY)
                val t = res.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                val settled = ae == CaptureResult.CONTROL_AE_STATE_CONVERGED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED
                if (settled && now - meterStart > 800) meterConv++ else if (!settled) meterConv = 0
                if (i != null && t != null && (meterConv >= 4 || now - meterStart > 3500)) {
                    meterPhase = 2
                    ui.post { finishMeter(i, t) }
                }
            }
        }
    }

    private fun updateRepeating() {
        if (sonyFeedMode) return
        val s = session ?: return
        val d = device ?: return
        val ps = previewSurface ?: return
        try {
            val b = d.createCaptureRequest(if (videoMode) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps)
            monitorReader?.surface?.let { b.addTarget(it) }
            if (recording) recorderSurface?.let { b.addTarget(it) }
            applySettings(b, videoMode)
            if (faceAf && faceMode > 0) b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode)
            s.setRepeatingRequest(b.build(), previewCb, bg)
        } catch (e: Exception) { /* session is closing */ }
    }

    // =====================================================================
    // The core: manual controls + processing removal
    // =====================================================================
    private fun applySettings(b: CaptureRequest.Builder, video: Boolean) {
        val monitorStream = ::remote.isInitialized && remote.hasWifiClient() && !recording
        val captureFps = if (monitorStream) {
            MonitorH264Encoder.PROFILES[monitorQualityLevel.coerceIn(0, MonitorH264Encoder.PROFILES.lastIndex)].fps
        } else fps
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_EFFECT_MODE, CameraMetadata.CONTROL_EFFECT_MODE_OFF)

        // exposure: 0 = phone AE, 1 = cine (locked shutter, smart ISO), 2 = manual (EV trims it)
        val canManual = hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val em = effMode()
        if (meterPhase == 1) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            val mr = meterRegion
            if (maxAeRegions > 0 && mr != null) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(toMetering(mr)))
        } else if (em != 0 && canManual) {
            val iso: Int
            val ns: Long
            if (em == 2) { val mm = effectiveManual(); iso = mm.first; ns = mm.second } else { iso = cineIso; ns = cineShutNs }
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ns)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(ns, (1e9 / captureFps).toLong()))
        } else {
            val boost = lowBoost && hasLowBoost
            b.set(CaptureRequest.CONTROL_AE_MODE, if (boost) 6 else CameraMetadata.CONTROL_AE_MODE_ON)
            val step = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
            val range = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            if (aeCompOk && step > 0f && range != null) b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (ev() / step).roundToInt().coerceIn(range.lower, range.upper))
        }

        if (video || monitorStream) {
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            val r = ranges?.firstOrNull { it.lower == captureFps && it.upper == captureFps }
                ?: ranges?.filter { it.upper == captureFps }?.maxByOrNull { it.lower }
                ?: ranges?.filter { it.lower <= captureFps && it.upper >= captureFps }?.minByOrNull { it.upper - it.lower }
                ?: ranges?.filter { it.upper <= captureFps }?.maxByOrNull { it.upper }
            if (r != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r)
        }

        // focus
        if (manualFocus && minFocus() > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, minFocus() * focusP / 1000f)
        } else {
            val wantAf = if (afScan) CameraMetadata.CONTROL_AF_MODE_AUTO
                else if (video) CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            if (avail(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, wantAf)) b.set(CaptureRequest.CONTROL_AF_MODE, wantAf)
            val reg = afRegion
            if (reg != null && maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(reg))
        }

        // white balance: manual Kelvin, or the measured gains held steady while flat colour is on
        val k = satK()
        val flatOn = flatActive()
        val base = lastTransform
        val g = when { manualWb -> gainsFor(kelvinFromP(kelvinP)); flatOn && wbAutoHold -> wbBase; else -> null }
        if (g != null && base != null) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, g)
            b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, if (flatOn) flatTransform(base, k) else base)
        } else b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)

        // Processing removal: Flat, Log and extended 8/10-bit profiles avoid vendor sharpening.
        val hdrVideoActive = profile == 3 && videoMode
        val logProfile = profile in 1..2 || profile == 4
        val edgeSel = if (logProfile || hdrVideoActive) 0 else edgeLvl
        val edge = intArrayOf(CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST, CameraMetadata.EDGE_MODE_HIGH_QUALITY)[edgeSel]
        if (avail(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, edge)) b.set(CaptureRequest.EDGE_MODE, edge)
        if ((logProfile || hdrVideoActive) && avail(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF))
            b.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF)
        var nrL = nrLvl
        if (expMode == 1 && cineIso > isoRange().lower * 12 && nrL == 0) nrL = 1   // light temporal NR only when really dark
        val nr = intArrayOf(CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, CameraMetadata.NOISE_REDUCTION_MODE_FAST)[nrL]
        if (avail(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, nr)) b.set(CaptureRequest.NOISE_REDUCTION_MODE, nr)

        // Built-in looks use Camera2's hardware tone mapper, like FilTarPro 1.3.
        // This grades the full-resolution preview/video path without per-pixel CPU work.
        val curveAvailable = avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
        val gammaAvailable = avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE)
        val hasBuiltInLook = !hdrVideoActive && lutIdx in 1..Looks.list.size
        if (hasBuiltInLook && curveAvailable) {
            val curves = cameraLookCurves()
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            b.set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(curves[0], curves[1], curves[2]))
        } else if (hasBuiltInLook && gammaAvailable) {
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE)
            b.set(CaptureRequest.TONEMAP_GAMMA, 1.12f)
        } else if (logProfile && curveAvailable) {
            val curveStrength = when (profile) { 1 -> 6f; 4 -> 48f; else -> 24f }
            val c = logCurve(curveStrength)
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            b.set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(c, c, c))
        } else if (logProfile && gammaAvailable) {
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE)
            b.set(CaptureRequest.TONEMAP_GAMMA, when (profile) { 1 -> 1.6f; 4 -> 1.2f; else -> 1.3f })
        }

        // stabilisation
        if (avail(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON))
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (ois) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        if (video && avail(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON))
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                if (eis) CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)

        // zoom
        if (Build.VERSION.SDK_INT >= 30 && zoomMax > zoomMin) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
    }

    private fun satK(): Float {
        val profileSat = if (profile in 1..2 || profile == 4) satOpts[satIdx] else 1f
        val lookSat = if (lutIdx in 1..Looks.list.size) Looks.list[lutIdx - 1].sat else 1f
        return profileSat * lookSat
    }
    private fun flatActive() = ::chars.isInitialized && kotlin.math.abs(satK() - 1f) > 0.01f &&
        hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)

    private var ftSrc: ColorSpaceTransform? = null
    private var ftK = 1f
    private var ftOut: ColorSpaceTransform? = null

    /** Scales the colour matrix toward luma so colour comes out at k x its normal saturation (k=1 unchanged). */
    private fun flatTransform(t: ColorSpaceTransform, k: Float): ColorSpaceTransform {
        if (ftSrc === t && ftK == k) ftOut?.let { return it }
        val m = Array(3) { r -> DoubleArray(3) { c -> t.getElement(c, r).toDouble() } }
        val lum = doubleArrayOf(0.2126, 0.7152, 0.0722)
        val out = Array(9) { i ->
            val r = i / 3; val c = i % 3
            var sum = 0.0
            for (j in 0..2) sum += ((if (r == j) k.toDouble() else 0.0) + (1.0 - k) * lum[j]) * m[j][c]
            Rational((sum * 10000).roundToInt(), 10000)
        }
        val res = ColorSpaceTransform(out)
        ftSrc = t; ftK = k; ftOut = res
        return res
    }

    /** y = ln(1 + k x) / ln(1 + k): lifts shadows and compresses highlights so more range fits the file. */
    private fun logCurve(k: Float): FloatArray {
        val n = (chars.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 33).coerceIn(2, 33)
        val a = FloatArray(n * 2)
        for (i in 0 until n) {
            val x = i / (n - 1f)
            a[2 * i] = x
            a[2 * i + 1] = ln(1f + k * x) / ln(1f + k)
        }
        return a
    }

    // =====================================================================
    // Value mapping helpers
    // =====================================================================
    private fun hasCap(c: Int) = ::chars.isInitialized && chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(c) == true
    private fun avail(key: CameraCharacteristics.Key<IntArray>, v: Int) = ::chars.isInitialized && chars.get(key)?.contains(v) == true
    private fun minFocus() = if (::chars.isInitialized) chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f else 0f
    private fun ev() = (evP - 500) / 500f * 3f

    private fun isoRange(): Range<Int> =
        (if (::chars.isInitialized) chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) else null) ?: Range(100, 3200)

    private fun expRange(): Range<Long> =
        (if (::chars.isInitialized) chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) else null) ?: Range(100_000L, 1_000_000_000L)

    private fun isoVal(): Int {
        val r = isoRange()
        return (r.lower * (r.upper.toDouble() / r.lower).pow(isoP / 1000.0)).roundToInt()
    }

    private fun shutterHi(): Double = min(expRange().upper.toDouble(), if (videoMode) 1e9 / fps else 1e9)

    private fun shutterNs(): Long {
        val lo = expRange().lower.toDouble()
        val hi = max(lo * 1.01, shutterHi())
        return (lo * (hi / lo).pow(shutP / 1000.0)).toLong()
    }

    private fun pFromIso(iso: Int): Int {
        val r = isoRange()
        return (1000.0 * ln(iso.toDouble().coerceIn(r.lower.toDouble(), r.upper.toDouble()) / r.lower) / ln(r.upper.toDouble() / r.lower)).roundToInt().coerceIn(0, 1000)
    }

    private fun pFromShutter(ns: Long): Int {
        val lo = expRange().lower.toDouble()
        val hi = max(lo * 1.01, shutterHi())
        return (1000.0 * ln(ns.toDouble().coerceIn(lo, hi) / lo) / ln(hi / lo)).roundToInt().coerceIn(0, 1000)
    }

    private fun shutterText(ns: Long) = if (ns >= 500_000_000L) "%.1fs".format(ns / 1e9) else "1/${(1e9 / max(ns, 1L)).roundToInt()}"
    private fun shutterAngle(ns: Long) = "${(ns / 1e9 * fps * 360).roundToInt()}°"

    private fun kelvinFromP(p: Int) = 2000f + 8f * p

    private fun kelvinToRgb(k: Float): FloatArray {
        val t = k / 100f
        val r = if (t <= 66f) 255f else 329.698727446f * (t - 60f).pow(-0.1332047592f)
        val g = if (t <= 66f) 99.4708025861f * ln(t) - 161.1195681661f else 288.1221695283f * (t - 60f).pow(-0.0755148492f)
        val b = if (t >= 66f) 255f else if (t <= 19f) 1f else 138.5177312231f * ln(t - 10f) - 305.0447927307f
        return floatArrayOf(r.coerceIn(1f, 255f) / 255f, g.coerceIn(1f, 255f) / 255f, b.coerceIn(1f, 255f) / 255f)
    }

    /** Relative neutralising gains for a colour temperature, applied on top of the auto-WB gains captured when manual WB was switched on. */
    private fun gainsFor(k: Float): RggbChannelVector? {
        val base = wbBase ?: return null
        fun n(x: Float): FloatArray { val c = kelvinToRgb(x); return floatArrayOf(c[1] / c[0], c[1] / c[2]) }
        val a = n(k); val ref = n(kelvinFromP(437))
        return RggbChannelVector(base.red * a[0] / ref[0], base.greenEven, base.greenOdd, base.blue * a[1] / ref[1])
    }

    /** EV only works through the phone's AE when it supports compensation; otherwise cine auto-ISO provides it. */
    private fun effMode(): Int =
        if (expMode == 0 && !aeCompOk && abs(ev()) > 0.05f && hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) 1 else expMode

    /** Manual ISO / shutter with the EV slider applied as a trim (ISO first, then shutter when ISO runs out). */
    private fun effectiveManual(): Pair<Int, Long> {
        val r = isoRange(); val e = expRange()
        var iso = isoVal().toDouble()
        var ns = shutterNs().toDouble()
        if (abs(ev()) > 0.01f) {
            iso *= 2.0.pow(ev().toDouble())
            if (iso > r.upper) { ns = min(ns * iso / r.upper, shutterHi()); iso = r.upper.toDouble() }
            else if (iso < r.lower) { ns = max(ns * iso / r.lower, e.lower.toDouble()); iso = r.lower.toDouble() }
        }
        return Pair(iso.roundToInt().coerceIn(r.lower, r.upper), ns.toLong().coerceIn(e.lower, e.upper))
    }

    private fun pFromDist(d: Float): Int {
        val mf = minFocus()
        return if (mf <= 0f) 0 else (d / mf * 1000f).roundToInt().coerceIn(0, 1000)
    }

    // =====================================================================
    // Geometry: view <-> sensor
    // =====================================================================
    /** Clockwise rotation (0/90/180/270) that turns the sensor picture upright for the current display rotation. */
    private fun orient(): Int {
        val deg = when (displayRot()) {
            Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
        }
        return ((chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90) - deg + 360) % 360
    }

    /** Rotation to record in photos and videos. Front cameras turn the opposite way to back cameras. */
    private fun mediaRotation(): Int {
        if (curFacing != 1) return orient()
        val deg = when (displayRot()) {
            Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
        }
        return ((chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270) + deg) % 360
    }

    /** The part of the sensor that is visible in the preview, in sensor coordinates (accounts for crop and zoom). */
    private fun visibleRect(): RectF {
        val a = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)
        val target = previewSize.width.toFloat() / previewSize.height
        val arr = a.width().toFloat() / a.height()
        var vw: Float
        var vh: Float
        if (arr > target) { vh = a.height().toFloat(); vw = vh * target } else { vw = a.width().toFloat(); vh = vw / target }
        vw /= zoom; vh /= zoom
        val cx = a.exactCenterX(); val cy = a.exactCenterY()
        return RectF(cx - vw / 2, cy - vh / 2, cx + vw / 2, cy + vh / 2)
    }

    private fun viewToSensor(x: Float, y: Float): PointF {
        var u = ((x - imgRect.left) / imgRect.width()).coerceIn(0f, 1f)
        val v = ((y - imgRect.top) / imgRect.height()).coerceIn(0f, 1f)
        if (mirrorOn()) u = 1f - u
        val bu: Float
        val bv: Float
        when (orient()) {
            90 -> { bu = v; bv = 1f - u }
            180 -> { bu = 1f - u; bv = 1f - v }
            270 -> { bu = 1f - v; bv = u }
            else -> { bu = u; bv = v }
        }
        val vis = visibleRect()
        return PointF(vis.left + bu * vis.width(), vis.top + bv * vis.height())
    }

    private fun sensorToView(sx: Float, sy: Float): PointF {
        val vis = visibleRect()
        val bu = (sx - vis.left) / vis.width()
        val bv = (sy - vis.top) / vis.height()
        var u: Float
        val v: Float
        when (orient()) {
            90 -> { u = 1f - bv; v = bu }
            180 -> { u = 1f - bu; v = 1f - bv }
            270 -> { u = bv; v = 1f - bu }
            else -> { u = bu; v = bv }
        }
        if (mirrorOn()) u = 1f - u
        return PointF(imgRect.left + u * imgRect.width(), imgRect.top + v * imgRect.height())
    }

    private fun sensorRectToView(r: Rect): RectF {
        val a = sensorToView(r.left.toFloat(), r.top.toFloat())
        val b = sensorToView(r.right.toFloat(), r.bottom.toFloat())
        return RectF(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }

    private fun toMetering(r: Rect): MeteringRectangle {
        val a = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)
        val l = r.left.coerceIn(a.left, a.right - 2)
        val t = r.top.coerceIn(a.top, a.bottom - 2)
        val w = r.width().coerceIn(2, a.right - l)
        val h = r.height().coerceIn(2, a.bottom - t)
        return MeteringRectangle(l, t, w, h, MeteringRectangle.METERING_WEIGHT_MAX)
    }

    // =====================================================================
    // Smart AF: face detection, face lock, tap-to-focus lock, light meter, histogram, cine auto-ISO
    // =====================================================================
    private val tick = object : Runnable {
        override fun run() {
            try { doTick() } catch (_: Throwable) {}
            ui.postDelayed(this, 140)
        }
    }

    private fun doTick() {
        tickN++
        if (recording || (sonyFeedMode && sonyBusyRecording)) {
            val s = (SystemClock.elapsedRealtime() - recStartMs) / 1000
            timerTv.text = "● %02d:%02d".format(s / 60, s % 60)
            if (recording || sonyPhone != null) updateVu() else vu.level = 0f
        } else { timerTv.text = ""; vu.level = 0f }
        if (sonyPhone != null) {
            if (ExternalCameraFeed.sonyController?.connected != true) stopSonyPhoneRecording("The camera disconnected")
            else if (tickN % 35 == 0 && phoneSpaceLeft() < 200L * 1024 * 1024) stopSonyPhoneRecording("Storage is nearly full")
        }
        if (tickN % 2 == 0) updatePills()
        if (tickN % 7 == 0) updateSpaceChip()
        if (sonyFeedMode) {
            sonyLiveTick()
            if (tickN % 14 == 1) updateAudioChip()
            remoteTick(SystemClock.elapsedRealtime())
            return
        }
        if (tickN % 14 == 1) updateAudioChip()
        val now = SystemClock.elapsedRealtime()
        val focusSearchTimeoutMs = if (::remote.isInitialized && remote.hasWifiClient()) 5_000L else 3_000L
        if (afScan && now - scanStart > focusSearchTimeoutMs) {
            afScan = false
            if (pendingMarkPoint != null) {
                pendingMarkPoint = null; pointRect = null
                toast("Could not focus there, so no mark was saved")
            }
            updateRepeating()
        }
        if (waitSettle && now - tapTime > 4500) { waitSettle = false; finishScan(lastFocusDist, pendingMarkPoint == null) }
        val vw = tv.width; val vh = tv.height
        if (!tv.isAvailable || vw == 0 || vh == 0 || device == null || !::chars.isInitialized) return
        if (imgRect.width() <= 0f) configureTransform()
        // flat colour: once auto white balance has settled, freeze it so the grade stays consistent
        if (flatActive()) {
            if (!manualWb && !wbAutoHold && lastGains != null && lastTransform != null && now - awbSince > 1200) {
                wbBase = lastGains; wbAutoHold = true; updateRepeating()
            }
        } else if (wbAutoHold) { wbAutoHold = false; awbSince = now }
        remoteTick(now)
        if (padCursorT != 0L && now - padCursorT > 4000) { overlay.cursor = null; padCursorT = 0L }
        grabGray(vw, vh)
        val stats = lumaStats(vw, vh)
        if (showHist) hist.update(stats.bins, stats.clip, stats.crush)
        val em = effMode()
        if (em == 1 && prevEff != 1) { autoE = lastIso.toDouble() * lastExpNs; wide = false; cineIso = lastIso; cineShutNs = lastExpNs }
        prevEff = em
        if (em == 1 && tickN % 2 == 0 && stats.valid && meterPhase == 0) cineStep(stats.mean, stats.clip)
        trackAndFocus(vw, vh)
        updateAfChip()
    }

    private class Stats(val bins: IntArray, val mean: Float, val clip: Float, val crush: Float, val valid: Boolean)

    private fun grabGray(vw: Int, vh: Int) {
        val w = 160
        val h = (160f * vh / vw).roundToInt().coerceAtLeast(40)
        if (gbmp == null || gw != w || gh != h) {
            gbmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            gpx = IntArray(w * h); gray = IntArray(w * h); gw = w; gh = h
        }
        tv.getBitmap(gbmp!!)
        gbmp!!.getPixels(gpx, 0, w, 0, 0, w, h)
        for (i in gpx.indices) {
            val p = gpx[i]
            gray[i] = (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
        }
    }

    private fun lumaStats(vw: Int, vh: Int): Stats {
        val bins = IntArray(48)
        val x0 = (imgRect.left / vw * gw).toInt().coerceIn(0, gw - 1)
        val x1 = (imgRect.right / vw * gw).toInt().coerceIn(x0 + 1, gw)
        val y0 = (imgRect.top / vh * gh).toInt().coerceIn(0, gh - 1)
        val y1 = (imgRect.bottom / vh * gh).toInt().coerceIn(y0 + 1, gh)
        var sum = 0L; var n = 0; var clip = 0; var crush = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val g = gray[y * gw + x]
            bins[g * 48 / 256]++
            sum += g; n++
            if (g >= 250) clip++
            if (g <= 6) crush++
        }
        val nn = max(n, 1)
        val mean = sum / (nn * 255f)
        return Stats(bins, mean, clip.toFloat() / nn, crush.toFloat() / nn, mean > 0.004f || clip > 0)
    }

    /**
     * Cine auto-ISO: shutter stays at 180 degrees (like a cinema camera) and ISO follows the scene smoothly.
     * When ISO would climb high, the shutter opens to 360 degrees first, which halves the ISO needed and
     * keeps the image clean. Exposure aims slightly bright (expose-to-the-right) because the flat/log curve
     * pulls highlights back down, and this puts the shadows well above the noise floor.
     */
    private fun cineStep(mean: Float, clip: Float) {
        val r = isoRange()
        val e = expRange()
        if (autoE <= 0.0) autoE = lastIso.toDouble() * lastExpNs
        val target = (0.44 * 2.0.pow(ev() * 0.6)).coerceIn(0.10, 0.88)
        var err = ln(target / max(mean.toDouble(), 0.03)) / ln(2.0)
        if (clip > 0.02f) err = min(err, -0.25)
        var step = (0.4 * err).coerceIn(-0.3, 0.3)
        if (abs(err) < 0.06) step = 0.0
        autoE *= 2.0.pow(step * 1.5)
        val frameNs = 1e9 / fps
        var t = 0.5 * frameNs
        if (!wide && autoE / t > r.lower * 8.0) wide = true
        if (wide && autoE / (0.5 * frameNs) < r.lower * 4.0) wide = false
        if (wide) t = min(frameNs, e.upper.toDouble())
        var iso = autoE / t
        if (iso > r.upper) { iso = r.upper.toDouble(); autoE = iso * t }
        if (iso < r.lower) { iso = r.lower.toDouble(); t = (autoE / iso).coerceIn(e.lower.toDouble(), t); autoE = iso * t }
        val ni = iso.roundToInt()
        val nt = t.toLong()
        if (abs(ni - cineIso) > cineIso * 0.03 || abs(nt - cineShutNs) > cineShutNs * 0.03) {
            cineIso = ni; cineShutNs = nt
            updateRepeating()
        }
    }

    // ---- tapping ------------------------------------------------------------------
    private fun handleTap(x: Float, y: Float) {
        if (sonyFeedMode) {
            if (modalOpen()) return
            val point = sonyImagePoint(x, y) ?: return
            if (meterArmed) { sonyMeterAt(point.first, point.second, x, y); return }
            overlay.ripple(x, y)
            // after manual focus, a tap goes straight back to autofocus
            if (sonyFocusMode() == SonyA6400UsbController.FOCUS_MANUAL) toast("Switching the camera back to autofocus")
            val tracking = sonyTracking
            val method = SonyTracking.method(this)
            SonyTracking.onLost = { toast("App follow lost the subject. Tap it again.") }
            sendSonyCommand(if (tracking) "Tracking Sony subject…" else "Sony autofocus…") { camera ->
                if (tracking) toast(SonyTracking.start(camera, method, point.first, point.second))
                else camera.autofocusAt(point.first, point.second)
            }
            return
        }
        if (modalOpen() || !imgRect.contains(x, y) || gw == 0) return
        overlay.ripple(x, y)
        val hit = faceViewRects.indexOfFirst { r ->
            val e = RectF(r); e.inset(-r.width() * 0.2f, -r.height() * 0.2f); e.contains(x, y)
        }
        if (meterArmed) { startMeter(x, y, hit); return }
        if (lockFocus) { toast("Focus is locked. Unlock it in the FOCUS strip."); return }
        val mi = nearestMark(x, y)
        if (mi >= 0) { rackTo(marks[mi]); return }
        rackAnim?.cancel()
        clearFocusTarget()
        if (hit >= 0 && faceAf) {
            // follow this face with real face detection, with picture tracking as the backup
            val face = faceViewRects[hit]
            manualFocus = false
            afMode = 1
            lockCenter = PointF(face.centerX(), face.centerY())
            startTracking(face.centerX(), face.centerY())
        } else {
            // focus on what was tapped and follow it; the lens stays in auto focus and no mark is made
            if (!canAutoFocus()) { toast("This lens has fixed focus"); return }
            afMode = 2
            tappedSensor = viewToSensor(x, y)
            pointRect = spotRect(x, y)
            startTracking(x, y)
            focusAt(regionAround(tappedSensor!!, 1f))
        }
        refreshStrip(true); updatePills()
        updateRepeating()
    }

    /** Two-second hold: focus on this exact spot, hold the lens there and save it as A, B or C. */
    private fun markSpot(x: Float, y: Float) {
        if (modalOpen() || meterArmed || !imgRect.contains(x, y)) return
        if (lockFocus) { toast("Focus is locked. Unlock it in the FOCUS strip."); return }
        if (minFocus() <= 0f || !canAutoFocus()) { toast("This lens has fixed focus"); return }
        rackAnim?.cancel()
        clearFocusTarget()
        overlay.ripple(x, y)
        val point = viewToSensor(x, y)
        pendingMarkPoint = point
        pointRect = spotRect(x, y)
        if (recording) toast("Marking while recording: the phone's own focus moves to this spot now")
        focusAt(regionAround(point, 0.8f))
    }

    private fun canAutoFocus() = avail(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, CameraMetadata.CONTROL_AF_MODE_AUTO)

    private fun spotRect(x: Float, y: Float, scale: Float = 1f): RectF {
        val half = 0.075f * imgRect.height() * scale
        return RectF(x - half, y - half, x + half, y + half)
    }

    private fun regionAround(p: PointF, scale: Float): Rect {
        val half = 0.075f * visibleRect().height() * scale
        return Rect((p.x - half).toInt(), (p.y - half).toInt(), (p.x + half).toInt(), (p.y + half).toInt())
    }

    private fun startTracking(x: Float, y: Float) {
        if (imgRect.width() <= 0f || imgRect.height() <= 0f) return
        val u = ((x - imgRect.left) / imgRect.width()).coerceIn(0f, 1f)
        val v = ((y - imgRect.top) / imgRect.height()).coerceIn(0f, 1f)
        trackResult = null
        trackLostSince = 0L
        trackRotation = displayRot()
        val generation = trackGeneration + 1
        trackSeed = TrackSeed(u, v, generation)
        trackGeneration = generation
        trackingOn = true
    }

    /** Stops following or marking anything. Leaves the manual/auto choice to the caller. */
    private fun clearFocusTarget() {
        trackingOn = false; trackGeneration++; trackSeed = null; trackResult = null; trackLostSince = 0L
        afMode = 0; lockCenter = null; lockRect = null; lastLockRegion = null; pointRect = null
        primaryCenter = null; lostTicks = 0
        afScan = false; waitSettle = false; pendingMarkPoint = null
        afRegion = null; appliedRegion = null
        if (::overlay.isInitialized) { overlay.target = null; overlay.targetState = 0 }
    }

    private fun focusAt(region: Rect) {
        if (!avail(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, CameraMetadata.CONTROL_AF_MODE_AUTO)) { toast("This lens has fixed focus"); return }
        if (maxAfRegions <= 0) toast("This phone ignores tap regions, so it will focus on the centre")
        appliedRegion = region
        afRegion = toMetering(region)
        manualFocus = false
        tapTime = SystemClock.elapsedRealtime()
        if (recording) { afScan = false; waitSettle = true; settledSince = 0L }
        else { afScan = true; waitSettle = false; scanStart = tapTime }
        updateRepeating()
        if (afScan) sendAfTrigger()
    }

    private fun sendAfTrigger() {
        val s = session ?: return
        val d = device ?: return
        val ps = previewSurface ?: return
        try {
            fun request(trigger: Int): CaptureRequest = d.createCaptureRequest(
                if (videoMode) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            ).apply {
                addTarget(ps)
                if (recording) recorderSurface?.let { addTarget(it) }
                applySettings(this, videoMode)
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                if (maxAfRegions > 0) afRegion?.let { set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)) }
                set(CaptureRequest.CONTROL_AF_TRIGGER, trigger)
            }.build()

            val cancelRequest = request(CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            val startRequest = request(CameraMetadata.CONTROL_AF_TRIGGER_START)
            fun startScan() {
                if (!afScan || session !== s || device !== d) return
                scanStart = SystemClock.elapsedRealtime()
                try { s.capture(startRequest, previewCb, bg) } catch (_: Exception) {}
            }
            s.capture(cancelRequest, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) = startScan()

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: android.hardware.camera2.CaptureFailure
                ) = startScan()
            }, bg)
        } catch (_: Exception) {
            // Some camera implementations reject AF_TRIGGER_CANCEL. Still send a fresh START.
            try {
                val b = d.createCaptureRequest(if (videoMode) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                b.addTarget(ps)
                if (recording) recorderSurface?.let { b.addTarget(it) }
                applySettings(b, videoMode)
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                if (maxAfRegions > 0) afRegion?.let { b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(it)) }
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                scanStart = SystemClock.elapsedRealtime()
                s.capture(b.build(), previewCb, bg)
            } catch (_: Exception) {}
        }
    }

    /**
     * Called when the first focus search on a spot ends. After a tap the camera simply carries on in continuous
     * auto focus. After a 2-second hold the lens is held there and the spot is saved as a mark.
     */
    private fun finishScan(dist: Float?, ok: Boolean) {
        afScan = false; waitSettle = false
        val spot = pendingMarkPoint
        pendingMarkPoint = null
        if (spot != null) {
            pointRect = null
            if (dist != null && minFocus() > 0f && !lockFocus) {
                focusP = pFromDist(dist)
                manualFocus = true
                afRegion = null; appliedRegion = null
                val slot = storeSpotMark(focusP, spot)
                toast("Mark ${"ABC"[slot]} saved" + if (ok) "" else ", but focus did not lock. Check it, or hold again.")
            } else toast("This phone did not report a focus distance, so no mark was saved")
        }
        updateRepeating()
        refreshStrip(true)
        updatePills()
    }

    private fun releaseLock() {
        if (sonyFeedMode) {
            if (sonyTracking) {
                sonyTracking = false
                afChip.text = "TOUCH AF"
                sendSonyCommand("") { SonyTracking.stop(it) }
                refreshStrip(true)
            }
            return
        }
        rackAnim?.cancel()
        clearFocusTarget()
        manualFocus = false; lockFocus = false; manualRowOpen = false
        refreshStrip(true); stylePills()
        updateRepeating()
        toast("Auto focus")
    }

    // ---- external card, noise reader, and the Sony live-view meter ------------------------------
    private var videoOutputOnCard = false
    private var sonyPhoneOnCard = false
    private var pendingCard: ExternalCard.Card? = null
    private var offeredCard = ""
    private var cardReceiver: android.content.BroadcastReceiver? = null
    private lateinit var meterApplyChip: TextView
    private lateinit var meterLockChip: TextView
    private val analysisWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var sonyMeterPlan: ExposureMath.Plan? = null
    private var sonyMeterPlanLow: ExposureMath.Plan? = null
    private var sonyMeterExp: SonyExp? = null

    /** 0 = phone storage, 1 = external card. Used for phone camera videos and Sony proxy videos. */
    private fun videoToCard() = prefs.getInt("videoTarget", 0) == 1
    private fun phoneSideName() = if (videoToCard()) "EXT CARD" else "PHONE"

    /** Creates the video file where the user chose. If the card is chosen but not ready, the phone is used. */
    private fun openVideoOutput(name: String): Pair<Uri, ParcelFileDescriptor> {
        videoOutputOnCard = false
        if (videoToCard()) {
            val card = ExternalCard.find(this)
            val folder = card?.let { ExternalCard.folderFor(this, it) }
            if (card != null && folder != null) {
                val uri = ExternalCard.create(this, folder, name, "video/mp4")
                val file = try { contentResolver.openFileDescriptor(uri, "rw") } catch (_: Exception) { null }
                if (file == null) { ExternalCard.delete(this, uri); throw java.io.IOException("The card would not open the file") }
                val free = ExternalCard.freeBytes(file.fileDescriptor)
                if (free != null && free < 500L * 1024 * 1024) {
                    try { file.close() } catch (_: Exception) {}
                    ExternalCard.delete(this, uri)
                    throw java.io.IOException("The card has less than 500 MB free")
                }
                videoOutputOnCard = true
                return uri to file
            }
            toast("External card not ready. Saving to the phone instead.")
        }
        val uri = createMedia(name, "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES + "/FilTarPro")
        return uri to contentResolver.openFileDescriptor(uri, "w")!!
    }

    private fun deleteMedia(uri: Uri) {
        try { if (ExternalCard.isCardFile(this, uri)) ExternalCard.delete(this, uri) else contentResolver.delete(uri, null, null) } catch (_: Exception) {}
    }

    private fun registerCardWatcher() {
        if (cardReceiver != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i?.action == Intent.ACTION_MEDIA_MOUNTED) ui.postDelayed({ offerCard() }, 1500)
                else offeredCard = ""
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED); addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED); addAction(Intent.ACTION_MEDIA_EJECT); addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        try { registerReceiver(receiver, filter); cardReceiver = receiver } catch (_: Exception) {}
        ui.postDelayed({ offerCard() }, 2000)
    }

    private fun unregisterCardWatcher() {
        cardReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        cardReceiver = null
    }

    /** Asks once per plugged-in card whether to save videos on it. */
    private fun offerCard() {
        if (isFinishing || isDestroyed || recording || sonyBusyRecording) return
        val card = ExternalCard.find(this) ?: return
        if (offeredCard == card.uuid) return
        offeredCard = card.uuid
        if (videoToCard() && ExternalCard.folderFor(this, card) != null) return
        AlertDialog.Builder(this).setTitle("External card found")
            .setMessage("${card.name} is connected. Save videos on it instead of the phone?")
            .setPositiveButton("Use the card") { _, _ -> chooseCard(card) }
            .setNegativeButton("Not now", null).show()
    }

    private fun chooseCard(card: ExternalCard.Card) {
        if (ExternalCard.folderFor(this, card) != null) {
            prefs.edit().putInt("videoTarget", 1).apply()
            toast("Videos will be saved on ${card.name}")
            refreshInfo()
            return
        }
        pendingCard = card
        AlertDialog.Builder(this).setTitle("Choose a folder on the card")
            .setMessage("Android needs you to pick the folder once. On the next screen open or create a folder on ${card.name} (for example FilTarPro), then tap \"Use this folder\" and Allow.")
            .setPositiveButton("Continue") { _, _ ->
                try { startActivityForResult(ExternalCard.pickerIntent(card), 78) } catch (_: Exception) { toast("This phone has no file picker for the card") }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun cardFolderChosen(res: Int, data: Intent?) {
        val card = pendingCard ?: return
        pendingCard = null
        val tree = data?.data
        if (res != RESULT_OK || tree == null) { toast("No folder chosen. Videos stay on the phone."); return }
        if (ExternalCard.remember(this, card, tree)) {
            prefs.edit().putInt("videoTarget", 1).apply()
            toast("Videos will be saved on ${card.name}")
            refreshInfo()
        } else toast("Android would not allow that folder. Pick a folder inside the card, not the card itself.")
    }

    // ---- grabbing pictures to measure -----------------------------------------------------
    private class Grab(val luma: IntArray, val w: Int, val h: Int)

    private fun lumaOf(bitmap: Bitmap): Grab? {
        if (bitmap.isRecycled) return null
        val w = bitmap.width; val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            px[i] = (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
        }
        return Grab(px, w, h)
    }

    /** Two pictures a moment apart, so grain can be told apart from the scene. The second may be null. */
    private fun grabPair(done: (Grab, Grab?) -> Unit) {
        val first: Grab?
        var again: () -> Grab?
        if (sonyFeedMode) {
            first = latestSonyFrame?.let { lumaOf(it) }
            again = { latestSonyFrame?.let { lumaOf(it) } }
        } else {
            if (!tv.isAvailable || tv.width == 0 || tv.height == 0) { toast("The camera picture is not ready"); return }
            val w = 640
            val h = (640f * tv.height / tv.width).roundToInt().coerceAtLeast(64)
            val one = { val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); tv.getBitmap(b); lumaOf(b) }
            first = one()
            again = one
        }
        if (first == null) { toast("No picture to measure yet"); return }
        ui.postDelayed({
            val second = again()
            done(first, if (second != null && second.w == first.w && second.h == first.h) second else null)
        }, 300)
    }

    private fun measureNoise(a: Grab, b: Grab?): NoiseMeter.Reading {
        if (b != null && !a.luma.contentEquals(b.luma) && NoiseMeter.looksStill(a.luma, b.luma, a.w * a.h)) {
            val t = NoiseMeter.temporal(a.luma, b.luma, a.w, a.h)
            if (t.valid) return t
        }
        return NoiseMeter.spatial(a.luma, a.w, a.h)
    }

    private fun noiseLines(r: NoiseMeter.Reading): String {
        if (!r.valid) return "NOISE: could not be measured (too dark, too bright or too little picture)"
        fun z(v: Float) = if (v < 0f) "-" else "%.1f".format(v)
        return "NOISE ${NoiseMeter.verdict(r.sigma)}: %.1f levels (${if (r.temporal) "two pictures" else "one picture, hold still for a better reading"})".format(r.sigma) +
            "\nshadows ${z(r.shadows)}  mids ${z(r.mids)}  highs ${z(r.highs)}"
    }

    private fun stopsText(v: Float) = "%.1f".format(v).trimEnd('0').trimEnd('.').ifEmpty { "0" }

    private fun adviceText(adv: NoiseAdvice.Advice): String {
        if (adv.clean) return "Grain is below what you can see. Keep this exposure."
        val sb = StringBuilder("To get under the visible level you need about ${stopsText(adv.needStops)} stops more light.")
        if (adv.isoDown > 0.2f) {
            sb.append("\nBy settings: lower ISO ${stopsText(adv.isoDown)} stop(s)")
            if (adv.shutterOpen > 0.2f) sb.append(", slower shutter ${stopsText(adv.shutterOpen)}")
            if (adv.apertureOpen > 0.2f) sb.append(", wider aperture ${stopsText(adv.apertureOpen)}")
            sb.append(". The picture keeps its brightness.")
        }
        if (adv.addLight > 0.2f) sb.append("\nSettings alone cannot do the last ${stopsText(adv.addLight)} stops. Add light to the scene.")
        sb.append("\nGrain can be reduced a lot but never fully removed.")
        return sb.toString()
    }

    // ---- Sony exposure ------------------------------------------------------------------
    private class SonyExp(val iso: Double, val shutter: Double, val aperture: Double,
                          val isos: List<Pair<Long, Double>>, val shutters: List<Pair<Long, Double>>, val apertures: List<Pair<Long, Double>>)

    private fun readSonyExposure(c: SonyA6400UsbController): SonyExp? {
        fun isoVal(v: Long): Double? = if (v <= 0L || (v ushr 24) != 0L || (v and 0xFFFFFF) == 0xFFFFFFL) null else v.toDouble()
        fun shutterVal(v: Long): Double? { val n = (v ushr 16) and 0xFFFF; val d = v and 0xFFFF; return if (n == 0L || d == 0L) null else n.toDouble() / d }
        fun apertureVal(v: Long): Double? = if (v > 0) v / 100.0 else null
        fun read(code: Int, conv: (Long) -> Double?): Pair<Double?, List<Pair<Long, Double>>> {
            val s = c.setting(code) ?: return null to emptyList()
            val now = (s.current as? Number)?.toLong()?.let(conv)
            val list = s.choices.mapNotNull { (it as? Number)?.toLong() }.mapNotNull { raw -> conv(raw)?.let { raw to it } }
            return now to list
        }
        val (iso, isos) = read(SonyA6400UsbController.PROP_ISO, ::isoVal)
        val (shutter, shutters) = read(SonyA6400UsbController.PROP_SHUTTER, ::shutterVal)
        val (aperture, apertures) = read(SonyA6400UsbController.PROP_APERTURE, ::apertureVal)
        if (iso == null || shutter == null || isos.isEmpty() || shutters.isEmpty()) return null
        return SonyExp(iso, shutter, aperture ?: 0.0, isos, shutters, apertures)
    }

    private fun sonyExpText(iso: Double, t: Double, f: Double) =
        "ISO ${iso.roundToInt()}  ${shutterText((t * 1e9).toLong())}" + if (f > 0) "  f/${"%.1f".format(f)}" else ""

    private val sonyShutterCap = 1.0 / 48

    private fun styleMeterChips(sony: Boolean) {
        if (!::meterLockChip.isInitialized) return
        meterLockChip.text = if (sony) "APPLY + LOW NOISE" else "APPLY + LOCK"
        meterLockChip.visibility = View.VISIBLE
    }

    /** Light meter for the Sony live view: reads the tapped spot, plans ISO / shutter / aperture, and reads the grain. */
    private fun sonyMeterAt(px: Int, py: Int, vx: Float, vy: Float) {
        val c = ExternalCameraFeed.sonyController
        if (c == null || !c.connected) { toast("Connect the Sony camera first"); return }
        val exp = readSonyExposure(c)
        styleMeterChips(true)
        meterText.text = "Metering…"
        meterCard.visibility = View.VISIBLE
        overlay.meter = RectF(vx - dp(30), vy - dp(30), vx + dp(30), vy + dp(30)); overlay.invalidate()
        grabPair { a, b ->
            analysisWorker.execute {
                val side = (0.12f * a.h).toInt().coerceAtLeast(8)
                val cx = (px / 639f * a.w).toInt(); val cy = (py / 426f * a.h).toInt()
                val x0 = (cx - side / 2).coerceIn(0, a.w - side); val y0 = (cy - side / 2).coerceIn(0, a.h - side)
                var sum = 0L
                for (y in y0 until y0 + side) for (x in x0 until x0 + side) sum += a.luma[y * a.w + x]
                val spot = sum.toFloat() / (side * side)
                val noise = measureNoise(a, b)
                runOnUiThread { if (!isFinishing && meterCard.visibility == View.VISIBLE) showSonyMeter(spot, noise, exp) }
            }
        }
    }

    /** Settings that keep the brightness of [base] but trade ISO for shutter and aperture, as far as the advice allows. */
    private fun lowNoisePlan(base: ExposureMath.Plan, exp: SonyExp, adv: NoiseAdvice.Advice): ExposureMath.Plan {
        if (adv.clean || adv.isoDown < 0.2f) return base
        fun stops(v: Double) = ln(v) / ln(2.0)
        fun nearest(list: List<Double>, want: Double) = list.minByOrNull { abs(stops(it) - stops(want)) } ?: want
        var t = base.shutter; var f = base.aperture
        val cap = max(base.shutter, sonyShutterCap)
        if (adv.shutterOpen > 0.2f) t = nearest(exp.shutters.map { it.second }.filter { it <= cap * 1.001 }, min(base.shutter * 2.0.pow(adv.shutterOpen.toDouble()), cap))
        if (adv.apertureOpen > 0.2f && f > 0 && exp.apertures.isNotEmpty()) f = min(f, nearest(exp.apertures.map { it.second }, f / 2.0.pow(adv.apertureOpen / 2.0)))
        val gained = stops(t / base.shutter) + (if (f > 0) 2 * stops(base.aperture / f) else 0.0)
        val iso = nearest(exp.isos.map { it.second }, base.iso / 2.0.pow(gained))
        return ExposureMath.Plan(iso, t, f, base.reached, base.missing)
    }

    private fun sonyAdvice(noise: NoiseMeter.Reading, iso: Double, t: Double, f: Double, exp: SonyExp): NoiseAdvice.Advice {
        if (!noise.valid) return NoiseAdvice.advise(0f, 0f, 0f, 0f)
        fun stops(v: Double) = (ln(v) / ln(2.0)).toFloat()
        val base = exp.isos.minOf { it.second }
        val shutterRoom = stops(max(1.0, max(sonyShutterCap, t) / t))
        val apertureRoom = if (f > 0 && exp.apertures.isNotEmpty()) 2f * stops(max(1.0, f / exp.apertures.minOf { it.second })) else 0f
        return NoiseAdvice.advise(noise.sigma, stops(max(1.0, iso / base)), shutterRoom, apertureRoom)
    }

    private fun showSonyMeter(spot: Float, noise: NoiseMeter.Reading, exp: SonyExp?) {
        val delta = ExposureMath.stopsToTarget(spot)
        val sb = StringBuilder("SPOT luma ${spot.roundToInt()}: ")
        sb.append(when {
            abs(delta) < 0.25f -> "well exposed"
            delta > 0 -> "${stopsText(delta)} stops too dark"
            else -> "${stopsText(-delta)} stops too bright"
        })
        sonyMeterPlan = null; sonyMeterPlanLow = null; sonyMeterExp = exp
        if (exp == null) {
            sb.append("\nTo apply a reading the camera needs manual exposure: ISO and shutter must not be Auto.")
            meterApplyChip.visibility = View.GONE; meterLockChip.visibility = View.GONE
        } else {
            val hasAp = exp.aperture > 0 && exp.apertures.isNotEmpty()
            val raw = ExposureMath.plan(delta, exp.iso, exp.shutter, if (hasAp) exp.aperture else 1.0,
                exp.isos.map { it.second }, exp.shutters.map { it.second }, if (hasAp) exp.apertures.map { it.second } else emptyList(), sonyShutterCap)
            val plan = if (hasAp) raw else ExposureMath.Plan(raw.iso, raw.shutter, exp.aperture, raw.reached, raw.missing)
            val adv = sonyAdvice(noise, plan.iso, plan.shutter, plan.aperture, exp)
            val low = lowNoisePlan(plan, exp, adv)
            sonyMeterPlan = plan; sonyMeterPlanLow = low
            sb.append("\nNow     ${sonyExpText(exp.iso, exp.shutter, exp.aperture)}")
            sb.append("\nSuggest ${sonyExpText(plan.iso, plan.shutter, plan.aperture)}")
            if (plan.missing > 0.4f) sb.append("\nStill ${stopsText(plan.missing)} stops too dark at the limits. Add light.")
            if (plan.missing < -0.4f) sb.append("\nStill ${stopsText(-plan.missing)} stops too bright at base ISO. Add ND filter.")
            meterApplyChip.visibility = View.VISIBLE
            meterLockChip.visibility = if (low !== plan && (low.iso != plan.iso || low.shutter != plan.shutter || low.aperture != plan.aperture)) View.VISIBLE else View.GONE
            sb.append("\n").append(noiseLines(noise))
            if (noise.valid) sb.append("\n").append(adviceText(adv))
            if (meterLockChip.visibility == View.VISIBLE) sb.append("\nLow noise: ${sonyExpText(low.iso, low.shutter, low.aperture)}")
            meterText.text = sb.toString()
            return
        }
        sb.append("\n").append(noiseLines(noise))
        meterText.text = sb.toString()
    }

    private fun applySonyMeter(lowNoise: Boolean) {
        val exp = sonyMeterExp ?: return
        val plan = (if (lowNoise) sonyMeterPlanLow else sonyMeterPlan) ?: return
        fun raw(list: List<Pair<Long, Double>>, v: Double) = list.firstOrNull { it.second == v }?.first
        val changes = ArrayList<Pair<Int, Long>>()
        if (plan.iso != exp.iso) raw(exp.isos, plan.iso)?.let { changes += SonyA6400UsbController.PROP_ISO to it }
        if (plan.shutter != exp.shutter) raw(exp.shutters, plan.shutter)?.let { changes += SonyA6400UsbController.PROP_SHUTTER to it }
        if (plan.aperture != exp.aperture && plan.aperture > 0) raw(exp.apertures, plan.aperture)?.let { changes += SonyA6400UsbController.PROP_APERTURE to it }
        closeMeter()
        if (changes.isEmpty()) { toast("The camera is already at these settings"); return }
        sendSonyCommand("Setting exposure…") { c ->
            for ((code, value) in changes) { val s = c.setting(code) ?: continue; c.setSetting(s, value) }
        }
    }

    /** Standalone grain reader (phone camera or Sony). */
    private fun noiseCheck() {
        if (!sonyFeedMode && !::chars.isInitialized) { toast("The camera is not ready"); return }
        toast("Reading grain. Hold the camera still.")
        grabPair { a, b ->
            analysisWorker.execute {
                val noise = measureNoise(a, b)
                runOnUiThread { if (!isFinishing) showNoiseDialog(noise) }
            }
        }
    }

    private fun showNoiseDialog(noise: NoiseMeter.Reading) {
        var apply: (() -> Unit)? = null
        val body = StringBuilder(noiseLines(noise))
        if (noise.valid) {
            if (sonyFeedMode) {
                val c = ExternalCameraFeed.sonyController
                val exp = if (c != null && c.connected) readSonyExposure(c) else null
                if (exp != null) {
                    val adv = sonyAdvice(noise, exp.iso, exp.shutter, exp.aperture, exp)
                    body.append("\n\n").append(adviceText(adv))
                    val base = ExposureMath.Plan(exp.iso, exp.shutter, exp.aperture, 0f, 0f)
                    val low = lowNoisePlan(base, exp, adv)
                    if (low.iso != exp.iso || low.shutter != exp.shutter || low.aperture != exp.aperture) {
                        body.append("\n\nNow  ${sonyExpText(exp.iso, exp.shutter, exp.aperture)}\nSuggest ${sonyExpText(low.iso, low.shutter, low.aperture)}")
                        sonyMeterExp = exp; sonyMeterPlanLow = low
                        apply = { applySonyMeter(true) }
                    }
                } else body.append("\n\n").append(adviceText(NoiseAdvice.advise(noise.sigma, 0f, 0f, 0f)))
                    .append("\n(Set the camera to manual exposure so the app can suggest settings.)")
            } else {
                val r = isoRange(); val e = expRange()
                val frameNs = 1e9 / fps
                val iso = lastIso.coerceAtLeast(1); val ns = lastExpNs.coerceAtLeast(1L)
                val cap = min(frameNs, e.upper.toDouble())
                val isoAbove = (ln(iso.toDouble() / r.lower) / ln(2.0)).toFloat()
                val room = (ln(max(1.0, cap / ns)) / ln(2.0)).toFloat()
                val adv = NoiseAdvice.advise(noise.sigma, isoAbove, room, 0f)
                body.append("\n\n").append(adviceText(adv))
                if (adv.isoDown > 0.2f) {
                    val newIso = (iso / 2.0.pow(adv.isoDown.toDouble())).roundToInt().coerceAtLeast(r.lower)
                    val newNs = (ns * 2.0.pow(adv.shutterOpen.toDouble())).toLong().coerceIn(e.lower, e.upper)
                    body.append("\n\nNow  ISO $iso  ${shutterText(ns)}\nSuggest ISO $newIso  ${shutterText(newNs)}")
                    apply = {
                        goManual()
                        isoP = pFromIso(newIso); shutP = pFromShutter(newNs)
                        refreshStrip(true); updatePills(); updateRepeating()
                        toast("Applied ISO $newIso, ${shutterText(newNs)}")
                    }
                }
            }
            body.append("\n\nThis reads the live preview, which the camera has already cleaned a little, so real footage can look slightly grainier.")
        }
        val builder = AlertDialog.Builder(this).setTitle("Grain reader").setMessage(body.toString())
            .setNegativeButton("Close", null)
        val action = apply
        if (action != null) builder.setPositiveButton("Apply suggestion") { _, _ -> action() }
        builder.show()
    }
    // ---- LUT and recording-mode pickers that sit over the bottom of the screen, never over the picture -----
    private val choiceChips = ArrayList<Triple<TextView, () -> Boolean, () -> Boolean>>()
    private var lutRowChip: TextView? = null

    private fun addChoice(label: String, enabled: () -> Boolean = { true }, isOn: () -> Boolean, onPick: () -> Unit) {
        val c = chip(label) { _ -> onPick(); restyleChoices() }
        choiceChips.add(Triple(c, isOn, enabled))
        presetRow.addView(c, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(5) })
    }

    private fun restyleChoices() {
        for ((c, on, enabled) in choiceChips) {
            val s = on()
            c.background = round(if (s) amber else glass, 14, if (s) amber else hair)
            c.setTextColor(if (s) Color.BLACK else if (enabled()) Color.WHITE else 0xFF888888.toInt())
        }
    }

    private fun lutShort(): String = when {
        lutIdx <= 0 -> "OFF"
        lutIdx <= Looks.list.size -> Looks.list[lutIdx - 1].short
        else -> LogLooks.list.getOrNull(lutIdx - Looks.list.size - 1)?.short ?: "CUSTOM"
    }

    private fun setLut(i: Int) {
        lutIdx = i
        lutKey = ""
        hardwareLookKey = ""
        wbAutoHold = false
        awbSince = SystemClock.elapsedRealtime()
        applyMonitorSettings()
        updateRepeating()
        updatePills()
        lutRowChip?.text = lutNames().getOrNull(i) ?: "-"
        if (i > Looks.list.size && i - Looks.list.size - 1 < LogLooks.list.size)
            toast("${LogLooks.list[i - Looks.list.size - 1].name}: for footage shot in that log. On normal footage it looks flat or dark.")
    }

    private fun buildLutChoices() {
        addChoice("✕ CLOSE", isOn = { false }) { selectParam(0) }
        var selectedChip: TextView? = null
        lutNames().forEachIndexed { i, n ->
            addChoice(n.removePrefix("LUT: ").uppercase().replace("(FLAT)", "").trim(), isOn = { lutIdx == i }) { setLut(i) }
            if (i == lutIdx) selectedChip = choiceChips.last().first
        }
        addChoice("+ IMPORT .cube", isOn = { false }) { pickLut() }
        presetScroll.visibility = View.VISIBLE
        restyleChoices()
        selectedChip?.let { c -> presetScroll.post { presetScroll.scrollTo(max(0, c.left - dp(60)), 0) } }
    }

    private fun buildProfileChoices() {
        addChoice("✕ CLOSE", isOn = { false }) { selectParam(0) }
        for (i in listOf(0, 1, 2, 4, 3))
            addChoice(profileName(i).uppercase(), enabled = { profileEnabled(i) }, isOn = { profile == i }) { applyProfileChoice(i) }
        presetScroll.visibility = View.VISIBLE
        restyleChoices()
    }

    private fun openProfileStrip() {
        setSettingsOpen(false)
        ui.postDelayed({ selectParam(8) }, 250)
    }

    private var forceHevc: Boolean
        get() = prefs.getBoolean("forceHevc", true)
        set(v) { prefs.edit().putBoolean("forceHevc", v).apply() }

    // ---- digital lens: crop to a chosen focal length, and say how much real detail is left -----------------
    private val focalMms = listOf(16, 18, 24, 28, 35, 40, 50, 60, 70, 85, 105, 135, 200)
    private var spanKey = ""
    private var spanCache: List<LensMath.Span> = emptyList()

    /** 35 mm equivalent focal length of the camera at zoom 1, if the phone reports it. */
    private fun baseEquiv(): Float? = ids.getOrNull(idIdx)?.let { lensFocal(it).equivalent }?.takeIf { it > 5f }

    /** Widest picture, in pixels, the sensor can really deliver for a stream of this kind. */
    private fun nativeWidth(c: CameraCharacteristics, still: Boolean): Int {
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return 0
        val sizes = if (still) map.getOutputSizes(ImageFormat.JPEG) else map.getOutputSizes(android.graphics.SurfaceTexture::class.java)
        return sizes?.maxOfOrNull { it.width } ?: 0
    }

    /** Width in pixels of the picture that will be saved. */
    private fun outputWidth(): Int =
        if (videoMode) (curRec ?: plannedCfg())?.size?.width ?: videoSizes.getOrNull(videoIdx)?.width ?: 1920
        else photoOpts.getOrNull(photoIdx)?.size?.width ?: 4000

    /**
     * Zoom ranges where the saved picture is still made from at least as many real sensor pixels as it has.
     * Up to [1 .. nativeWidth / outputWidth] on the main lens, and the same again from each telephoto lens that the
     * phone's camera switches to.
     */
    private fun cleanSpans(): List<LensMath.Span> {
        if (!::chars.isInitialized) return emptyList()
        val outW = outputWidth().coerceAtLeast(1)
        val key = "$idIdx|$videoMode|$outW|$zoomMax"
        if (key == spanKey) return spanCache
        val still = !videoMode
        val base = baseEquiv()
        val teles = ArrayList<LensMath.Tele>()
        if (base != null && Build.VERSION.SDK_INT >= 28) {
            for (pid in chars.physicalCameraIds) {
                val eq = lensFocal(pid).equivalent ?: continue
                val w = try { nativeWidth(cm.getCameraCharacteristics(pid), still) } catch (_: Exception) { 0 }
                teles += LensMath.Tele(eq / base, w)
            }
        }
        val list = LensMath.spans(nativeWidth(chars, still), outW, teles, zoomMax)
        spanKey = key; spanCache = list
        return list
    }

    private fun isClean(z: Float) = LensMath.isClean(cleanSpans(), z)
    private fun bestCleanZoom(): Float = LensMath.best(cleanSpans(), zoomMax)

    private fun focalPillText(): String {
        val eq = baseEquiv()
        val base = if (eq != null) "${(eq * zoom).roundToInt()}mm" else "%.1f×".format(zoom)
        return if (zoom > 1.04f && !isClean(zoom)) "$base*" else base
    }

    /** (label, zoom) for each digital lens offered on this phone. */
    private fun focalChoices(): List<Pair<String, Float>> {
        val eq = baseEquiv()
        val out = ArrayList<Pair<String, Float>>()
        if (eq == null) {
            for (z in listOf(1f, 1.5f, 2f, 3f, 4f, 5f)) if (z >= zoomMin - 0.01f && z <= zoomMax + 0.01f) out += "%.1f×".format(z) to z
            return out
        }
        out += "${eq.roundToInt()}mm MAIN" to 1f
        for (mm in focalMms) {
            val z = mm / eq
            if (z < zoomMin - 0.01f || z > zoomMax + 0.01f || abs(z - 1f) < 0.07f) continue
            out += "${mm}mm" to z
        }
        return out.sortedBy { it.second }
    }

    private fun focalReport(): String {
        val eq = baseEquiv()
        val label = if (eq != null) "${(eq * zoom).roundToInt()}mm" else "%.1f×".format(zoom)
        if (zoom <= 1.04f) return "$label: the full view of the lens"
        if (isClean(zoom)) return "$label: clean. The sensor has enough real detail for ${outputWidth()} px."
        val bestMm = if (eq != null) " Cleanest: ${(eq * bestCleanZoom()).toInt()}mm." else ""
        val hint = if (videoMode && outputWidth() > 1920 && nativeWidth(chars, false) / zoom >= 1920f) " Record at 1080p to make this crop clean." else ""
        return "$label: enlarged ${"%.1f".format(LensMath.enlargement(cleanSpans(), zoom))}× beyond the real detail, so it looks softer.$bestMm$hint"
    }

    private fun setFocal(z0: Float) {
        if (zoomMax <= zoomMin && z0 > 1.01f) { toast("Digital lens needs Android 11 or newer on this phone"); return }
        zoom = z0.coerceIn(zoomMin, zoomMax)
        if (!videoMode && zoom > 1.02f && photoOpts.getOrNull(photoIdx)?.maxRes == true) {
            photoIdx = photoOpts.indexOfFirst { !it.maxRes }.coerceAtLeast(0)
            startPreviewSession()
        }
        updateRepeating(); refreshInfo(); refreshFlipUi(); updatePills()
        toast(focalReport())
    }

    private fun buildFocalChoices() {
        addChoice("✕ CLOSE", isOn = { false }) { selectParam(0) }
        if (zoomMax <= zoomMin) toast("Digital lens needs Android 11 or newer on this phone")
        val eq = baseEquiv(); val best = bestCleanZoom()
        if (eq != null && best > 1.1f) {
            val mm = (eq * best).toInt()
            addChoice("BEST ${mm}mm", isOn = { false }) { setFocal(mm / eq) }
        }
        for ((label, z) in focalChoices()) addChoice(label, enabled = { isClean(z) }, isOn = { abs(zoom - z) < 0.03f }) { setFocal(z) }
        presetScroll.visibility = View.VISIBLE
        restyleChoices()
    }

    // ---- recording time left ---------------------------------------------------------------------------------
    private lateinit var spaceTv: TextView
    private val rateMeter = LensMath.RateMeter()
    private var cardSmallKey = ""
    private var cardSmall = false

    private class Space(val free: Long, val total: Long, val onCard: Boolean, val name: String)

    /** Free room where the next video will be saved. free is -1 if the phone does not say. */
    private fun currentSpace(): Space? {
        if (videoToCard()) {
            val card = ExternalCard.find(this)
            if (card != null && ExternalCard.folderFor(this, card) != null) {
                val open = if (recording) recPfd else if (sonyPhone != null) sonyPhoneFile else null
                val live = open?.let { ExternalCard.freeBytes(it.fileDescriptor) }
                val sp = ExternalCard.space(card)
                return Space(live ?: sp?.first ?: -1L, sp?.second ?: 0L, true, card.name)
            }
        }
        return try {
            val st = android.os.StatFs(Environment.getExternalStorageDirectory().path)
            Space(st.availableBytes, st.totalBytes, false, "Phone")
        } catch (_: Exception) { null }
    }

    /** Small cards (32 GB and under) are almost always FAT32, which cannot hold a file bigger than 4 GB. */
    private fun cardNeedsSplit(): Boolean {
        if (!videoToCard()) return false
        val card = ExternalCard.find(this) ?: return false
        if (cardSmallKey != card.uuid) {
            cardSmallKey = card.uuid
            val total = ExternalCard.space(card)?.second ?: 0L
            cardSmall = total in 1L..34_000_000_000L
        }
        return cardSmall
    }

    private fun videoBitrateFor(cfg: RecCfg, encoded: Size): Int {
        val mime = if (cfg.hevc) "video/hevc" else "video/avc"
        val want = (encoded.width.toLong() * encoded.height * cfg.fps * (if (cfg.hevc) 0.22 else 0.30)).toLong()
        return min(want, maxBitrate(mime).toLong()).coerceIn(4_000_000L, 200_000_000L).toInt()
    }

    private fun plannedEncoded(cfg: RecCfg): Size = try {
        videoCrop(cfg.size)?.let { croppedOutput(cfg, it).first } ?: cfg.size
    } catch (_: Exception) { cfg.size }

    private fun audioAllowed() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Bits per second the recording will use, video and sound, before any measurement. */
    private fun nominalBps(): Long? {
        if (sonyFeedMode) {
            if (sonyDestination == 0) return null
            val frame = latestSonyFrame
            val (w, h) = when (sonyPhoneSizeChoice) {
                0 -> 1920 to 1080
                1 -> 1280 to 720
                else -> (frame?.width ?: 1024) to (frame?.height ?: 680)
            }
            val video = SonyPhoneRecorder.bitRate(w, h, prefs.getBoolean("sonyRecordSmall", false)).toLong()
            val hevc = forceHevc && !compat264 && encoderCaps("video/hevc").isNotEmpty()
            return (if (hevc) video * 7 / 10 else video) + (if (audioAllowed()) 128_000L else 0L)
        }
        if (!::chars.isInitialized) return null
        val cfg = curRec ?: plannedCfg() ?: return null
        val audio = if (recording) (if (usedAudioMode > 0) 192_000L else 0L) else if (audioAllowed()) 192_000L else 0L
        return videoBitrateFor(cfg, plannedEncoded(cfg)) + audio
    }

    /** Rate in bits per second: the real one, measured from the growing file, once a few seconds have been recorded. */
    private fun effectiveBps(nominal: Long): Long {
        if (!(recording || sonyPhone != null)) return nominal
        return LensMath.effectiveBps(nominal, rateMeter.bps, rateMeter.elapsed(SystemClock.elapsedRealtime()))
    }

    private fun sampleRate() {
        if (!(recording || sonyPhone != null)) { rateMeter.reset(); return }
        val size = try { (if (recording) recPfd else sonyPhoneFile)?.statSize ?: -1L } catch (_: Exception) { -1L }
        if (size >= 0) rateMeter.sample(size, SystemClock.elapsedRealtime())
    }

    private fun fmtLeft(seconds: Double) = LensMath.fmtLeft(seconds)

    private fun fmtBytes(b: Long): String = when {
        b >= 1_000_000_000L -> "%.1f GB".format(b / 1e9)
        else -> "%d MB".format(b / 1_000_000L)
    }

    private val storageReserve = 200L * 1024 * 1024

    private fun updateSpaceChip() {
        if (!::spaceTv.isInitialized) return
        sampleRate()
        val sp = currentSpace()
        val nominal = nominalBps()
        if (sp == null || nominal == null || (sonyFeedMode && sonyDestination == 0)) { spaceTv.text = ""; return }
        val tag = if (sp.onCard) "CARD" else "PHONE"
        if (sp.free < 0) { spaceTv.text = "$tag ?"; spaceTv.setTextColor(0xFFB0B0B0.toInt()); return }
        val left = LensMath.secondsLeft(sp.free, storageReserve, effectiveBps(nominal).toDouble())
        spaceTv.text = "$tag ${fmtLeft(left)}"
        spaceTv.setTextColor(when { left < 180 -> red; left < 600 -> amber; else -> 0xFFE0E0E0.toInt() })
    }

    private fun showSpaceInfo() {
        val sp = currentSpace()
        val nominal = nominalBps()
        if (sp == null || nominal == null) { toast("Recording time is not available right now"); return }
        val eff = effectiveBps(nominal)
        val sb = StringBuilder()
        val usable = (sp.free - storageReserve).coerceAtLeast(0L)
        sb.append(if (sp.onCard) "Saving to the card: ${sp.name}\n" else "Saving to the phone's storage\n")
        if (sp.free >= 0) sb.append("Free ${fmtBytes(sp.free)}" + (if (sp.total > 0) " of ${fmtBytes(sp.total)}" else "") + "\n")
        else sb.append("The phone does not report this card's free space.\n")
        sb.append("\nRate: %.1f Mbps".format(eff / 1e6))
        if ((recording || sonyPhone != null) && eff != nominal) sb.append(" (measured; set to %.1f)".format(nominal / 1e6)) else sb.append(" (as set, picture and sound)")
        if (sp.free >= 0) {
            sb.append("\nTime left: ${fmtLeft(usable * 8.0 / eff)}")
            sb.append("\n(${fmtBytes(storageReserve)} is kept free.)")
        }
        if (!sonyFeedMode && ::chars.isInitialized && sp.free >= 0 && !recording) {
            val fps = (curRec ?: plannedCfg())?.fps ?: 30
            val hevc = (curRec ?: plannedCfg())?.hevc ?: true
            val audio = if (audioAllowed()) 192_000L else 0L
            sb.append("\n\nAt this much room, by size at ${fps}p:")
            for (size in videoSizes.take(4)) {
                val bps = videoBitrateFor(RecCfg(size, fps, hevc), size) + audio
                sb.append("\n${size.width}x${size.height}: ${fmtLeft(usable * 8.0 / bps)}")
            }
        }
        if (sp.onCard && cardNeedsSplit()) {
            sb.append("\n\nThis card looks like FAT32, which cannot hold a clip over 4 GB. A clip stops at 4 GB (about ${fmtLeft(4e9 * 8 / eff)} at this rate); start a new one to carry on.")
        }
        if (sonyFeedMode) sb.append("\n\nThis is for the proxy video saved on the phone or card. The camera's own card is not measured.")
        sb.append("\n\nThe estimate assumes the same picture quality throughout. Busy scenes use more space.")
        AlertDialog.Builder(this).setTitle("Recording time left").setMessage(sb.toString()).setPositiveButton("OK", null).show()
    }
    // ---- light meter -----------------------------------------------------------------
    private fun toggleMeter() {
        meterArmed = !meterArmed
        meterBtn.background = round(if (meterArmed) amber else glass, 14, hair)
        meterBtn.setTextColor(if (meterArmed) Color.BLACK else Color.WHITE)
        if (meterArmed) toast(if (sonyFeedMode) "Tap the part of the picture to meter" else "Tap a face or object to read the exposure for it")
        else closeMeter()
    }

    private fun closeMeter() {
        meterArmed = false; meterPhase = 0
        meterBtn.background = round(glass, 14, hair); meterBtn.setTextColor(Color.WHITE)
        meterCard.visibility = View.GONE
        overlay.meter = null; overlay.invalidate()
        updateRepeating()
    }

    private fun startMeter(x: Float, y: Float, hit: Int) {
        styleMeterChips(false); meterApplyChip.visibility = View.VISIBLE
        val region: Rect
        val face = hit >= 0 && hit < facesSensor.size
        if (face) region = expand(facesSensor[hit], 0.8f)
        else {
            val p = viewToSensor(x, y)
            val side = 0.10f * visibleRect().height()
            region = Rect((p.x - side / 2).toInt(), (p.y - side / 2).toInt(), (p.x + side / 2).toInt(), (p.y + side / 2).toInt())
        }
        val half = if (face) max(faceViewRects[hit].width(), faceViewRects[hit].height()) * 0.4f else 0.05f * imgRect.height()
        overlay.meter = RectF(x - half, y - half, x + half, y + half)
        overlay.invalidate()
        meterFace = face
        meterRegion = region
        meterConv = 0
        meterStart = SystemClock.elapsedRealtime()
        meterPhase = 1
        meterText.text = if (face) "Metering the face..." else "Metering the spot..."
        meterCard.visibility = View.VISIBLE
        if (maxAeRegions <= 0) toast("This phone cannot spot-meter, so the reading covers the whole frame")
        updateRepeating()
    }

    private fun ndName(stops: Double): String {
        val n = kotlin.math.ceil(stops).toInt().coerceIn(1, 10)
        return "ND${if (n == 10) 1000 else 1 shl n}"
    }

    /** The phone's own exposure engine metered the chosen spot; turn that into usable ISO / shutter numbers. */
    private fun finishMeter(iso: Int, ns: Long) {
        meterPhase = 0
        val r = isoRange(); val e = expRange()
        var total = iso.toDouble() * ns
        if (meterFace) total *= 2.0.pow(0.6)            // skin sits about 0.6 stop above middle grey
        val frameNs = 1e9 / fps
        val tPref = 0.5 * frameNs                        // 180 degree shutter
        var i2 = total / tPref
        var t2 = tPref
        val advice: String
        if (i2 < r.lower) {
            val stops = ln(r.lower / i2) / ln(2.0)
            i2 = r.lower.toDouble()
            t2 = (total / i2).coerceAtLeast(e.lower.toDouble())
            advice = "Bright: for ${shutterText(tPref.toLong())} at ISO ${r.lower} add ${ndName(stops)} (-%.1f stops) or accept ${shutterText(t2.toLong())}".format(stops)
        } else if (i2 > r.upper) {
            i2 = r.upper.toDouble()
            t2 = min(total / i2, frameNs)
            advice = "Dark: at max ISO. Add light, or accept ${shutterText(t2.toLong())}"
        } else {
            advice = if (analogMax > 0 && i2 > analogMax) "ISO is above the analog limit ($analogMax): expect some noise" else "Clean exposure: ISO is within the analog range"
        }
        meterIso = i2.roundToInt()
        meterNs = t2.toLong()
        val ap = lastAperture
        val ev100 = if (ap > 0f) "  EV100 %.1f".format(ln((ap * ap).toDouble() / (ns / 1e9)) / ln(2.0) - ln(iso / 100.0) / ln(2.0)) else ""
        meterText.text = (if (meterFace) "FACE " else "SPOT ") + "ISO $meterIso  ${shutterText(meterNs)} ${shutterAngle(meterNs)}$ev100\n$advice"
        updateRepeating()
    }

    private fun applyMeter(lock: Boolean) {
        if (sonyFeedMode) { applySonyMeter(lock); return }
        if (meterPhase != 0) return
        expMode = 2
        isoP = pFromIso(meterIso); shutP = pFromShutter(meterNs); evP = 500
        if (lock) lockExp = true
        meterCard.visibility = View.GONE
        overlay.meter = null
        meterArmed = false
        meterBtn.background = round(glass, 14, hair); meterBtn.setTextColor(Color.WHITE)
        selectParam(if (selected == 0) 1 else selected)
        updatePills(); updateRepeating()
        toast("Applied ISO $meterIso, ${shutterText(meterNs)}" + if (lock) " (locked)" else "")
    }

    // ---- face / focus overlay ---------------------------------------------------------------
    private fun trackAndFocus(vw: Int, vh: Int) {
        val fr = faceRects
        val frv = fr.map { sensorRectToView(it) }
        faceViewRects = frv
        facesSensor = fr
        // after the phone is turned, the old screen position no longer points at the subject
        if (afMode != 0 && trackRotation != displayRot()) { clearFocusTarget(); updateRepeating() }
        var primary = -1
        var region: Rect? = null
        var state = 0
        var targetRect: RectF? = null

        when (afMode) {
            0 -> {
                if (faceAf && frv.isNotEmpty() && !manualFocus) {
                    val pc = primaryCenter
                    var idx = -1
                    if (pc != null) {
                        var bd = Float.MAX_VALUE
                        frv.forEachIndexed { i, r -> val d = hypot(r.centerX() - pc.x, r.centerY() - pc.y); if (d < bd) { bd = d; idx = i } }
                        if (bd > 0.15f * vw) idx = -1
                    }
                    if (idx < 0) idx = frv.indices.maxByOrNull { frv[it].width() * frv[it].height() } ?: 0
                    primary = idx
                    primaryCenter = PointF(frv[idx].centerX(), frv[idx].centerY())
                    region = expand(fr[idx], 1.1f)
                } else primaryCenter = null
                lockRect = null
            }
            1 -> {
                val lc = lockCenter
                if (lc != null) {
                    var idx = -1
                    var bd = Float.MAX_VALUE
                    frv.forEachIndexed { i, r -> val d = hypot(r.centerX() - lc.x, r.centerY() - lc.y); if (d < bd) { bd = d; idx = i } }
                    if (idx >= 0 && bd < 0.22f * vw) {
                        lockCenter = PointF(frv[idx].centerX(), frv[idx].centerY())
                        lastLockRegion = expand(fr[idx], 1.1f)
                        lockRect = smooth(lockRect, frv[idx])
                        lostTicks = 0; primary = idx; state = 1
                        // keep the picture tracker on this face so it can take over if the face turns away
                        if (tickN % 7 == 0) startTracking(frv[idx].centerX(), frv[idx].centerY())
                    } else {
                        lostTicks++
                        val backup = currentTrack()
                        if (lostTicks > 8 && backup != null && backup.trackable && !backup.lost) {
                            afMode = 2
                            pointRect = spotRect(imgRect.left + backup.u * imgRect.width(), imgRect.top + backup.v * imgRect.height())
                        }
                        state = if (lostTicks > 8) 3 else 1
                    }
                    region = lastLockRegion
                    targetRect = lockRect
                    if (lostTicks > 45) loseSubject()
                }
            }
            2 -> {
                val track = currentTrack()
                var lost = false
                if (track != null && track.trackable) {
                    if (!track.lost) {
                        trackLostSince = 0L
                        val next = spotRect(imgRect.left + track.u * imgRect.width(), imgRect.top + track.v * imgRect.height(),
                            track.scale.coerceIn(0.7f, 1.6f))
                        pointRect = smooth(pointRect, next)
                    } else if (track.lostFrames > 2) {
                        lost = true
                        if (trackLostSince == 0L) trackLostSince = SystemClock.elapsedRealtime()
                    }
                }
                val spot = pointRect
                if (spot != null) {
                    val size = if (track != null && track.trackable) track.scale.coerceIn(0.7f, 1.6f) else 1f
                    region = regionAround(viewToSensor(spot.centerX(), spot.centerY()), size)
                }
                targetRect = spot
                state = if (afScan || waitSettle) 4 else if (lost) 3 else 2
                if (trackLostSince != 0L && SystemClock.elapsedRealtime() - trackLostSince > 2500) loseSubject()
            }
        }
        if (pendingMarkPoint != null) { targetRect = pointRect; state = 4 }
        if (afMode == 0 && pendingMarkPoint == null) targetRect = null

        overlay.marks.clear()
        for (i in 0..2) {
            val pt = markPts[i] ?: continue
            if (marks[i] < 0) continue
            val v = sensorToView(pt.x, pt.y)
            overlay.marks.add(OverlayView.MarkPt("ABC"[i].toString(), v.x, v.y, manualFocus && abs(focusP - marks[i]) < 25))
        }
        overlay.faceRects.clear(); overlay.faceRects.addAll(frv)
        overlay.primary = primary
        overlay.target = targetRect
        overlay.targetState = if (targetRect != null) state else 0
        overlay.invalidate()
        if (pendingMarkPoint == null) applyRegion(region)
    }

    private fun currentTrack(): SubjectTracker.Result? = trackResult?.takeIf { it.first == trackGeneration }?.second

    private fun loseSubject() {
        clearFocusTarget()
        updateRepeating()
        toast("Lost the subject. Back to normal auto focus.")
    }

    private fun expand(r: Rect, f: Float): Rect {
        val dw = (r.width() * (f - 1f) / 2f).toInt(); val dh = (r.height() * (f - 1f) / 2f).toInt()
        return Rect(r.left - dw, r.top - dh, r.right + dw, r.bottom + dh)
    }

    private fun smooth(old: RectF?, new: RectF): RectF {
        if (old == null) return RectF(new)
        val a = 0.5f
        return RectF(old.left + (new.left - old.left) * a, old.top + (new.top - old.top) * a,
            old.right + (new.right - old.right) * a, old.bottom + (new.bottom - old.bottom) * a)
    }

    private fun applyRegion(r: Rect?) {
        if (maxAfRegions <= 0 || manualFocus || afScan || waitSettle) return
        val last = appliedRegion
        val vis = visibleRect()
        val changed = when {
            r == null && last == null -> false
            r == null || last == null -> true
            else -> hypot((r.exactCenterX() - last.exactCenterX()).toDouble(), (r.exactCenterY() - last.exactCenterY()).toDouble()) > 0.02 * vis.width() ||
                abs(r.width() - last.width()) > 0.25f * last.width()
        }
        val now = SystemClock.elapsedRealtime()
        if (changed && now - lastAfUpdate > 250) {
            appliedRegion = r
            afRegion = r?.let { toMetering(it) }
            lastAfUpdate = now
            updateRepeating()
        }
    }

    private fun updateAfChip() {
        val txt = when {
            lockFocus -> "FOCUS LOCKED"
            manualFocus -> "MF"
            pendingMarkPoint != null -> "MARKING"
            afScan || waitSettle -> "FOCUSING"
            afMode == 1 -> "AF  FACE LOCK"
            afMode == 2 -> "AF  FOLLOW"
            faceRects.isNotEmpty() && faceAf -> "AF  FACE x${faceRects.size}"
            else -> "AF  AUTO"
        }
        if (afChip.text != txt) afChip.text = txt
        afChip.setTextColor(if (afMode != 0 || lockFocus || manualFocus || pendingMarkPoint != null) Color.parseColor("#4CD964") else Color.WHITE)
    }

    private fun updateVu() {
        val a = sonyPhone?.maxAmplitude() ?: try { recorder?.maxAmplitude ?: 0 } catch (_: Exception) { 0 }
        val db = if (a <= 0) -60.0 else 20.0 * kotlin.math.log10(a / 32767.0)
        val target = ((db + 60.0) / 60.0).toFloat().coerceIn(0f, 1f)
        vu.level = if (target > vu.level) target else vu.level * 0.85f
    }

    // =====================================================================
    // Stills
    // =====================================================================
    private fun flash() { flashView.animate().cancel(); flashView.alpha = 0.55f; flashView.animate().alpha(0f).setDuration(220).start() }

    private fun capture() {
        if (nightOn && !videoMode) { captureNight(); return }
        val d = device ?: return
        val s = session ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            applySettings(b, false)
            matchPreviewExposure(b)
            b.set(CaptureRequest.JPEG_QUALITY, 100)
            b.set(CaptureRequest.JPEG_ORIENTATION, mediaRotation())
            lastJpegOrient = mediaRotation()
            stillSpec = makeStillSpec()
            awaitingRaw = false
            val mx = maxReader
            if (mx != null) {
                b.addTarget(mx.surface)
                if (Build.VERSION.SDK_INT >= 31) b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            } else {
                jpegReader?.let { b.addTarget(it.surface) }
                rawReader?.let { b.addTarget(it.surface); awaitingRaw = true }
            }
            flash()
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(ss: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                    if (awaitingRaw) { pendingResult = res; trySaveRaw() }
                }
            }, bg)
        } catch (e: Exception) { toast("Capture failed: ${e.message}") }
    }

    /**
     * The still pipeline runs its own auto exposure and processing, which can make a photo brighter, darker or
     * toned differently from the screen. This pins the shot to the exposure the preview is showing right now.
     */
    private fun matchPreviewExposure(b: CaptureRequest.Builder) {
        if (Build.VERSION.SDK_INT >= 26 && b.get(CaptureRequest.CONTROL_ENABLE_ZSL) != null)
            b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
        if (b.get(CaptureRequest.CONTROL_AE_MODE) == 6) return   // low-light boost only works with auto exposure
        if (havePreviewExposure && hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) {
            val iso = isoRange()
            val time = expRange()
            val ns = lastExpNs.coerceIn(time.lower, time.upper)
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, lastIso.coerceIn(iso.lower, iso.upper))
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ns)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(ns, lastFrameNs))
            if (Build.VERSION.SDK_INT >= 24) {
                val range = chars.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)
                val boost = lastBoost
                if (range != null && boost != null) b.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, boost.coerceIn(range.lower, range.upper))
            }
        } else if (chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true) {
            b.set(CaptureRequest.CONTROL_AE_LOCK, true)
        }
        // Use the preview's tone mapping too, unless a look or log curve has already set one.
        val tone = lastTonemapMode
        val hasOwnCurve = lutIdx in 1..Looks.list.size || profile in 1..2 || profile == 4
        if (!hasOwnCurve && (tone == CameraMetadata.TONEMAP_MODE_FAST || tone == CameraMetadata.TONEMAP_MODE_HIGH_QUALITY) &&
            avail(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, tone)) b.set(CaptureRequest.TONEMAP_MODE, tone)
    }

    /**
     * Night stack: N identical short frames, aligned and averaged on the phone. The exposure is split so each frame
     * is short enough to hold by hand (about 1/15 s), and the stack recovers the light and cuts noise by ~sqrt(N).
     */
    private fun captureNight() {
        val d = device ?: return
        val s = session ?: return
        val rd = jpegReader
        if (rd == null || !hasCap(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) {
            toast("Night stack needs a non-MAX photo size and manual sensor support"); nightOn = false; return
        }
        val r = isoRange(); val e = expRange()
        val iso0 = when (expMode) { 2 -> isoVal(); 1 -> cineIso; else -> lastIso }
        val t0 = when (expMode) { 2 -> shutterNs(); 1 -> cineShutNs; else -> lastExpNs }
        val total = iso0.toDouble() * t0
        var t = min(66_000_000.0, e.upper.toDouble())
        var iso = total / t
        if (iso < r.lower * 1.5) { toast("Bright scene: normal shot is enough"); nightOn = false; capture(); return }
        if (iso > r.upper) { iso = r.upper.toDouble(); t = min(125_000_000.0, min(e.upper.toDouble(), total / iso)) }
        t = t.coerceIn(e.lower.toDouble(), e.upper.toDouble())
        val n = nightFrames[nightIdx]
        try {
            val reqs = ArrayList<CaptureRequest>()
            for (i in 0 until n) {
                val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                applySettings(b, false)
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso.roundToInt().coerceIn(r.lower, r.upper))
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t.toLong())
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(t.toLong(), 33_000_000L))
                if (avail(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, CameraMetadata.EDGE_MODE_OFF)) b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                if (avail(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL))
                    b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                b.set(CaptureRequest.JPEG_QUALITY, 97)
                b.set(CaptureRequest.JPEG_ORIENTATION, mediaRotation())
                b.addTarget(rd.surface)
                reqs.add(b.build())
            }
            stillSpec = makeStillSpec()
            synchronized(burstFrames) { burstFrames.clear(); burstExpected = n; burstOrient = mediaRotation() }
            flash()
            toast("Hold still: capturing $n frames")
            s.captureBurst(reqs, object : CameraCaptureSession.CaptureCallback() {}, bg)
        } catch (ex: Exception) { toast("Night capture failed: ${ex.message}"); synchronized(burstFrames) { burstExpected = 0 } }
    }

    private val jpegListener = ImageReader.OnImageAvailableListener { r ->
        val img = r.acquireNextImage() ?: return@OnImageAvailableListener
        try {
            val buf = img.planes[0].buffer
            val bytes = ByteArray(buf.remaining()); buf.get(bytes)
            var stackNow: List<ByteArray>? = null
            synchronized(burstFrames) {
                if (burstExpected > 0) {
                    burstFrames.add(bytes)
                    if (burstFrames.size >= burstExpected) { stackNow = ArrayList(burstFrames); burstFrames.clear(); burstExpected = 0 }
                    if (stackNow == null) return@OnImageAvailableListener
                }
            }
            val frames = stackNow
            if (frames != null) { processStack(frames, burstOrient); return@OnImageAvailableListener }
            val spec = stillSpec ?: makeStillSpec()
            val photo = StillRenderer.render(bytes, spec, lastJpegOrient)
            savePhoto("FilTarPro_${stamp()}${ratioTag(spec.frameRatio)}.jpg", photo)
            toast("Saved ${photo.width}x${photo.height} JPEG" + if (photo.downscaled) " (reduced size: low memory)" else "")
        } catch (e: Exception) { toast("Save failed: ${e.message}") } finally { img.close() }
    }

    private fun processStack(frames: List<ByteArray>, rot: Int) {
        toast("Stacking ${frames.size} frames...")
        Thread {
            var out: ByteArray? = null
            try { out = NightStack.merge(frames, StillRenderer.rotationOf(frames[0], rot)) } catch (t: Throwable) { toast("Stack failed, saving single frame") }
            try {
                val spec = stillSpec ?: makeStillSpec()
                val merged = out
                val photo = if (merged != null) StillRenderer.render(merged, spec, 0) else StillRenderer.render(frames[0], spec, rot)
                savePhoto("FilTarPro_NIGHT_${stamp()}${ratioTag(spec.frameRatio)}.jpg", photo)
                toast(if (out != null) "Saved night stack" else "Saved single frame")
            } catch (e: Exception) { toast("Save failed: ${e.message}") }
        }.start()
    }

    @Synchronized private fun trySaveRaw() {
        val img = pendingRaw ?: return
        val res = pendingResult ?: return
        pendingRaw = null; pendingResult = null; awaitingRaw = false
        try {
            val dng = DngCreator(chars, res)
            val uri = createMedia("FilTarPro_${stamp()}.dng", "image/x-adobe-dng", MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES + "/FilTarPro")
            contentResolver.openOutputStream(uri)?.use { dng.writeImage(it, img) }
            dng.close()
            finishMedia(uri)
            toast("Saved RAW DNG")
        } catch (e: Exception) { toast("DNG failed: ${e.message}") } finally { img.close() }
    }

    // =====================================================================
    // Video (with automatic fallback so the encoder can never block recording)
    // =====================================================================
    private fun buildCandidates(): List<RecCfg> {
        val sel = videoSizes.getOrNull(videoIdx) ?: Size(1920, 1080)
        val sizes = ArrayList<Size>()
        sizes.add(sel)
        videoSizes.filter { it.width.toLong() * it.height < sel.width.toLong() * sel.height }.take(5).forEach { sizes.add(it) }
        val f0 = fpsOpts[fpsIdx]
        val hdr = ArrayList<RecCfg>()
        if (profile == 3 && hlg10Available && !compat264) {
            for ((i, sz) in sizes.withIndex()) {
                if (videoCrop(sz) != null) continue   // the crop stage is 8-bit only
                val f = if (i == 0) f0 else min(f0, 30)
                hevcMain10Level(sz.width, sz.height, f)?.let { hdr.add(RecCfg(sz, f, true, true, it)) }
                if (f > 30) hevcMain10Level(sz.width, sz.height, 30)?.let { hdr.add(RecCfg(sz, 30, true, true, it)) }
            }
        }
        val sdr = ArrayList<RecCfg>()
        for ((i, sz) in sizes.withIndex()) {
            val f = if (i == 0) f0 else min(f0, 30)
            // The 8-bit Log profile deliberately uses AVC so the recorded stream stays 8-bit.
            if ((profile != 4 || forceHevc) && !compat264 && sizeOk("video/hevc", sz.width, sz.height, f)) sdr.add(RecCfg(sz, f, true))
            if (sizeOk("video/avc", sz.width, sz.height, f)) sdr.add(RecCfg(sz, f, false))
            if (f > 30 && sizeOk("video/avc", sz.width, sz.height, 30)) sdr.add(RecCfg(sz, 30, false))
        }
        // HDR candidates are tried first. If any camera/recorder combination is refused,
        // the existing SDR recorder remains available as a safe fallback.
        sdr.add(RecCfg(sel, min(f0, 30), false))
        sdr.add(RecCfg(Size(1920, 1080), 30, false))
        sdr.add(RecCfg(Size(1280, 720), 30, false))
        return (hdr + sdr).distinct()
    }

    private var recCands: List<RecCfg> = emptyList()

    /** The crop needed so this video size matches the frame on screen, in sensor orientation; null if none. */
    private fun videoCrop(size: Size): FrameMath.Crop? {
        val shown = frameRatioEff()
        if (shown <= 0f) return null
        val frame = if (mediaRotation() % 180 != 0) 1f / shown else shown
        val preview = choosePreview(size)
        val crop = FrameMath.crop(size.width.toFloat() / size.height, preview.width.toFloat() / preview.height, sensorAspect(0), frame)
        return if (crop.isFull) null else crop
    }

    /** The encoded video size for [crop], and the crop trimmed to exactly that shape so nothing is stretched. */
    private fun croppedOutput(cfg: RecCfg, crop: FrameMath.Crop): Pair<Size, FrameMath.Crop> {
        val mime = if (cfg.hevc) "video/hevc" else "video/avc"
        var size = FrameMath.encodeSize(cfg.size.width, cfg.size.height, crop, 2, 2)
        if (!sizeOk(mime, size.first, size.second, cfg.fps)) {
            size = FrameMath.encodeSize(cfg.size.width, cfg.size.height, crop, 16, 16)
            if (!sizeOk(mime, size.first, size.second, cfg.fps)) throw IllegalStateException("Encoder cannot record this frame size")
        }
        val shape = size.first.toFloat() / size.second
        var w = cfg.size.width * crop.fx
        var h = cfg.size.height * crop.fy
        if (w / h > shape) w = h * shape else h = w / shape
        return Size(size.first, size.second) to FrameMath.Crop(w / cfg.size.width, h / cfg.size.height)
    }

    /** audioMode: 0 none, 1 phone mic, 2 external mic (stereo 48k), 3 external mic (mono 48k). */
    private fun prepareOnce(cfg: RecCfg, audioMode: Int): Boolean {
        val mr = MediaRecorder()
        var uri: Uri? = null
        var pfd: ParcelFileDescriptor? = null
        val dev = if (audioMode >= 2) chosenAudio() else null
        var stage: FrameCropper? = null
        return try {
            val crop = videoCrop(cfg.size)
            if (crop != null && cfg.tenBit) throw IllegalStateException("10-bit video cannot be cropped")
            val cropped = crop?.let { croppedOutput(cfg, it) }
            val encoded = cropped?.first ?: cfg.size
            if (audioMode > 0) mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (dev != null) {
                if (dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO && !scoOn) {
                    @Suppress("DEPRECATION") audioMgr.startBluetoothSco()
                    scoOn = true
                    Thread.sleep(800)
                }
                mr.setPreferredDevice(dev)
            }
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            val out = openVideoOutput("FilTarPro_${stamp()}${ratioTag()}.mp4")
            uri = out.first; pfd = out.second
            mr.setOutputFile(pfd.fileDescriptor)
            val br = videoBitrateFor(cfg, encoded)
            mr.setVideoEncodingBitRate(br)
            mr.setVideoFrameRate(cfg.fps)
            mr.setVideoSize(encoded.width, encoded.height)
            mr.setVideoEncoder(if (cfg.hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            if (cfg.tenBit) {
                if (Build.VERSION.SDK_INT < 26 || !cfg.hevc || cfg.hevcLevel == 0) throw IllegalStateException("HEVC Main10 is unavailable")
                mr.setVideoEncodingProfileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10, cfg.hevcLevel)
            }
            if (audioMode > 0) {
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioEncodingBitRate(192_000)
                if (dev != null && dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) { mr.setAudioSamplingRate(16_000); mr.setAudioChannels(1) }
                else if (dev != null) { mr.setAudioSamplingRate(48_000); mr.setAudioChannels(if (audioMode == 2) 2 else 1) }
                else mr.setAudioSamplingRate(44_100)
            }
            mr.setOrientationHint(mediaRotation())
            if (videoOutputOnCard && cardNeedsSplit()) {
                mr.setMaxFileSize(4_000_000_000L)
                mr.setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)
                        ui.post { if (recording) { stopRecording(); toast("This card holds clips of up to 4 GB (FAT32). The clip was saved; start a new one.") } }
                }
            }
            mr.prepare()
            if (cropped != null) stage = FrameCropper(mr.surface, cfg.size.width, cfg.size.height, encoded.width, encoded.height, cropped.second)
            recorder = mr; recPfd = pfd; recUri = uri; cropper = stage
            true
        } catch (e: Exception) {
            stage?.release()
            try { mr.release() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
            uri?.let { deleteMedia(it) }
            false
        }
    }

    private fun startRecording(from: Int) {
        val d = device ?: return
        if (from == 0) recCands = buildCandidates()
        closeSession()
        var i = from
        while (i < recCands.size) {
            val cfg = recCands[i]
            val modes = if (chosenAudio() != null) intArrayOf(2, 3, 1, 0) else intArrayOf(1, 0)
            var okMode = -1
            for (m in modes) { if (prepareOnce(cfg, m)) { okMode = m; break } }
            if (okMode >= 0) { usedAudioMode = okMode; beginRecordSession(d, cfg, i); return }
            i++
        }
        toast(if (frameRatioEff() > 0f) "This phone could not record this aspect ratio. Try another ratio, a lower resolution, or Full frame."
            else "This phone's encoder refused every video setting")
        startPreviewSession()
    }

    private fun releaseCropper() {
        cropper?.release()
        cropper = null
    }

    private fun discardRecorder() {
        releaseCropper()
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null; recorderSurface = null
        try { recPfd?.close() } catch (_: Exception) {}
        recPfd = null
        recUri?.let { deleteMedia(it) }
        recUri = null
    }

    private fun beginRecordSession(d: CameraDevice, cfg: RecCfg, idx: Int) {
        val mr = recorder ?: return
        val input = cropper?.inputSurface ?: mr.surface
        recorderSurface = input
        val st = tv.surfaceTexture ?: run { discardRecorder(); return }
        previewSize = choosePreview(cfg.size)
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val ps = Surface(st); previewSurface = ps
        tv.post { configureTransform(); applyAspect() }
        curRec = cfg
        try {
            val outs = ArrayList<OutputConfiguration>().apply {
                add(OutputConfiguration(ps))
                val recordOutput = OutputConfiguration(input)
                if (cropper != null && Build.VERSION.SDK_INT >= 33)
                    recordOutput.setTimestampBase(OutputConfiguration.TIMESTAMP_BASE_MONOTONIC)
                if (cfg.tenBit) {
                    if (Build.VERSION.SDK_INT < 33) throw IllegalStateException("10-bit camera output requires Android 13 or newer")
                    recordOutput.setDynamicRangeProfile(DynamicRangeProfiles.HLG10)
                }
                add(recordOutput)
                monitorReader?.let { add(OutputConfiguration(it.surface)) }
            }
            val sc = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        recording = true
                        runOnUiThread { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED }
                        updateRepeating()
                        try {
                            mr.start()
                            cropper?.start()
                            if (cropper != null) toast("Recording in the selected aspect ratio")
                            recStartMs = SystemClock.elapsedRealtime()
                            runOnUiThread { recBtn.recording = true }
                            refreshInfo()
                            if (chosenAudio() != null && usedAudioMode < 2) toast("External mic could not be used. Recording with the phone mic.")
                            else if (usedAudioMode == 0) toast("Recording without audio")
                            if (cfg.tenBit) toast("Recording 10-bit HDR · HLG10 / HEVC Main10")
                            else if (profile == 3) toast(if (cropper != null) "10-bit HDR cannot be cropped. Recording 8-bit; choose Full frame for HDR."
                                else "This size/FPS combination could not use 10-bit HDR. Recording standard video instead.")
                            val chosen = videoSizes.getOrNull(videoIdx)
                            if (idx > 0 || (chosen != null && chosen != cfg.size)) toast("Recording ${cfg.size.width}x${cfg.size.height} ${cfg.fps}p (auto-adjusted for this phone's encoder)")
                        } catch (e: Exception) {
                            recording = false
                            discardRecorder(); closeSession()
                            startRecording(idx + 1)
                        }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        discardRecorder(); closeSession()
                        startRecording(idx + 1)
                    }
                })
            d.createCaptureSession(sc)
        } catch (e: Exception) {
            discardRecorder()
            startRecording(idx + 1)
        }
    }

    private fun stopRecording() { stopRecordingQuiet(); startPreviewSession(); toast("Video saved") }

    private fun stopRecordingQuiet() {
        val wasRec = recording
        recording = false
        try { session?.stopRepeating() } catch (_: Exception) {}
        releaseCropper()   // must let go of the encoder's surface before the recorder stops
        try { if (wasRec) recorder?.stop() } catch (_: RuntimeException) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null; recorderSurface = null
        try { recPfd?.close() } catch (_: Exception) {}
        recPfd = null
        recUri?.let { finishMedia(it) }; recUri = null
        curRec = null
        if (scoOn) { try { @Suppress("DEPRECATION") audioMgr.stopBluetoothSco() } catch (_: Exception) {}; scoOn = false }
        runOnUiThread { recBtn.recording = false; requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR }
        refreshInfo()
    }

    // =====================================================================
    // Misc helpers
    // =====================================================================
    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun createMedia(name: String, mime: String, collection: Uri, relPath: String): Uri {
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return contentResolver.insert(collection, cv)!!
    }

    private fun finishMedia(uri: Uri) {
        if (ExternalCard.isCardFile(this, uri)) return   // files on the card are complete as soon as they are closed
        val cv = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        contentResolver.update(uri, cv, null, null)
        loadThumb(uri)
    }

    private fun loadThumb(uri: Uri) {
        Thread {
            try {
                val b = contentResolver.loadThumbnail(uri, Size(192, 192), null)
                runOnUiThread { thumbView.setImageBitmap(b) }
            } catch (_: Exception) {}
        }.start()
    }

    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
}
