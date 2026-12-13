package dev.zacx.muster.feature.notify

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * An officer draft's image, decoded for its notification's big picture with
 * bounds: its size is read first (inJustDecodeBounds), a side over
 * [MAX_SOURCE_PX] or an unreadable header is refused, and the decode is
 * subsampled so neither side exceeds [MAX_PX]. Null for anything that does
 * not decode — which leaves the card without a button, since the phone did
 * not draw what it would sign.
 */
object DraftPicture {
    /**
     * The largest side drawn. The bitmap travels in the notification's
     * RemoteViews over binder (about 1 MB per transaction), so it is kept
     * small: 480 px a side in RGB_565 is at most 450 KiB, and the view shows
     * it at most 128 dp tall.
     */
    const val MAX_PX = 480

    /** The largest side read at all (an image muster accepted is far smaller). */
    const val MAX_SOURCE_PX = 16384

    fun decode(bytes: ByteArray): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val (w, h) = bounds.outWidth to bounds.outHeight
        if (w <= 0 || h <= 0 || w > MAX_SOURCE_PX || h > MAX_SOURCE_PX) {
            null
        } else {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(w, h, MAX_PX)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** The power-of-two subsampling that brings both sides to at most [maxPx]. */
    fun sampleSize(w: Int, h: Int, maxPx: Int): Int {
        var s = 1
        while (w / s > maxPx || h / s > maxPx) s *= 2
        return s
    }
}
