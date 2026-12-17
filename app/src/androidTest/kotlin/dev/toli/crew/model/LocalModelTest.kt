package dev.toli.crew.model

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import dev.toli.core.model.ModelSpec
import java.io.File
import java.security.MessageDigest
import dev.toli.core.model.ModelDownload
import dev.toli.core.model.LocalModels
import dev.toli.core.model.ModelDelta
import kotlinx.coroutines.flow.take
import org.junit.Assume.assumeTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Paths that need no real model: they prove the LiteRT-LM library loads here and that failures arrive as [ModelError], not crashes. */
@RunWith(AndroidJUnit4::class)
class LocalModelTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val spec = ModelSpec("probe", "probe.litertlm", "https://example.invalid/p", 4096, "00")
    private val file = File(LocalModel.modelDir(ctx), spec.fileName)
    private val ask = ModelRequest("sys", listOf(ModelMessage("user", "hi")))

    @After fun cleanUp() { file.delete(); File(file.path + ".ok").delete() }

    private fun failure(req: ModelRequest = ask): ModelError {
        val m = LocalModel(ctx, spec)
        try { runBlocking { m.stream(req).toList() } } catch (e: ModelError) { return e }
        fail("expected a ModelError"); throw IllegalStateException()
    }

    @Test fun missingFileSaysNotDownloaded() {
        file.delete()
        assertTrue("not downloaded" in failure().message!!)
    }

    @Test fun wrongSizeFileIsNotLoaded() {
        file.parentFile!!.mkdirs(); file.writeBytes(ByteArray(10))
        assertTrue("not downloaded" in failure().message!!)
    }

    @Test fun lastMessageMustBeFromTheUser() {
        assertTrue("user message" in failure(ask.copy(messages = listOf(ModelMessage("assistant", "x")))).message!!)
    }

    @Test fun unverifiedFileIsNotLoadedEvenWithTheRightSize() {
        file.parentFile!!.mkdirs(); file.writeBytes(ByteArray(4096))
        assertTrue("not been checked" in failure().message!!)
    }

    @Test fun garbageFileOfTheRightSizeFailsAsModelError() {
        file.parentFile!!.mkdirs(); file.writeBytes(ByteArray(4096))
        val sp = spec.copy(sha256 = MessageDigest.getInstance("SHA-256").digest(ByteArray(4096)).joinToString("") { "%02x".format(it) })
        runBlocking { ModelDownload(sp, file.parentFile!!).run().toList() } // the real hash check; it also leaves the marker LocalModel requires
        val m = LocalModel(ctx, sp)
        val e = try { runBlocking { m.stream(ask).toList() }; null } catch (e: ModelError) { e }
        assertTrue("expected the load to fail", e != null)
        assertEquals("The model could not be loaded on this phone.", e!!.message)
        assertFalse(m.stats.value.loaded)
    }

    /** Runs only when a real model was pushed to the app's models folder (adb push). Prints measurements to logcat under TOLI_MODEL. */
    @Test fun realModelWhenPresent() {
        val real = LocalModels.E2B
        val f = File(LocalModel.modelDir(ctx), real.fileName)
        assumeTrue("no model file on this phone", f.exists() && f.length() == real.bytes)
        val done = runBlocking { ModelDownload(real, f.parentFile!!).run().toList() }.last()
        assertTrue("hash check: $done", done is dev.toli.core.model.DownloadEvent.Done)
        val m = LocalModel(ctx, real)
        val st = runBlocking { m.measure() }
        Log.i("TOLI_MODEL", "measure: $st")
        assertTrue(st.loadMs!! > 0); assertTrue(st.decodeTps!! > 0.0); assertTrue(st.prefillTps!! > 0.0)
        val out = runBlocking { m.stream(ModelRequest("Answer briefly.", listOf(ModelMessage("user", "What is 2+2? Answer with one word.")))).toList() }
        val text = out.filterIsInstance<ModelDelta.Text>().joinToString("") { it.text }
        Log.i("TOLI_MODEL", "answer: ${text.take(200)}")
        assertTrue("empty answer", text.isNotBlank()); assertTrue(out.last() is ModelDelta.End)
        // cancel really stops: take(3) cancels the stream, and the next request must start promptly and answer
        val t0 = System.nanoTime()
        runBlocking { m.stream(ModelRequest("s", listOf(ModelMessage("user", "Count from 1 to 500, one number per line.")))).take(3).toList() }
        Log.i("TOLI_MODEL", "cancel returned after ${(System.nanoTime() - t0) / 1_000_000} ms")
        val again = runBlocking { m.stream(ModelRequest("Answer briefly.", listOf(ModelMessage("user", "Say yes.")))).toList() }
        assertTrue(again.filterIsInstance<ModelDelta.Text>().isNotEmpty())
        m.unload()
    }

    /** The speed test dies on purpose in its own process: the app must live and answer on the CPU. Needs the real E2B on the phone. */
    @Test fun speedTestProcessDyingDoesNotHurtTheApp() {
        val real = LocalModels.E2B
        val f = File(LocalModel.modelDir(ctx), real.fileName)
        assumeTrue("no model file on this phone", f.exists() && f.length() == real.bytes)
        runBlocking { ModelDownload(real, f.parentFile!!).run().toList() }
        File(ctx.filesDir, "speed").deleteRecursively()
        val m = LocalModel(ctx, real)
        assertEquals(null, m.gpuVerdict)
        val ranIt = runBlocking { SpeedTestRunner(ctx).run(m, dieForTest = true) }
        assertTrue("service did not start", ranIt)
        assertEquals("a dead test must leave GPU not trusted", false, m.gpuVerdict)
        val out = runBlocking { m.stream(ModelRequest("Answer briefly.", listOf(ModelMessage("user", "Say yes.")))).toList() }
        assertTrue(out.filterIsInstance<dev.toli.core.model.ModelDelta.Text>().isNotEmpty())
        assertEquals("cpu", m.stats.value.backend)
        Log.i("TOLI_MODEL", "speed-test process died on purpose; app answered on ${m.stats.value.backend}")
        m.unload()
    }
}
