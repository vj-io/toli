package dev.toli.crew.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.toli.core.agent.PhotoRequest
import dev.toli.core.model.LocalModels
import dev.toli.core.model.ModelDownload
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A photo of a paper register on its way to the model: made upright and small, then read by the model on this phone. */
@RunWith(AndroidJUnit4::class)
class PhotoReadTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val shot = File(ctx.cacheDir, "photo-test.jpg")

    @After fun cleanUp() { shot.delete() }

    /** A phone held upright stores the picture on its side and says so in EXIF. */
    @Test fun aSidewaysCameraPhotoComesOutUprightAndSmall() {
        shot.outputStream().use { Bitmap.createBitmap(3000, 1500, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        ExifInterface(shot.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        val jpeg = photoJpeg(shot)!!
        val back = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(512, back.width)
        assertEquals(1024, back.height)
    }

    @Test fun aMissingOrBrokenPhotoGivesNothing() {
        shot.delete()
        assertNull(photoJpeg(shot))
        shot.writeText("not a picture")
        assertNull(photoJpeg(shot))
    }

    /**
     * Needs a real model in the app's models folder; runs with each one there (the OnePlus has E2B and E4B, the Galaxy E2B).
     * The register says MILK in large letters and Litres in a column, which a model ignoring the picture cannot guess. Answers go to logcat under TOLI_MODEL.
     */
    @Test fun aPrintedRegisterBecomesARequestWithEveryModelHere() {
        val dir = LocalModel.modelDir(ctx)
        val here = listOf(LocalModels.E2B, LocalModels.E4B).filter { File(dir, it.fileName).let { f -> f.exists() && f.length() == it.bytes } }
        assumeTrue("no model file on this phone", here.isNotEmpty())
        val register = register()
        for (spec in here) {
            runBlocking { ModelDownload(spec, dir).run().toList() } // the hash check leaves the mark LocalModel needs
            val m = LocalModel(ctx, spec)
            val t0 = System.nanoTime()
            val en = runBlocking { m.readImage(register, PhotoRequest.prompt(hindi = false), PhotoRequest.MAX_TOKENS) }
            Log.i("TOLI_MODEL", "${spec.id} read the photo in ${(System.nanoTime() - t0) / 1_000_000} ms, English: $en")
            val hi = runBlocking { m.readImage(register, PhotoRequest.prompt(hindi = true), PhotoRequest.MAX_TOKENS) }
            Log.i("TOLI_MODEL", "${spec.id} Hindi: $hi")
            m.unload()
            val enText = PhotoRequest.clean(en)
            val hiText = PhotoRequest.clean(hi)
            assertTrue("${spec.id} did not read the register: $en", enText != null && listOf("milk", "litre", "liter").any { it in enText.lowercase() })
            assertTrue("${spec.id} wrote no Hindi: $hi", hiText != null && hiText.any { it in 'ऀ'..'ॿ' })
        }
    }

    /** A paper milk register as a camera might see it: a big heading, ruled columns, a few rows. No names. */
    private fun register(): ByteArray {
        val page = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 30, 90); textSize = 110f; isFakeBoldText = true }
        Canvas(page).run {
            drawColor(Color.rgb(250, 247, 235))
            drawText("MILK REGISTER", 120f, 150f, pen)
            pen.textSize = 52f; pen.isFakeBoldText = false; pen.strokeWidth = 3f
            val cols = listOf(80f, 380f, 680f, 940f)
            listOf("Date", "Litres", "Rupees", "Paid").forEachIndexed { i, h -> drawText(h, cols[i] + 10, 280f, pen) }
            drawLine(80f, 300f, 1140f, 300f, pen)
            listOf(listOf("1 Dec", "2", "120", "yes"), listOf("2 Dec", "1.5", "90", "yes"), listOf("3 Dec", "2", "120", "no"), listOf("4 Dec", "2.5", "150", "no"))
                .forEachIndexed { r, row -> row.forEachIndexed { i, v -> drawText(v, cols[i] + 10, 380f + r * 110, pen) }; drawLine(80f, 400f + r * 110, 1140f, 400f + r * 110, pen) }
            cols.drop(1).forEach { drawLine(it, 220f, it, 840f, pen) }
        }
        return ByteArrayOutputStream().also { page.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
}
