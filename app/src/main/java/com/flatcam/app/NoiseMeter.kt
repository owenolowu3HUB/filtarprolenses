package com.flatcam.app

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Measures how much grain (random noise) is in a picture, from 8-bit luma (0..255, as shown on screen).
 *
 * Two methods:
 *  - temporal: two pictures of a still scene taken a moment apart. What differs between them is noise, whatever
 *    the picture shows, so this is the more reliable one. It needs the camera and subject to hold still.
 *  - spatial: one picture. Fine pixel-to-pixel roughness in the smoothest blocks. Real texture reads as noise, so
 *    only the smoothest blocks are used and the result is an upper estimate. It cannot see noise that the camera
 *    or video compression has already smoothed away, so it can read low.
 *
 * Numbers are standard deviations in 8-bit levels. Pure maths, no Android.
 */
object NoiseMeter {
    private const val BLOCK = 8

    class Reading(
        /** Overall noise in 8-bit levels, or -1 if the picture could not be measured. */
        val sigma: Float,
        /** Noise in dark (<60), middle and bright (>170) areas, or -1 where there was not enough of that tone. */
        val shadows: Float, val mids: Float, val highs: Float,
        /** Average luma of the measured area. */
        val mean: Float,
        val blocks: Int,
        val temporal: Boolean,
    ) {
        val valid get() = sigma >= 0f
    }

    /** Words for how visible the grain is at a normal viewing size. These bands are rules of thumb. */
    fun verdict(sigma: Float): String = when {
        sigma < 0f -> "Could not measure"
        sigma < 1.0f -> "Clean"
        sigma < 2.0f -> "Very light grain"
        sigma < 3.5f -> "Visible grain"
        sigma < 6.0f -> "Noisy"
        else -> "Heavy noise"
    }

    private class Block(val mean: Float, val sigma: Float)

    private fun finish(blocks: List<Block>, temporal: Boolean): Reading {
        val usable = blocks.filter { it.mean in 12f..243f }
        if (usable.size < 8) return Reading(-1f, -1f, -1f, -1f, -1f, usable.size, temporal)
        // Only the quietest blocks are used, as texture and edges add to a block's reading and never subtract.
        // Picking a low percentile reads a little under the true noise; the factors put that back (found with
        // pictures of known noise).
        val keep = if (temporal) 0.5f else 0.3f
        val correction = if (temporal) 1.06f else 1.28f
        fun low(list: List<Block>): Float {
            if (list.size < 6) return -1f
            val s = list.map { it.sigma }.sorted()
            val n = max(3, (s.size * keep).toInt())
            return s[(n / 2).coerceAtMost(s.size - 1)] * correction
        }
        val sh = usable.filter { it.mean < 60f }
        val mi = usable.filter { it.mean in 60f..170f }
        val hi = usable.filter { it.mean > 170f }
        val all = low(usable)
        return Reading(all, low(sh), low(mi), low(hi), usable.map { it.mean }.average().toFloat(), usable.size, temporal)
    }

    /** One picture. [x0..x1) and [y0..y1) limit the measured area; use the whole picture for none. */
    fun spatial(luma: IntArray, w: Int, h: Int, x0: Int = 0, y0: Int = 0, x1: Int = w, y1: Int = h): Reading {
        if (luma.size < w * h) return Reading(-1f, -1f, -1f, -1f, -1f, 0, false)
        val blocks = ArrayList<Block>()
        val c = sqrt(Math.PI / 2.0)
        var by = y0.coerceAtLeast(0)
        while (by + BLOCK <= min(y1, h)) {
            var bx = x0.coerceAtLeast(0)
            while (bx + BLOCK <= min(x1, w)) {
                var sum = 0.0; var mean = 0.0
                for (y in 1 until BLOCK - 1) for (x in 1 until BLOCK - 1) {
                    val i = (by + y) * w + bx + x
                    val v = luma[i - w - 1] - 2 * luma[i - w] + luma[i - w + 1] -
                        2 * luma[i - 1] + 4 * luma[i] - 2 * luma[i + 1] +
                        luma[i + w - 1] - 2 * luma[i + w] + luma[i + w + 1]
                    sum += abs(v)
                }
                for (y in 0 until BLOCK) for (x in 0 until BLOCK) mean += luma[(by + y) * w + bx + x]
                val n = (BLOCK - 2) * (BLOCK - 2)
                blocks += Block((mean / (BLOCK * BLOCK)).toFloat(), (c * sum / (6.0 * n)).toFloat())
                bx += BLOCK
            }
            by += BLOCK
        }
        return finish(blocks, false)
    }

    /** Two pictures of the same still scene, same size. Differences within a block are taken as noise. */
    fun temporal(a: IntArray, b: IntArray, w: Int, h: Int, x0: Int = 0, y0: Int = 0, x1: Int = w, y1: Int = h): Reading {
        if (a.size < w * h || b.size < w * h) return Reading(-1f, -1f, -1f, -1f, -1f, 0, true)
        val blocks = ArrayList<Block>()
        val d = DoubleArray(BLOCK * BLOCK)
        var by = y0.coerceAtLeast(0)
        while (by + BLOCK <= min(y1, h)) {
            var bx = x0.coerceAtLeast(0)
            while (bx + BLOCK <= min(x1, w)) {
                var mean = 0.0; var k = 0
                for (y in 0 until BLOCK) for (x in 0 until BLOCK) {
                    val i = (by + y) * w + bx + x
                    d[k++] = (a[i] - b[i]).toDouble()
                    mean += (a[i] + b[i]) / 2.0
                }
                val med = d.sorted().let { (it[31] + it[32]) / 2.0 }
                val dev = DoubleArray(d.size) { abs(d[it] - med) }.sorted()
                val rough = max(1.4826 * (dev[31] + dev[32]) / 2.0, 1.0)
                // spread of the differences with movement outliers left out; two independent pictures double the variance
                var sum = 0.0; var count = 0
                for (v in d) if (abs(v - med) <= 3.5 * rough) { sum += (v - med) * (v - med); count++ }
                blocks += Block((mean / (BLOCK * BLOCK)).toFloat(), if (count < 40) 99f else sqrt(sum / count / 2.0).toFloat())
                bx += BLOCK
            }
            by += BLOCK
        }
        return finish(blocks, true)
    }

    /** Whether two pictures show the same still scene well enough for [temporal]. Mean absolute difference, in levels. */
    fun looksStill(a: IntArray, b: IntArray, n: Int): Boolean {
        if (n <= 0) return false
        var s = 0L
        for (i in 0 until n) s += abs(a[i] - b[i])
        return s.toDouble() / n < 12.0
    }
}

/** From a noise reading to what to change. All amounts are in stops (a stop is a doubling of light). */
object NoiseAdvice {
    /** Noise level that cannot be seen at normal size. Noise is never exactly zero, so this is the goal. */
    const val TARGET = 1.0f

    class Advice(
        /** Light still to gain to reach the goal. 0 if the picture is already clean. */
        val needStops: Float,
        /** Stops of ISO to give up, paired with the same amount of shutter and aperture opening. */
        val isoDown: Float,
        val shutterOpen: Float,
        val apertureOpen: Float,
        /** What remains once ISO is at its base and shutter and aperture are at their limits: needs more light. */
        val addLight: Float,
    ) {
        val clean get() = needStops <= 0f
    }

    /**
     * Random noise in a picture of the same brightness falls with the square root of the light collected, so
     * halving the noise needs about two stops more light. Gaining light only helps noise if ISO is then lowered
     * to keep the same brightness, so the gain is limited by how far ISO sits above its base.
     *
     * @param isoStopsAboveBase how many stops the current ISO is above the camera's lowest clean ISO
     * @param shutterRoom stops the shutter can open before motion looks wrong (to a 360 degree shutter)
     * @param apertureRoom stops the lens can open
     */
    fun advise(sigma: Float, isoStopsAboveBase: Float, shutterRoom: Float, apertureRoom: Float): Advice {
        if (sigma <= TARGET) return Advice(0f, 0f, 0f, 0f, 0f)
        val need = (2.0 * ln((sigma / TARGET).toDouble()) / ln(2.0)).toFloat().coerceAtMost(8f)
        val iso = max(0f, isoStopsAboveBase)
        val canOpen = max(0f, shutterRoom) + max(0f, apertureRoom)
        val gain = min(need, min(iso, canOpen))
        val s = min(gain, max(0f, shutterRoom))
        val a = min(gain - s, max(0f, apertureRoom))
        return Advice(need, gain, s, a, max(0f, need - gain))
    }
}

/** Light meter for a live view picture, and the step from "this much too dark" to camera settings. */
object ExposureMath {
    /** Luma that a middle grey card shows as in an ordinary 8-bit picture (about 18% reflectance). */
    const val GREY = 116f
    private fun linear(luma: Float) = (max(luma, 1f) / 255f).toDouble().pow(2.2)

    /** Stops to add (+) or remove (-) so that an area showing [measured] luma shows [target] luma. */
    fun stopsToTarget(measured: Float, target: Float = GREY): Float =
        (ln(linear(target) / linear(measured)) / ln(2.0)).toFloat().coerceIn(-6f, 6f)

    /** Skin sits about 0.6 stop above middle grey. */
    fun faceTarget(): Float = (255.0 * (linear(GREY) * 2.0.pow(0.6)).pow(1 / 2.2)).toFloat()

    class Plan(
        val iso: Double, val shutter: Double, val aperture: Double,
        /** Stops of brightness change actually reached, and what could not be reached (+ needs light, - needs ND). */
        val reached: Float, val missing: Float,
    )

    private fun stops(value: Double) = ln(value) / ln(2.0)

    /** Nearest list value to [wanted], within [lo]..[hi] of the list's order. */
    private fun nearest(list: List<Double>, wanted: Double): Double = list.minByOrNull { abs(stops(it) - stops(wanted)) } ?: wanted

    /**
     * Chooses new settings that move the picture's brightness by [delta] stops, changing the least noisy thing
     * first. Darker picture needed: open the shutter (to [shutterCap] seconds), then the aperture, then raise ISO.
     * Brighter picture needed: lower ISO, then close the aperture. The shutter is never speeded up, because that
     * changes how motion looks; a leftover is reported as needing ND.
     */
    fun plan(delta: Float, iso: Double, shutter: Double, aperture: Double,
             isos: List<Double>, shutters: List<Double>, apertures: List<Double>, shutterCap: Double): Plan {
        var i = iso; var t = shutter; var f = aperture
        var left = delta.toDouble()
        fun gained(): Double = stops(i / iso) + stops(t / shutter) - 2 * stops(f / aperture)
        fun step(order: Int) {
            if (abs(left) < 0.17) return
            when (order) {
                0 -> { // shutter, only longer
                    if (left > 0) {
                        val cap = max(shutter, shutterCap)
                        val c = shutters.filter { it <= cap * 1.001 }
                        if (c.isNotEmpty()) t = max(t, nearest(c, min(t * 2.0.pow(left), cap)))
                    }
                }
                1 -> { // aperture
                    val c = apertures
                    if (c.isNotEmpty()) {
                        val want = if (left > 0) f / 2.0.pow(left / 2) else f * 2.0.pow(-left / 2)
                        val n = nearest(c, want)
                        f = if (left > 0) min(f, n) else max(f, n)
                    }
                }
                else -> { // ISO
                    if (isos.isNotEmpty()) {
                        val n = nearest(isos, i * 2.0.pow(left))
                        i = n
                    }
                }
            }
            left = delta - gained()
        }
        val order = if (delta > 0) intArrayOf(0, 1, 2) else intArrayOf(2, 1)
        for (o in order) step(o)
        val reached = gained().toFloat()
        return Plan(i, t, f, reached, (delta - reached))
    }
}
