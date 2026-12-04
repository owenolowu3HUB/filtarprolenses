package com.flatcam.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import kotlin.math.min
import kotlin.math.roundToInt

/** Turns the camera's JPEG into the picture that was on screen: same frame, and the same monitor look. */
object StillRenderer {
    /** What the screen showed when the shutter was pressed. Aspects are width / height, upright. */
    class Spec(val frameRatio: Float, val previewAspect: Float, val sensorAspect: Float, val lut: Lut3D?)

    /** [exif] holds the camera's metadata to copy onto a re-encoded file; null if the original bytes are kept. */
    class Output(val bytes: ByteArray, val width: Int, val height: Int, val downscaled: Boolean, val exif: Map<String, String>?)

    private val copiedTags = listOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH
    )

    /** Clockwise degrees the stored pixels must be turned to stand upright. */
    fun rotationOf(jpeg: ByteArray, hint: Int): Int {
        val exif = try { ExifInterface(ByteArrayInputStream(jpeg)) } catch (_: Exception) { return hint }
        return when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }

    /**
     * [rotationHint] is only used if the JPEG's metadata cannot be read. Throws rather than returning
     * an uncropped picture, so a wrong frame is never saved without the user knowing.
     */
    fun render(jpeg: ByteArray, spec: Spec, rotationHint: Int = 0): Output {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        require(rawW > 0 && rawH > 0) { "The camera returned an unreadable picture" }

        // Some phones rotate the pixels themselves; others only record the rotation in the EXIF tag.
        // The tag tells which, so the two cases are never confused.
        val source = try { ExifInterface(ByteArrayInputStream(jpeg)) } catch (_: Exception) { null }
        val rotation = rotationOf(jpeg, rotationHint)
        val swap = rotation == 90 || rotation == 270
        val uprightW = if (swap) rawH else rawW
        val uprightH = if (swap) rawW else rawH
        val crop = FrameMath.crop(uprightW.toFloat() / uprightH, spec.previewAspect, spec.sensorAspect, spec.frameRatio)
        if (crop.isFull && spec.lut == null) return Output(jpeg, uprightW, uprightH, false, null)

        val rawCrop = if (swap) FrameMath.Crop(crop.fy, crop.fx) else crop
        val cw = (rawW * rawCrop.fx).roundToInt().coerceIn(1, rawW)
        val ch = (rawH * rawCrop.fy).roundToInt().coerceIn(1, rawH)
        val left = (rawW - cw) / 2
        val top = (rawH - ch) / 2
        val area = Rect(left, top, left + cw, top + ch)
        val tags = HashMap<String, String>()
        if (source != null) for (tag in copiedTags) source.getAttribute(tag)?.let { tags[tag] = it }

        var sample = 1
        while (true) {
            try {
                @Suppress("DEPRECATION")
                val decoder = BitmapRegionDecoder.newInstance(jpeg, 0, jpeg.size, false)
                    ?: throw IllegalStateException("The picture could not be cropped")
                var bitmap = try {
                    decoder.decodeRegion(area, BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }) ?: throw IllegalStateException("The picture could not be cropped")
                } finally { decoder.recycle() }
                if (rotation != 0) {
                    val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                        Matrix().apply { postRotate(rotation.toFloat()) }, true)
                    if (turned !== bitmap) bitmap.recycle()
                    bitmap = turned
                }
                spec.lut?.let { bitmap = applyLut(bitmap, it) }
                val out = ByteArrayOutputStream(jpeg.size)
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, out)) { "The picture could not be encoded" }
                val result = Output(out.toByteArray(), bitmap.width, bitmap.height, sample > 1, tags)
                bitmap.recycle()
                return result
            } catch (e: OutOfMemoryError) {
                if (sample >= 4) throw IllegalStateException("Not enough memory to process this photo size")
                sample *= 2
            }
        }
    }

    private fun applyLut(input: Bitmap, lut: Lut3D): Bitmap {
        var bitmap = input
        if (!bitmap.isMutable) {
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: throw OutOfMemoryError()
            bitmap.recycle()
            bitmap = copy
        }
        val w = bitmap.width
        val rows = 128
        val src = IntArray(w * rows)
        val dst = IntArray(w * rows)
        var y = 0
        while (y < bitmap.height) {
            val n = min(rows, bitmap.height - y)
            bitmap.getPixels(src, 0, w, 0, y, w, n)
            lut.apply(src, dst, w * n)
            bitmap.setPixels(dst, 0, w, 0, y, w, n)
            y += n
        }
        return bitmap
    }

    /** Puts the camera's exposure details back on a file that had to be re-encoded. */
    fun writeExif(file: FileDescriptor, output: Output) {
        val tags = output.exif ?: return
        try {
            val exif = ExifInterface(file)
            for ((tag, value) in tags) exif.setAttribute(tag, value)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.saveAttributes()
        } catch (_: Exception) { /* the picture itself is already saved */ }
    }
}
