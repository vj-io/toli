package dev.toli.crew

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.crew.CrewEngine
import dev.toli.core.link.CrewLink
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.Inbound
import dev.toli.core.link.LinkEngine
import dev.toli.core.agent.CheckEdit
import dev.toli.core.agent.PhotoRequest
import dev.toli.core.job.AppBundle
import dev.toli.core.job.TraceRole
import dev.toli.core.job.checksJson
import dev.toli.core.job.editProblem
import dev.toli.core.job.trace
import dev.toli.core.link.PairRequest
import dev.toli.core.store.FileLogStore
import dev.toli.crew.link.Connector
import dev.toli.crew.link.LinkFailed
import dev.toli.crew.link.LinkService
import dev.toli.crew.link.LinkStore
import dev.toli.crew.model.Brains
import dev.toli.crew.model.LocalModel
import dev.toli.crew.model.photoJpeg
import dev.toli.crew.model.photoRefusal
import dev.toli.crew.runtime.PhoneBridge
import dev.toli.crew.runtime.RunActivity
import dev.toli.crew.runtime.TraceWords
import dev.toli.crew.runtime.WebAppDriver
import dev.toli.crew.runtime.exportHtml
import dev.toli.crew.runtime.exportZip as zipOf
import dev.toli.crew.runtime.picture
import dev.toli.crew.runtime.traceHtml
import dev.toli.crew.runtime.traceText
import dev.toli.crew.ui.CrewActions
import dev.toli.crew.ui.CrewUiState
import dev.toli.crew.ui.Ink
import dev.toli.crew.ui.MeterUi
import dev.toli.crew.ui.meterOf
import dev.toli.crew.ui.PairingUi
import dev.toli.crew.ui.PhotoUi
import dev.toli.crew.ui.addCheckRequest
import dev.toli.crew.ui.cleanRules
import dev.toli.crew.ui.editChecks
import dev.toli.crew.ui.isDevanagari
import dev.toli.crew.ui.phoneName
import dev.toli.crew.ui.said
import dev.toli.crew.voice.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream

/** A new phone starts with finished jobs from real runs, so that its owner can replay and test one before Toli has a model. */
private fun jobsFolder(app: Application) = File(app.filesDir, "crew").also {
    seedExamples(it, File(app.cacheDir, "examples"), { dir -> app.assets.list(dir).orEmpty().toList() }, app.assets::open)
}

/** Puts the examples in [jobs] unless it already exists. [list] names the files of an assets folder, [open] reads one; [work] is where they are gathered first. */
internal fun seedExamples(jobs: File, work: File, list: (String) -> List<String>, open: (String) -> InputStream) {
    if (jobs.exists()) return
    work.deleteRecursively()
    for (kind in listOf("jobs", "blobs")) for (name in list("examples/$kind"))
        open("examples/$kind/$name").use { from -> File(work, kind).apply { mkdirs() }.resolve(name).outputStream().use(from::copyTo) }
    work.renameTo(jobs) // all or nothing: half a job would look like one to go on with
}

/** The proof screenshots named in example logs ([texts]). */
internal fun shippedShots(texts: List<String>): Set<String> =
    Regex("\"shot\":\"([0-9a-f]{64})\"").findAll(texts.joinToString("\n")).mapTo(HashSet()) { it.groupValues[1] }

/** What only this phone's screen knows. */
data class Local(val open: String? = null, val replay: Int? = null, val pairing: PairingUi = PairingUi.Idle, val notice: String? = null, val examples: Set<String> = emptySet(), val rules: String = "", val photo: PhotoUi = PhotoUi(),
    val webView: String? = null)

/** Joins the link, the crew engine, the sandbox and the models, and turns their state into what the screens draw. Use it from the main thread. */
class Controller(private val app: Application, private val foreground: () -> Boolean) : CrewActions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val device = Device(app)
    private val links = LinkStore(app, device.name)
    private val link = LinkEngine(links.identity, links)
    private val connector = Connector(app, link, links)
    private val voice = Voice(app)
    val driver = WebAppDriver(app)
    val brains: Brains = Brains(app, scope, busy = { jobRunning() }, job = { engine.state.value.working() }) { notice(app.getString(R.string.spend_warning, it.usd, it.capUsd)) }
    private val started = System.currentTimeMillis() - SystemClock.elapsedRealtime() // A correction of the phone's clock must not make other phones look gone.
    private val store = FileLogStore(jobsFolder(app))
    /** Debug builds: a long press on the meter makes this phone say it is hot, so the Lead role can be filmed moving without heating a phone. */
    @Volatile private var hotByHand = false
    fun toggleHot() { hotByHand = BuildConfig.DEBUG && !hotByHand }
    private fun status() = device.status(link.self, null, false, foreground()).let { if (hotByHand) it.copy(thermal = maxOf(it.thermal, PowerManager.THERMAL_STATUS_SEVERE)) else it }
    private val engine = CrewEngine(
        link.self, if (BuildConfig.DEBUG) Traced(link) else link, store, driver, { brains.client },
        ::status, { started + SystemClock.elapsedRealtime() }, CoroutineScope(SupervisorJob() + Dispatchers.Default),
        reach = { node -> connector.members().firstOrNull { it.node == node } },
    )

    /** A job that is not over and moved in the last ten minutes. */
    private fun jobRunning(): Boolean = engine.state.value.jobs.values.any { !it.over && (it.log.lastOrNull()?.at ?: 0) > System.currentTimeMillis() - 600_000 }

    private val prefs = app.getSharedPreferences("toli_brain", Context.MODE_PRIVATE) // the phone's one settings file; the house rules are the key "rules"
    private val rules get() = cleanRules(prefs.getString("rules", "").orEmpty())
    private val local = MutableStateFlow(Local(examples = app.assets.list("examples/jobs").orEmpty().map { it.substringBeforeLast('.') }.toSet(), rules = rules))
    private val words = Words(app)
    val state: StateFlow<CrewUiState> = combine(engine.state, local, brains.state, voice.state, brains.costs) { e, l, b, v, c -> crewUi(e, l, b, v, c, words) }
        .combine(PhoneBridge.answers(app)) { s, p -> s.copy(job = s.job?.let { it.copy(phone = p[RunActivity.key(it.id)]) }) }
        .flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, CrewUiState(link.self, device.name))

    /** For the phone meter: one sample a second, off the main thread, only while a screen collects it. Battery and heat are what this phone last told the crew. */
    val meter: Flow<MeterUi> = flow {
        while (true) {
            val model = brains.client
            emit(meterOf(engine.state.value.phones.firstOrNull()?.status, device.batteryTempC(), device.rssKb(), model, (model as? LocalModel)?.stats?.value))
            delay(1_000)
        }
    }.flowOn(Dispatchers.Default)

    private var asked: PairRequest? = null
    private var pairing: Job? = null

    init {
        val wasWorking = prefs.getBoolean("working", false) // before the service collector below writes this start's value
        scope.launch { lastExitWords(app, wasWorking)?.let { notice(app.getString(it)) } } // the job itself goes on through engine.start()
        engine.start() // before the first socket: messages that nobody listens to are lost
        scope.launch { link.pairRequests.collect { asked = it; show(PairingUi.Confirm(it.friend.name, it.code)) } }
        scope.launch { connector.invite.collect { if (local.value.pairing is PairingUi.Starting || local.value.pairing is PairingUi.Showing) showInvite() } }
        scope.launch { // The crew's job opens by itself on the phones that help with it.
            engine.state.map { e -> e.jobs.values.filter { !it.over && e.lead != e.self }.maxByOrNull { it.startedAt }?.id }
                .distinctUntilChanged().filterNotNull().collect { id -> local.update { if (it.open == null) it.copy(open = id) else it } }
        }
        scope.launch { // Every phone's connector learns the crew, so that two phones that joined the same one trust each other.
            engine.state.map { CrewMsg.Roster(it.term, it.lead, it.members, it.phones.associate { p -> p.node to p.roles }) }
                .distinctUntilChanged().collect { if (it.members.size > 1) connector.use(it) }
        }
        scope.launch { // The service keeps Toli alive while a crew is together, and also while a job runs on this phone alone.
            val rule = ServiceRule()
            engine.state.map { e -> e.phones.drop(1).joinToString { it.name } to e.jobs.values.any { !it.over && it.id !in e.waiting } }
                .distinctUntilChanged().collect { (names, working) ->
                    prefs.edit().putBoolean("working", working).apply() // read at the next start, to tell an end during a job
                    when (rule.next(names, working)) {
                        true -> runCatching { LinkService.show(app, names, working) }
                        false -> endService()
                        null -> Unit
                    }
                }
        }
        resumeCrew()
        // Photos of registers are not kept. One younger than half an hour may still be read: Android can close Toli while the camera is open.
        scope.launch(Dispatchers.IO) { File(app.cacheDir, "photo").listFiles()?.forEach { if (it.lastModified() < System.currentTimeMillis() - 30 * 60_000) it.delete() } }
    }

    // ---- Jobs ----

    override fun ask(request: String) {
        if (request.isBlank()) return
        val id = engine.ask(request, languageOf(request), rules)
        local.update { it.copy(open = id, replay = null) }
        scope.launch { // A request this phone could not save says so. The draft stays on screen.
            val e = withTimeoutOrNull(60_000) { engine.state.first { id in it.jobs || id in it.waiting } } ?: return@launch
            if (id !in e.jobs) notice(e.waiting.getValue(id))
        }
    }

    override fun openJob(id: String) = local.update { it.copy(open = id, replay = null) }
    override fun closeJob() = local.update { it.copy(open = null, replay = null) }
    override fun stopJob() = onJob(engine::stop)
    override fun retryJob() = onJob { engine.retry(it, rules) }
    override fun proveAgain() = onJob(engine::proveAgain)
    override fun changeJob(request: String) = onJob { if (request.isNotBlank()) engine.change(it, request, rules) }
    override fun replay(step: Int?) = local.update { it.copy(replay = step) }
    override fun setTheme(theme: dev.toli.core.job.Theme) = onJob { engine.style(it, theme) }
    override fun editApp(files: Map<String, String>, note: String) = onJob { id ->
        val bundle = AppBundle(files)
        editProblem(bundle)?.let { return@onJob notice(app.getString(R.string.app_failed, app.resources.said(it))) }
        engine.edit(id, bundle, note)
    }
    override fun restore(version: Hash, n: Int) = onJob { id ->
        engine.state.value.jobs[id]?.versions?.get(version)?.let { engine.edit(id, it, app.getString(R.string.restored_version, n)) }
    }
    override fun dropCheck(checkId: String, reason: String) = onJob { engine.dispute(it, checkId, reason) }
    override fun addCheck(text: String) { addCheckRequest(text)?.let(::changeJob) }
    override fun setChecksJson(text: String) = onJob { id ->
        when (val edit = editChecks(text)) {
            is CheckEdit.Ok -> engine.setChecks(id, edit.ui, edit.checks)
            is CheckEdit.Refused -> notice(edit.reasons.joinToString(" ") { app.resources.said(it) })
        }
    }
    override fun setRules(text: String) {
        val clean = cleanRules(text)
        prefs.edit().putString("rules", clean).apply()
        local.update { it.copy(rules = clean) }
    }
    private fun onJob(act: (String) -> Unit) { local.value.open?.let { local.update { l -> l.copy(replay = null) }; act(it) } }
    private fun languageOf(text: String) = if (isDevanagari(text)) "hi" else "en"

    /** The screenshots that the example logs name. They were never shipped, so no phone has them: asking each peer would wait 20 s per picture. */
    private val shipped: Set<Hash> by lazy { shippedShots(app.assets.list("examples/jobs").orEmpty().map { app.assets.open("examples/jobs/$it").bufferedReader().use { r -> r.readText() } }) }

    suspend fun shot(hash: Hash): ImageBitmap? = (if (hash in shipped) store.blob(hash) else engine.blob(hash))?.let { withContext(Dispatchers.Default) { picture(it)?.asImageBitmap() } }

    // ---- Finished apps ----

    /** [version] null is the current version; the card passes the last proven one while a newer change is not proven. */
    private fun withApp(id: String, version: Hash?, act: suspend (title: String, bundle: dev.toli.core.job.AppBundle) -> Unit) {
        val view = engine.state.value.jobs[id] ?: return
        val bundle = (if (version == null) view.bundle else view.versions[version])?.let { dev.toli.core.job.styled(it, view.theme) } ?: return
        scope.launch {
            try { act(view.title.ifBlank { app.getString(R.string.app_untitled) }, bundle) } catch (e: CancellationException) { throw e } catch (e: Exception) { notice(app.getString(R.string.app_failed, app.resources.said(e.message.orEmpty()))) }
        }
    }

    override fun runApp(id: String, version: Hash?) = withApp(id, version) { title, bundle ->
        app.startActivity(withContext(Dispatchers.IO) { RunActivity.intent(app, id, title, bundle) }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun shareApp(id: String, version: Hash?) = withApp(id, version) { title, bundle ->
        send(withContext(Dispatchers.IO) { shareFile(title, "html").apply { writeText(exportHtml(bundle)) } }, "text/html", title)
    }

    /** The open job's current version with its checks, as `<title>.zip`. */
    override fun exportZip() {
        val id = local.value.open ?: return
        val view = engine.state.value.jobs[id] ?: return
        withApp(id, null) { title, bundle ->
            send(withContext(Dispatchers.IO) { shareFile(title, "zip").apply { writeBytes(zipOf(bundle, checksJson(view.ui, view.live))) } }, "application/zip", title)
        }
    }

    /** The open job's agent steps, from its log, as `<title>.html` or `<title>.txt`. */
    override fun exportSteps(html: Boolean) {
        val id = local.value.open ?: return
        val view = engine.state.value.jobs[id] ?: return
        // A phone that never tested has no name in the log; the crew knows the names of the phones that are here.
        val names = engine.state.value.names()
        scope.launch {
            try {
                val title = view.title.ifBlank { app.getString(R.string.app_untitled) }
                send(withContext(Dispatchers.IO) {
                    val words = traceWords(); val trace = view.trace(names)
                    shareFile(title, if (html) "html" else "txt").apply { writeText(if (html) traceHtml(trace, words) else traceText(trace, words)) }
                }, if (html) "text/html" else "text/plain", title)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { notice(app.getString(R.string.app_failed, app.resources.said(e.message.orEmpty()))) }
        }
    }

    private fun traceWords(): TraceWords {
        val r = app.resources
        fun time(ms: Long) = (ms / 1000).toInt().let { if (it < 60) r.getString(R.string.seconds, it) else r.getString(R.string.minutes_seconds, it / 60, it % 60) }
        return TraceWords(
            r.configuration.locales[0].language, r.getString(R.string.trace_title), r.getString(R.string.trace_intact), { r.getString(R.string.trace_broken, it) },
            r.getString(R.string.trace_total), r.getString(R.string.trace_model_time), r.getString(R.string.trace_test_time), r.getString(R.string.trace_rounds),
            r.getString(R.string.trace_versions), r.getString(R.string.trace_proved), { a, b -> r.getString(R.string.trace_proved_of, a, b) },
            { role, lane -> when (role) {
                TraceRole.LEAD -> r.getString(R.string.trace_lead); TraceRole.PROVER -> r.getString(R.string.trace_prover)
                TraceRole.LANE -> r.getString(R.string.trace_lane, lane); TraceRole.PERSON -> r.getString(R.string.trace_person)
            } },
            { hash, n -> r.getString(R.string.version, hash) + (n?.let { " ($it)" } ?: "") },
            r::said, ::time, ::phoneName,
        )
    }

    /** An empty file in the folder that is cleared before each share. */
    private fun shareFile(title: String, extension: String): File {
        val name = title.replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), "-").trim('-').take(40).ifEmpty { "app" }
        return File(app.cacheDir, "share").run { deleteRecursively(); mkdirs(); File(this, "$name.$extension") }
    }

    private fun send(file: File, type: String, title: String) {
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(title, uri) }
        app.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun pinApp(id: String, version: Hash?) = withApp(id, version) { title, bundle ->
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(app)) return@withApp notice(app.getString(R.string.pin_refused))
        val intent = withContext(Dispatchers.IO) { RunActivity.intent(app, id, title, bundle) }
        ShortcutManagerCompat.requestPinShortcut(
            app, ShortcutInfoCompat.Builder(app, id).setShortLabel(title).setIcon(IconCompat.createWithAdaptiveBitmap(tile(title))).setIntent(intent).build(), null,
        )
    }

    override fun allowPhone(id: String, allow: Boolean) = PhoneBridge.allow(app, RunActivity.key(id), allow)

    /** The app's first letter on lime. */
    private fun tile(title: String): Bitmap = createBitmap(432, 432).apply {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ink.ink.toArgb(); textSize = 200f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        Canvas(this).run { drawColor(Ink.fixed.toArgb()); drawText(title.substring(0, title.offsetByCodePoints(0, 1)).uppercase(), 216f, 216f - (pen.ascent() + pen.descent()) / 2, pen) }
    }

    // ---- Crew ----

    override fun hostCrew() = pair {
        show(PairingUi.Starting)
        connector.host()
        showInvite()
    }

    override fun scanToJoin() { stopPairing(); show(PairingUi.Scanning) }

    override fun joinWith(payload: String) = pair {
        show(PairingUi.Joining("", app.getString(R.string.join_looking)))
        connector.join(payload) { host, code -> scope.launch { show(PairingUi.Joining(host, app.getString(R.string.join_compare, host), code)) } }
        show(PairingUi.Idle)
    }

    override fun confirmPair(matches: Boolean) {
        asked?.answer?.invoke(matches)
        asked = null
        showInvite()
    }

    override fun cancelPairing() { stopPairing(); show(PairingUi.Idle) }

    override fun leaveCrew() {
        cancelPairing()
        engine.leave()
        scope.launch {
            delay(500) // The goodbye needs the link.
            connector.leave()
            endService()
        }
    }

    /** Every start of LinkService must reach startForeground, so the service is asked to end itself. stopService only when Android refuses that start. */
    private fun endService() { runCatching { LinkService.show(app, "", false) }.onFailure { LinkService.stop(app) } }

    fun resumeCrew() { scope.launch { runCatching { connector.resume() } } }

    private fun pair(steps: suspend () -> Unit) {
        stopPairing()
        pairing = scope.launch {
            try { steps() } catch (e: CancellationException) { throw e } catch (e: LinkFailed) { show(PairingUi.Failed(e.message.orEmpty())) } catch (e: Exception) { show(PairingUi.Failed(app.getString(R.string.link_failed, app.resources.said(e.message.orEmpty())))) }
        }
    }

    private fun stopPairing() {
        pairing?.cancel()
        asked?.answer?.invoke(false)
        asked = null
        connector.closePairing()
    }

    private fun show(p: PairingUi) = local.update { it.copy(pairing = p) }
    private fun showInvite() = show(connector.invite.value?.let { PairingUi.Showing(it.payload(), "", emptyList()) } ?: PairingUi.Starting)

    // ---- Model, voice, the rest ----

    override fun setCloudModel(baseUrl: String, model: String, key: String) = brains.setCloud(baseUrl, model, key)
    override fun setCheapModel(model: String) = brains.setCheap(model)
    override fun downloadLocalModel() = brains.download()
    override fun pauseDownload() = brains.pause()
    override fun useLocalModel() = brains.useLocal()
    override fun importLocalModel() {} // MainActivity opens the file picker, then calls importModel.
    fun importModel(file: android.net.Uri) = brains.import { app.contentResolver.openInputStream(file)!! }
    override fun listen(lang: String) = voice.start(lang)
    override fun stopListening() = voice.stop()

    /** Where the system camera writes the photo. A fixed name, so a photo taken while Android had closed Toli is still found. */
    private val photoFile get() = File(app.cacheDir, "photo/photo.jpg")
    fun photoUri(): Uri = FileProvider.getUriForFile(app, "${app.packageName}.files", photoFile.apply { parentFile!!.mkdirs(); delete() })
    /** A register holds other people's names: the photo goes as soon as it was read, or not taken. */
    fun dropPhoto() { scope.launch(Dispatchers.IO) { photoFile.delete() } }
    /** Whether each model file takes images, read once from its header. */
    private val seesImages = mutableMapOf<String, Boolean?>()

    /** Null when this phone can read a photo now, otherwise why not, in one line. Asked before the camera opens. */
    suspend fun photoRefusal(): String? {
        val model = brains.client as? LocalModel
        val sees = model?.let { m ->
            seesImages.getOrPut(m.file.path) {
                withContext(Dispatchers.IO) { runCatching { com.google.ai.edge.litertlm.ModelInfo.from(m.file.path).use { it.inputModalities().vision } }.getOrNull() }
            }
        }
        return photoRefusal(model != null, jobRunning(), sees)?.let(app::getString)
    }

    /** Reads the photo the camera just wrote to [photoFile] into a request for the field; MainActivity takes the photo first. Never starts a job. */
    override fun readPhoto(lang: String) {
        val model = brains.client as? LocalModel
        photoRefusal(model != null, jobRunning(), null)?.let { dropPhoto(); return notice(app.getString(it)) } // a job may have started while the camera was open
        if (model == null || local.value.photo.reading) return
        local.update { it.copy(photo = it.photo.copy(reading = true)) }
        scope.launch {
            try {
                val jpeg = withContext(Dispatchers.IO) { try { photoJpeg(photoFile) } finally { photoFile.delete() } } ?: return@launch notice(app.getString(R.string.photo_unreadable))
                val text = PhotoRequest.clean(model.readImage(jpeg, PhotoRequest.prompt(hindi = lang == "hi"), PhotoRequest.MAX_TOKENS))
                if (text == null) notice(app.getString(R.string.photo_nothing)) else local.update { it.copy(photo = PhotoUi(text = text, n = it.photo.n + 1)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice(app.resources.said(e.message.orEmpty()))
            } finally {
                local.update { it.copy(photo = it.photo.copy(reading = false)) }
            }
        }
    }
    override fun answerPermission(allow: Boolean) {} // RunActivity asks for itself.
    override fun dismissNotice() = local.update { it.copy(notice = null) }
    fun notice(text: String) = local.update { it.copy(notice = text) }

    /** Home says before the first job when this phone's WebView would refuse every job; MainActivity asks again on each return, as from the Play Store. */
    fun checkWebView() = local.update { it.copy(webView = dev.toli.crew.runtime.Sandbox.problem(app)) }
}

/** Debug builds write every crew message to the system log: its kind and who it is for, never what it says. */
private class Traced(private val link: CrewLink) : CrewLink by link {
    override suspend fun send(to: NodeId, msg: CrewMsg, blob: ByteArray?) {
        if (msg !is CrewMsg.Status && msg !is CrewMsg.Roster) Log.d("ToliMsg", "send ${kind(msg)} to $to")
        link.send(to, msg, blob)
    }

    override suspend fun ask(to: NodeId, msg: CrewMsg.Request, blob: ByteArray?, timeoutMs: Long): Inbound {
        Log.d("ToliMsg", "ask ${kind(msg)} of $to")
        return runCatching { link.ask(to, msg, blob, timeoutMs) }
            .also { Log.d("ToliMsg", "end ${kind(msg)} of $to: ${it.exceptionOrNull()?.toString() ?: kind(it.getOrThrow().msg)}") }.getOrThrow()
    }

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    override val inbox = object : SharedFlow<Inbound> by link.inbox {
        override suspend fun collect(collector: FlowCollector<Inbound>): Nothing = link.inbox.collect {
            if (it.msg !is CrewMsg.Status && it.msg !is CrewMsg.Roster) Log.d("ToliMsg", "got ${kind(it.msg)} from ${it.from}")
            collector.emit(it)
        }
    }

    private fun kind(m: CrewMsg) = "${m::class.simpleName} ${(m as? CrewMsg.Request)?.id?.takeLast(4) ?: (m as? CrewMsg.Reply)?.re?.takeLast(4) ?: ""}"
}

/** Decides the notification as the crew and the jobs of this phone change. It ends only after it was shown, so that the first empty value does not stop a service that Android restarted to resume a crew. */
internal class ServiceRule {
    private var shown = false

    /** True: show it with these names. False: end it. Null: leave it as it is. */
    fun next(names: String, working: Boolean): Boolean? = when {
        names.isNotEmpty() || working -> true.also { shown = true }
        shown -> false.also { shown = false }
        else -> null
    }
}
