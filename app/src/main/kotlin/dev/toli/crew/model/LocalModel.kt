package dev.toli.crew.model

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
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
)

/**
 * The model on this phone, through LiteRT-LM. Loads on first use, runs one generation at a time (others wait in order),
 * and unloads on critical memory trim or after [idleMs] without use. Always streams: blocking calls can fail on long answers.
 * CPU is the default; the GPU is used only after [selfTestGpu] found it gives the same text as the CPU on this phone.
 */
@OptIn(ExperimentalApi::class)
class LocalModel(
    context: Context,
    private val spec: ModelSpec,
    private val idleMs: Long = 5 * 60_000,
    private val readMem: () -> Mem = { parseMeminfo(File("/proc/meminfo").readText()) },
) : ModelClient {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("toli_local_model", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Mutex() // fair: waiting generations run in the order they asked
    private var engine: Engine? = null
    private var idle: Job? = null
    @Volatile private var unloadWhenFree = false
    private val _stats = MutableStateFlow(LocalStats())

    override val name get() = "${spec.id} on this phone"
    override val local get() = true
    val stats: StateFlow<LocalStats> get() = _stats
    val file: File get() = File(modelDir(app), spec.fileName)

    /** Null until [selfTestGpu] ran for this model and app version. */
    val gpuVerdict: Boolean? get() = verdictKey.let { if (prefs.contains(it)) prefs.getBoolean(it, false) else null }
    private val verdictKey get() = "gpu_ok:${spec.id}:${BuildConfig.VERSION_CODE}"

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
                val eng = load(useGpu = gpuVerdict == true)
                generate(eng, req, last)
            } finally {
                if (unloadWhenFree) { unloadWhenFree = false; closeEngine() } else scheduleIdleUnload()
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ModelDelta>.generate(eng: Engine, req: ModelRequest, last: ModelMessage) {
        val history = req.messages.dropLast(1).map { if (it.role == "assistant") Message.model(it.text) else Message.user(it.text) }
        val system = if (req.json) req.system + "\n\nReply with a single JSON value and nothing else: no prose, no code fences." else req.system
        val conv = try {
            eng.createConversation(ConversationConfig(
                systemInstruction = Contents.of(system),
                initialMessages = history,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = req.temperature, seed = 0),
                maxOutputToken = req.maxTokens.coerceIn(1, MAX_OUTPUT),
                enableResponseFormat = false,
            ))
        } catch (e: Exception) { throw ModelError("The model on this phone could not start this request.", retryable = true, cause = e) }
        try {
            conv.sendMessageAsync(last.text).collect { m -> emit(ModelDelta.Text(m.text())) }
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
            val e = Engine(config(useGpu))
            try {
                val ms = measureTimeMillis { e.initialize() }
                _stats.value = _stats.value.copy(loaded = true, backend = if (useGpu) "gpu" else "cpu", loadMs = ms, peakMemMb = peakMemMb())
            } catch (x: Exception) {
                runCatching { e.close() } // close() itself throws when initialize() never succeeded
                throw ModelError("The model could not be loaded on this phone.", retryable = true, cause = x)
            }
            engine = e
            e
        }
    }

    private fun config(gpu: Boolean) = EngineConfig(
        modelPath = file.path, backend = if (gpu) Backend.GPU() else Backend.CPU(),
        maxNumTokens = CONTEXT_TOKENS, cacheDir = File(app.cacheDir, "litert").apply { mkdirs() }.path,
    )

    private fun closeEngine() {
        engine?.close(); engine = null
        _stats.value = _stats.value.copy(loaded = false)
    }

    private fun scheduleIdleUnload() {
        idle?.cancel()
        idle = scope.launch { delay(idleMs); unload() }
    }

    /**
     * Runs the same copy-this-text prompt greedily on the CPU and the GPU, keeps the verdict for this model and app version.
     * GPU output is known to be silently wrong on some phones, so the GPU is only trusted when the texts are identical.
     */
    suspend fun selfTestGpu(): Boolean = gate.withLock {
        closeEngine()
        prefs.edit().putBoolean(verdictKey, false).commit() // a native crash during the GPU run then leaves "not trusted", not "unknown"
        val ok = try { copyText(false).let { cpu -> cpu.isNotBlank() && cpu == copyText(true) } } catch (e: Exception) { false }
        prefs.edit().putBoolean(verdictKey, ok).commit()
        ok
    }

    private suspend fun copyText(gpu: Boolean): String = withContext(Dispatchers.IO) {
        Engine(config(gpu)).use { e ->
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

    /** Unloads, loads again and runs a fixed prompt, so [stats] holds load time, speeds and memory for this phone. */
    suspend fun measure(): LocalStats {
        gate.withLock { closeEngine() }
        stream(ModelRequest("You are a helpful assistant.", listOf(ModelMessage("user", MEASURE_PROMPT)), temperature = 0.2, maxTokens = 96)).collect { }
        return _stats.value.also { unload() } // a trial instance should not stay in memory for the idle period
    }

    private fun Message.text() = contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

    private fun peakMemMb(): Long? = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }.split(Regex("\\s+"))[1].toLong() / 1024
    }.getOrNull()

    companion object {
        private const val CONTEXT_TOKENS = 8192
        private const val MAX_OUTPUT = 4096
        private const val COPY_PROMPT = "function add(a, b) { return a + b; } // 12345 abc"
        private const val MEASURE_PROMPT = "Write a JavaScript function that returns the sum of an array of numbers, and explain it in two sentences."
        /** Where the model file lives; `adb push` a model here and [ModelDownload][dev.toli.core.model.ModelDownload] will accept it after the hash check. */
        fun modelDir(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, "models")
    }
}
