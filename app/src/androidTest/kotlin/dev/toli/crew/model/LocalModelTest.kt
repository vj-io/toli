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
import kotlinx.coroutines.flow.onEach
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
        withEmptySpeedDir {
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

    /**
     * Runs [block] with an empty `files/speed`, then puts the phone's own folder back (moved, so contents and file times stay).
     * That folder holds the app's verdicts and measured speeds, which belong to the phone's owner, not to the test.
     */
    private fun withEmptySpeedDir(block: () -> Unit) {
        val dir = File(ctx.filesDir, "speed"); val kept = File(ctx.filesDir, "speed-kept-by-test")
        check(!kept.exists()) { "an earlier run left $kept: move it back to $dir by hand" }
        if (dir.exists()) check(dir.renameTo(kept))
        try { block() } finally { dir.deleteRecursively(); if (kept.exists()) check(kept.renameTo(dir)) }
    }

    /** Speculative decoding and the kept prefix (switched on here; the app leaves it off) must not change the text (greedy). Needs the real E2B. */
    @Test fun speculativeDecodingAndWarmPrefixKeepTheText() {
        val real = LocalModels.E2B
        val f = File(LocalModel.modelDir(ctx), real.fileName)
        assumeTrue("no model file on this phone", f.exists() && f.length() == real.bytes)
        runBlocking { ModelDownload(real, f.parentFile!!).run().toList() }
        fun ask(m: LocalModel, q: String) = runBlocking { m.stream(ModelRequest("Answer with code only.", listOf(ModelMessage("user", q)), temperature = 0.0, maxTokens = 80)).toList() }
            .filterIsInstance<dev.toli.core.model.ModelDelta.Text>().joinToString("") { it.text }
        val qs = listOf("Write a JavaScript function that sums an array.", "Write a JavaScript function that reverses a string.")
        val plain = LocalModel(ctx, real).apply { forceGpu = false; specMode = null; warm = false }
        val base = qs.map { ask(plain, it) }; plain.unload(); Thread.sleep(800)
        val fast = LocalModel(ctx, real).apply { forceGpu = false; warm = true }   // spec mode stays at its default (on); warm is off by default now, so turn the kept prefix on
        val twice = qs.map { ask(fast, it) } + ask(fast, qs[0])        // the later calls reuse the kept conversation
        fast.unload()
        assertEquals(base, twice.take(2)); assertEquals(base[0], twice[2])
        assertTrue(base.all { it.isNotBlank() })
    }

    /**
     * A Prover phone writes the checks of job after job with one [LocalModel] (phone session 5: the second job's checks failed with
     * "Cannot auto-resize tensor kv_cache_v_20"). The app's own settings: E4B on the CPU, speculative decoding and the kept prefix on.
     * Needs the real E4B and `-e toliRepeat yes` (it takes minutes); every model call is logged under TOLI_KV.
     */
    @Test fun e4bWritesChecksJobAfterJob() {
        assumeTrue("needs -e toliRepeat yes", androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("toliRepeat") == "yes")
        val real = LocalModels.E4B
        val f = File(LocalModel.modelDir(ctx), real.fileName)
        assumeTrue("no E4B on this phone", f.exists() && f.length() == real.bytes)
        runBlocking { ModelDownload(real, f.parentFile!!).run().toList() }
        val m = LocalModel(ctx, real)
        var n = 0
        val logged = object : dev.toli.core.model.ModelClient by m {
            override fun stream(req: ModelRequest) = kotlinx.coroutines.flow.flow {
                val call = ++n; val t0 = System.nanoTime()
                Log.i("TOLI_KV", "call $call ${req.system.take(24).replace('\n', ' ')} messages=${req.messages.size} chars=${req.messages.sumOf { it.text.length }}")
                try {
                    m.stream(req).collect { if (it is ModelDelta.End) Log.i("TOLI_KV", "call $call end in ${(System.nanoTime() - t0) / 1_000_000} ms: prefill ${it.inputTokens} decode ${it.outputTokens} cutOff ${it.cutOff}"); emit(it) }
                } catch (e: Exception) {
                    Log.i("TOLI_KV", "call $call failed after ${(System.nanoTime() - t0) / 1_000_000} ms: ${e.message} / ${e.cause?.message?.take(400)}"); throw e
                }
            }
        }
        val agent = dev.toli.core.agent.Agent(logged, kotlinx.coroutines.Dispatchers.IO) { _, _ -> }
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        // `-e toliJobs n` jobs, the tip calculator and the milk account in turn (phone session 5), `-e toliGapS s` seconds after the first.
        val asks = listOf(
            "A tip calculator: enter the bill amount and the tip percent, and show the tip and the total.",
            "A daily milk account: add the litres for each day and show the month's total and the amount at 60 rupees a litre.",
        )
        val jobs = List(args.getString("toliJobs")?.toInt() ?: 3) { asks[it % 2] }
        val gapMs = (args.getString("toliGapS")?.toLong() ?: 0L) * 1000
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val failed = jobs.mapIndexedNotNull { i, ask ->
            if (i == 1 && gapMs > 0) { Log.i("TOLI_KV", "gap of $gapMs ms"); Thread.sleep(gapMs) }
            if (power.currentThermalStatus > 1) { Log.i("TOLI_KV", "thermal status ${power.currentThermalStatus}: stopping before job ${i + 1}"); return@mapIndexedNotNull "job ${i + 1}: not run, phone too warm" }
            val t0 = System.nanoTime()
            try {
                val d = runBlocking { agent.writeChecks(listOf(ask), emptyList(), emptyList()) }
                Log.i("TOLI_KV", "job ${i + 1} wrote ${d.checks.size} checks in ${(System.nanoTime() - t0) / 1_000_000} ms"); null
            } catch (e: Exception) {
                Log.i("TOLI_KV", "job ${i + 1} failed after ${(System.nanoTime() - t0) / 1_000_000} ms: ${e.message}"); "job ${i + 1}: ${e.message}"
            }
        }
        m.unload()
        assertEquals(emptyList<String>(), failed)
    }

    /**
     * The Prover's model calls for the checks of job after job, as in phone session 5 and e4bWritesChecksJobAfterJob, with fixed texts
     * so that no call depends on what the model wrote before: per job the checks question (kept prefix), the repair question (a new
     * conversation with history), then the second-opinion question (kept prefix) twice. Jobs alternate tip calculator and milk account.
     * Needs the real E4B and `-e toliRepeat yes`; `-e toliJobs n`, `-e toliGapS s` (pause after the first job), and the arms
     * `-e toliWarm yes|no` (kept prefix on or off) and `-e toliSpec no` (no speculative decoding). Every call is logged under TOLI_KV.
     */
    @Test fun e4bRepeatsTheProverCallsWithFixedTexts() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        assumeTrue("needs -e toliRepeat yes", args.getString("toliRepeat") == "yes")
        val real = LocalModels.E4B
        val f = File(LocalModel.modelDir(ctx), real.fileName)
        assumeTrue("no E4B on this phone", f.exists() && f.length() == real.bytes)
        runBlocking { ModelDownload(real, f.parentFile!!).run().toList() }
        // An hour before the idle unload, so that `-e toliGapS` can let the kept prefixes age past the default five minutes.
        val m = LocalModel(ctx, real, idleMs = 60 * 60_000).apply { args.getString("toliWarm")?.let { warm = it == "yes" }; if (args.getString("toliSpec") == "no") specMode = null }
        Log.i("TOLI_KV", "arm warm=${m.warm} specMode=${m.specMode}")
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val p = dev.toli.core.agent.Prompts
        fun type(t: String, x: String) = dev.toli.core.job.Step.Type(t, x)
        fun tap(t: String) = dev.toli.core.job.Step.Tap(t)
        fun read(t: String, v: Double) = dev.toli.core.job.Step.ExpectNumber(t, v)
        fun second(ask: String, checks: List<dev.toli.core.job.Check>, purposes: Map<String, String>) = p.recompute(listOf(ask),
            checks.flatMap { c -> c.steps.withIndex().filter { it.value is dev.toli.core.job.Step.ExpectNumber }.map { (i, s) -> Triple(c, i, purposes.getValue((s as dev.toli.core.job.Step.ExpectNumber).target)) } })
        class Fixed(val ask: String, val answer: String, val second: String)
        val tipAsk = "A tip calculator: enter the bill amount and the tip percent, and show the tip and the total."
        val milkAsk = "A daily milk account: add the litres for each day and show the month's total and the amount at 60 rupees a litre."
        // Answers the Lead's model wrote for these requests in phone session 5.
        val tip = Fixed(tipAsk, """{"ui":[{"id":"bill-amount","kind":"input","purpose":""},{"id":"tip-percent","kind":"input","purpose":""},{"id":"tip-amount","kind":"text","purpose":""},{"id":"total-amount","kind":"text","purpose":""}],"checks":[{"title":"Calculates the tip amount","why":"show the tip","steps":[{"t":"type","target":"bill-amount","text":"50"},{"t":"type","target":"tip-percent","text":"20"},{"t":"expectNumber","target":"tip-amount","value":10.0,"tolerance":0.01}]},{"title":"Calculates the total amount","why":"","steps":[{"t":"type","target":"bill-amount","text":"50"},{"t":"type","target":"tip-percent","text":"20"},{"t":"expectNumber","target":"total-amount","value":60.0,"tolerance":0.01}]},{"title":"Tests different bill amount","why":"enter the bill amount","steps":[{"t":"type","target":"bill-amount","text":"200"},{"t":"type","target":"tip-percent","text":"10"},{"t":"expectNumber","target":"tip-amount","value":20.0,"tolerance":0.01}]},{"title":"Tests different tip percent","why":"the tip percent","steps":[{"t":"type","target":"bill-amount","text":"100"},{"t":"type","target":"tip-percent","text":"50"},{"t":"expectNumber","target":"total-amount","value":150.0,"tolerance":0.01}]}]}""", second(tipAsk, listOf(
            dev.toli.core.job.Check("c1", "Tip", steps = listOf(type("bill-amount", "800"), type("tip-percent", "15"), read("tip-amount", 120.0), read("total-amount", 920.0))),
            dev.toli.core.job.Check("c2", "Total", steps = listOf(type("bill-amount", "250"), type("tip-percent", "10"), read("total-amount", 275.0))),
        ), mapOf("tip-amount" to "bill times tip percent divided by 100", "total-amount" to "bill plus tip")))
        val milk = Fixed(milkAsk, """{"ui":[{"id":"entry-date","kind":"date","purpose":"day for the milk entry"},{"id":"entry-litres","kind":"number","purpose":"litres of milk for that day"},{"id":"add-entry","kind":"button","purpose":"adds the litres for the selected day to the account"},{"id":"month-total","kind":"text","purpose":"total litres entered for the selected month; number only"},{"id":"month-amount","kind":"text","purpose":"month's total litres multiplied by 60 rupees per litre; number only"},{"id":"milk-entry-row","kind":"row","purpose":"one milk entry: its date and litres, in the order added"}],"checks":[{"title":"Adds daily litres to the monthly total and amount","why":"add the litres for each day and show the month's total and the amount at 60 rupees a litre","steps":[{"t":"type","target":"entry-date","text":"2026-12-01"},{"t":"type","target":"entry-litres","text":"2"},{"t":"tap","target":"add-entry"},{"t":"type","target":"entry-date","text":"2026-12-02"},{"t":"type","target":"entry-litres","text":"3.5"},{"t":"tap","target":"add-entry"},{"t":"expectNumber","target":"month-total","value":5.5,"tolerance":0.01},{"t":"expectNumber","target":"month-amount","value":330.0,"tolerance":0.01}]},{"title":"Calculates the amount from litres at 60 rupees a litre","why":"the amount at 60 rupees a litre","steps":[{"t":"type","target":"entry-date","text":"2026-12-10"},{"t":"type","target":"entry-litres","text":"4"},{"t":"tap","target":"add-entry"},{"t":"expectNumber","target":"month-amount","value":240.0,"tolerance":0.01}]}]}""", second(milkAsk, listOf(
            dev.toli.core.job.Check("c1", "Month", steps = listOf(type("entry-date", "2026-12-01"), type("entry-litres", "2"), tap("add-entry"), type("entry-date", "2026-12-02"), type("entry-litres", "3.5"), tap("add-entry"), read("month-total", 5.5), read("month-amount", 330.0))),
        ), mapOf("month-total" to "total litres entered for the selected month; number only", "month-amount" to "month's total litres multiplied by 60 rupees per litre; number only")))
        val failed = mutableListOf<String>()
        var n = 0
        fun ask(system: String, messages: List<ModelMessage>) {
            val call = ++n; val t0 = System.nanoTime(); val kind = if (system == p.CHECKS) "checks" else "second"
            var first = -1L; var deltas = 0
            try {
                val end = runBlocking { m.stream(ModelRequest(system, messages, 0.1, 6_000, json = true)).onEach { if (it is ModelDelta.Text) { if (first < 0) first = (System.nanoTime() - t0) / 1_000_000; deltas++ } }.toList() }.last() as ModelDelta.End
                Log.i("TOLI_KV", "call $call $kind messages=${messages.size} chars=${messages.sumOf { it.text.length }} end in ${(System.nanoTime() - t0) / 1_000_000} ms: prefill ${end.inputTokens} decode ${end.outputTokens} first text at $first ms thermal ${power.currentThermalStatus}")
            } catch (e: ModelError) {
                Log.i("TOLI_KV", "call $call $kind messages=${messages.size} thermal ${power.currentThermalStatus} failed after ${(System.nanoTime() - t0) / 1_000_000} ms (first text at $first ms, $deltas pieces): ${e.message} / ${e.cause?.message?.take(400)}")
                failed += "call $call ($kind, ${messages.size} messages): ${e.message}"
            }
        }
        val gapMs = (args.getString("toliGapS")?.toLong() ?: 0L) * 1000
        for (i in 0 until (args.getString("toliJobs")?.toInt() ?: 3)) {
            if (i == 1 && gapMs > 0) { Log.i("TOLI_KV", "gap of $gapMs ms"); Thread.sleep(gapMs) }
            if (power.currentThermalStatus > 1) { Log.i("TOLI_KV", "thermal status ${power.currentThermalStatus}: stopping before job ${i + 1}"); failed += "job ${i + 1}: not run, phone too warm"; break }
            val job = if (i % 2 == 0) tip else milk
            Log.i("TOLI_KV", "job ${i + 1}")
            val q = ModelMessage("user", p.checks(listOf(job.ask), emptyList(), emptyList()))
            ask(p.CHECKS, listOf(q))
            ask(p.CHECKS, listOf(q, ModelMessage("assistant", job.answer), ModelMessage("user", p.repairChecks(listOf("Check 2: \"why\" must copy words of the request.", "Write at least 4 checks.")))))
            repeat(2) { ask(p.RECOMPUTE, listOf(ModelMessage("user", job.second))) }
        }
        // `-e toliSoak n`: after the jobs, n more one-message calls (checks, second, second; tip and milk in turn), waiting while the phone is warm.
        val soak = args.getString("toliSoak")?.toInt() ?: 0
        if (soak > 0 && gapMs > 0) { Log.i("TOLI_KV", "gap of $gapMs ms before the soak"); Thread.sleep(gapMs) }
        for (j in 0 until soak) {
            var waited = 0
            while (power.currentThermalStatus > 1 && waited < 40) { if (waited == 0) Log.i("TOLI_KV", "thermal status ${power.currentThermalStatus}: waiting"); Thread.sleep(30_000); waited++ }
            if (power.currentThermalStatus > 1) { failed += "soak: stopped, phone too warm"; break }
            val job = if ((j / 3) % 2 == 0) tip else milk
            if (j % 3 == 0) ask(p.CHECKS, listOf(ModelMessage("user", p.checks(listOf(job.ask), emptyList(), emptyList()))))
            else ask(p.RECOMPUTE, listOf(ModelMessage("user", job.second)))
        }
        Log.i("TOLI_KV", "done: ${failed.size} failed of $n calls")
        m.unload()
        assertEquals(emptyList<String>(), failed)
    }

    /** The speed test process measures E4B; the stored speed then decides the model on this phone. Needs both real files. */
    @Test fun e4bSpeedIsMeasuredInTheSpeedTestProcessAndDecidesTheModel() {
        val dir = LocalModel.modelDir(ctx)
        assumeTrue("no E2B and E4B on this phone", listOf(LocalModels.E2B, LocalModels.E4B).all { File(dir, it.fileName).let { f -> f.exists() && f.length() == it.bytes } })
        for (sp in listOf(LocalModels.E2B, LocalModels.E4B)) runBlocking { ModelDownload(sp, dir).run().toList() }
        withEmptySpeedDir {
            assertEquals(null, LocalModel.storedTps(ctx, LocalModels.E4B))
            assertTrue(runBlocking { SpeedTestRunner(ctx).run(LocalModel(ctx, LocalModels.E2B), measureSpeedOf = LocalModels.E4B) })
            val tps = LocalModel.storedTps(ctx, LocalModels.E4B)
            Log.i("TOLI_MODEL", "E4B measured $tps tokens/s in the speed-test process")
            assertTrue("no speed stored", tps != null && tps > 0)
            val mem = dev.toli.core.model.parseMeminfo(File("/proc/meminfo").readText())
            Log.i("TOLI_MODEL", "pick with that speed: ${dev.toli.core.model.pickLocalModel(mem, tps).spec?.id}")
            assertEquals(dev.toli.core.model.pickLocalModel(mem, tps).spec == LocalModels.E4B, tps!! >= dev.toli.core.model.MIN_E4B_DECODE_TPS)
        }
    }
}
