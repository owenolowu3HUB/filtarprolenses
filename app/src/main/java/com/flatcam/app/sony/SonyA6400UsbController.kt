package com.flatcam.app.sony

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import io.github.gallo.sonycamera.ptp.PtpConstants
import io.github.gallo.sonycamera.ptp.PtpTransport
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** Sony a6400 PC-Remote USB session and live-view/property bridge. */
class SonyA6400UsbController(context: Context) {
    companion object {
        const val SONY_VENDOR_ID = 0x054C
        const val A6400_PC_REMOTE_PRODUCT_ID = 0x0CAA
        const val ACTION_USB_PERMISSION = "com.filmtarget.filtarpro.SONY_USB_PERMISSION"
        const val PROP_ISO = 0xD21E
        const val PROP_SHUTTER = 0xD20D
        const val PROP_APERTURE = 0x5007
        const val PROP_EXPOSURE_COMP = 0x5010
        const val PROP_FOCUS_POINT = 0xD232
        const val PROP_WHITE_BALANCE = 0x5005
        const val PROP_FOCUS_MODE = 0x500A
        const val PROP_FOCUS_AREA = 0xD22C
        const val PROP_MOVIE_STATUS = 0xD21D
        const val FOCUS_MANUAL = 1L
        const val FOCUS_CONTINUOUS = 0x8004L
        const val FOCUS_DIRECT_MANUAL = 0x8006L
        const val AREA_FLEXIBLE_SPOT_M = 0x102L
        const val AREA_TRACKING_SPOT_M = 0x205L
        /** The a6400 changes these one click at a time, like turning a dial; it does not accept a typed value. */
        val STEPPED = setOf(PROP_ISO, PROP_SHUTTER, PROP_APERTURE, PROP_EXPOSURE_COMP)
        val STANDARD_FOCUS_MODES = listOf(1L, 2L, 0x8004L, 0x8005L, 0x8006L)
        val STANDARD_FOCUS_AREAS = listOf(1L, 2L, 3L, 0x101L, 0x102L, 0x103L, 0x104L,
            0x201L, 0x202L, 0x203L, 0x204L, 0x205L, 0x206L, 0x207L)
        private const val OP_SONY_AF_AREA_POSITION = 0xD2DC
        private const val LIVEVIEW_HANDLE = 0xFFFFC002.toInt()
        private const val OP_GET_OBJECT_INFO = 0x1008
        private const val OP_SONY_SDIO_CONNECT = 0x9201
        private const val OP_SONY_GET_EXT_DEVICE_INFO = 0x9202
        private const val OP_SONY_GET_ALL_DEVICE_PROP_DATA = 0x9209
        private const val OP_SONY_SET_PROP = 0x9205
        private const val OP_SONY_CONTROL = 0x9207
    }

    data class Setting(
        val code: Int,
        val dataType: Int,
        val writable: Boolean,
        val enabled: Boolean,
        val current: Any?,
        val choices: List<Any?>
    )

    private val appContext = context.applicationContext
    private val usb = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    @Volatile private var usbConnection: UsbDeviceConnection? = null
    @Volatile private var usbInterface: UsbInterface? = null
    @Volatile private var transport: PtpTransport? = null
    @Volatile private var liveThread: Thread? = null
    private val stopLive = AtomicBoolean(false)
    @Volatile var connected = false
        private set
    @Volatile var status: String = "Connect a Sony a6400 in USB PC Remote mode"
        private set
    @Volatile var model: String = ""
        private set
    @Volatile var properties: List<Setting> = emptyList()
        private set
    @Volatile var liveViewFps: Float = 0f
        private set
    @Volatile private var trackingFocusHeld = false
    @Volatile var movieRecording = false
        private set
    private val stepRequest = java.util.concurrent.atomic.AtomicInteger()
    private val stepLock = Any()

    fun setting(code: Int): Setting? = properties.firstOrNull { it.code == code }
    private fun numberOf(code: Int): Long? = (setting(code)?.current as? Number)?.toLong()

    fun sonyDevice(): UsbDevice? {
        val devices = usb.deviceList.values.filter { it.vendorId == SONY_VENDOR_ID }
        return devices.firstOrNull { it.productId == A6400_PC_REMOTE_PRODUCT_ID }
            ?: devices.firstOrNull()
    }

    fun hasPermission(device: UsbDevice) = usb.hasPermission(device)
    fun requestPermission(device: UsbDevice, pendingIntent: android.app.PendingIntent) = usb.requestPermission(device, pendingIntent)

    @Synchronized
    @Throws(IOException::class)
    fun connect(device: UsbDevice, onFrame: (ByteArray) -> Unit) {
        close()
        if (device.vendorId != SONY_VENDOR_ID) throw IOException("The connected USB device is not a Sony camera")
        if (device.productId != A6400_PC_REMOTE_PRODUCT_ID) {
            throw IOException("Sony camera found. Set MENU → USB Connection → PC Remote, then reconnect")
        }

        var chosen: UsbInterface? = null
        var bulkIn: UsbEndpoint? = null
        var bulkOut: UsbEndpoint? = null
        var interruptIn: UsbEndpoint? = null
        for (index in 0 until device.interfaceCount) {
            val iface = device.getInterface(index)
            if (iface.interfaceClass != UsbConstants.USB_CLASS_STILL_IMAGE) continue
            var candidateIn: UsbEndpoint? = null
            var candidateOut: UsbEndpoint? = null
            var candidateInterrupt: UsbEndpoint? = null
            for (epIndex in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(epIndex)
                when {
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN -> candidateIn = ep
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT -> candidateOut = ep
                    ep.type == UsbConstants.USB_ENDPOINT_XFER_INT && ep.direction == UsbConstants.USB_DIR_IN -> candidateInterrupt = ep
                }
            }
            if (candidateIn != null && candidateOut != null) {
                chosen = iface; bulkIn = candidateIn; bulkOut = candidateOut; interruptIn = candidateInterrupt; break
            }
        }
        val iface = chosen ?: throw IOException("Sony USB camera interface was not found")
        val connection = usb.openDevice(device) ?: throw IOException("Android could not open the camera. Check USB host/OTG support")
        if (!connection.claimInterface(iface, true)) {
            connection.close()
            throw IOException("Could not claim the Sony camera USB interface")
        }
        usbConnection = connection
        usbInterface = iface
        val ptp = PtpTransport(connection, bulkOut!!, bulkIn!!, interruptIn)
        transport = ptp
        ptp.resetTransactionId()

        try {
            // Follow the a6400's normal PTP startup sequence. A USB class
            // DeviceReset here is unnecessary for a fresh host connection and
            // can leave this body rejecting the first standard PTP request.
            status = "Opening Sony PC Remote session…"
            openPtpSession(ptp)

            // The a6400's working USB sequence requests standard DeviceInfo
            // before starting Sony SDIO. This is transaction 1 after the
            // required OpenSession transaction 0, leaving SDIO phase 1 at 2.
            status = "Reading Sony camera information…"
            val info = ptp.sendCommandWithData(PtpConstants.OP_GET_DEVICE_INFO)
            if (!info.isSuccess || info.data.isEmpty()) {
                throw IOException("Sony camera information request failed (${PtpConstants.responseCodeName(info.responseCode)}; PTP transaction ${info.transactionId}). Check that Ctrl w/ Smartphone is Off and USB Connection is PC Remote.")
            }
            model = findModel(info.data).ifBlank { "Sony ILCE-6400" }

            status = "Starting Sony remote control…"
            // SDIOConnect phases 1 and 2 have a PTP data-in phase on Sony Alpha
            // bodies. Read those containers fully before sending the next
            // command; treating them as response-only commands desynchronizes
            // the bulk-IN pipe and makes GetExtDeviceInfo return General Error.
            val phase1 = ptp.sendCommandWithData(OP_SONY_SDIO_CONNECT, 1, 0, 0)
            if (!phase1.isSuccess) {
                val setupHint = if (phase1.responseCode == PtpConstants.RESP_GENERAL_ERROR) {
                    ". On the a6400, set MENU → Network → Ctrl w/ Smartphone → Off, then reconnect"
                } else ""
                throw IOException("Sony PC Remote handshake phase 1 failed (${PtpConstants.responseCodeName(phase1.responseCode)})$setupHint")
            }
            val phase2 = ptp.sendCommandWithData(OP_SONY_SDIO_CONNECT, 2, 0, 0)
            if (!phase2.isSuccess) {
                throw IOException("Sony PC Remote handshake phase 2 failed (${PtpConstants.responseCodeName(phase2.responseCode)})")
            }
            val extension = ptp.sendCommandWithData(OP_SONY_GET_EXT_DEVICE_INFO, 200)
            if (!extension.isSuccess) {
                throw IOException("Sony PC Remote device-info handshake failed (${PtpConstants.responseCodeName(extension.responseCode)})")
            }
            // Phases 1 and 2 initialize SDIO. Phase 3 is an exit/close phase
            // and can stall the a6x00 USB pipe, so do not send it at connect.
            // Give the USB host camera control while connected; always release it in close().
            try { ptp.sendCommandWithDataOut(OP_SONY_SET_PROP, byteArrayOf(1), 0xD25A) } catch (_: Exception) {}

            // Ask the body for the property list before exposing controls. This is best-effort;
            // preview can still run if the camera firmware omits its settings table.
            properties = try { parseSettings(ptp.sendCommandWithData(OP_SONY_GET_ALL_DEVICE_PROP_DATA, 0).data) }
            catch (_: Exception) { emptyList() }
            movieRecording = (properties.firstOrNull { it.code == 0xD21D }?.current as? Number)?.toLong() == 1L
            connected = true
            status = "Connected · $model"
            startLiveView(ptp, onFrame)
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    /**
     * Open the PTP session with recovery for Sony bodies that are still
     * clearing PC Remote state from the previous connection. In particular,
     * the a6x00 family can return 0x2002 briefly after USB reconnect.
     */
    @Throws(IOException::class)
    private fun openPtpSession(ptp: PtpTransport) {
        fun open(): io.github.gallo.sonycamera.ptp.PtpResponse {
            ptp.resetTransactionId()
            return ptp.sendCommand(
                operationCode = PtpConstants.OP_OPEN_SESSION,
                params = *intArrayOf(1)
            )
        }

        var response = open()
        if (response.isSuccess) return

        // Sony requires the session ID in CloseSession even though standard
        // PTP marks that operation as parameterless. Omitting it can leave
        // the old session open and make every subsequent OpenSession fail.
        if (response.responseCode == 0x201E) {
            try {
                ptp.sendCommand(
                    operationCode = PtpConstants.OP_CLOSE_SESSION,
                    params = *intArrayOf(1)
                )
            } catch (_: Exception) { }
            Thread.sleep(250)
            response = open()
            if (response.isSuccess) return
        }

        val retryDelaysMs = longArrayOf(2000, 2500, 3000)
        for ((attempt, delayMs) in retryDelaysMs.withIndex()) {
            if (response.responseCode != PtpConstants.RESP_GENERAL_ERROR &&
                response.responseCode != PtpConstants.RESP_DEVICE_BUSY &&
                response.responseCode != 0x201E) break

            status = "Sony is resetting PC Remote… retry ${attempt + 1}/${retryDelaysMs.size}"
            Thread.sleep(delayMs)

            if (response.responseCode == 0x201E) {
                try {
                    ptp.sendCommand(
                        operationCode = PtpConstants.OP_CLOSE_SESSION,
                        params = *intArrayOf(1)
                    )
                } catch (_: Exception) { }
            }
            response = open()
            if (response.isSuccess) return
        }

        val code = "0x${response.responseCode.toString(16).uppercase().padStart(4, '0')}"
        throw IOException("PTP session failed: ${PtpConstants.responseCodeName(response.responseCode)} ($code). Turn PC Remote off and on, then reconnect the USB cable.")
    }

    @Synchronized
    fun close() {
        stopLive.set(true)
        try { liveThread?.join(150) } catch (_: Exception) {}
        liveThread = null
        val ptp = transport
        if (ptp != null) {
            try { if (trackingFocusHeld) sendControl(0xD2C1, 1) } catch (_: Exception) {}
            trackingFocusHeld = false
            try { ptp.sendCommandWithDataOut(OP_SONY_SET_PROP, byteArrayOf(0), 0xD25A) } catch (_: Exception) {}
            try { ptp.sendCommand(operationCode = PtpConstants.OP_CLOSE_SESSION, params = *intArrayOf(1)) } catch (_: Exception) {}
        }
        connected = false
        focusMoved()
        properties = emptyList()
        liveViewFps = 0f
        transport = null
        val connection = usbConnection
        val iface = usbInterface
        usbConnection = null
        usbInterface = null
        try { if (connection != null && iface != null) connection.releaseInterface(iface) } catch (_: Exception) {}
        try { connection?.close() } catch (_: Exception) {}
        status = "Disconnected"
    }

    fun refreshSettings() {
        val ptp = transport ?: return
        properties = parseSettings(ptp.sendCommandWithData(OP_SONY_GET_ALL_DEVICE_PROP_DATA, 0).data)
        numberOf(PROP_FOCUS_MODE)?.let { if (it != FOCUS_MANUAL) focusMoved() }
        (properties.firstOrNull { it.code == 0xD21D }?.current as? Number)?.toLong()?.let { movieRecording = it == 1L }
    }

    @Throws(IOException::class)
    fun setSetting(setting: Setting, value: Any?) {
        val ptp = transport ?: throw IOException("Camera is disconnected")
        if (setting.code in STEPPED) {
            stepTo(setting, (value as? Number)?.toLong() ?: throw IOException("Unsupported value for this setting"))
            return
        }
        val payload = encodeValue(setting.dataType, value)
        val response = ptp.sendCommandWithDataOut(OP_SONY_SET_PROP, payload, setting.code)
        if (!response.isSuccess) throw IOException("Camera rejected ${settingName(setting.code)} (${PtpConstants.responseCodeName(response.responseCode)})")
        refreshSettings()
    }

    @Throws(IOException::class)
    fun stepExposure(code: Int, direction: Int) {
        val ptp = transport ?: throw IOException("Camera is disconnected")
        if (code !in STEPPED) throw IOException("Unsupported exposure control")
        sendStep(ptp, code, if (direction >= 0) 1 else -1)
        Thread.sleep(80)
        refreshSettings()
    }

    private fun sendStep(ptp: PtpTransport, code: Int, offset: Int) {
        val response = ptp.sendCommandWithDataOut(OP_SONY_CONTROL, byteArrayOf(offset.toByte()), code)
        if (!response.isSuccess) throw IOException("Camera rejected ${settingName(code)} (${PtpConstants.responseCodeName(response.responseCode)})")
    }

    /** Call before queuing a newer value, so a slow earlier walk toward an old value gives up. */
    fun supersedeStepping() { stepRequest.incrementAndGet() }

    /**
     * Walks a stepped property to [target], reading the camera back after every move. It learns which direction
     * is "up" from what the camera does, and reports failure instead of assuming the change worked.
     */
    private fun stepTo(setting: Setting, target: Long) {
        val ticket = stepRequest.get()
        synchronized(stepLock) {
            val code = setting.code
            var polarity = 1           // which way a positive click moves through the list
            var learned = false
            var stalls = 0
            var overshoots = 0
            for (attempt in 0 until 90) {
                if (ticket != stepRequest.get()) return
                val ptp = transport ?: throw IOException("Camera is disconnected")
                val before = numberOf(code) ?: throw IOException("The camera stopped reporting ${settingName(code)}")
                if (sameValue(code, before, target)) return
                val choices = (this.setting(code)?.choices?.takeIf { it.isNotEmpty() } ?: setting.choices)
                    .mapNotNull { (it as? Number)?.toLong() }
                val at = choices.indexOfFirst { sameValue(code, it, before) }
                val goal = choices.indexOfFirst { sameValue(code, it, target) }
                if (at < 0 || goal < 0) throw IOException("The camera's list for ${settingName(code)} changed. Use − / + instead.")
                val toward = if (goal > at) 1 else -1
                val size = if (learned) kotlin.math.abs(goal - at).coerceAtMost(3) else 1
                val click = toward * polarity * size
                sendStep(ptp, code, click)
                var after = before
                for (poll in 0 until 15) {
                    Thread.sleep(80)
                    refreshSettings()
                    after = numberOf(code) ?: before
                    if (after != before) break
                }
                if (after == before) {
                    if (++stalls >= 2) {
                        // at the end of the dial the other direction is the only one that can move
                        if (!learned && stalls == 2) polarity = -polarity
                        else throw IOException("The camera did not change ${settingName(code)}. Set the mode dial to M (or a mode that allows it) and check Auto ISO.")
                    }
                    continue
                }
                stalls = 0
                val now = choices.indexOfFirst { sameValue(code, it, after) }
                if (now < 0) continue
                if (now != at) { polarity = if ((now - at > 0) == (click > 0)) 1 else -1; learned = true }
                if (now != goal && (goal - now > 0) != (goal - at > 0) && ++overshoots >= 4) break
            }
            if (numberOf(code)?.let { sameValue(code, it, target) } != true)
                throw IOException("${settingName(code)} stopped at ${formatSetting(code, numberOf(code))}")
        }
    }

    private fun sameValue(code: Int, a: Long, b: Long): Boolean =
        if (code == PROP_ISO) (a and 0xFFFFFFFFL) == (b and 0xFFFFFFFFL) else a == b

    /** Writes a setting and reads it back. False means the camera did not take it. */
    fun setVerified(code: Int, value: Long): Boolean {
        val ptp = transport ?: throw IOException("Camera is disconnected")
        if (numberOf(code) == value) return true
        val type = setting(code)?.dataType ?: 4
        val response = ptp.sendCommandWithDataOut(OP_SONY_SET_PROP, encodeValue(type, value), code)
        if (!response.isSuccess) return false
        for (poll in 0 until 10) {
            Thread.sleep(120)
            refreshSettings()
            if (numberOf(code) == value) return true
        }
        return false
    }

    /** Manual focus must be MF or DMF for the focus motor to follow NEAR / FAR. True if the mode was switched. */
    fun ensureManualFocus(): Boolean {
        val mode = numberOf(PROP_FOCUS_MODE)
        if (mode == FOCUS_MANUAL || mode == FOCUS_DIRECT_MANUAL) return false
        if (!setVerified(PROP_FOCUS_MODE, FOCUS_MANUAL))
            throw IOException("Could not switch the camera to manual focus. Check the lens AF/MF switch.")
        return true
    }

    /**
     * Counts everything that can move the lens apart from the calibrated focus control (autofocus, mode changes,
     * plain NEAR / FAR nudges, reconnecting). A change means any counted lens position is no longer valid.
     */
    @Volatile var focusEpoch = 0
        private set
    fun focusMoved() { focusEpoch++ }

    /** Autofocus needs an AF mode. Switches from manual focus to Continuous AF; true if it switched. */
    fun ensureAutoFocus(): Boolean {
        if (numberOf(PROP_FOCUS_MODE) != FOCUS_MANUAL) return false
        if (!setVerified(PROP_FOCUS_MODE, FOCUS_CONTINUOUS))
            throw IOException("Could not switch the camera to autofocus. Check the lens AF/MF switch.")
        return true
    }

    /** One nudge of the focus motor: -7..7, larger moves further. [tracked] is set by the calibrated control. */
    fun driveFocus(step: Int, tracked: Boolean = false) {
        val ptp = transport ?: throw IOException("Camera is disconnected")
        val value = step.coerceIn(-7, 7)
        if (value == 0) return
        if (!tracked) focusMoved()
        val response = ptp.sendCommandWithDataOut(OP_SONY_CONTROL, littleEndian(value.toLong(), 2), 0xD2D1)
        if (!response.isSuccess) throw IOException("Camera rejected the focus move (${PtpConstants.responseCodeName(response.responseCode)})")
    }

    fun isSpotArea(area: Long?) = area != null && (area in 0x101L..0x104L || area in 0x204L..0x207L)

    /** Moves the Flexible Spot box. x is 0..639 and y is 0..426, as in the live view. */
    fun setAreaPosition(x: Int, y: Int): Boolean {
        val ptp = transport ?: return false
        val tall = (y.coerceIn(0, 426) * 479) / 426
        val packed = (x.coerceIn(0, 639).toLong() shl 16) or tall.toLong()
        return try { ptp.sendCommandWithDataOut(OP_SONY_CONTROL, littleEndian(packed, 4), OP_SONY_AF_AREA_POSITION).isSuccess }
        catch (_: Exception) { false }
    }

    /** Remote touch first; if the camera refuses and a spot area is active, move the spot there instead. */
    fun pointFocus(x: Int, y: Int): Boolean =
        sendRemoteTouch(x, y) || (isSpotArea(numberOf(PROP_FOCUS_AREA)) && setAreaPosition(x, y))

    /** Keeps the shutter half-pressed so continuous AF stays active. */
    fun holdFocus() {
        if (!trackingFocusHeld) focusDown()
        trackingFocusHeld = true
    }

    @Throws(IOException::class)
    fun moveFocusPoint(x: Int, y: Int) {
        val ptp = transport ?: throw IOException("Camera is disconnected")
        val packed = ((x.coerceIn(0, 639).toLong() and 0xFFFF) shl 16) or (y.coerceIn(0, 426).toLong() and 0xFFFF)
        val response = ptp.sendCommandWithDataOut(OP_SONY_SET_PROP, littleEndian(packed, 4), PROP_FOCUS_POINT)
        if (!response.isSuccess) throw IOException("Tap-to-focus failed (${PtpConstants.responseCodeName(response.responseCode)})")
    }

    /** Move the focus frame and issue a short shutter half-press to start autofocus. */
    @Throws(IOException::class)
    fun autofocusAt(x: Int, y: Int) {
        ensureAutoFocus()
        if (trackingFocusHeld) { focusUp(); trackingFocusHeld = false }
        if (!pointFocus(x, y)) throw IOException("The camera refused the focus point. In TRACKING SETUP choose a Flexible Spot focus area, then try again.")
        focusDown()
        // long enough for continuous AF to finish travelling, including from the far end
        try { Thread.sleep(900) } finally { focusUp() }
    }

    /** Keep the camera's half-press active while retargeting its configured subject tracking. */
    @Throws(IOException::class)
    fun setTrackingAt(x: Int, y: Int, enabled: Boolean) {
        if (!enabled) {
            try { sendControl(0xD2E5, 0) } catch (_: Exception) {}
            if (trackingFocusHeld) focusUp()
            trackingFocusHeld = false
            return
        }
        if (!pointFocus(x, y)) throw IOException("The camera refused the tracking point. Open TRACKING SETUP, or choose App follow.")
        holdFocus()
    }

    /** Start or stop movie recording on the a6400; the file is written by the camera to its card. */
    @Throws(IOException::class)
    fun setMovieRecording(start: Boolean) {
        refreshSettings()
        if (movieRecording == start) return
        // The movie button uses the same convention as the shutter button: 2 = pressed, 1 = released.
        sendControl(0xD2C8, if (start) 2 else 1)
        val first = waitForMovie(start)
        if (first == null) { movieRecording = start; return }   // this camera does not report its state
        if (first) return
        // Some firmware treats it as a push button that toggles, so give one full press.
        sendControl(0xD2C8, 2)
        Thread.sleep(150)
        sendControl(0xD2C8, 1)
        if (waitForMovie(start) == true) return
        throw IOException(if (start) "The camera did not start recording. Check that a memory card with free space is inserted and the mode allows movies."
            else "The camera did not confirm that recording stopped. Check the camera's red light, or press its MOVIE button.")
    }

    private fun waitForMovie(wanted: Boolean): Boolean? {
        for (poll in 0 until 15) {
            Thread.sleep(150)
            refreshSettings()
            if (setting(PROP_MOVIE_STATUS) == null) return null
            if (movieRecording == wanted) return true
        }
        return false
    }

    /** Sony Remote Touch operation. The fallback focus-magnifier property is not a touch AF point. */
    private fun sendRemoteTouch(x: Int, y: Int): Boolean {
        val ptp = transport ?: return false
        val touchEnabled = properties.firstOrNull { it.code == 0xD284 }
        if (touchEnabled != null && touchEnabled.writable && (touchEnabled.current as? Number)?.toLong() != 1L) {
            try { setSetting(touchEnabled, 1L) } catch (_: Exception) { return false }
        }
        val remoteY = ((y.coerceIn(0, 426) / 426f) * 479f).toInt()
        val packed = ((x.coerceIn(0, 639).toLong() and 0xFFFF) shl 16) or (remoteY.toLong() and 0xFFFF)
        return try {
            val response = ptp.sendCommandWithDataOut(OP_SONY_CONTROL, littleEndian(packed, 4), 0xD2E4)
            response.isSuccess
        } catch (_: Exception) { false }
    }

    @Throws(IOException::class)
    fun focusDown() = sendControl(0xD2C1, 2)

    @Throws(IOException::class)
    fun focusUp() = sendControl(0xD2C1, 1)

    @Throws(IOException::class)
    fun takePhoto() {
        sendControl(0xD2C1, 2)
        Thread.sleep(350)
        sendControl(0xD2C2, 2)
        Thread.sleep(150)
        sendControl(0xD2C2, 1)
        sendControl(0xD2C1, 1)
    }

    private fun sendControl(code: Int, value: Int) {
        val ptp = transport ?: throw IOException("Camera is disconnected")
        // a shutter half-press can run autofocus unless the camera is in manual focus
        if (code == 0xD2C1 && value == 2 && numberOf(PROP_FOCUS_MODE) != FOCUS_MANUAL) focusMoved()
        val response = ptp.sendCommandWithDataOut(OP_SONY_CONTROL, littleEndian(value.toLong(), 2), code)
        if (!response.isSuccess) throw IOException("Camera rejected control (${PtpConstants.responseCodeName(response.responseCode)})")
    }

    private fun startLiveView(ptp: PtpTransport, onFrame: (ByteArray) -> Unit) {
        stopLive.set(false)
        liveThread = Thread({
            var frameCount = 0
            var rateStart = System.currentTimeMillis()
            var lastFrameAt = System.currentTimeMillis()
            var lastRecoveryAt = 0L
            var consecutiveErrors = 0
            var refreshLiveViewObjectMetadata = false
            while (!stopLive.get() && connected && transport === ptp) {
                try {
                    val requestStartedAt = System.currentTimeMillis()
                    if (refreshLiveViewObjectMetadata) {
                        // Some PC-Remote firmware exposes the virtual frame
                        // as a changing PTP object and expects its info to be
                        // refreshed before each subsequent image request.
                        ptp.sendCommandWithData(OP_GET_OBJECT_INFO, LIVEVIEW_HANDLE)
                    }
                    var result = ptp.sendCommandWithData(PtpConstants.OP_GET_OBJECT, LIVEVIEW_HANDLE)
                    if (result.responseCode == PtpConstants.RESP_GENERAL_ERROR) {
                        // Some Alpha bodies need the virtual live-view object
                        // metadata refreshed after a dropped frame. Re-query
                        // it and retry the frame once before treating this as
                        // a stream stall.
                        val objectInfo = ptp.sendCommandWithData(OP_GET_OBJECT_INFO, LIVEVIEW_HANDLE)
                        if (objectInfo.isSuccess) {
                            refreshLiveViewObjectMetadata = true
                            result = ptp.sendCommandWithData(PtpConstants.OP_GET_OBJECT, LIVEVIEW_HANDLE)
                        }
                    }
                    if (result.isSuccess) {
                        val jpeg = extractJpeg(result.data)
                        if (jpeg != null) {
                            onFrame(jpeg)
                            frameCount++
                            consecutiveErrors = 0
                            val now = System.currentTimeMillis()
                            lastFrameAt = now
                            if (status.startsWith("Live view")) status = "Connected · $model"
                            if (now - rateStart >= 1500) {
                                liveViewFps = frameCount * 1000f / (now - rateStart)
                                frameCount = 0
                                rateStart = now
                            }
                            // Sony USB live view is camera-paced. Avoid
                            // hammering GetObject between available frames.
                            val remainingPace = 30L - (now - requestStartedAt)
                            if (remainingPace > 0) Thread.sleep(remainingPace)
                        } else {
                            consecutiveErrors++
                        }
                    } else {
                        consecutiveErrors++
                        if (result.responseCode != PtpConstants.RESP_ACCESS_DENIED &&
                            result.responseCode != PtpConstants.RESP_DEVICE_BUSY &&
                            (consecutiveErrors == 1 || consecutiveErrors % 10 == 0)
                        ) {
                            status = "Live view retrying · ${PtpConstants.responseCodeName(result.responseCode)}"
                        }
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastFrameAt >= 1800 && now - lastRecoveryAt >= 1800) {
                        lastRecoveryAt = now
                        status = "Live view recovering…"
                        // Clear only after a time-based frame stall. Sporadic
                        // camera-busy replies are normal and should not reset
                        // a healthy PTP session.
                        try { ptp.clearEndpoints() } catch (_: Exception) { }
                        try { Thread.sleep(120) } catch (_: InterruptedException) { break }
                    } else if (consecutiveErrors > 0) {
                        val pause = if (result.responseCode == PtpConstants.RESP_ACCESS_DENIED ||
                            result.responseCode == PtpConstants.RESP_DEVICE_BUSY) 12L else 60L
                        Thread.sleep(pause)
                    }
                } catch (e: Exception) {
                    if (!stopLive.get()) status = "Live view retrying · ${e.message ?: "USB timeout"}"
                    val now = System.currentTimeMillis()
                    if (now - lastFrameAt >= 1800 && now - lastRecoveryAt >= 1800) {
                        lastRecoveryAt = now
                        status = "Live view recovering…"
                        try { ptp.clearEndpoints() } catch (_: Exception) { }
                    }
                    try { Thread.sleep(80) } catch (_: InterruptedException) { break }
                }
            }
        }, "filtar-sony-liveview").apply { isDaemon = true; start() }
    }

    private fun extractJpeg(data: ByteArray): ByteArray? {
        var start = -1
        for (i in 0 until data.size - 1) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte()) { start = i; break }
        }
        if (start < 0) return null
        for (i in data.size - 2 downTo start + 1) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD9.toByte()) return data.copyOfRange(start, i + 2)
        }
        return null
    }

    private fun parseSettings(data: ByteArray): List<Setting> {
        if (data.size < 10) return emptyList()
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val countLong = b.long
        val count = countLong.coerceIn(0, 1000).toInt()
        val out = ArrayList<Setting>(count)
        repeat(count) {
            if (b.remaining() < 6) return@repeat
            val code = b.short.toInt() and 0xFFFF
            val type = b.short.toInt() and 0xFFFF
            val writable = (b.get().toInt() and 0xFF) != 0
            val enabled = (b.get().toInt() and 0xFF) != 0
            readValue(b, type)
            val currentValue = readValue(b, type)
            if (b.remaining() < 1) return@repeat
            val form = b.get().toInt() and 0xFF
            val choices = when (form) {
                1 -> { readValue(b, type); readValue(b, type); readValue(b, type); emptyList() }
                2 -> {
                    if (b.remaining() < 2) emptyList() else {
                        val n = b.short.toInt() and 0xFFFF
                        if (n > 2048) throw IOException("Camera settings table is malformed")
                        List(n) { readValue(b, type) }
                    }
                }
                else -> emptyList()
            }
            if (code != 0 && currentValue != null) out += Setting(code, type, writable, enabled, currentValue, choices)
        }
        return out.distinctBy { it.code }.sortedBy { settingName(it.code).lowercase() }
    }

    private fun readValue(b: ByteBuffer, type: Int): Any? = when (type) {
        1 -> b.get().toLong()
        2 -> (b.get().toInt() and 0xFF).toLong()
        3 -> b.short.toLong()
        4 -> (b.short.toInt() and 0xFFFF).toLong()
        5 -> b.int.toLong()
        6 -> b.int.toLong() and 0xFFFFFFFFL
        7, 8 -> b.long
        0xFFFF -> readPtpString(b)
        in 0x4001..0x4008 -> {
            val length = b.int.toLong() and 0xFFFFFFFFL
            if (length > 4096) throw IOException("Camera property array too large")
            repeat(length.toInt()) { readValue(b, type and 0xFF) }
            length
        }
        else -> throw IOException("Unsupported Sony PTP property type 0x${type.toString(16)}")
    }

    private fun readPtpString(b: ByteBuffer): String {
        val chars = b.get().toInt() and 0xFF
        if (chars == 0) return ""
        val bytes = ByteArray(chars * 2)
        b.get(bytes)
        return String(bytes, Charsets.UTF_16LE).trimEnd('\u0000')
    }

    private fun encodeValue(type: Int, value: Any?): ByteArray {
        if (type == 0xFFFF && value is String) {
            val clean = value.take(254)
            val encoded = clean.toByteArray(Charsets.UTF_16LE)
            return byteArrayOf((clean.length + 1).toByte()) + encoded + byteArrayOf(0, 0)
        }
        val number = (value as? Number)?.toLong() ?: throw IOException("Unsupported value for this setting")
        val size = when (type) { 1, 2 -> 1; 3, 4 -> 2; 5, 6 -> 4; 7, 8 -> 8; else -> throw IOException("Unsupported setting format") }
        return littleEndian(number, size)
    }

    private fun littleEndian(value: Long, size: Int): ByteArray = ByteArray(size).also { b ->
        repeat(size) { i -> b[i] = (value ushr (8 * i)).toByte() }
    }

    private fun findModel(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val text = String(data, Charsets.ISO_8859_1)
        return Regex("ILCE[- ]?\\d{3,4}", RegexOption.IGNORE_CASE).find(text)?.value ?: ""
    }

    fun settingName(code: Int): String = when (code) {
        0x5001 -> "Battery level"
        0x5002 -> "Camera operation mode"
        0x5003 -> "Image size"
        0x5004 -> "Image quality"
        0x5005 -> "White balance"
        0x5006 -> "Color correction"
        0x5007 -> "Aperture"
        0x5008 -> "Lens focal length"
        0x5009 -> "Focus distance"
        0x500A -> "Focus mode"
        0x500B -> "Metering mode"
        0x500C -> "Flash mode"
        0x500D -> "Exposure time"
        0x500E -> "Exposure mode"
        0x500F -> "ISO sensitivity"
        PROP_EXPOSURE_COMP -> "Exposure compensation"
        0x5011 -> "Camera date and time"
        0x5012 -> "Capture delay"
        0x5013 -> "Drive mode"
        0x5014 -> "Contrast"
        0x5015 -> "Sharpness"
        0x5016 -> "Digital zoom"
        0x5017 -> "Picture effect"
        PROP_SHUTTER -> "Shutter speed"
        PROP_ISO -> "ISO"
        0xD200 -> "Exposure fine adjustment"
        0xD201 -> "Dynamic range optimizer"
        0xD203 -> "JPEG image size"
        0xD20F -> "White balance color temperature"
        0xD210 -> "White balance color filter"
        0xD211 -> "Photo aspect ratio"
        0xD213 -> "Autofocus status"
        0xD215 -> "Photo transfer status"
        0xD216 -> "Exposure index"
        0xD218 -> "Camera battery level"
        0xD21B -> "Creative style / picture effect"
        0xD21C -> "White balance fine tune"
        0xD21D -> "Movie recording status"
        0xD221 -> "Live view status"
        0xD222 -> "Photo save destination"
        0xD224 -> "Exposure compensation"
        0xD231 -> "Live view exposure effect"
        0xD24E -> "White balance lock"
        0xD250 -> "Interval recording status"
        0xD22C -> "Focus area"
        0xD26A -> "Live-view quality"
        0xD241 -> "Movie file format"
        0xD242 -> "Movie record setting"
        0xD283 -> "Touch operation"
        0xD284 -> "Remote touch enable"
        0xD214 -> "Zoom position"
        0xD2C8 -> "Movie recording"
        0xD2D1 -> "Manual focus drive"
        else -> "Other camera setting"
    }

    fun formatSetting(code: Int, value: Any?): String {
        val v = (value as? Number)?.toLong() ?: return value?.toString() ?: "—"
        return when (code) {
            PROP_ISO -> if ((v and 0xFFFFFF) == 0xFFFFFFL) "AUTO" else "ISO $v"
            PROP_APERTURE -> if (v > 0) "f/${"%.1f".format(v / 100.0).trimEnd('0').trimEnd('.')}" else "—"
            PROP_SHUTTER -> {
                val num = (v ushr 16) and 0xFFFF
                val den = v and 0xFFFF
                when { den == 0L -> "BULB"; num == 1L && den > 1 -> "1/$den"; else -> "${"%.1f".format(num.toDouble() / den)}s" }
            }
            PROP_EXPOSURE_COMP -> {
                val ev = (v.toShort().toInt()) / 1000.0
                "${if (ev > 0) "+" else ""}${"%.1f".format(ev)} EV"
            }
            0x5005 -> when (v.toInt()) {
                1 -> "Manual"; 2 -> "Auto WB"; 3 -> "One-push WB"
                4 -> "Daylight"; 5 -> "Fluorescent"; 6 -> "Tungsten"; 7 -> "Flash"
                0x8001 -> "Fluor. warm white"; 0x8002 -> "Fluor. cool white"
                0x8003 -> "Fluor. day white"; 0x8004 -> "Fluor. daylight"
                0x8010 -> "Cloudy"; 0x8011 -> "Shade"; 0x8012 -> "Colour temp."
                else -> "White balance option ${enumIndex(code, v)}"
            }
            0x500A -> when (v.toInt()) {
                1 -> "Manual focus"; 2 -> "Single AF"; 0x8004 -> "Continuous AF"; 0x8005 -> "Automatic AF"
                0x8006 -> "Direct manual (DMF)"
                else -> "Focus mode option ${enumIndex(code, v)}"
            }
            0x500E -> when (v.toInt()) {
                1 -> "Manual exposure"; 2 -> "Program auto"; 3 -> "Aperture priority"; 4 -> "Shutter priority"
                else -> "Exposure mode option ${enumIndex(code, v)}"
            }
            0x500B -> "Metering option ${enumIndex(code, v)}"
            0x5013 -> "Drive option ${enumIndex(code, v)}"
            0xD200, 0xD224 -> "${if (v > 0) "+" else ""}${"%.1f".format(v / 1000.0)} EV"
            0xD201 -> when (v.toInt()) {
                1 -> "Off"; 16 -> "Auto"; in 17..22 -> "Level ${v.toInt() - 16}"; 31 -> "Auto HDR"
                else -> "DRO option ${enumIndex(code, v)}"
            }
            0xD20F -> if (v in 2000L..14000L) "$v K" else "Color temperature option ${enumIndex(code, v)}"
            0xD213 -> when (v.toInt()) { 1 -> "Focusing"; 2 -> "In focus"; 3 -> "Focus failed"; else -> "Autofocus status" }
            0xD214 -> if (v > 1000000L) "${"%.1f".format(v / 1_000_000.0)} mm" else "Lens position"
            0xD218 -> "$v%"
            0xD21D -> when (v.toInt()) { 0 -> "Stopped"; 1 -> "Recording"; 2 -> "Paused"; else -> "Movie status" }
            0xD222 -> when (v.toInt()) { 1 -> "Card + connected device"; 16 -> "Memory card"; 17 -> "Connected device"; else -> "Save destination option ${enumIndex(code, v)}" }
            0xD231 -> when (v.toInt()) { 1 -> "Setting effect on"; 2 -> "Setting effect off"; else -> "Live view option ${enumIndex(code, v)}" }
            0xD24E, 0xD284 -> if (v == 1L) "Enabled" else "Disabled"
            0xD221 -> when (v.toInt()) { 0 -> "Off"; 1 -> "Active"; 2 -> "Starting"; else -> "Live view status" }
            0xD2D1 -> "Focus step $v"
            0xD22C -> when (v.toInt()) {
                1 -> "Wide"; 2 -> "Zone"; 3 -> "Center"; 0x101 -> "Flexible Spot S"; 0x102 -> "Flexible Spot M"
                0x103 -> "Flexible Spot L"; 0x104 -> "Expanded Spot"; 0x201 -> "Tracking Wide"; 0x202 -> "Tracking Zone"
                0x203 -> "Tracking Center"; 0x204 -> "Tracking Spot S"; 0x205 -> "Tracking Spot M"
                0x206 -> "Tracking Spot L"; 0x207 -> "Tracking Expanded Spot"; else -> "Focus area option ${enumIndex(code, v)}"
            }
            else -> "Option ${enumIndex(code, v)}"
        }
    }

    private fun enumIndex(code: Int, value: Long): Int = (properties.firstOrNull { it.code == code }?.choices
        ?.indexOfFirst { (it as? Number)?.toLong() == value } ?: -1).let { if (it >= 0) it + 1 else value.toInt().coerceAtLeast(1) }
}
