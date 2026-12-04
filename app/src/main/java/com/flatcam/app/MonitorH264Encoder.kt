package com.flatcam.app

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import kotlin.math.max

/** Hardware AVC encoder for the monitor. It keeps HD detail and avoids a JPEG encode per frame. */
class MonitorH264Encoder(
    sourceWidth: Int,
    sourceHeight: Int,
    qualityLevel: Int,
    private val onFormat: (Int, Int, ByteArray, ByteArray) -> Unit,
    private val onFrame: (ByteArray, Boolean, Long) -> Unit
) {
    val width: Int
    val height: Int
    val effectiveQualityLevel: Int
    private var profile = PROFILES[qualityLevel.coerceIn(0, PROFILES.lastIndex)]
    private val codec: MediaCodec
    private val colorFormat: Int
    private val useSurfaceInput: Boolean
    private val inputSurface: Surface?
    val encoderInputSurface: Surface? get() = inputSurface
    private val dstRect: Rect
    private val scalePaint: Paint
    private val semiplanar: Boolean
    private val pixels: IntArray
    private val yuv: ByteArray
    @Volatile private var formatSent = false
    private var bitRate = 0
    private var targetBitRate = 0
    private var minBitRate = 0
    private var lastCongestionAt = 0L
    private var lastBitRateChange = 0L
    @Volatile private var released = false
    private val outputThread: Thread

    init {
        val preferred = findEncoder(sourceWidth, sourceHeight, qualityLevel, allowSurfaceInput = true)
        val configured = try {
            configureEncoder(preferred)
        } catch (surfaceFailure: Exception) {
            if (preferred.colorFormat != MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) throw surfaceFailure
            val fallback = findEncoder(sourceWidth, sourceHeight, qualityLevel, allowSurfaceInput = false)
            try { configureEncoder(fallback) } catch (fallbackFailure: Exception) {
                fallbackFailure.addSuppressed(surfaceFailure)
                throw fallbackFailure
            }
        }
        val candidate = configured.selection
        profile = candidate.profile
        effectiveQualityLevel = candidate.qualityLevel
        width = candidate.width
        height = candidate.height
        dstRect = Rect(0, 0, width, height)
        scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        bitRate = profile.bitRate
        targetBitRate = profile.bitRate
        minBitRate = maxOf(350_000, profile.bitRate / 2)
        colorFormat = candidate.colorFormat
        useSurfaceInput = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        inputSurface = configured.inputSurface
        semiplanar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        codec = configured.codec
        if (useSurfaceInput) {
            pixels = IntArray(0)
            yuv = ByteArray(0)
        } else {
            pixels = IntArray(width * height)
            yuv = ByteArray(width * height * 3 / 2)
        }
        outputThread = Thread({ drainOutput() }, "filtar-h264-enc-out").apply {
            isDaemon = true
            start()
        }
    }

    private data class ConfiguredEncoder(
        val selection: EncoderSelection,
        val codec: MediaCodec,
        val inputSurface: Surface?
    )

    private fun configureEncoder(selection: EncoderSelection): ConfiguredEncoder {
        fun tryConfigure(baseline: Boolean, lowLatency: Boolean): ConfiguredEncoder {
            var active: MediaCodec? = null
            var surface: Surface? = null
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, selection.width, selection.height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, selection.colorFormat)
                    setInteger(MediaFormat.KEY_BIT_RATE, selection.profile.bitRate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, selection.profile.fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    setInteger("priority", 0)
                    try { setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) } catch (_: Exception) {}
                    if (baseline) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    if (lowLatency) {
                        try { setInteger(MediaFormat.KEY_LATENCY, 1) } catch (_: Exception) {}
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            try { setInteger("low-latency", 1) } catch (_: Exception) {}
                        }
                    }
                }
                active = MediaCodec.createByCodecName(selection.info.name)
                active.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                if (selection.colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) {
                    surface = active.createInputSurface()
                }
                active.start()
                return ConfiguredEncoder(selection, active, surface)
            } catch (failure: Exception) {
                try { surface?.release() } catch (_: Exception) {}
                try { active?.stop() } catch (_: Exception) {}
                try { active?.release() } catch (_: Exception) {}
                throw failure
            }
        }

        var previousFailure: Exception? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { return tryConfigure(baseline = true, lowLatency = true) }
            catch (failure: Exception) { previousFailure = failure }
        }
        try { return tryConfigure(baseline = true, lowLatency = false) }
        catch (failure: Exception) { previousFailure?.let(failure::addSuppressed); previousFailure = failure }
        try { return tryConfigure(baseline = false, lowLatency = false) }
        catch (failure: Exception) { previousFailure?.let(failure::addSuppressed); throw failure }
    }

    @Synchronized
    fun encode(bitmap: Bitmap) {
        if (released || bitmap.isRecycled) return
        adaptBitRateIfStable()
        val surface = inputSurface
        if (useSurfaceInput && surface != null) {
            val canvas = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) surface.lockHardwareCanvas()
                else surface.lockCanvas(null)
            } catch (_: Exception) {
                try { surface.lockCanvas(null) } catch (_: Exception) { return }
            }
            try {
                canvas.drawBitmap(bitmap, null, dstRect, scalePaint)
            } catch (_: Exception) {
                return
            } finally {
                try { surface.unlockCanvasAndPost(canvas) } catch (_: Exception) {}
            }
            return
        }
        val scaled = if (bitmap.width == width && bitmap.height == height) bitmap
            else Bitmap.createScaledBitmap(bitmap, width, height, true)
        try {
            scaled.getPixels(pixels, 0, width, 0, 0, width, height)
            convertToYuv420()
        } finally { if (scaled !== bitmap) scaled.recycle() }

        val inputIndex = try { codec.dequeueInputBuffer(INPUT_TIMEOUT_US) } catch (_: Exception) { -1 }
        if (inputIndex < 0) return
        try {
            val input = codec.getInputBuffer(inputIndex) ?: return
            input.clear()
            input.put(yuv)
            codec.queueInputBuffer(inputIndex, 0, yuv.size, System.nanoTime() / 1_000L, 0)
        } catch (_: Exception) {}
    }

    @Synchronized
    fun requestSyncFrame() {
        if (released) return
        try { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        catch (_: Exception) {}
    }

    @Synchronized
    fun notifyNetworkCongestion() {
        if (released) return
        val now = SystemClock.elapsedRealtime()
        lastCongestionAt = now
        lastBitRateChange = now
        bitRate = (bitRate * 0.75f).toInt().coerceAtLeast(minBitRate)
        applyBitRate()
    }

    /** Change stream load without restarting the codec or changing its HD frame size. */
    @Synchronized
    fun setQualityLevel(level: Int) {
        if (released) return
        val target = PROFILES[level.coerceIn(0, PROFILES.lastIndex)]
        targetBitRate = target.bitRate
        minBitRate = maxOf(350_000, target.bitRate / 2)
        bitRate = minOf(bitRate, targetBitRate)
        lastBitRateChange = SystemClock.elapsedRealtime()
        applyBitRate()
    }

    @Synchronized
    fun close() {
        if (released) return
        released = true
        try { outputThread.join(100) } catch (_: Exception) {}
        try { inputSurface?.release() } catch (_: Exception) {}
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }

    private fun drainOutput() {
        val info = MediaCodec.BufferInfo()
        while (!released) {
            val index = try { codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US) } catch (_: Exception) { return }
            when (index) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> continue
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> publishFormat(codec.outputFormat)
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                else -> if (index >= 0) {
                    try {
                        val output = codec.getOutputBuffer(index)
                        if (output != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 && !formatSent) {
                            val bytes = copyOutput(output, info)
                            formatSent = true
                            onFormat(width, height, bytes, ByteArray(0))
                        } else if (output != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val bytes = copyOutput(output, info)
                            if (formatSent) onFrame(bytes, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0, info.presentationTimeUs)
                        }
                    } finally { try { codec.releaseOutputBuffer(index, false) } catch (_: Exception) {} }
                }
            }
        }
    }

    private fun copyOutput(output: ByteBuffer, info: MediaCodec.BufferInfo): ByteArray {
        val data = ByteArray(info.size)
        output.position(info.offset); output.limit(info.offset + info.size); output.get(data)
        return data
    }

    private fun publishFormat(format: MediaFormat) {
        val csd0 = format.getByteBuffer("csd-0")?.copyRemaining() ?: return
        val csd1 = format.getByteBuffer("csd-1")?.copyRemaining() ?: ByteArray(0)
        formatSent = true
        onFormat(width, height, csd0, csd1)
    }

    private fun adaptBitRateIfStable() {
        val now = SystemClock.elapsedRealtime()
        if (bitRate >= targetBitRate || now - maxOf(lastCongestionAt, lastBitRateChange) < RECOVERY_INTERVAL_MS) return
        bitRate = (bitRate * 1.10f).toInt().coerceAtMost(targetBitRate)
        lastBitRateChange = now
        applyBitRate()
    }

    private fun applyBitRate() {
        try { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitRate) }) }
        catch (_: Exception) {}
    }

    private fun convertToYuv420() {
        val frameSize = width * height
        var chroma = frameSize
        var uvIndex = frameSize
        for (row in 0 until height) {
            val rowBase = row * width
            for (col in 0 until width) {
                val c = pixels[rowBase + col]
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                yuv[rowBase + col] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).coerceIn(0, 255).toByte()
                if ((row and 1) == 0 && (col and 1) == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    if (semiplanar) { yuv[uvIndex++] = u; yuv[uvIndex++] = v }
                    else { yuv[chroma++] = u; yuv[chroma + frameSize / 4 - 1] = v }
                }
            }
        }
    }

    private data class EncoderSelection(
        val info: MediaCodecInfo,
        val colorFormat: Int,
        val profile: Profile,
        val qualityLevel: Int,
        val width: Int,
        val height: Int
    )

    private fun findEncoder(sourceWidth: Int, sourceHeight: Int, requestedLevel: Int, allowSurfaceInput: Boolean): EncoderSelection {
        val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { type -> type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            .sortedByDescending { try { it.isHardwareAccelerated } catch (_: Exception) { false } }
        for (level in requestedLevel.coerceIn(0, PROFILES.lastIndex)..PROFILES.lastIndex) {
            val candidateProfile = PROFILES[level]
            val sourceLong = max(sourceWidth, sourceHeight).coerceAtLeast(2)
            val scale = minOf(1f, candidateProfile.maxLongEdge.toFloat() / sourceLong)
            val outWidth = even((sourceWidth * scale).toInt().coerceAtLeast(2))
            val outHeight = even((sourceHeight * scale).toInt().coerceAtLeast(2))
            for (info in infos) {
                val caps = try { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC) } catch (_: Exception) { continue }
                val color = when {
                    allowSurfaceInput && caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) ->
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                    caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                    caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                    else -> continue
                }
                val videoCaps = try { caps.videoCapabilities } catch (_: Exception) { null } ?: continue
                val supportsSizeAndRate = videoCaps.areSizeAndRateSupported(outWidth, outHeight, candidateProfile.fps.toDouble()) ||
                    videoCaps.areSizeAndRateSupported(outHeight, outWidth, candidateProfile.fps.toDouble())
                if (supportsSizeAndRate) return EncoderSelection(info, color, candidateProfile, level, outWidth, outHeight)
            }
        }
        throw IllegalStateException("No AVC encoder supports the selected stream profiles")
    }

    private fun even(value: Int) = if (value % 2 == 0) value else value - 1
    private fun ByteBuffer.copyRemaining(): ByteArray = duplicate().let { copy -> ByteArray(copy.remaining()).also(copy::get) }

    companion object {
        data class Profile(val maxLongEdge: Int, val fps: Int, val bitRate: Int)
        val PROFILES = listOf(
            Profile(1280, 60, 3_200_000),
            Profile(1280, 30, 2_400_000),
            Profile(1280, 30, 1_800_000),
            Profile(1280, 24, 1_500_000),
            Profile(1280, 20, 1_250_000),
            Profile(1280, 15, 1_000_000)
        )
        private const val I_FRAME_INTERVAL_SEC = 3
        private const val RECOVERY_INTERVAL_MS = 6_000L
        private const val INPUT_TIMEOUT_US = 3_000L
        private const val OUTPUT_TIMEOUT_US = 10_000L
    }
}
