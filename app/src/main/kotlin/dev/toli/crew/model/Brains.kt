package dev.toli.crew.model

import android.content.Context
import dev.toli.core.model.AppCost
import dev.toli.core.model.DownloadEvent
import dev.toli.core.model.JobSpend
import dev.toli.core.model.KEY_REFUSED
import dev.toli.core.model.LocalModels
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDownload
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelSpec
import dev.toli.core.model.OpenAiClient
import dev.toli.core.model.Price
import dev.toli.core.model.SpendGuard
import dev.toli.core.model.SpendStatus
import dev.toli.core.model.TwoModels
import dev.toli.core.model.isLoopback
import dev.toli.core.model.parseMeminfo
import dev.toli.core.model.pickLocalModel
import dev.toli.crew.BuildConfig
import dev.toli.crew.ui.BrainUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.net.URI

/** What all cloud models of this phone have spent, shared by every guard. */
fun spendFile(context: Context) = File(context.filesDir, "spend.json")

/** The cloud client: [main] alone, or with [cheap] for checks and first versions. [guard] wraps each one. */
internal fun cloudModels(main: OpenAiClient, cheap: OpenAiClient?, guard: (OpenAiClient) -> ModelClient): ModelClient =
    if (cheap == null) guard(main) else TwoModels.forCrew(cheap = guard(cheap), main = guard(main))

/** The one model this phone thinks with: a cloud endpoint (maybe with a cheaper second model), the model on the phone, or none. */
class Brains(
    private val context: Context, private val scope: CoroutineScope,
    /** True while a job is running; the one-time speed test of the phone's model never starts then. */
    private val busy: () -> Boolean = { false },
    /** The job a cloud call that starts now works for, so its tokens and cost count for that app. */
    private val job: () -> String? = { null },
    private val onSpendWarning: (SpendStatus) -> Unit,
) {
    private val store = BrainStore(context)
    private val spend = JobSpend(File(context.filesDir, "app-costs.json"))
    /** Tokens and cost of the cloud calls this phone made, by job. */
    val costs: StateFlow<Map<String, AppCost>> = spend.costs
    private val dir = LocalModel.modelDir(context)
    private val mem = parseMeminfo(File("/proc/meminfo").readText())
    @Volatile private var pick = pickLocalModel(mem, LocalModel.storedTps(context, LocalModels.E4B))
    private val ui = MutableStateFlow<BrainUi>(BrainUi.None)
    val state: StateFlow<BrainUi> = ui
    val localMb: Int? = pick.spec?.let { (it.bytes / 1_000_000).toInt() }

    @Volatile var client: ModelClient? = null
        private set
    @Volatile private var prices = emptyMap<String, Price>()
    private var download: ModelDownload? = null
    private var loading: Job? = null
    private var speedTest: Job? = null

    init {
        scope.launch {
            val ready = withContext(Dispatchers.IO) { pick.spec?.let { ModelDownload.verified(it, dir) } == true }
            when {
                store.brain == Brain.CLOUD && store.baseUrl.isNotEmpty() -> connect()
                ready -> useLocal()
                pick.spec?.let { File(dir, it.fileName).length() == it.bytes } == true -> download() // A file copied here by hand: checks it, then uses it.
            }
        }
    }

    /** A blank [key] keeps the saved one, but only for the same server. */
    fun setCloud(baseUrl: String, model: String, key: String) {
        val server = { url: String -> runCatching { URI(url.trim()).let { it.scheme to it.authority } }.getOrNull() }
        if (key.isNotBlank()) store.saveKey(key) else if (server(baseUrl) != server(store.baseUrl)) store.clearKey()
        store.baseUrl = baseUrl
        store.modelName = model
        store.brain = Brain.CLOUD
        connect()
    }

    /** Fixes stay with the main model; checks and first versions go to [model]. Empty goes back to one model. */
    fun setCheap(model: String) {
        store.cheapModel = model
        if (store.brain == Brain.CLOUD && store.baseUrl.isNotEmpty()) connect()
    }

    private fun connect() {
        loading?.cancel()
        val cloud = try {
            OpenAiClient(store.baseUrl, store.modelName, store::key, BuildConfig.DEBUG)
        } catch (e: ModelError) {
            client = null
            ui.value = BrainUi.Failed(e.message.orEmpty())
            return
        }
        // Each model has its own guard, which prices calls by its model's name; all of them add to one total.
        fun guarded(c: OpenAiClient) = if (isLoopback(store.baseUrl)) c else SpendGuard(c, store.spendCapUsd, spendFile(context), { prices }, onSpendWarning)
        val cheap = store.cheapModel.takeIf { it.isNotEmpty() && it != store.modelName }?.let { OpenAiClient(store.baseUrl, it, store::key, BuildConfig.DEBUG) }
        client = spend.meter(cloudModels(cloud, cheap, ::guarded), job)
        ui.value = BrainUi.Ready(cloud.name, local = false)
        loading = scope.launch {
            try {
                prices = cloud.listModels().mapNotNull { m -> m.price?.let { m.id to it } }.toMap()
            } catch (e: ModelError) { // Not every endpoint lists its models. Only a refused key is certain to fail later too.
                if (e.message == KEY_REFUSED) { client = null; ui.value = BrainUi.Failed(KEY_REFUSED) }
            }
        }
    }

    /** [choice] other than the picked model is for tests. */
    fun useLocal(choice: ModelSpec? = pick.spec) {
        val spec = choice ?: return fail(pick.why)
        if (!ModelDownload.verified(spec, dir)) return download()
        val old = client as? LocalModel
        if (old != null && old.spec != spec) old.unload()
        store.brain = Brain.LOCAL
        val model = old?.takeIf { it.spec == spec } ?: LocalModel(context, spec).also { client = it }
        ui.value = BrainUi.Ready(spec.id, local = true)
        if (model.gpuVerdict == null || (pick.trialE4b && LocalModel.storedTps(context, LocalModels.E4B) == null)) testSpeed(model)
    }

    /** Once per model and app version, in the background: finds out whether the GPU gives the same text and is faster. Shows nothing. */
    private fun testSpeed(model: LocalModel) {
        if (speedTest?.isActive == true) return
        speedTest = scope.launch(Dispatchers.Default) {
            delay(30_000) // let the app settle first
            while (busy() || client !== model) delay(15_000) // a job may be running; try again later
            val runner = SpeedTestRunner(context) // its own process: a native crash there must not close the app
            // A phone that could take the larger model, and has its file already, finds out how fast it is. Nothing is downloaded for this.
            if (pick.trialE4b && ModelDownload.verified(LocalModels.E4B, dir) && LocalModel.storedTps(context, LocalModels.E4B) == null) {
                runner.run(model, measureSpeedOf = LocalModels.E4B)
                pick = pickLocalModel(mem, LocalModel.storedTps(context, LocalModels.E4B))
                if (pick.spec == LocalModels.E4B) { useLocal(); return@launch } // the new model runs its own speed test
            }
            if (model.gpuVerdict == null) runner.run(model)
        }
    }

    fun download() {
        val spec = pick.spec ?: return fail(pick.why)
        if (loading?.isActive == true && download != null) return
        val mb = (spec.bytes / 1_000_000).toInt()
        val file = ModelDownload(spec, dir).also { download = it }
        loading = scope.launch {
            var done = 0
            ui.value = BrainUi.Downloading(spec.id, done, mb)
            try {
                file.run().collect {
                    when (it) {
                        is DownloadEvent.Progress -> { done = (it.done / 1_000_000).toInt(); ui.value = BrainUi.Downloading(spec.id, done, mb) }
                        DownloadEvent.Paused -> ui.value = BrainUi.Downloading(spec.id, done, mb, paused = true)
                        is DownloadEvent.Done -> useLocal()
                    }
                }
            } catch (e: ModelError) {
                fail(e.message.orEmpty())
            } catch (e: Exception) { // a full disk or a refused rename must not take the app down with it
                if (e is kotlinx.coroutines.CancellationException) throw e
                fail("The download stopped: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                download = null
            }
        }
    }

    /** A model file the person picked, for a phone that cannot download it: copied in and checked like a download, then used. A wrong file changes nothing. */
    fun import(open: () -> InputStream) {
        val spec = pick.spec ?: return fail(pick.why)
        if (loading?.isActive == true && download != null) return
        loading = scope.launch {
            ui.value = BrainUi.Loading(spec.id)
            try {
                withContext(Dispatchers.IO) { open().use { ModelDownload(spec, dir).import(it) } }
                useLocal()
            } catch (e: ModelError) {
                fail(e.message.orEmpty())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                fail("The import stopped: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun pause() { download?.pause() }

    private fun fail(why: String) { ui.value = BrainUi.Failed(why) }
}
