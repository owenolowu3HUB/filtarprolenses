package com.filmtarget.filtarview

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/** Surface decoder for FilTarPro's low-latency AVC monitor stream. */
class H264VideoDecoder(private val onKeyFrameNeeded: () -> Unit = {}) {
    private val renderThread = HandlerThread("filtar-h264-render").apply { start() }
    private val renderHandler = Handler(renderThread.looper)
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var csd0: ByteArray? = null
    private var csd1: ByteArray? = null
    private var pendingKeyFrame: Pair<ByteArray, Long>? = null
    @Volatile private var awaitingKeyFrame = true
    @Volatile private var lastKeyFrameRequestAtMs = 0L
    private var released = false
    private var drainRunning: AtomicBoolean? = null
    private var drainThread: Thread? = null
    @Volatile var renderedFrames: Long = 0L
        private set
    @Volatile var lastRenderedAtMs: Long = 0L
        private set
    @Volatile var inputFrames: Long = 0L
        private set
    @Volatile var inputDropCount: Long = 0L
        private set
    @Volatile var averageRenderDelayMs: Long = 0L
        private set
    private val renderDelaysMs = ArrayDeque<Long>()

    @Synchronized
    fun setSurface(value: Surface?) {
        if (released || surface === value) return
        surface = value
        awaitingKeyFrame = true
        restartIfReady()
    }

    @Synchronized
    fun configure(videoWidth: Int, videoHeight: Int, codecData0: ByteArray, codecData1: ByteArray) {
        if (released) return
        val sameConfig = codec != null && width == videoWidth && height == videoHeight &&
            csd0 != null && csd0.contentEquals(codecData0) &&
            csd1 != null && csd1.contentEquals(codecData1)
        if (sameConfig) {
            awaitingKeyFrame = true
            return
        }
        width = videoWidth; height = videoHeight
        csd0 = codecData0.copyOf(); csd1 = codecData1.copyOf()
        pendingKeyFrame = null
        awaitingKeyFrame = true
        renderedFrames = 0L; lastRenderedAtMs = 0L
        inputFrames = 0L; inputDropCount = 0L; averageRenderDelayMs = 0L
        synchronized(renderDelaysMs) { renderDelaysMs.clear() }
        restartIfReady()
    }

    @Synchronized
    fun decode(packet: ByteArray, offset: Int, size: Int, ptsUs: Long, keyFrame: Boolean) {
        val active = codec
        if (released || size <= 0 || offset < 0 || offset + size > packet.size) return
        if (active == null) {
            if (keyFrame) pendingKeyFrame = packet.copyOfRange(offset, offset + size) to ptsUs
            else if (width > 0 && csd0 != null) requestKeyFrameRecovery()
            return
        }
        if (keyFrame) {
            // A newly received IDR supersedes an older buffered IDR.
            pendingKeyFrame = null
        } else {
            pendingKeyFrame?.let { (bytes, _) ->
                if (!queueAccessUnit(active, bytes, 0, bytes.size, keyFrame = true)) return
            }
        }
        if (awaitingKeyFrame && !keyFrame) {
            requestKeyFrameRecovery()
            return
        }
        queueAccessUnit(active, packet, offset, size, keyFrame)
    }

    private fun queueAccessUnit(active: MediaCodec, packet: ByteArray, offset: Int, size: Int, keyFrame: Boolean): Boolean =
        queueAccessUnitLocked(active, packet, offset, size, keyFrame)

    private fun queueAccessUnitLocked(active: MediaCodec, packet: ByteArray, offset: Int, size: Int, keyFrame: Boolean): Boolean {
        var inputIndex = try { active.dequeueInputBuffer(INPUT_TIMEOUT_US) } catch (_: Exception) {
            inputDropCount++
            awaitingKeyFrame = true
            requestKeyFrameRecovery()
            return false
        }
        if (inputIndex < 0 && keyFrame) {
            // Keep the newest IDR for the next free input slot. Avoid flush here:
            // it can race MediaCodec's independent output-drain thread.
            pendingKeyFrame = packet.copyOfRange(offset, offset + size) to 0L
        }
        if (inputIndex < 0) {
            inputDropCount++
            awaitingKeyFrame = true
            if (keyFrame) pendingKeyFrame = packet.copyOfRange(offset, offset + size) to 0L
            requestKeyFrameRecovery()
            return false
        }
        try {
            val input = active.getInputBuffer(inputIndex) ?: run {
                inputDropCount++
                awaitingKeyFrame = true
                requestKeyFrameRecovery()
                return false
            }
            input.clear(); input.put(packet, offset, size)
            // Use the receiver's clock so the decoder does not wait for the sender's clock base.
            val ptsUs = System.nanoTime() / 1_000L
            active.queueInputBuffer(inputIndex, 0, size, ptsUs, 0)
            awaitingKeyFrame = false
            pendingKeyFrame = null
            inputFrames++
            return true
        } catch (_: Exception) {
            inputDropCount++
            awaitingKeyFrame = true
            requestKeyFrameRecovery()
            return false
        }
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        stopCodec()
        surface = null; csd0 = null; csd1 = null
        try { renderThread.quitSafely() } catch (_: Exception) {}
        try { renderThread.join(100) } catch (_: Exception) {}
    }

    private fun restartIfReady() {
        stopCodec()
        val target = surface ?: return
        val header0 = csd0 ?: return
        val header1 = csd1 ?: return
        if (!target.isValid || width <= 0 || height <= 0) return
        try {
            val active = createLowLatencyDecoder()
            codec = active
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(header0))
                if (header1.isNotEmpty()) setByteBuffer("csd-1", ByteBuffer.wrap(header1))
                try { setInteger("low-latency", 1) } catch (_: Exception) {}
                try { setInteger(MediaFormat.KEY_PRIORITY, 0) } catch (_: Exception) {}
                try { setInteger(MediaFormat.KEY_OPERATING_RATE, 120) } catch (_: Exception) {}
            }
            try {
                active.configure(format, target, null, 0)
            } catch (_: Exception) {
                val fallback = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(header0))
                    if (header1.isNotEmpty()) setByteBuffer("csd-1", ByteBuffer.wrap(header1))
                    try { setInteger("low-latency", 1) } catch (_: Exception) {}
                }
                active.configure(fallback, target, null, 0)
            }
            active.start()
            active.setOnFrameRenderedListener({ _, ptsUs, renderTimeNs ->
                renderedFrames++
                lastRenderedAtMs = SystemClock.elapsedRealtime()
                val renderAtUs = if (renderTimeNs > 0L) renderTimeNs / 1_000L else System.nanoTime() / 1_000L
                val delayMs = ((renderAtUs - ptsUs) / 1_000L).coerceAtLeast(0L)
                synchronized(renderDelaysMs) {
                    renderDelaysMs.addLast(delayMs)
                    while (renderDelaysMs.size > 12) renderDelaysMs.removeFirst()
                    averageRenderDelayMs = if (renderDelaysMs.isEmpty()) 0L else renderDelaysMs.sum() / renderDelaysMs.size
                }
            }, renderHandler)
            try { active.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT) } catch (_: Exception) {}
            val running = AtomicBoolean(true)
            drainRunning = running
            drainThread = Thread({ drainLoop(active, running) }, "filtar-h264-dec-out").apply {
                isDaemon = true
                start()
            }
            pendingKeyFrame?.let { (bytes, _) ->
                queueAccessUnit(active, bytes, 0, bytes.size, keyFrame = true)
            }
        } catch (_: Exception) { stopCodec() }
    }

    private fun createLowLatencyDecoder(): MediaCodec {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { type -> type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val lowLatency = infos.firstOrNull { info ->
                try {
                    info.isHardwareAccelerated && info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
                } catch (_: Exception) { false }
            }
            if (lowLatency != null) return MediaCodec.createByCodecName(lowLatency.name)
        }
        val hardware = infos.firstOrNull { info ->
            try { info.isHardwareAccelerated } catch (_: Exception) { false }
        }
        if (hardware != null) return MediaCodec.createByCodecName(hardware.name)
        return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    }

    private fun drainLoop(active: MediaCodec, running: AtomicBoolean) {
        val info = MediaCodec.BufferInfo()
        while (running.get()) {
            var latestIndex = try {
                active.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
            } catch (_: Exception) {
                scheduleDecoderRestart(active, running)
                return
            }
            if (latestIndex < 0) continue
            while (running.get()) {
                val nextIndex = try { active.dequeueOutputBuffer(info, 0L) } catch (_: Exception) {
                    scheduleDecoderRestart(active, running)
                    return
                }
                if (nextIndex < 0) break
                try { active.releaseOutputBuffer(latestIndex, false) } catch (_: Exception) {
                    scheduleDecoderRestart(active, running)
                    return
                }
                latestIndex = nextIndex
            }
            try {
                // Release the newest decoded frame for the next display opportunity.
                active.releaseOutputBuffer(latestIndex, System.nanoTime())
            } catch (_: Exception) {
                scheduleDecoderRestart(active, running)
                return
            }
        }
    }

    private fun scheduleDecoderRestart(active: MediaCodec, running: AtomicBoolean) {
        if (!running.get() || released) return
        awaitingKeyFrame = true
        requestKeyFrameRecovery()
        renderHandler.post {
            synchronized(this) {
                if (!released && codec === active) restartIfReady()
            }
        }
    }

    private fun requestKeyFrameRecovery() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastKeyFrameRequestAtMs < KEY_FRAME_REQUEST_INTERVAL_MS) return
        lastKeyFrameRequestAtMs = now
        try { onKeyFrameNeeded() } catch (_: Exception) {}
    }

    private fun stopCodec() {
        drainRunning?.set(false)
        drainRunning = null
        try { drainThread?.join(200) } catch (_: Exception) {}
        drainThread = null
        codec?.let { active ->
            try { active.stop() } catch (_: Exception) {}
            try { active.release() } catch (_: Exception) {}
        }
        codec = null
    }

    companion object {
        private const val INPUT_TIMEOUT_US = 3_000L
        private const val OUTPUT_TIMEOUT_US = 10_000L
        private const val KEY_FRAME_REQUEST_INTERVAL_MS = 250L
    }
}
