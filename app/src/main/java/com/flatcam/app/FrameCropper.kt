package com.flatcam.app

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Records an exact aspect ratio: the camera draws into [inputSurface], and the GPU copies only the centred
 * crop of each frame into the video encoder's surface.
 *
 * The output keeps the sensor's orientation, the same as a camera that records straight into MediaRecorder,
 * so MediaRecorder's orientation hint still applies.
 */
class FrameCropper(
    private val target: Surface,
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private val outWidth: Int,
    private val outHeight: Int,
    private val crop: FrameMath.Crop
) {
    lateinit var inputSurface: Surface
        private set

    private val thread = HandlerThread("frame-cropper").apply { start() }
    private val handler = Handler(thread.looper)
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var textureId = 0
    private var program = 0
    private var aPosition = 0
    private var uBox = 0
    private var uScale = 0
    private var recording = false
    private var released = false
    private var clockOffset: Long? = null
    private var lastTimestamp = 0L
    private val matrix = FloatArray(16)
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    init {
        var failure: Throwable? = null
        runAndWait { try { setUp() } catch (t: Throwable) { failure = t } }
        if (failure != null || !::inputSurface.isInitialized) {
            release()
            throw IllegalStateException("The video crop stage could not start", failure)
        }
    }

    /** Begin passing frames to the encoder. Call after MediaRecorder.start(). */
    fun start() { handler.post { recording = true } }

    /** Stops drawing and frees the GPU objects. Returns only when the encoder surface is no longer in use. */
    fun release() {
        if (!thread.isAlive) return
        runAndWait {
            if (released) return@runAndWait
            released = true
            recording = false
            try { texture?.setOnFrameAvailableListener(null) } catch (_: Exception) {}
            if (::inputSurface.isInitialized) try { inputSurface.release() } catch (_: Exception) {}
            try { texture?.release() } catch (_: Exception) {}
            texture = null
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
            surface = EGL14.EGL_NO_SURFACE
            context = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
        }
        thread.quitSafely()
    }

    private fun runAndWait(block: () -> Unit) {
        val done = CountDownLatch(1)
        if (!handler.post { try { block() } finally { done.countDown() } }) return
        done.await(2500, TimeUnit.MILLISECONDS)
    }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "No EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL init failed" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No recordable EGL config" }
        val config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "No EGL context" }
        surface = EGL14.eglCreateWindowSurface(display, config, target, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "No EGL surface for the encoder" }
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed" }

        program = buildProgram()
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        uBox = GLES20.glGetUniformLocation(program, "uBox")
        uScale = GLES20.glGetUniformLocation(program, "uScale")

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        val kind = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(kind, textureId)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(textureId)
        st.setDefaultBufferSize(sourceWidth, sourceHeight)
        st.setOnFrameAvailableListener({ draw() }, handler)
        texture = st
        inputSurface = Surface(st)
    }

    private fun draw() {
        if (released) return
        val st = texture ?: return
        try {
            st.updateTexImage()
            if (!recording) return
            st.getTransformMatrix(matrix)

            // The camera attaches a rotation (and, on front cameras, a mirror) for on-screen display. A recorder
            // fed straight from the camera ignores it, so keep only the valid buffer area it describes.
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (s in 0..1) for (t in 0..1) {
                val x = matrix[0] * s + matrix[4] * t + matrix[12]
                val y = matrix[1] * s + matrix[5] * t + matrix[13]
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
            }

            // The camera's clock may not match the one MediaRecorder uses for audio; shift it if it is far off.
            var time = st.timestamp
            val offset = clockOffset ?: (System.nanoTime() - time).let { if (abs(it) < 1_000_000_000L) 0L else it }
                .also { clockOffset = it }
            time += offset
            if (time <= lastTimestamp) return
            lastTimestamp = time

            GLES20.glViewport(0, 0, outWidth, outHeight)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            // u runs left to right; v is flipped, matching an untransformed SurfaceTexture.
            GLES20.glUniform4f(uBox, minX, maxX - minX, maxY, -(maxY - minY))
            GLES20.glUniform2f(uScale, crop.fx, crop.fy)
            GLES20.glEnableVertexAttribArray(aPosition)
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, surface, time)
            EGL14.eglSwapBuffers(display, surface)
        } catch (_: Exception) {
            // A late frame while the recorder is shutting down is harmless.
        }
    }

    private fun buildProgram(): Int {
        val vertex = """
            attribute vec2 aPosition;
            uniform vec4 uBox;
            uniform vec2 uScale;
            varying vec2 vTexture;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vec2 p = (aPosition * uScale) * 0.5 + 0.5;
                vTexture = vec2(uBox.x + p.x * uBox.y, uBox.z + p.y * uBox.w);
            }
        """
        val fragment = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES uTexture;
            varying vec2 vTexture;
            void main() { gl_FragColor = texture2D(uTexture, vTexture); }
        """
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(shader) }
            return shader
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, compile(GLES20.GL_VERTEX_SHADER, vertex.trimIndent()))
        GLES20.glAttachShader(id, compile(GLES20.GL_FRAGMENT_SHADER, fragment.trimIndent()))
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Program: " + GLES20.glGetProgramInfoLog(id) }
        return id
    }
}
