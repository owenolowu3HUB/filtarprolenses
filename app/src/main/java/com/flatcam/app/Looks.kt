package com.flatcam.app

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/** A 3D colour lookup table (red varies fastest). Used for monitor-only looks; recorded files stay flat. */
class Lut3D(val n: Int, val d: FloatArray) {
    fun apply(src: IntArray, dst: IntArray, count: Int) {
        val m = (n - 1) / 255f
        val last = n - 2
        val rStep = 3
        val gStep = n * 3
        val bStep = n * n * 3
        for (i in 0 until count) {
            val p = src[i]
            val r = ((p shr 16) and 255) * m
            val g = ((p shr 8) and 255) * m
            val b = (p and 255) * m
            val r0 = r.toInt().coerceAtMost(last); val g0 = g.toInt().coerceAtMost(last); val b0 = b.toInt().coerceAtMost(last)
            val fr = r - r0; val fg = g - g0; val fb = b - b0
            val base = ((b0 * n + g0) * n + r0) * 3
            val i000 = base
            val i100 = base + rStep
            val i010 = base + gStep
            val i001 = base + bStep
            val i110 = base + rStep + gStep
            val i101 = base + rStep + bStep
            val i011 = base + gStep + bStep
            val i111 = base + rStep + gStep + bStep

            // Tetrahedral interpolation uses four LUT corners instead of trilinear's
            // eight, which keeps live preview looks responsive on mobile CPUs.
            val i1: Int; val i2: Int
            val w0: Float; val w1: Float; val w2: Float; val w3: Float
            when {
                fr >= fg && fg >= fb -> { i1 = i100; i2 = i110; w0 = 1f - fr; w1 = fr - fg; w2 = fg - fb; w3 = fb }
                fr >= fb && fb > fg -> { i1 = i100; i2 = i101; w0 = 1f - fr; w1 = fr - fb; w2 = fb - fg; w3 = fg }
                fb > fr && fr >= fg -> { i1 = i001; i2 = i101; w0 = 1f - fb; w1 = fb - fr; w2 = fr - fg; w3 = fg }
                fg > fr && fr >= fb -> { i1 = i010; i2 = i110; w0 = 1f - fg; w1 = fg - fr; w2 = fr - fb; w3 = fb }
                fg >= fb && fb > fr -> { i1 = i010; i2 = i011; w0 = 1f - fg; w1 = fg - fb; w2 = fb - fr; w3 = fr }
                else -> { i1 = i001; i2 = i011; w0 = 1f - fb; w1 = fb - fg; w2 = fg - fr; w3 = fr }
            }
            val oR = d[i000] * w0 + d[i1] * w1 + d[i2] * w2 + d[i111] * w3
            val og = d[i000 + 1] * w0 + d[i1 + 1] * w1 + d[i2 + 1] * w2 + d[i111 + 1] * w3
            val ob = d[i000 + 2] * w0 + d[i1 + 2] * w1 + d[i2 + 2] * w2 + d[i111 + 2] * w3
            val ri = (oR * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (og * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (ob * 255f + 0.5f).toInt().coerceIn(0, 255)
            dst[i] = (255 shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
    }

    companion object {
        /** Parses an Adobe/Resolve .cube 3D LUT. Returns null if it is not a usable 3D cube. */
        fun parseCube(text: String): Lut3D? {
            var n = 0
            var out: FloatArray? = null
            var k = 0
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (line.startsWith("LUT_3D_SIZE")) { n = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: return null; if (n < 2 || n > 129) return null; out = FloatArray(n * n * n * 3); continue }
                if (line.startsWith("LUT_1D_SIZE")) return null
                val c = line[0]
                if (!(c.isDigit() || c == '-' || c == '.')) continue
                val o = out ?: return null
                val p = line.split(Regex("\\s+"))
                if (p.size < 3 || k + 3 > o.size) continue
                o[k++] = (p[0].toFloatOrNull() ?: 0f).coerceIn(0f, 1f)
                o[k++] = (p[1].toFloatOrNull() ?: 0f).coerceIn(0f, 1f)
                o[k++] = (p[2].toFloatOrNull() ?: 0f).coerceIn(0f, 1f)
            }
            val o = out ?: return null
            return if (k == o.size) Lut3D(n, o) else null
        }
    }
}

class Look(
    val name: String, val sat: Float, val contrast: Float,
    val sh: FloatArray = floatArrayOf(0f, 0f, 0f), val hi: FloatArray = floatArrayOf(0f, 0f, 0f),
    val fade: Float = 0f, val expo: Float = 1f, val bw: Boolean = false,
    val short: String = name.take(7).uppercase(), val filtar: Boolean = false, val natural: Boolean = false
)

/** Built-in cinematic looks. They expect the flat/log picture FilTarPro records and turn it into a graded display image. */
object Looks {
    val list = listOf(
        Look("FILTAR LOG", 1.12f, 1.1f, short = "FILTAR", filtar = true),
        Look("FILTAR NATURAL", 1.06f, 1.08f, short = "F-NAT", natural = true),
        Look("Natural Rec.709", 1.0f, 1.0f),
        Look("Teal and Orange", 1.15f, 1.08f, floatArrayOf(-0.06f, 0.02f, 0.07f), floatArrayOf(0.08f, 0.03f, -0.06f)),
        Look("Bleach Bypass", 0.55f, 1.3f),
        Look("Kodak Warm Film", 1.1f, 1.05f, floatArrayOf(0.02f, 0f, -0.02f), floatArrayOf(0.07f, 0.04f, -0.05f), 0.02f),
        Look("Moonlight Cool", 0.85f, 1.05f, floatArrayOf(-0.03f, 0f, 0.07f), floatArrayOf(-0.03f, 0f, 0.05f)),
        Look("Noir B&W", 0f, 1.25f, bw = true),
        Look("Faded Vintage", 0.8f, 0.95f, floatArrayOf(0.02f, 0.01f, 0.03f), floatArrayOf(0.05f, 0.03f, -0.02f), 0.06f),
        Look("Golden Hour", 1.2f, 1.05f, hi = floatArrayOf(0.09f, 0.05f, -0.07f), expo = 1.1f),
        Look("Neon Cyber", 1.4f, 1.15f, floatArrayOf(0.05f, -0.02f, 0.08f), floatArrayOf(-0.03f, 0.05f, 0.08f)),
        Look("Soft Pastel", 0.9f, 0.9f, hi = floatArrayOf(0.04f, 0.02f, 0.04f), fade = 0.08f),
        Look("Cinema Contrast", 1.05f, 1.25f, sh = floatArrayOf(0f, 0f, 0.02f))
    )

    /** k = strength of the log curve being recorded (0 = standard profile, picture is already display-ready). */
    fun build(look: Look, k: Float, gamma: Float = 0f): Lut3D {
        if (look.filtar) return buildFiltar(look, k, gamma)
        if (look.natural) return buildNatural(look, k, gamma)
        val n = 17
        val d = FloatArray(n * n * n * 3)
        val lk = if (k > 0f) ln(1f + k) else 0f
        val flat = k > 0f || gamma > 0f
        fun dec(y: Float): Float = if (k > 0f) (exp(y * lk) - 1f) / k else if (gamma > 0f) y.pow(gamma) else y
        fun disp(x: Float): Float {
            if (!flat) return x
            val e = x * look.expo
            val t = (e * (2.51f * e + 0.03f) / (e * (2.43f * e + 0.59f) + 0.14f)).coerceIn(0f, 1f)
            return t.pow(1f / 2.2f)
        }
        var i = 0
        for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
            var r = disp(dec(ri / (n - 1f))); var g = disp(dec(gi / (n - 1f))); var b = disp(dec(bi / (n - 1f)))
            r = (r - 0.5f) * look.contrast + 0.5f; g = (g - 0.5f) * look.contrast + 0.5f; b = (b - 0.5f) * look.contrast + 0.5f
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            if (look.bw) { r = l; g = l; b = l } else {
                r = l + (r - l) * look.sat; g = l + (g - l) * look.sat; b = l + (b - l) * look.sat
            }
            val lc = l.coerceIn(0f, 1f)
            val ws = (1f - lc) * (1f - lc); val wh = lc * lc
            r += look.sh[0] * ws + look.hi[0] * wh; g += look.sh[1] * ws + look.hi[1] * wh; b += look.sh[2] * ws + look.hi[2] * wh
            if (look.fade > 0f) { r = look.fade + r * (1f - look.fade); g = look.fade + g * (1f - look.fade); b = look.fade + b * (1f - look.fade) }
            d[i++] = r.coerceIn(0f, 1f); d[i++] = g.coerceIn(0f, 1f); d[i++] = b.coerceIn(0f, 1f)
        }
        return Lut3D(n, d)
    }

    private fun aces(e: Float): Float = (e * (2.51f * e + 0.03f) / (e * (2.43f * e + 0.59f) + 0.14f)).coerceIn(0f, 1f)

    /**
     * FILTAR LOG: reads whichever profile is being recorded (k / gamma describe its curve; both 0 = Standard), turns it
     * into a display picture with a soft shoulder, then grades it. Every step is strictly rising, so no tone is merged
     * with its neighbour: the toe is lifted a little instead of crushed, the S-curve keeps a slope of at least 0.7 at both
     * ends, and the colour boost is strongest on muted colours and fades out in the deepest shadows and brightest highlights.
     */
    private fun smooth(e0: Float, e1: Float, x: Float): Float { val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

    private fun hueOf(r: Float, g: Float, b: Float): Float {
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val c = mx - mn
        if (c < 1e-6f) return 0f
        val h = when (mx) { r -> ((g - b) / c) % 6f; g -> (b - r) / c + 2f; else -> (r - g) / c + 4f } * 60f
        return if (h < 0f) h + 360f else h
    }

    private fun fromHsv(h: Float, s: Float, v: Float): FloatArray {
        val c = v * s; val hh = (h % 360f) / 60f
        val x = c * (1f - kotlin.math.abs(hh % 2f - 1f)); val m = v - c
        val (r, g, b) = when (hh.toInt()) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
        return floatArrayOf(r + m, g + m, b + m)
    }

    /**
     * FILTAR NATURAL: a modern, neutral grade. Grey stays exactly grey (one curve for all three channels, no tint in
     * shadows or highlights), highlights roll off softly, and colour is boosted only on muted, non-skin colours. Skin
     * (orange-red hues of moderate saturation, at any brightness) is detected and gently pulled toward the skin line so
     * light and dark skin both stay natural, with no extra saturation.
     */
    private fun buildNatural(look: Look, k: Float, gamma: Float): Lut3D {
        val n = 33
        val d = FloatArray(n * n * n * 3)
        val lk = if (k > 0f) ln(1f + k) else 0f
        val flat = k > 0f || gamma > 0f
        fun dec(y: Float): Float = if (k > 0f) (exp(y * lk) - 1f) / k else if (gamma > 0f) y.pow(gamma) else y
        fun disp(c: Float): Float = if (flat) aces(dec(c)).pow(1f / 2.2f) else c
        fun grade(v: Float): Float {
            val u = 1f - v
            val lifted = v + 0.015f * u * u * u
            val s = lifted * lifted * (3f - 2f * lifted)
            return lifted + 0.22f * (s - lifted)
        }
        /** Highlight roll-off on brightness only, so colour keeps its hue and saturation as it nears white. */
        fun shoulder(l: Float): Float {
            if (l <= 0.85f) return l
            val t = (l - 0.85f) / 0.15f
            return 0.85f + 0.15f * (t - 0.35f * t * t)
        }
        var i = 0
        for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
            var r = grade(disp(ri / (n - 1f))); var g = grade(disp(gi / (n - 1f))); var b = grade(disp(bi / (n - 1f)))
            val l0 = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
            val f0 = if (!flat && l0 > 0.85f) shoulder(l0) / l0 else 1f   // log profiles already get a shoulder from the tone map
            r *= f0; g *= f0; b *= f0
            val l = l0 * f0
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            val sat = if (mx > 1e-4f) (mx - mn) / mx else 0f
            if (sat > 1e-4f) {
                val h = hueOf(r, g, b)
                val dh = ((h - 22f + 540f) % 360f) - 180f
                val hueW = smooth(0f, 1f, 1f - kotlin.math.abs(dh) / 28f)
                val satW = smooth(0.08f, 0.20f, sat) * (1f - smooth(0.62f, 0.85f, sat))
                val lumW = smooth(0.05f, 0.16f, l) * (1f - smooth(0.93f, 0.99f, l))
                val skin = hueW * satW * lumW
                val protect = (4f * l * (1f - l)).coerceIn(0f, 1f)
                val s = look.sat * (1f + 0.24f * (1f - sat) * protect * (1f - skin)) - 0.07f * skin
                r = l + (r - l) * s; g = l + (g - l) * s; b = l + (b - l) * s
                if (skin > 0f) {
                    val m2 = maxOf(r, g, b); val n2 = minOf(r, g, b)
                    val h2 = hueOf(r, g, b)
                    val dh2 = ((h2 - 22f + 540f) % 360f) - 180f
                    val rgb = fromHsv(h2 - dh2 * 0.30f * skin + 360f, if (m2 > 1e-4f) (m2 - n2) / m2 else 0f, m2)
                    val l3 = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2]
                    val sc = if (l3 > 1e-4f) l / l3 else 1f
                    r = rgb[0] * sc; g = rgb[1] * sc; b = rgb[2] * sc
                }
            }
            d[i++] = r.coerceIn(0f, 1f); d[i++] = g.coerceIn(0f, 1f); d[i++] = b.coerceIn(0f, 1f)
        }
        return Lut3D(n, d)
    }

    private fun buildFiltar(look: Look, k: Float, gamma: Float): Lut3D {
        val n = 25
        val d = FloatArray(n * n * n * 3)
        val lk = if (k > 0f) ln(1f + k) else 0f
        val flat = k > 0f || gamma > 0f
        fun dec(y: Float): Float = if (k > 0f) (exp(y * lk) - 1f) / k else if (gamma > 0f) y.pow(gamma) else y
        fun disp(c: Float): Float = if (flat) aces(dec(c)).pow(1f / 2.2f) else c
        fun grade(v: Float): Float {
            val u = 1f - v
            val lifted = v + 0.025f * u * u * u
            val s = lifted * lifted * (3f - 2f * lifted)
            return lifted + 0.28f * (s - lifted)
        }
        var i = 0
        for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
            var r = grade(disp(ri / (n - 1f))); var g = grade(disp(gi / (n - 1f))); var b = grade(disp(bi / (n - 1f)))
            val l = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
            val sat = if (mx > 1e-4f) (mx - mn) / mx else 0f
            val protect = (4f * l * (1f - l)).coerceIn(0f, 1f)
            val s = look.sat * (1f + 0.30f * (1f - sat) * protect)
            r = l + (r - l) * s; g = l + (g - l) * s; b = l + (b - l) * s
            val ws = (1f - l) * (1f - l); val wh = l * l
            r += -0.012f * ws + 0.012f * wh
            b += 0.014f * ws - 0.012f * wh
            d[i++] = r.coerceIn(0f, 1f); d[i++] = g.coerceIn(0f, 1f); d[i++] = b.coerceIn(0f, 1f)
        }
        return Lut3D(n, d)
    }
}

/**
 * Camera-log to Rec.709 viewing LUTs, built from the published curve formulas. They are for monitoring footage that was
 * really shot in that log (for example a Sony camera set to S-Log3). They assume full-range code values and do not
 * convert colour gamut, so they are close approximations, not the makers' official LUTs.
 */
object LogLooks {
    class Spec(val name: String, val short: String, val greyCode: Float, val decode: (Float) -> Float)

    private fun p10(x: Double) = 10.0.pow(x)

    val list = listOf(
        Spec("Sony S-Log3", "S-LOG3", 420f / 1023f) { y ->
            val c = y * 1023.0
            (if (y >= 171.2102946929 / 1023.0) p10((c - 420.0) / 261.5) * 0.19 - 0.01 else (c - 95.0) * 0.01125 / (171.2102946929 - 95.0)).toFloat()
        },
        Spec("Sony S-Log2", "S-LOG2", 0.30796f) { y -> ((p10((y - 0.646596) / 0.432699) - 0.037584) * 219.0 / 155.0).toFloat() },
        Spec("Nikon N-Log", "N-LOG", (650.0 * (0.18 + 0.0075).pow(1.0 / 3.0)).toFloat() / 1023f) { y ->
            val c = y * 1023.0
            (if (c <= 452.0) (c / 650.0).pow(3) - 0.0075 else kotlin.math.exp((c - 619.0) / 150.0)).toFloat()
        },
        Spec("RED Log3G10", "RED", 1f / 3f) { y -> ((p10(y / 0.224282) - 1.0) / 155.975327 - 0.01).toFloat() },
        Spec("Canon C-Log", "C-LOG", 0.3121f) { y -> ((p10((y - 0.0730597) / 0.529136) - 1.0) / 10.1596).toFloat() },
        Spec("Panasonic V-Log", "V-LOG", 0.4233f) { y -> (p10((y - 0.598206) / 0.241514) - 0.00873).toFloat() },
        Spec("ARRI LogC3", "LOGC", 0.3910f) { y -> ((p10((y - 0.385537) / 0.24719) - 0.052272) / 5.555556).toFloat() },
        Spec("Fujifilm F-Log", "F-LOG", 0.4593f) { y -> ((p10((y - 0.790453) / 0.344676) - 0.009468) / 0.555556).toFloat() },
    )

    private fun aces(e: Float): Float = (e * (2.51f * e + 0.03f) / (e * (2.43f * e + 0.59f) + 0.14f)).coerceIn(0f, 1f)

    /** Scene light with 18% grey at 0.18, shown with a soft highlight shoulder and a standard display gamma. */
    fun display(lin: Float): Float = aces(maxOf(0f, lin) * 0.62f).pow(1f / 2.2f)

    fun build(spec: Spec): Lut3D {
        val n = 25
        val d = FloatArray(n * n * n * 3)
        val curve = FloatArray(n) { display(spec.decode(it / (n - 1f))) }
        var i = 0
        for (bi in 0 until n) for (gi in 0 until n) for (ri in 0 until n) {
            var r = curve[ri]; var g = curve[gi]; var b = curve[bi]
            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
            r = l + (r - l) * 1.1f; g = l + (g - l) * 1.1f; b = l + (b - l) * 1.1f
            d[i++] = r.coerceIn(0f, 1f); d[i++] = g.coerceIn(0f, 1f); d[i++] = b.coerceIn(0f, 1f)
        }
        return Lut3D(n, d)
    }
}
