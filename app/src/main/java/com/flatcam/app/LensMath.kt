package com.flatcam.app

import kotlin.math.max

/** Pure arithmetic behind the digital lens and the "recording time left" display. */
object LensMath {
    /** A range of zoom values where the saved picture still has as many real sensor pixels as it needs. */
    class Span(val from: Float, val to: Float)
    /** A telephoto lens the camera switches to at [zoomRatio] (relative to the main lens), and its widest real picture. */
    class Tele(val zoomRatio: Float, val nativeWidth: Int)

    fun spans(mainNativeWidth: Int, outputWidth: Int, teles: List<Tele>, zoomMax: Float): List<Span> {
        val out = outputWidth.coerceAtLeast(1)
        val list = ArrayList<Span>()
        list += Span(0f, max(1f, mainNativeWidth.toFloat() / out))
        for (t in teles) {
            if (t.zoomRatio <= 1.1f || t.zoomRatio > zoomMax + 0.01f || t.nativeWidth <= 0) continue
            list += Span(t.zoomRatio, t.zoomRatio * max(1f, t.nativeWidth.toFloat() / out))
        }
        return list
    }

    fun isClean(spans: List<Span>, z: Float): Boolean = z <= 1.04f || spans.any { z >= it.from - 0.02f && z <= it.to + 0.02f }

    fun best(spans: List<Span>, zoomMax: Float): Float = (spans.maxOfOrNull { it.to } ?: 1f).coerceIn(1f, max(1f, zoomMax))

    /** How many times the picture is enlarged past its real detail at zoom z (1 = not at all). */
    fun enlargement(spans: List<Span>, z: Float): Float {
        val reach = spans.filter { it.from <= z + 0.02f }.maxOfOrNull { it.to } ?: 1f
        return max(1f, z / reach)
    }

    fun fmtLeft(seconds: Double): String {
        val s = if (seconds.isFinite()) seconds.toLong().coerceAtLeast(0) else 0L
        val h = s / 3600; val m = (s % 3600) / 60
        return when { h >= 100 -> "${h}h"; h >= 1 -> "${h}h%02dm".format(m); m >= 1 -> "${m}m"; else -> "<1m" }
    }

    fun secondsLeft(freeBytes: Long, reserveBytes: Long, bitsPerSecond: Double): Double =
        if (bitsPerSecond <= 0.0) 0.0 else (freeBytes - reserveBytes).coerceAtLeast(0L) * 8.0 / bitsPerSecond

    /** The nominal rate until about 8 s have been recorded, then the measured rate, kept within a believable band. */
    fun effectiveBps(nominal: Long, measured: Double, elapsedMs: Long): Long {
        if (elapsedMs < 8000 || measured <= 0.0) return nominal
        return measured.coerceIn(nominal * 0.4, nominal * 1.25).toLong()
    }

    /** Measures how fast a file grows: a moving average over one-second steps, so lumpy writes even out. */
    class RateMeter {
        private var lastT = 0L
        private var lastSize = 0L
        var startT = 0L; private set
        var bps = 0.0; private set
        fun reset() { lastT = 0L; bps = 0.0; startT = 0L }
        fun sample(sizeBytes: Long, nowMs: Long) {
            if (lastT == 0L) { lastT = nowMs; lastSize = sizeBytes; startT = nowMs; return }
            val dt = (nowMs - lastT) / 1000.0
            if (dt < 1.0) return
            val rate = (sizeBytes - lastSize) * 8 / dt
            lastT = nowMs; lastSize = sizeBytes
            if (rate >= 0) bps = if (bps == 0.0) rate else bps * 0.85 + rate * 0.15
        }
        fun elapsed(nowMs: Long) = if (startT == 0L) 0L else nowMs - startT
    }
}
