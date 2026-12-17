package dev.toli.crew.runtime

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/** The most pixels on a side of a screenshot from another phone. Toli's own are at most 720 wide. */
const val MAX_SIDE = 4096

/**
 * Decodes a screenshot that came from another phone. A few kilobytes can describe a picture whose pixels fill the whole memory,
 * so only its size is read first, and a picture larger than [MAX_SIDE] on a side, or a broken one, gives null.
 */
fun picture(bytes: ByteArray): Bitmap? {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
    if (size.outWidth !in 1..MAX_SIDE || size.outHeight !in 1..MAX_SIDE) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
