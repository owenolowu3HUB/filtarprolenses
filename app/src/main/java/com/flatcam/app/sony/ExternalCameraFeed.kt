package com.flatcam.app.sony

import android.graphics.Bitmap

/** Optional bridge to the existing FilTarView monitor connection while USB live view is active. */
object ExternalCameraFeed {
    @Volatile var frameSink: ((Bitmap) -> Unit)? = null
    @Volatile var filTarProSink: ((Bitmap) -> Unit)? = null
    @Volatile var latestFrame: Bitmap? = null
    @Volatile var sonyController: SonyA6400UsbController? = null

    fun publish(frame: Bitmap) {
        latestFrame = frame
        try { frameSink?.invoke(frame) } catch (_: Exception) {}
        try { filTarProSink?.invoke(frame) } catch (_: Exception) {}
    }
}
