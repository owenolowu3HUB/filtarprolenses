package com.flatcam.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioDeviceInfo
import android.media.MediaRecorder
import android.os.SystemClock
import android.view.Surface
import java.io.FileDescriptor

/**
 * Records the Sony live view on the phone, with sound from the phone's side.
 *
 * The camera sends separate still pictures at an uneven pace. This draws the newest one onto the video
 * encoder at a steady rate, so the file plays at the right speed and stays in step with the sound.
 * If the picture pauses, the last frame is repeated while the sound carries on.
 */
class SonyPhoneRecorder(private val setup: Setup, private val onProblem: (String) -> Unit) {
    /**
     * @param width encoded size
     * @param crop part of each incoming picture to keep, centred
     * @param audioMode 0 none, 1 phone mic, 2 external mic (stereo 48k), 3 external mic (mono 48k)
     */
    class Setup(
        val width: Int, val height: Int, val crop: FrameMath.Crop, val upsideDown: Boolean,
        val bitRate: Int, val audioMode: Int, val microphone: AudioDeviceInfo?,
        val hevc: Boolean = false,
        val maxFileBytes: Long = 0L,
    )

    private var recorder: MediaRecorder? = null
    private var surface: Surface? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var framesWritten = 0
    @Volatile private var lastFrameAt = 0L

    private val frameLock = Any()
    private var held: Bitmap? = null       // our own copy, so the screen may reuse its bitmaps freely
    private var heldCanvas: Canvas? = null

    /** Hand over every new live-view picture. Safe from any thread. */
    fun submit(frame: Bitmap) {
        synchronized(frameLock) {
            if (frame.isRecycled) return
            var copy = held
            if (copy == null || copy.width != frame.width || copy.height != frame.height) {
                copy = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
                held = copy
                heldCanvas = Canvas(copy)
            }
            heldCanvas?.drawBitmap(frame, 0f, 0f, null)
            lastFrameAt = SystemClock.elapsedRealtime()
        }
    }

    /** Throws if the phone refuses these settings; nothing is left open in that case, apart from the caller's file. */
    fun start(output: FileDescriptor, first: Bitmap) {
        if (setup.hevc) {
            try { startWith(output, first, true); return } catch (_: Exception) { /* no H.265 here: use H.264 */ }
        }
        startWith(output, first, false)
    }

    private fun startWith(output: FileDescriptor, first: Bitmap, hevc: Boolean) {
        submit(first)
        val mr = MediaRecorder()
        try {
            val mic = setup.microphone
            if (setup.audioMode > 0) mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (mic != null) mr.setPreferredDevice(mic)
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setOutputFile(output)
            mr.setVideoEncodingBitRate(if (hevc) setup.bitRate * 7 / 10 else setup.bitRate)
            mr.setVideoFrameRate(FPS)
            mr.setVideoSize(setup.width, setup.height)
            mr.setVideoEncoder(if (hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            if (setup.audioMode > 0) {
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioEncodingBitRate(192_000)
                if (mic != null && mic.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    mr.setAudioSamplingRate(16_000); mr.setAudioChannels(1)
                } else if (mic != null) {
                    mr.setAudioSamplingRate(48_000); mr.setAudioChannels(if (setup.audioMode == 2) 2 else 1)
                } else mr.setAudioSamplingRate(44_100)
            }
            mr.setOnErrorListener { _, what, _ -> onProblem("The phone's recorder stopped (error $what)") }
            if (setup.maxFileBytes > 0) {
                mr.setMaxFileSize(setup.maxFileBytes)
                mr.setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) onProblem("This card holds clips of up to 4 GB (FAT32). The clip was saved.")
                }
            }
            mr.prepare()
            val input = mr.surface
            mr.start()
            recorder = mr
            surface = input
        } catch (e: Exception) {
            try { mr.release() } catch (_: Exception) {}
            throw e
        }
        running = true
        lastFrameAt = SystemClock.elapsedRealtime()
        thread = Thread({ drawLoop() }, "sony-phone-recorder").also { it.start() }
    }

    private fun drawLoop() {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val transform = Matrix()
        val target = RectF(0f, 0f, setup.width.toFloat(), setup.height.toFloat())
        val interval = 1_000_000_000L / FPS
        var due = System.nanoTime()
        var failures = 0
        var reported = false
        while (running) {
            try {
                synchronized(frameLock) {
                    val picture = held
                    val output = surface
                    if (picture != null && output != null) {
                        val w = picture.width * setup.crop.fx
                        val h = picture.height * setup.crop.fy
                        val left = (picture.width - w) / 2f
                        val top = (picture.height - h) / 2f
                        transform.setRectToRect(RectF(left, top, left + w, top + h), target, Matrix.ScaleToFit.FILL)
                        if (setup.upsideDown) transform.postRotate(180f, target.centerX(), target.centerY())
                        val canvas = output.lockHardwareCanvas()
                        try { canvas.drawBitmap(picture, transform, paint) }
                        finally { output.unlockCanvasAndPost(canvas) }
                        framesWritten++
                        failures = 0
                    }
                }
            } catch (e: Exception) {
                if (++failures >= 15 && !reported && running) {
                    reported = true
                    onProblem("The phone could not keep writing video")
                }
            }
            if (!reported && running && SystemClock.elapsedRealtime() - lastFrameAt > STALL_MS) {
                reported = true
                onProblem("The Sony live view stopped")
            }
            due += interval
            val wait = (due - System.nanoTime()) / 1_000_000L
            if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) { break }
            else if (wait < -500) due = System.nanoTime()   // fell far behind: do not rush to catch up
        }
    }

    /** Loudest recent sound, for the level meter. */
    fun maxAmplitude(): Int = try { if (running && setup.audioMode > 0) recorder?.maxAmplitude ?: 0 else 0 } catch (_: Exception) { 0 }

    /** Finishes the file. True if it holds a playable recording. */
    fun stop(): Boolean {
        val wasRunning = running
        running = false
        try { thread?.join(1500) } catch (_: InterruptedException) {}
        thread = null
        var good = wasRunning && framesWritten > 0
        try { if (wasRunning) recorder?.stop() } catch (_: RuntimeException) { good = false }
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        surface = null
        synchronized(frameLock) { held = null; heldCanvas = null }
        return good
    }

    companion object {
        const val FPS = 30
        private const val STALL_MS = 6000L

        /** High: about 10 Mbps at 1024 x 680, up to 16 Mbps at 1080p. Small: half of that, never under 2.5 Mbps. */
        fun bitRate(width: Int, height: Int, small: Boolean): Int {
            val high = (width.toLong() * height * FPS * 0.48).toLong().coerceIn(2_500_000L, 16_000_000L)
            return (if (small) (high / 2).coerceAtLeast(2_500_000L) else high).toInt()
        }
    }
}
