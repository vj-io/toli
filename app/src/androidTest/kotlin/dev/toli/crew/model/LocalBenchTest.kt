package dev.toli.crew.model

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.core.model.LocalModels
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Speed of the model on this phone, CPU against GPU, alternating. Runs only with `-e benchModel E2B|E4B`. Lines tagged TOLI_BENCH. */
@RunWith(AndroidJUnit4::class)
class LocalBenchTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private val args = InstrumentationRegistry.getArguments()

    private fun tempC(): Double? =
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it >= 0 }?.div(10.0)

    private val prompt = buildString {
        repeat(14) { append("Rule $it: the app is one HTML file with inline script and style, it must work offline, every button and input has an id and an accessible label, state survives a reload through localStorage, and numbers are shown with two decimals. ") }
        append("Now write a function that sums an array of numbers.")
    }

    private fun verify(spec: dev.toli.core.model.ModelSpec) {
        runBlocking { dev.toli.core.model.ModelDownload(spec, LocalModel.modelDir(ctx)).run().collect { } } // hash check; leaves the marker LocalModel needs
    }

    @Test fun bench() {
        val which = args.getString("benchModel"); assumeTrue(which != null)
        val spec = if (which == "E4B") LocalModels.E4B else LocalModels.E2B
        val f = File(LocalModel.modelDir(ctx), spec.fileName)
        assumeTrue("no model file", f.exists() && f.length() == spec.bytes)
        verify(spec)
        val runs = args.getString("benchRuns")?.toInt() ?: 3
        val m = LocalModel(ctx, spec)
        if (args.getString("benchGpuTest") != "no") {
            val t0 = System.nanoTime(); val ok = runBlocking { m.selfTestGpu() }
            Log.i("TOLI_BENCH", "$which selftest gpu_ok=$ok took ${(System.nanoTime() - t0) / 1_000_000} ms temp=${tempC()}")
        }
        val backends = args.getString("benchBackends")?.split(',') ?: listOf("cpu", "gpu")
        for (run in 1..runs) for (b in backends) {
            val (be, th) = b.split(':').let { it[0] to it.getOrNull(1)?.toInt() }
            m.forceGpu = be == "gpu"; m.threads = th
            val before = tempC()
            val t0 = System.nanoTime()
            val line = try {
                val st = runBlocking { m.measure(prompt, 64) }
                "loadMs=${st.loadMs} prefillTps=${st.prefillTps?.let { "%.1f".format(it) }} decodeTps=${st.decodeTps?.let { "%.1f".format(it) }} peakMb=${st.peakMemMb}"
            } catch (e: Exception) { "FAILED ${e.message}" }
            Log.i("TOLI_BENCH", "$which $b run=$run $line tempBefore=$before tempAfter=${tempC()} wallMs=${(System.nanoTime() - t0) / 1_000_000}")
        }
    }

    /** Same long system prompt, several calls, with and without a kept prefilled conversation. `-e benchWarm E2B|E4B` */
    @Test fun warmPrefix() {
        val which = args.getString("benchWarm"); assumeTrue(which != null)
        val spec = if (which == "E4B") LocalModels.E4B else LocalModels.E2B
        assumeTrue("no model file", File(LocalModel.modelDir(ctx), spec.fileName).let { it.exists() && it.length() == spec.bytes })
        verify(spec)
        val m = LocalModel(ctx, spec)
        m.forceGpu = args.getString("benchWarmGpu") == "yes"
        val rss = { File("/proc/self/status").readLines().first { it.startsWith("VmRSS:") }.split(Regex("\\s+"))[1].toLong() / 1024 }
        val questions = listOf("Write a function that sums an array of numbers.", "Write a function that returns the largest number.", "Write a function that reverses a string.")
        val texts = HashMap<String, String>()
        for (warm in listOf(false, true, false, true)) {
            m.warm = warm
            questions.forEachIndexed { i, q ->
                val t0 = System.nanoTime(); var first = 0L; val sb = StringBuilder()
                var end: dev.toli.core.model.ModelDelta.End? = null
                runBlocking {
                    m.stream(dev.toli.core.model.ModelRequest(prompt, listOf(dev.toli.core.model.ModelMessage("user", q)), temperature = 0.0, maxTokens = 48)).collect { d ->
                        if (d is dev.toli.core.model.ModelDelta.Text) { if (first == 0L) first = System.nanoTime(); sb.append(d.text) }
                        if (d is dev.toli.core.model.ModelDelta.End) end = d
                    }
                }
                val key = "q$i"; val prev = texts.getOrPut(key + warm) { sb.toString() }
                Log.i("TOLI_BENCH", "$which warm=$warm call=${i + 1} firstTokenMs=${(first - t0) / 1_000_000} totalMs=${(System.nanoTime() - t0) / 1_000_000} prefillTokens=${end?.inputTokens} sameAsOtherMode=${texts[key + !warm]?.let { it == sb.toString() }} text=${sb.take(60).replace(Regex("\\s+"), " ")}")
            }
            Log.i("TOLI_BENCH", "$which warm=$warm gpu=${m.forceGpu} rssMbAfter3Calls=${rss()}")
            m.unload(); Thread.sleep(500)
        }
    }
}
