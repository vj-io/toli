package dev.toli.crew.model

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import dev.toli.crew.BuildConfig
import dev.toli.core.model.Mem
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDownload
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import dev.toli.core.model.ModelSpec
import dev.toli.core.model.loadRefusal
import dev.toli.core.model.parseMeminfo
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.system.measureTimeMillis

/** What the last load and generation measured on this phone. Null means not measured yet. */
data class LocalStats(
    val loaded: Boolean = false,
    val backend: String = "cpu",
    val loadMs: Long? = null,
    val prefillTps: Double? = null,
    val decodeTps: Double? = null,
    /** Peak resident memory of the whole app process (VmHWM), not of the model alone. */
    val peakMemMb: Long? = null,
    /** Milliseconds from sending the last request to its first words, the model already loaded. For the role score. */
    val firstTokenMs: Long? = null,
)

/**
 * The model on this phone, through LiteRT-LM. Loads on first use, runs one generation at a time (others wait in order),
 * and unloads on critical memory trim or after [idleMs] without use. Always streams: blocking calls can fail on long answers.
 * CPU is the default; the GPU is used only after [selfTestGpu] found it gives the same text as the CPU on this phone.
 */
@OptIn(ExperimentalApi::class)
class LocalModel(
    context: Context,
    val spec: ModelSpec,
    private val idleMs: Long = 5 * 60_000,
    private val readMem: () -> Mem = { parseMeminfo(File("/proc/meminfo").readText()) },
) : ModelClient {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Mutex() // fair: waiting generations run in the order they asked
    private var engine: Engine? = null
    private var idle: Job? = null
    @Volatile private var unloadWhenFree = false
    private val _stats = MutableStateFlow(LocalStats())
    /** Benchmark hooks: force a backend, or set the CPU thread count (null = the library's choice). */
    @Volatile var forceGpu: Boolean? = null
    @Volatile var threads: Int? = null
    /**
     * Keep a prefilled conversation per system prompt and copy it for each call. CPU only: on the GPU it measured slower and gave different text.
     * Off: with speculative decoding on, the copies failed on the OnePlus 10T with LiteRT-LM 0.20.1 ("Cannot auto-resize tensor kv_cache_v_4:
     * no dims_signature exists"), at the sixth call of LocalModelTest.e4bRepeatsTheProverCallsWithFixedTexts in 3 runs of 3; with either off, 0 of 9.
     */
    @Volatile var warm = false
    /**
     * Speculative decoding: writes 1.3 to 1.9 times faster on every CPU measured, with the same text. Used on the CPU always and on the
     * GPU only when [gpuSpec] is true; never in the GPU numerics check of [selfTestGpu]. Null leaves the library's default (off).
     * Takes effect when the engine is next loaded.
     */
    @Volatile var specMode: SpeculativeDecodingMode? = SpeculativeDecodingMode.ON
    /** Every speculative-decoding choice of this class goes through here (see [SpecChoice]). */
    internal val specChoice = SpecChoice()
    /** Whether the GPU uses [specMode] too. Default [SPEC_ON_GPU], decided from whole jobs in docs/bench/model.md section 8. */
    var gpuSpec: Boolean by specChoice::onGpu
    @Volatile private var onGpu = false
    private val bases = LinkedHashMap<String, com.google.ai.edge.litertlm.Conversation>()

    override val name get() = "${spec.id} on this phone"
    override val local get() = true
    val stats: StateFlow<LocalStats> get() = _stats
    val file: File get() = File(modelDir(app), spec.fileName)

    /**
     * Null until [selfTestGpu] ran for this model, app version and [SELFTEST_VERSION]; then whether the GPU passed and is faster. It now decides photo reading only; jobs follow [JOBS_ON_GPU]. Kept in a file, read fresh
     * each time, because the test runs in another process and SharedPreferences are cached per process.
     */
    val gpuVerdict: Boolean? get() = readVerdict(File(app.filesDir, "speed"), spec.id, BuildConfig.VERSION_CODE)
    private val verdictFile get() = File(app.filesDir, "speed/" + verdictName(spec.id, BuildConfig.VERSION_CODE))
    val specId: String get() = spec.id
    /** After a speed test that left no verdict (it died early or never started): not trusted. */
    fun settleVerdict() { if (!verdictFile.exists()) writeVerdict("untrusted") }
    private fun writeVerdict(v: String) {
        verdictFile.parentFile!!.mkdirs()
        val tmp = File(verdictFile.path + ".tmp"); tmp.writeText(v); check(tmp.renameTo(verdictFile))
    }

    init {
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // 20 (UI hidden) only says the screen is gone; the levels from 15 on, except that one, say memory is short.
                if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) unload()
            }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            override fun onLowMemory() { unload() }
        })
    }

    /** Frees the model now, or right after the running generation if there is one. */
    fun unload() {
        scope.launch {
            if (gate.tryLock()) try { closeEngine() } finally { gate.unlock() } else unloadWhenFree = true
        }
    }

    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
        val last = req.messages.lastOrNull()
        if (last == null || last.role != "user") throw ModelError("The model on this phone needs a user message to answer.", retryable = false)
        gate.withLock {
            idle?.cancel()
            try {
                val eng = load(useGpu = gpuFor(forceGpu, gpuVerdict, forJobs = true))
                generate(eng, req, last)
            } finally {
                if (unloadWhenFree) { unloadWhenFree = false; closeEngine() } else scheduleIdleUnload()
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ModelDelta>.generate(eng: Engine, req: ModelRequest, last: ModelMessage) {
        val history = req.messages.dropLast(1).map { if (it.role == "assistant") Message.model(it.text) else Message.user(it.text) }
        val system = if (req.json) req.system + "\n\nReply with a single JSON value and nothing else: no prose, no code fences." else req.system
        val maxOut = req.maxTokens.coerceIn(1, MAX_OUTPUT)
        val mode = specMode.takeIf { specChoice.forAnswers(onGpu) }
        fun config(withHistory: Boolean) = ConversationConfig(
            systemInstruction = Contents.of(system),
            initialMessages = if (withHistory) history else emptyList(),
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = req.temperature, seed = 0),
            maxOutputToken = maxOut,
            enableResponseFormat = false,
            enableSpeculativeDecoding = mode?.let { it != SpeculativeDecodingMode.OFF },
            speculativeDecodingConfig = mode?.let { SpeculativeDecodingConfig(it) },
            prefillPrefaceOnInit = warm && !onGpu && history.isEmpty(),
        )
        val conv = try {
            if (warm && !onGpu && history.isEmpty()) {
                // The same system prompt comes back for every call of a role: keep its prefilled conversation and copy it.
                val key = "$maxOut|${req.temperature}|$system"
                if (bases.size >= 4 && key !in bases) bases.values.forEach { it.close() }.also { bases.clear() }
                bases.getOrPut(key) { eng.createConversation(config(false)) }.clone()
            } else eng.createConversation(config(true))
        } catch (e: Exception) { throw ModelError("The model on this phone could not start this request.", retryable = true, cause = e) }
        try {
            val asked = System.nanoTime(); var first = true
            conv.sendMessageAsync(last.text).collect { m ->
                if (first) { first = false; _stats.value = _stats.value.copy(firstTokenMs = (System.nanoTime() - asked) / 1_000_000) }
                emit(ModelDelta.Text(m.text()))
            }
            // Speeds are a bonus: a failure reading them must not turn a finished answer into an error.
            val b = runCatching { conv.getBenchmarkInfo() }.getOrNull()
            if (b != null) _stats.value = _stats.value.copy(prefillTps = b.lastPrefillTokensPerSecond, decodeTps = b.lastDecodeTokensPerSecond, peakMemMb = peakMemMb())
            emit(ModelDelta.End(b?.lastPrefillTokenCount, b?.lastDecodeTokenCount, null, cutOff = (b?.lastDecodeTokenCount ?: 0) >= req.maxTokens.coerceIn(1, MAX_OUTPUT)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError) {
            throw e
        } catch (e: Exception) {
            throw ModelError("The model on this phone stopped with an error.", retryable = true, cause = e)
        } finally {
            conv.cancelProcess() // collecting stopped early or failed: make sure the native side stops generating
            conv.close()
        }
    }

    private suspend fun load(useGpu: Boolean): Engine {
        engine?.let { return it }
        if (!file.exists() || file.length() != spec.bytes) throw ModelError("The model is not downloaded on this phone yet.", retryable = false)
        // A pushed or downloaded file is trusted only after ModelDownload checked its hash.
        if (!ModelDownload.verified(spec, file.parentFile!!)) throw ModelError("The model file has not been checked yet. Run the model download step to verify it.", retryable = false)
        loadRefusal(readMem(), spec)?.let { throw ModelError(it, retryable = true) }
        return withContext(Dispatchers.IO) {
            ExperimentalFlags.enableBenchmark = true
            val e = Engine(config(useGpu, specChoice.forAnswers(useGpu)))
            try {
                val ms = measureTimeMillis { e.initialize() }
                _stats.value = _stats.value.copy(loaded = true, backend = if (useGpu) "gpu" else "cpu", loadMs = ms, peakMemMb = peakMemMb())
            } catch (x: Exception) {
                runCatching { e.close() } // close() itself throws when initialize() never succeeded
                throw ModelError("The model could not be loaded on this phone.", retryable = true, cause = x)
            }
            engine = e
            onGpu = useGpu
            e
        }
    }

    private fun config(gpu: Boolean, spec: Boolean) = EngineConfig(
        modelPath = file.path, backend = if (gpu) Backend.GPU() else Backend.CPU(threads, null),
        maxNumTokens = CONTEXT_TOKENS, speculativeDecodingConfig = specMode.takeIf { spec }?.let { SpeculativeDecodingConfig(it) }, cacheDir = File(app.cacheDir, "litert").apply { mkdirs() }.path,
    )

    private fun closeEngine() {
        bases.values.forEach { runCatching { it.close() } }; bases.clear()
        engine?.close(); engine = null
        _stats.value = _stats.value.copy(loaded = false)
    }

    private fun scheduleIdleUnload() {
        idle?.cancel()
        idle = scope.launch { delay(idleMs); unload() }
    }

    /**
     * Decides once per model and app version whether the GPU should be used for reading photos (jobs follow [JOBS_ON_GPU], not this verdict). First the same copy-this-text prompt runs greedily on
     * CPU and GPU with speculative decoding off on both, and the texts must be identical: this tests the GPU's arithmetic, not the
     * drafter (GPU output is known to be silently wrong on some phones). Then both backends run a prompt of about 800 tokens with
     * speculative decoding as each will really use it ([specMode], on the GPU only if [gpuSpec]), and the GPU is kept only if it
     * finishes a typical call (that prompt plus [TYPICAL_OUT] tokens of answer) clearly sooner ([gpuWins]: at least 20 percent). Decode speed matters as much as prefill: one
     * measured phone prefills faster on the GPU but decodes slower.
     */
    suspend fun selfTestGpu(dieForTest: Boolean = false): Boolean {
        val copyOk = gate.withLock {
            closeEngine()
            writeVerdict("untrusted") // written first: if this process dies in the GPU run, the file still says not trusted
            if (dieForTest) android.os.Process.killProcess(android.os.Process.myPid())
            try { copyText(false).let { cpu -> cpu.isNotBlank() && cpu == copyText(true) } } catch (e: Exception) { false }
        }
        var use = false
        if (copyOk) {
            val saved = forceGpu
            try {
                forceGpu = false; val cpu = measure(BENCH_PROMPT, 48)
                forceGpu = true; val gpu = measure(BENCH_PROMPT, 48)
                use = gpuWins(callSeconds(cpu), callSeconds(gpu))
                Log.i("TOLI_MODEL", "selftest ${spec.id}: copy same, typical call cpu %.1f s, gpu %.1f s (gpuSpec=$gpuSpec)".format(callSeconds(cpu), callSeconds(gpu)))
            } catch (e: Exception) { use = false } finally { forceGpu = saved }
        } else Log.i("TOLI_MODEL", "selftest ${spec.id}: copy text differs or failed")
        writeVerdict(if (use) "gpu" else "cpu")
        return use
    }

    private fun callSeconds(s: LocalStats): Double = BENCH_TOKENS / (s.prefillTps ?: 1e-6) + TYPICAL_OUT / (s.decodeTps ?: 1e-6)

    private suspend fun copyText(gpu: Boolean): String = withContext(Dispatchers.IO) {
        Engine(config(gpu, specChoice.forCopyCheck(gpu))).use { e ->
            e.initialize()
            e.createConversation(ConversationConfig(
                systemInstruction = Contents.of("Copy the text you are given, character for character, with no other words."),
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 0), maxOutputToken = 64,
            )).use { c ->
                val sb = StringBuilder()
                c.sendMessageAsync(COPY_PROMPT).collect { sb.append(it.toString()) }
                sb.toString().trim()
            }
        }
    }

    /** Holds off every generation while [block] runs, with the model unloaded, so two copies are never in memory. */
    suspend fun <T> exclusive(block: suspend () -> T): T = gate.withLock { closeEngine(); block() }

    /** Unloads, loads again and runs a fixed prompt, so [stats] holds load time, speeds and memory for this phone. */
    /** Measures this model's write speed with the settings the app really uses and keeps it in a file for [storedTps]. */
    suspend fun recordSpeed() {
        val tps = measure(BENCH_PROMPT, 48).decodeTps ?: return
        val f = tpsFile(app, spec); f.parentFile!!.mkdirs(); f.writeText(tps.toString())
    }

    suspend fun measure(prompt: String = MEASURE_PROMPT, maxTokens: Int = 96, keepLoaded: Boolean = false): LocalStats {
        gate.withLock { closeEngine() }
        stream(ModelRequest("You are a helpful assistant.", listOf(ModelMessage("user", prompt)), temperature = 0.2, maxTokens = maxTokens)).collect { }
        return _stats.value.also { if (!keepLoaded) unload() } // a trial instance should not stay in memory for the idle period
    }

    private fun Message.text() = contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

    private fun peakMemMb(): Long? = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.split(Regex("\\s+"))[1].toLong() / 1024
    }.getOrNull()

    companion object {
        private const val CONTEXT_TOKENS = 8192
        private const val TYPICAL_OUT = 1500
        private const val BENCH_TOKENS = 800
        /** About 800 tokens, like the checks prompt. */
        val BENCH_PROMPT = buildString {
            repeat(14) { append("Rule $it: the app is one HTML file with inline script and style, it must work offline, every button and input has an id and an accessible label, state survives a reload through localStorage, and numbers are shown with two decimals. ") }
            append("Now write a function that sums an array of numbers.")
        }
        private const val MAX_OUTPUT = 4096
        private const val COPY_PROMPT = "function add(a, b) { return a + b; } // 12345 abc"
        private const val MEASURE_PROMPT = "Write a JavaScript function that returns the sum of an array of numbers, and explain it in two sentences."
        /** Where the model file lives; `adb push` a model here and [ModelDownload][dev.toli.core.model.ModelDownload] will accept it after the hash check. */
        private fun tpsFile(c: Context, spec: ModelSpec) = File(c.filesDir, "speed/${spec.id}-tps-${BuildConfig.VERSION_CODE}")
        /** Write speed in tokens per second that [recordSpeed] measured on this phone for this app version, or null. */
        fun storedTps(c: Context, spec: ModelSpec): Double? = runCatching { tpsFile(c, spec).readText().trim().toDouble() }.getOrNull()
        fun modelDir(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, "models")
    }

    /**
     * Answers [prompt] about one photo ([image]: JPEG or PNG bytes), greedily. Jobs keep their engine without the vision part, so this waits
     * its turn, frees that engine (two copies never fit) and loads one with the vision part for this answer only. The vision part runs where
     * [dev.toli.core.agent.PhotoRequest.visionBackend] says (the CPU only); the rest of the model keeps the app's rule. Nothing stays loaded afterwards.
     */
    suspend fun readImage(image: ByteArray, prompt: String, maxTokens: Int): String = withContext(Dispatchers.IO) {
        gate.withLock {
            idle?.cancel()
            try {
                closeEngine()
                // The same refusals as load().
                if (!file.exists() || file.length() != spec.bytes) throw ModelError("The model is not downloaded on this phone yet.", retryable = false)
                if (!ModelDownload.verified(spec, file.parentFile!!)) throw ModelError("The model file has not been checked yet. Run the model download step to verify it.", retryable = false)
                loadRefusal(readMem(), spec)?.let { throw ModelError(it, retryable = true) }
                val named = runCatching {
                    com.google.ai.edge.litertlm.ModelInfo.from(file.path).use { it.inputModalities().vision to it.supportedBackends(com.google.ai.edge.litertlm.Modality.VISION) }
                }.getOrNull()
                val vision = when (dev.toli.core.agent.PhotoRequest.visionBackend(named?.second?.map { it.name })) { "CPU" -> Backend.CPU(threads, null); else -> null }
                    ?.takeIf { named?.first != false } ?: throw ModelError("The model on this phone cannot read photos.", retryable = false)
                val gpu = gpuFor(forceGpu, gpuVerdict, forJobs = false)
                val e = Engine(config(gpu, specChoice.forVision(gpu)).copy(visionBackend = vision, maxNumImages = 1, speculativeDecodingConfig = null))
                try {
                    e.initialize()
                } catch (x: Exception) {
                    runCatching { e.close() } // close() itself throws when initialize() never succeeded
                    throw ModelError("The model on this phone cannot read photos.", retryable = false, cause = x)
                }
                android.util.Log.i("TOLI_MODEL", "reading a photo: vision on ${vision::class.simpleName}, model on ${if (gpu) "GPU" else "CPU"}")
                try {
                    e.createConversation(ConversationConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 0), maxOutputToken = maxTokens)).use { c ->
                        val sb = StringBuilder()
                        c.sendMessageAsync(Contents.of(Content.ImageBytes(image), Content.Text(prompt))).collect { sb.append(it.text()) }
                        sb.toString()
                    }
                } catch (x: CancellationException) {
                    throw x
                } catch (x: Exception) {
                    throw ModelError("The model on this phone could not read the photo.", retryable = true, cause = x)
                } finally {
                    e.close()
                }
            } finally {
                unloadWhenFree = false // nothing is loaded now, so an unload asked for during the photo is done
            }
        }
    }
}

/**
 * The bench decision (docs/bench/model.md section 8): whether the GPU writes with speculative decoding. The self-test times the GPU
 * with this setting, so raise [SELFTEST_VERSION] when it flips: stored verdicts are then tested again (SpecChoiceTest fails until then).
 */
internal const val SPEC_ON_GPU = false

/**
 * Whether jobs (model answers) run on the GPU when the self-test verdict says GPU. Off: jobs run on the CPU on every phone, and the
 * verdict chooses only for reading photos. Evidence: docs/bench/model.md section 9, E2B on the OnePlus 10T, one request finished of
 * two; the GPU with the mode off ended with a model error, while the CPU with the mode on finished 2 of 4 whole jobs. Measure again on
 * a new phone, and flip this one constant if the GPU then finishes jobs. Never key it by device.
 */
internal const val JOBS_ON_GPU = false

/**
 * The backend for one request. [force] (benchmarks, arm checks) wins in both directions. Otherwise reading a photo follows the
 * self-test [verdict], and jobs follow it only when [jobsOnGpu].
 */
internal fun gpuFor(force: Boolean?, verdict: Boolean?, forJobs: Boolean, jobsOnGpu: Boolean = JOBS_ON_GPU): Boolean =
    force ?: (verdict == true && (!forJobs || jobsOnGpu))

/**
 * Whether an engine or conversation gets [LocalModel.specMode]. The GPU numerics check ([numerics]) compares CPU and GPU arithmetic,
 * so the drafter is off on both sides. Otherwise the CPU always gets it, and the GPU only when [onGpuToo].
 */
internal fun useSpec(gpu: Boolean, onGpuToo: Boolean, numerics: Boolean = false): Boolean = !numerics && (!gpu || onGpuToo)

/**
 * Where [LocalModel] uses speculative decoding. Its engine and conversation configs call these functions and nothing else, and the
 * class has no LiteRT types, so JVM tests run the same decisions (the LiteRT classes themselves cannot load in a JVM test).
 * SpecWiringTest pins, by the source text, that the configs call these and read [LocalModel.specMode] nowhere else.
 */
internal class SpecChoice {
    /** Whether the GPU writes answers with the mode too. Starts at [SPEC_ON_GPU]; tests and benches may change it. */
    @Volatile var onGpu: Boolean = SPEC_ON_GPU
    /** Engines and conversations that write answers, and the self-test's timing: the CPU always, the GPU only when [onGpu]. */
    fun forAnswers(gpu: Boolean): Boolean = useSpec(gpu, onGpu)
    /** The GPU numerics check (the copy prompt): off on both backends, because it tests the GPU and not the drafter. */
    fun forCopyCheck(gpu: Boolean): Boolean = useSpec(gpu, onGpu, numerics = true)
    /** Reading a photo ([LocalModel.readImage]): off on both backends; that engine runs the vision part on the CPU for one answer. */
    @Suppress("UNUSED_PARAMETER") fun forVision(gpu: Boolean): Boolean = false
}

/**
 * The GPU's typical call must take at most this share of the CPU's. On the Galaxy A17 the two estimates were 0.6 to 8.6 percent
 * apart and swapped order between runs, while its GPU wrote at half the CPU's speed on real prompts; on the OnePlus 10T the GPU
 * took 51 to 56 percent of the CPU's time in three runs (docs/bench/model.md 8.2). A 20 percent lead is twice the noise seen and far below
 * the OnePlus's lead.
 */
internal const val GPU_MAX_SHARE = 0.8

/** Whether the self-test keeps the GPU: only when it is clearly faster, not within the run-to-run noise of the timing. */
internal fun gpuWins(cpuSeconds: Double, gpuSeconds: Double): Boolean = gpuSeconds <= GPU_MAX_SHARE * cpuSeconds

/**
 * Raised whenever [LocalModel.selfTestGpu] changes what it measures or how it decides, so a verdict from an older self-test is not
 * read (the app then runs the test once more), even within one app version. 1 (no suffix): v0.2.0. 2: copy check with speculative
 * decoding off on both backends, timing with it as each backend uses it, the GPU only with a clear lead ([gpuWins]).
 */
internal const val SELFTEST_VERSION = 2

/** File name of a verdict in the app's speed folder: model, app version and self-test version. */
internal fun verdictName(specId: String, versionCode: Int): String = "$specId-$versionCode-t$SELFTEST_VERSION"

/** The verdict stored in [dir] for this model, app version and self-test version: true = GPU, false = CPU or untrusted, null = not tested. */
internal fun readVerdict(dir: File, specId: String, versionCode: Int): Boolean? =
    File(dir, verdictName(specId, versionCode)).takeIf { it.exists() }?.let { runCatching { it.readText().trim() }.getOrNull() }?.let { it == "gpu" }
