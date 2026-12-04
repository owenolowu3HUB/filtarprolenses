package com.flatcam.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Follows whatever was tapped (person or object) from one preview frame to the next, so the camera's
 * focus area can move with it.
 *
 * It matches a small patch of the picture using zero-mean normalised correlation, which tolerates exposure
 * changes. It keeps the originally tapped patch to limit drift, adapts slowly to the subject turning, and
 * tries slightly larger and smaller sizes so the subject can move toward or away from the camera.
 *
 * Not thread safe: call it from one thread. Positions are fractions (0..1) of the frame.
 */
class SubjectTracker {
    class Result(val u: Float, val v: Float, val scale: Float, val lost: Boolean, val lostFrames: Int, val trackable: Boolean)

    private companion object {
        const val N = 21                 // samples along each side of the patch
        const val ACCEPT = 0.55f
        const val LEARN = 0.78f
        const val MIN_DEVIATION = 6f     // flatter patches than this have nothing to follow
    }

    private var original: FloatArray? = null
    private var model: FloatArray? = null
    private var cx = 0f
    private var cy = 0f
    private var vx = 0f
    private var vy = 0f
    private var scale = 1f
    private var width = 0
    private var height = 0
    private var lostFrames = 0
    private var trackable = false
    private val sample = FloatArray(N * N)

    /** Distance in pixels between patch samples at scale 1. */
    private fun spacing() = max(1f, min(width, height) * 0.20f / (N - 1))

    fun seed(gray: IntArray, w: Int, h: Int, u: Float, v: Float): Result {
        width = w; height = h
        cx = u.coerceIn(0f, 1f) * (w - 1)
        cy = v.coerceIn(0f, 1f) * (h - 1)
        vx = 0f; vy = 0f; scale = 1f; lostFrames = 0
        val patch = FloatArray(N * N)
        trackable = read(gray, cx, cy, scale, patch) >= MIN_DEVIATION && normalise(patch)
        original = if (trackable) patch else null
        model = original?.copyOf()
        return result(false)
    }

    fun track(gray: IntArray, w: Int, h: Int): Result {
        if (w != width || h != height) {
            // The preview changed shape (for example, recording started): re-learn at the same place.
            val u = if (width > 1) cx / (width - 1) else 0.5f
            val v = if (height > 1) cy / (height - 1) else 0.5f
            return seed(gray, w, h, u, v)
        }
        val first = original ?: return result(false)
        val current = model ?: return result(false)
        val reach = (max(w, h) * if (lostFrames > 2) 0.24f else 0.12f).roundToInt().coerceAtLeast(6)
        val px = cx + vx
        val py = cy + vy

        var bestScore = -2f
        var bestRank = -2f
        var bx = cx
        var by = cy
        var bs = scale

        fun consider(x: Float, y: Float, s: Float) {
            if (x < 0f || y < 0f || x > w - 1f || y > h - 1f) return
            if (read(gray, x, y, s, sample) < MIN_DEVIATION * 0.6f || !normalise(sample)) return
            val score = max(dot(sample, current), dot(sample, first) * 0.97f)
            // Prefer nearby matches of the same size when scores are close.
            val distance = sqrt((x - px) * (x - px) + (y - py) * (y - py)) / reach
            val rank = score - 0.04f * distance - (if (s != scale) 0.015f else 0f)
            if (rank > bestRank) { bestRank = rank; bestScore = score; bx = x; by = y; bs = s }
        }

        var dy = -reach
        while (dy <= reach) {
            var dx = -reach
            while (dx <= reach) { consider(px + dx, py + dy, scale); dx += 2 }
            dy += 2
        }
        val coarseX = bx
        val coarseY = by
        for (s in floatArrayOf((scale * 0.93f).coerceAtLeast(0.5f), scale, (scale * 1.07f).coerceAtMost(2.2f))) {
            for (oy in -2..2) for (ox in -2..2) consider(coarseX + ox, coarseY + oy, s)
        }

        if (bestScore < ACCEPT) {
            lostFrames++
            vx = 0f; vy = 0f
            return result(true)
        }
        vx = if (lostFrames == 0) (bx - cx) * 0.5f else 0f
        vy = if (lostFrames == 0) (by - cy) * 0.5f else 0f
        cx = bx; cy = by; scale = bs; lostFrames = 0
        if (bestScore > LEARN && read(gray, cx, cy, scale, sample) >= MIN_DEVIATION && normalise(sample)) {
            for (i in current.indices) current[i] = current[i] * 0.9f + sample[i] * 0.1f
            normalise(current)
        }
        return result(false)
    }

    private fun result(lost: Boolean) = Result(
        if (width > 1) cx / (width - 1) else 0.5f,
        if (height > 1) cy / (height - 1) else 0.5f,
        scale, lost, lostFrames, trackable
    )

    /** Bilinear samples of the patch around (x, y). Returns the standard deviation of the brightness. */
    private fun read(gray: IntArray, x: Float, y: Float, s: Float, out: FloatArray): Float {
        val step = spacing() * s
        val half = (N - 1) / 2
        var sum = 0f
        var squares = 0f
        var i = 0
        for (j in 0 until N) {
            val sy = (y + (j - half) * step).coerceIn(0f, height - 1.001f)
            val y0 = sy.toInt()
            val fy = sy - y0
            for (k in 0 until N) {
                val sx = (x + (k - half) * step).coerceIn(0f, width - 1.001f)
                val x0 = sx.toInt()
                val fx = sx - x0
                val at = y0 * width + x0
                val top = gray[at] + (gray[at + 1] - gray[at]) * fx
                val bottom = gray[at + width] + (gray[at + width + 1] - gray[at + width]) * fx
                val value = top + (bottom - top) * fy
                out[i++] = value
                sum += value
                squares += value * value
            }
        }
        val mean = sum / out.size
        return sqrt(max(0f, squares / out.size - mean * mean))
    }

    private fun normalise(a: FloatArray): Boolean {
        var sum = 0f
        for (v in a) sum += v
        val mean = sum / a.size
        var energy = 0f
        for (i in a.indices) { a[i] -= mean; energy += a[i] * a[i] }
        if (energy <= 1e-6f) return false
        val k = 1f / sqrt(energy)
        for (i in a.indices) a[i] *= k
        return true
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}
