package com.flatcam.app

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Runs [SubjectTracker] on preview bitmaps. Use from one thread only. */
class BitmapTracker {
    private val tracker = SubjectTracker()
    private var pixels = IntArray(0)
    private var gray = IntArray(0)

    /** Pass [seed] (fractions of the frame) to start following that spot; null continues following. */
    fun process(frame: Bitmap, seed: Pair<Float, Float>?): SubjectTracker.Result {
        val k = min(1f, 240f / max(frame.width, frame.height))
        val w = (frame.width * k).roundToInt().coerceAtLeast(16)
        val h = (frame.height * k).roundToInt().coerceAtLeast(16)
        val small = if (w == frame.width && h == frame.height) frame else Bitmap.createScaledBitmap(frame, w, h, true)
        val n = w * h
        if (pixels.size != n) { pixels = IntArray(n); gray = IntArray(n) }
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== frame) small.recycle()
        for (i in 0 until n) {
            val p = pixels[i]
            gray[i] = (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
        }
        return if (seed != null) tracker.seed(gray, w, h, seed.first, seed.second) else tracker.track(gray, w, h)
    }
}
