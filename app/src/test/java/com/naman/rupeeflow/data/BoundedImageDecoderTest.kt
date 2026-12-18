package com.naman.rupeeflow.data

import com.naman.rupeeflow.data.local.BoundedImageDecoder
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class BoundedImageDecoderTest {
    @Test fun decodesPixelsAndClosesBothPasses() {
        val original = android.graphics.Bitmap.createBitmap(64, 32, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().also {
            original.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        original.recycle()
        var closes = 0
        val decoded = BoundedImageDecoder.decode(32) {
            object : java.io.ByteArrayInputStream(bytes) {
                override fun close() { closes++; super.close() }
            }
        }
        assertNotNull(decoded)
        assertTrue(decoded!!.width <= 32)
        assertEquals(2, closes)
        decoded.recycle()
    }

    @Test fun boundsLargePhotosAndPanoramasBeforeAllocation() {
        for ((width, height) in listOf(12000 to 9000, 100000 to 1, 1 to 100000, Int.MAX_VALUE to Int.MAX_VALUE)) {
            val sample = BoundedImageDecoder.sampleSize(width, height, 1920)
            assertTrue((maxOf(width, height).toLong() + sample - 1) / sample <= 1920)
            assertEquals(0, sample and (sample - 1))
        }
    }
    @Test fun smallImagesRetainResolution() {
        assertEquals(1, BoundedImageDecoder.sampleSize(512, 256, 512))
    }
}
