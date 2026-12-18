package dev.toli.crew.model

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The photo at [file] upright and at most [longSide] pixels on its long side, as JPEG bytes for the model; null when it cannot be read.
 * Cameras store a photo taken upright on its side and say so in EXIF; the model reads text better the right way up.
 */
fun photoJpeg(file: File, longSide: Int = 1024): ByteArray? {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
    if (size.outWidth <= 0 || size.outHeight <= 0) return null
    var sample = 1
    while (maxOf(size.outWidth, size.outHeight) / (sample * 2) >= longSide) sample *= 2 // decode no larger than needed: a camera photo is 50 MB as pixels
    val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val turn = when (runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    val scale = minOf(1f, longSide.toFloat() / maxOf(raw.width, raw.height))
    val upright = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postScale(scale, scale); postRotate(turn) }, true)
    return ByteArrayOutputStream().also { upright.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
}
