package com.flatcam.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Lens calibration for a camera that accepts relative focus nudges but reports no focus position.
 * The only feedback is the live picture, so the lens is measured by how sharp the picture is.
 * No Android classes here, so the logic can be tested against a simulated lens.
 *
 * Unit of distance: how far one large nudge toward FAR moves the lens.
 */

/** What calibration measured. Positions run from 0 (near stop) to [travel] (far stop). */
data class LensProfile(
    val travel: Double,
    /** Distance moved by one large nudge toward NEAR (1.0 if both directions move equally). */
    val nearGain: Double,
    /** Small nudges that equal one large nudge. 0 if the lens ignores small nudges. */
    val fineRatio: Double,
    /** Motion lost when the direction reverses. */
    val slack: Double,
    val intervalMs: Long,
    val latencyMs: Long,
    /** Worst position error seen in the final check, as a percentage of the full travel. */
    val errorPercent: Double,
    /** The nudge size used for large moves on this lens. */
    val large: Int = LARGE_NUDGE,
) {
    fun encode(): String = listOf(travel, nearGain, fineRatio, slack, intervalMs, latencyMs, errorPercent, large).joinToString(";")

    companion object {
        fun decode(text: String?): LensProfile? = try {
            val p = text!!.split(";")
            LensProfile(p[0].toDouble(), p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p[4].toLong(), p[5].toLong(), p[6].toDouble(), p[7].toInt())
                .takeIf { it.travel > 1 && it.nearGain > 0.2 && it.nearGain < 5 && it.fineRatio >= 0 && it.slack >= 0 && it.large in 2..7 }
        } catch (_: Exception) { null }
    }
}

const val LARGE_NUDGE = 7
const val SMALL_NUDGE = 1

/**
 * Keeps count of where the lens is, and says which nudge gets it closer to a target.
 * The count is only valid after [zeroNear] or [zeroFar], i.e. after the lens has been pushed into a stop.
 */
class LensDrive(val profile: LensProfile) {
    var position = 0.0
        private set
    var known = false
        private set
    /** NEAR large-nudge equivalents sent since the last zero; calibration uses it to correct the NEAR gain. */
    var nearSent = 0.0
        private set
    private var direction = 0
    /** How much of the slack is still to be taken up before the lens moves in [direction]. */
    private var slackLeft = 0.0
    private var endPushes = 0

    fun zeroNear() { position = 0.0; known = true; direction = -1; slackLeft = 0.0; nearSent = 0.0; endPushes = 0 }
    fun zeroFar() { position = profile.travel; known = true; direction = 1; slackLeft = 0.0; nearSent = 0.0; endPushes = 0 }
    fun forget() { known = false; endPushes = 0 }

    /** Extra nudges pushed into a stop, so that arriving at either end removes any error that built up. */
    fun endOverrun(): Int = max(4, ceil(profile.travel * 0.12).toInt())

    private fun units(dir: Int, size: Int): Double {
        val large = if (dir > 0) 1.0 else profile.nearGain
        return if (size == profile.large) large else large / profile.fineRatio
    }

    /** The next nudge toward [target], or 0 when there. The caller must send it and then call [sent]. */
    fun next(target: Double): Int {
        if (!known) return 0
        val goal = target.coerceIn(0.0, profile.travel)
        val end = if (goal <= 0.0) -1 else if (goal >= profile.travel) 1 else 0
        val diff = goal - position
        if (end != 0) {
            val arrived = if (end < 0) position <= 1e-6 else position >= profile.travel - 1e-6
            return if (arrived && endPushes >= endOverrun()) 0 else end * profile.large
        }
        val dir = if (diff > 0) 1 else -1
        val lost = if (dir == direction) slackLeft else profile.slack - slackLeft
        // a large nudge is used only when it cannot jump past the target
        if (abs(diff) >= units(dir, profile.large) - lost - 1e-9) return dir * profile.large
        if (profile.fineRatio > 0) return if (abs(diff) > units(dir, SMALL_NUDGE) / 2) dir * SMALL_NUDGE else 0
        return if (abs(diff) > units(dir, profile.large) / 2) dir * profile.large else 0
    }

    fun sent(nudge: Int) {
        if (nudge == 0 || !known) return
        val dir = if (nudge > 0) 1 else -1
        val size = if (abs(nudge) == profile.large) profile.large else SMALL_NUDGE
        if (dir != direction) { slackLeft = (profile.slack - slackLeft).coerceIn(0.0, profile.slack); direction = dir }
        var move = units(dir, size)
        if (dir < 0) nearSent += if (size == profile.large) 1.0 else 1.0 / profile.fineRatio
        val taken = min(move, slackLeft)
        slackLeft -= taken
        move -= taken
        val before = position
        position = (position + dir * move).coerceIn(0.0, profile.travel)
        val wasAtEnd = if (dir < 0) before <= 1e-6 else before >= profile.travel - 1e-6
        if (wasAtEnd) {
            if (++endPushes >= endOverrun()) {   // certainly against the stop now
                slackLeft = 0.0; nearSent = 0.0
            }
        } else endPushes = 0
    }
}

/** Calibration's view of the camera. */
interface LensPort {
    /** Send one focus nudge, -7..7. Positive is toward FAR. */
    fun nudge(step: Int)
    fun now(): Long
    fun sleep(ms: Long)
    /** Waits for a live-view frame newer than the last one returned: arrival time and sharpness. */
    fun nextFrame(): Pair<Long, Double>
    val cancelled: Boolean
    fun progress(percent: Int, message: String)
}

class LensCalibrationException(message: String) : Exception(message)

class LensCalibrator(private val port: LensPort, private val config: Config = Config()) {
    data class Config(
        /** Nudges used to reach a stop before the travel is known; far more than a lens needs. */
        val blindHomeNudges: Int = 160,
        val maxScanNudges: Int = 170,
        /** With less travel than this many large nudges, a smaller nudge is used so the steps are fine enough. */
        val minTravelNudges: Int = 24,
        val slowIntervalMs: Long = 140,
        val fastIntervals: List<Long> = listOf(95, 70, 50),
        val passPercent: Double = 2.0,
        val saveLimitPercent: Double = 5.0,
    )

    private var latencyMs = 450L
    private var noise = 0.01
    private var large = LARGE_NUDGE

    private class TravelTooShort : Exception()

    /** One pass in one direction through the sharpness peak. samples[i] is the sharpness after i nudges. */
    private class Scan(val samples: DoubleArray, val peak: Double, val floor: Double, val best: Double) {
        val nudges get() = samples.size - 1
        val past get() = nudges - peak
        /** Fractional nudge count at which the rising side first reaches the sharpness [v]. */
        fun crossing(v: Double): Double? {
            var top = 0
            for (i in samples.indices) if (samples[i] > samples[top]) top = i
            var i = top
            while (i > 0 && samples[i - 1] > v) i--
            if (i == 0 || samples[i] < v) return null
            return i - 1 + (v - samples[i - 1]) / (samples[i] - samples[i - 1])
        }
    }

    private fun check() { if (port.cancelled) throw LensCalibrationException("Calibration cancelled") }

    private fun send(step: Int, interval: Long) { check(); port.nudge(step); port.sleep(interval) }

    /** Sharpness once the picture has caught up with the last nudge. */
    private fun measure(frames: Int = 3): Double {
        check()
        val after = port.now() + latencyMs
        var frame = port.nextFrame()
        var guard = 0
        while (frame.first < after) {
            check(); frame = port.nextFrame()
            if (++guard > 200) throw LensCalibrationException("The live view stopped updating")
        }
        val values = DoubleArray(frames)
        values[0] = frame.second
        for (i in 1 until frames) values[i] = port.nextFrame().second
        values.sort()
        return if (frames % 2 == 1) values[frames / 2] else (values[frames / 2 - 1] + values[frames / 2]) / 2
    }

    private fun home(dir: Int, count: Int, interval: Long) {
        repeat(count) { send(dir * large, interval) }
        port.sleep(latencyMs)
    }

    private fun scan(dir: Int, overshoot: Int): Scan {
        val samples = ArrayList<Double>()
        samples.add(measure())
        var bestAt = 0
        var floor = samples[0]
        while (true) {
            if (samples.size > config.maxScanNudges) throw LensCalibrationException(
                "No clear focus point was found. Aim at a still subject with fine detail (printed text works well) 0.5 to 2 m away, " +
                    "in good light, filling the middle of the picture. Check that the lens switch is not blocking focus control.")
            send(dir * large, 20)
            val s = measure()
            samples.add(s)
            val i = samples.size - 1
            if (s > samples[bestAt]) bestAt = i
            if (s < floor) floor = s
            val best = samples[bestAt]
            val significant = best - floor > max(0.25, 8 * noise) * best
            if (significant && s < floor + 0.55 * (best - floor) && i - bestAt >= max(2, overshoot)) break
        }
        val best = samples[bestAt]
        val half = floor + 0.6 * (best - floor)
        var lo = bestAt
        while (lo > 0 && samples[lo - 1] > half) lo--
        var hi = bestAt
        while (hi < samples.size - 1 && samples[hi + 1] > half) hi++
        // Centre of the top of the curve, using the points where it crosses [half] on each side.
        val left = if (lo == 0) 0.0 else lo - 1 + (half - samples[lo - 1]) / (samples[lo] - samples[lo - 1])
        val right = if (hi == samples.size - 1) hi.toDouble() else hi + (samples[hi] - half) / (samples[hi] - samples[hi + 1])
        var weight = 0.0
        var sum = 0.0
        for (i in lo..hi) { val w = samples[i] - half; weight += w; sum += w * i }
        val centroid = if (weight > 0) sum / weight else bestAt.toDouble()
        val peak = 0.5 * centroid + 0.5 * (left + right) / 2
        return Scan(samples.toDoubleArray(), peak, floor, best)
    }

    /** Time from sending a nudge until the live view shows it, taken on the side of the peak where change is quickest. */
    private fun measureLatency(): Long {
        val results = ArrayList<Long>()
        for (trial in 0 until 5) {
            val dir = if (trial % 2 == 0) 1 else -1
            val before = measure()
            val sentAt = port.now()
            check(); port.nudge(dir * large)
            val frames = ArrayList<Pair<Long, Double>>()
            while (port.now() - sentAt < 900) { check(); frames.add(port.nextFrame()) }
            if (frames.size < 4) continue
            val after = (frames[frames.size - 1].second + frames[frames.size - 2].second) / 2
            if (abs(after - before) < max(0.04, 5 * noise) * max(after, before)) continue
            val threshold = before + 0.8 * (after - before)
            val hit = frames.firstOrNull { if (after > before) it.second >= threshold else it.second <= threshold } ?: continue
            results.add(hit.first - sentAt)
        }
        if (results.isEmpty()) return 700L   // could not be timed: wait generously
        results.sort()
        return (results.last() + 80).coerceIn(150, 900)
    }

    fun run(): LensProfile {
        for (size in intArrayOf(LARGE_NUDGE, 4, 2)) {
            large = size
            latencyMs = 900   // until it has been measured, wait long enough for any camera
            try { return calibrate() } catch (_: TravelTooShort) {}
        }
        throw LensCalibrationException("This lens moves its whole focus range in too few steps to calibrate. Nothing was saved.")
    }

    private fun calibrate(): LensProfile {
        port.progress(2, "Checking the picture…")
        val still = DoubleArray(10) { port.nextFrame().second }
        val mean = still.average()
        if (mean <= 0) throw LensCalibrationException("The live view is blank")
        noise = sqrt(still.sumOf { (it - mean) * (it - mean) } / still.size) / mean
        if (noise > 0.06) throw LensCalibrationException("The picture is changing too much. Put the camera on a tripod, aim at a still subject and use steady light.")

        port.progress(6, "Moving the lens to its near end…")
        home(-1, config.blindHomeNudges, config.slowIntervalMs)
        port.progress(14, "Finding the subject from the near end…")
        val fromNear = scan(1, 5)
        port.progress(26, "Timing the lens response…")
        // Step back onto the near side of the peak, where one nudge changes the picture the most.
        repeat(ceil(fromNear.past).toInt() + 2) { send(-large, config.slowIntervalMs) }
        latencyMs = measureLatency()

        port.progress(30, "Moving the lens to its far end…")
        home(1, config.blindHomeNudges, config.slowIntervalMs)
        port.progress(38, "Finding the subject from the far end…")
        val fromFar = scan(-1, 5)
        if (fromNear.peak + fromFar.peak < config.minTravelNudges && large > 2) throw TravelTooShort()
        // Room needed on both sides of the subject, so that the test passes never run into a stop.
        val room = min(fromNear.peak, fromFar.peak)
        if (room < 6) throw LensCalibrationException(
            if (fromNear.peak < fromFar.peak) "The subject is too close to the lens's near limit. Move it farther away (about 1 m) and try again."
            else "The subject is too near the far end of the lens. Move it closer (about 1 m) and try again.")

        // Reverse back and forth through the subject. Each reversal gives one equation in NEAR gain (g) and slack (s):
        //   FAR then NEAR:  m·g − s = k      NEAR then FAR:  K·g + s = M
        // (k, K = how far the earlier pass ran beyond the subject; m, M = nudges needed to get back.)
        port.progress(46, "Comparing near and far movement…")
        var smm = 0.0; var sms = 0.0; var sss = 0.0; var smy = 0.0; var ssy = 0.0
        fun equation(a: Double, b: Double, y: Double) { smm += a * a; sms += a * b; sss += b * b; smy += a * y; ssy += b * y }
        var previous = fromFar
        val farCurves = arrayListOf(fromNear)
        val overshoots = intArrayOf(7, 6, 11, 9, 8, 7)
        val limit = max(3, (room * 0.7).toInt())
        var equations = 0
        // distance from the subject to the stop that lies ahead of a pass going in dir
        fun ahead(dir: Int) = if (dir > 0) fromFar.peak else fromNear.peak
        for ((index, extra) in overshoots.withIndex()) {
            val dir = if (index % 2 == 0) 1 else -1
            val pass = scan(dir, min(extra, limit))
            // a pass that reached a stop did not really move as far as it was told to, so it cannot be compared
            if (previous.past < ahead(-dir) * 0.9) {
                equations++
                if (dir > 0) equation(previous.past, 1.0, pass.peak)       // previous pass went NEAR
                else equation(pass.peak, -1.0, previous.past)              // previous pass went FAR
            }
            if (dir > 0) farCurves.add(pass)
            previous = pass
            port.progress(46 + (index + 1) * 3, "Comparing near and far movement…")
        }
        val det = smm * sss - sms * sms
        if (equations < 4 || abs(det) < 1e-6) throw LensCalibrationException(
            "The picture stays sharp over too much of the focus range to measure the lens. Use a wider aperture (low F number) and put the subject about 1 m away.")
        var gain = (smy * sss - ssy * sms) / det
        var slack = (smm * ssy - sms * smy) / det
        if (slack < 0.12) { slack = 0.0; gain = smy / smm }
        if (gain < 0.4 || gain > 2.5 || slack > 6) throw LensCalibrationException(
            "The lens moved inconsistently (near/far ratio ${"%.2f".format(gain)}). Keep the camera and subject still, leave the zoom and focus ring alone, and try again.")

        fun peakFromNear() = fromNear.peak - slack
        fun travelFor(g: Double) = peakFromNear() + (fromFar.peak * g - slack)

        var travel = travelFor(gain)
        if (travel < 10) throw LensCalibrationException("The measured focus travel is too short to calibrate. Try again.")

        port.progress(66, "Measuring fine steps…")
        val fine = measureFine(farCurves)

        port.progress(74, "Finding the fastest reliable speed…")
        val interval = measureSpeed(travel, gain, peakFromNear())

        // Final check: wander about without touching the stops, return to the subject, and see how far off the count is.
        var best: LensProfile? = null
        var lastError = 100.0
        for (round in 0 until 4) {
            val candidate = LensProfile(travel, gain, fine, slack, interval, latencyMs, 100.0, large)
            var roundWorst = 0.0
            var offsetSum = 0.0
            var nearSum = 0.0
            for ((trial, route) in listOf(listOf(0.85, 0.25, 0.7), listOf(0.15, 0.9, 0.4, 0.75), listOf(0.7, 0.3, 0.8, 0.2)).withIndex()) {
                port.progress(78 + round * 5 + trial, "Checking accuracy (round ${round + 1})…")
                val drive = LensDrive(candidate)
                home(-1, homeCount(travel, gain), max(interval, 70))
                drive.zeroNear()
                for (fraction in route) travelTo(drive, fraction * travel)
                val p = peakFromNear()
                val startBelow = max(0.5, p - 6.0)
                travelTo(drive, max(0.25, startBelow - 2.0))
                travelTo(drive, startBelow)
                port.sleep(latencyMs)
                val from = drive.position
                val nearSent = drive.nearSent
                val pass = scan(1, 5)
                val offset = from + pass.peak - p
                roundWorst = max(roundWorst, abs(offset) / travel * 100)
                offsetSum += offset
                nearSum += nearSent
            }
            lastError = roundWorst
            val measured = candidate.copy(errorPercent = roundWorst)
            if (best == null || roundWorst < best.errorPercent) best = measured
            if (roundWorst <= max(config.passPercent, 60.0 / travel)) return measured.also { port.progress(100, "Done") }
            if (nearSum > 3) {   // the leftover error grows with NEAR movement, so correct that gain and check again
                gain = (gain + 0.7 * offsetSum / nearSum).coerceIn(0.4, 2.5)
                travel = travelFor(gain)
            }
        }
        val result = best
        if (result != null && result.errorPercent <= config.saveLimitPercent) return result.also { port.progress(100, "Done") }
        throw LensCalibrationException("The lens did not repeat closely enough (error ${"%.1f".format(result?.errorPercent ?: lastError)}% of travel). " +
            "Nothing was saved. Use a tripod and a detailed, well lit subject about 1 m away, then run it again.")
    }

    private fun homeCount(travel: Double, gain: Double) = ceil(travel / min(gain, 1.0) * 1.3).toInt() + 8

    private fun travelTo(drive: LensDrive, target: Double) {
        var guard = 0
        while (true) {
            val n = drive.next(target)
            if (n == 0) return
            send(n, max(drive.profile.intervalMs, 40))
            drive.sent(n)
            if (++guard > 2000) throw LensCalibrationException("The lens did not reach its target")
        }
    }

    /** Compares how many small and large nudges it takes to climb the same part of the sharpness curve. */
    private fun measureFine(curves: List<Scan>): Double {
        val floor = curves.minOf { it.floor }
        val top = curves.map { it.best }.average()
        val low = floor + 0.3 * (top - floor)
        val high = floor + 0.85 * (top - floor)
        val span = largeSpan(curves, low, high) ?: return 0.0
        val ratios = ArrayList<Double>()
        for (trial in 0 until 3) {
            // The lens is on the near side of the subject here: back off until clearly below the lower level.
            var s = measure()
            var guard = 0
            while (s >= floor + 0.15 * (top - floor)) {
                send(-large, 20); s = measure()
                if (++guard > config.maxScanNudges) return 0.0
            }
            send(-large, 20); s = measure()
            var previous = s
            var lowAt = -1.0
            var highAt = -1.0
            var count = 0
            while (highAt < 0) {
                send(SMALL_NUDGE, 20); count++
                s = measure()
                if (lowAt < 0 && s >= low) lowAt = count - 1 + ((low - previous) / (s - previous)).coerceIn(0.0, 1.0)
                if (lowAt >= 0 && s >= high) highAt = count - 1 + ((high - previous) / (s - previous)).coerceIn(0.0, 1.0)
                previous = s
                if (count > 260) return 0.0   // small nudges do not move this lens enough to be useful
            }
            if (highAt > lowAt) ratios.add((highAt - lowAt) / span)
        }
        ratios.sort()
        val ratio = if (ratios.isEmpty()) 0.0 else ratios[ratios.size / 2]
        return if (ratio < 1.5 || ratio > 60) 0.0 else ratio
    }

    /** How many large nudges the far-going passes needed to climb from sharpness [low] to [high]. */
    private fun largeSpan(curves: List<Scan>, low: Double, high: Double): Double? {
        val spans = curves.mapNotNull { c ->
            val a = c.crossing(low); val b = c.crossing(high)
            if (a != null && b != null && b > a) b - a else null
        }
        return if (spans.isEmpty()) null else spans.average()
    }

    /** Repeats the same move from the near stop at shorter intervals until nudges start getting lost. */
    private fun measureSpeed(travel: Double, gain: Double, peak: Double): Long {
        val count = max(3, (peak - 2.0).roundToInt())
        fun attempt(interval: Long): Double {
            home(-1, homeCount(travel, gain), 95)
            repeat(count) { send(large, interval) }
            port.sleep(250)
            return measure(5)
        }
        val reference = attempt(config.slowIntervalMs)
        send(large, config.slowIntervalMs)
        val oneMore = measure(5)
        // sharpness change that one lost nudge would cause at this spot
        val oneNudge = max(abs(oneMore - reference), reference * max(0.03, 4 * noise))
        var chosen = config.slowIntervalMs
        for (interval in config.fastIntervals) {
            val ok = (0 until 2).all { abs(attempt(interval) - reference) <= 0.6 * oneNudge }
            if (!ok) break
            chosen = interval
        }
        return chosen
    }
}
