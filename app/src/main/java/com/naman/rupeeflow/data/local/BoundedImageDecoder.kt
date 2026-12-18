package com.naman.rupeeflow.data.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream

/** Two-pass decoding caps allocation before pixels are loaded, including extreme aspect ratios. */
internal object BoundedImageDecoder {
    fun decode(maxDimension: Int, open: () -> InputStream?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds); Unit } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        }
        return open()?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    internal fun sampleSize(width: Int, height: Int, maxDimension: Int): Int {
        require(width > 0 && height > 0 && maxDimension > 0)
        var sample = 1
        val largest = maxOf(width, height).toLong()
        while ((largest + sample - 1) / sample > maxDimension && sample < (1 shl 30)) {
            sample *= 2
        }
        return sample
    }
}
