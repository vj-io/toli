package dev.toli.crew.runtime

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PictureTest {
    /** A one-colour PNG of [w] by [h] pixels, one bit each, written without ever holding the picture in memory. */
    private fun png(w: Int, h: Int): ByteArray {
        val pixels = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { z -> val row = ByteArray(1 + (w + 7) / 8); repeat(h) { z.write(row) } } }.toByteArray()
        fun chunk(type: String, data: ByteArray): ByteArray {
            val crc = CRC32().apply { update(type.toByteArray()); update(data) }
            return ByteBuffer.allocate(12 + data.size).putInt(data.size).put(type.toByteArray()).put(data).putInt(crc.value.toInt()).array()
        }
        val header = ByteBuffer.allocate(13).putInt(w).putInt(h).put(1).put(0).put(0).put(0).put(0).array() // 1 bit, grey
        return byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + chunk("IHDR", header) + chunk("IDAT", pixels) + chunk("IEND", ByteArray(0))
    }

    private fun size(bytes: ByteArray) = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }.let { it.outWidth to it.outHeight }

    @Test fun aHugePictureFromAnotherPhoneIsRefused() {
        assertEquals(4096, picture(png(4096, 1))!!.width) // the control: such a file decodes, and the largest allowed side passes
        assertNull(picture(png(4097, 1)))
        assertNull(picture(png(1, 4097)))
        val huge = png(7000, 7000)
        note("a 7000 by 7000 picture takes ${huge.size} bytes")
        assertTrue(huge.size < 100_000)
        assertEquals(7000 to 7000, size(huge)) // a real picture, which would need 196 MB
        assertNull(picture(huge))
        assertNull(picture(byteArrayOf(1, 2, 3)))
    }
}
