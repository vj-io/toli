package dev.toli.core.crew

import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import dev.toli.core.agent.Prompts
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.Limits
import dev.toli.core.job.LogEntry
import dev.toli.core.job.LogStore
import dev.toli.core.job.LearnMemory
import dev.toli.core.job.LearnStore
import dev.toli.core.job.Metrics
import dev.toli.core.job.Step
import dev.toli.core.job.refuses
import dev.toli.core.link.CrewLink
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.Inbound
import dev.toli.core.link.Member
import dev.toli.core.link.PathKind
import dev.toli.core.link.PeerGone
import dev.toli.core.link.PeerLink
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelRequest
import dev.toli.core.prove.AppDriver
import dev.toli.core.prove.LoadReport
import dev.toli.core.prove.NoScreen
import dev.toli.core.prove.Outcome
import dev.toli.core.sha256
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Phones in one JVM, with the promises of the real LinkEngine: messages go through JSON, small ones keep their order, large ones too,
 * and a small one overtakes a large one. One message holds at most 4 MB of text.
 */
class FakeNet(private val scope: CoroutineScope) {
    class Sent(val from: NodeId, val to: NodeId, val msg: CrewMsg)
    val links = HashMap<NodeId, FakeLink>()
    val sent = ArrayList<Sent>()
    /** Pairs that lose every message while both still believe in the session. */
    val silent = HashSet<Set<NodeId>>()
    private val wires = HashMap<Triple<NodeId, NodeId, Boolean>, Channel<Pair<String, ByteArray?>>>()

    fun connect(a: NodeId, b: NodeId) {
        links.getValue(a).add(b); links.getValue(b).add(a)
    }

    fun cut(a: NodeId, b: NodeId) {
        wires.keys.filter { setOf(it.first, it.second) == setOf(a, b) }.forEach { wires.remove(it)?.close() }
        links[a]?.drop(b); links[b]?.drop(a)
    }

    fun carry(from: NodeId, to: NodeId, msg: CrewMsg, blob: ByteArray?) {
        val json = ToliJson.encodeToString(CrewMsg.serializer(), msg)
        require(json.length <= 4 * 1024 * 1024) { "too large" }
        sent += Sent(from, to, msg)
        val large = json.length + (blob?.size ?: 0) > 16_384
        wires.getOrPut(Triple(from, to, large)) {
            Channel<Pair<String, ByteArray?>>(Channel.UNLIMITED).also { wire ->
                scope.launch { for ((text, bytes) in wire) { delay(if (large) 80 else 5); if (setOf(from, to) !in silent) links[to]?.arrive(from, ToliJson.decodeFromString(CrewMsg.serializer(), text), bytes) } }
            }
        }.trySend(json to blob)
    }
}

class FakeLink(private val net: FakeNet, override val self: NodeId) : CrewLink {
    override val peers = MutableStateFlow<Map<NodeId, PeerLink>>(emptyMap())
    override val inbox = MutableSharedFlow<Inbound>(extraBufferCapacity = 100_000)
    private val asked = HashMap<String, Pair<NodeId, CompletableDeferred<Inbound>>>()

    init { net.links[self] = this }
    fun add(node: NodeId) { peers.value += node to PeerLink(node, "Phone $node", PathKind.LAN, 5) }
    fun drop(node: NodeId) {
        peers.value -= node
        asked.values.filter { it.first == node }.forEach { it.second.completeExceptionally(PeerGone(node)) }
    }
    fun arrive(from: NodeId, msg: CrewMsg, blob: ByteArray?) {
        val m = Inbound(from, msg, blob)
        if (msg is CrewMsg.Reply) asked.remove(msg.re)?.let { it.second.complete(m); return }
        check(inbox.tryEmit(m))
    }
    override suspend fun send(to: NodeId, msg: CrewMsg, blob: ByteArray?) {
        if (to !in peers.value) throw PeerGone(to)
        net.carry(self, to, msg, blob)
    }
    override suspend fun ask(to: NodeId, msg: CrewMsg.Request, blob: ByteArray?, timeoutMs: Long): Inbound {
        val answer = CompletableDeferred<Inbound>()
        asked[msg.id] = to to answer
        try {
            send(to, msg, blob)
            return withTimeoutOrNull(timeoutMs) { answer.await() } ?: throw TimeoutException("No answer from $to")
        } finally { if (asked.remove(msg.id) != null && to in peers.value) net.carry(self, to, CrewMsg.Cancel(msg.id), null) }
    }
}

/** Survives a restart of the engine. [onAppend] runs after an entry is stored and before anyone else hears of it. */
class MemoryStore : LogStore {
    val logs = LinkedHashMap<String, MutableList<LogEntry>>()
    val blobs = HashMap<String, ByteArray>()
    var onAppend: (String, LogEntry) -> Unit = { _, _ -> }
    /** The phone is off. What is stored stays stored. */
    var dead = false
    override fun jobs() = logs.keys.toList()
    override fun read(job: String) = logs[job].orEmpty().toList()
    override fun append(job: String, entries: List<LogEntry>) { check(!dead); entries.forEach { logs.getOrPut(job) { ArrayList() }.add(it); onAppend(job, it) } }
    override fun truncate(job: String, fromSeq: Int) { check(!dead); logs[job]?.removeAll { it.seq >= fromSeq } }
    override fun delete(job: String) { logs -= job }
    override fun putBlob(bytes: ByteArray) = sha256(bytes).also { blobs[it] = bytes }
    override fun blob(hash: String) = blobs[hash]
}

/** The in-memory [LearnStore] for tests. [saves] counts writes. */
class MemoryLearnStore(var memory: LearnMemory? = null) : LearnStore {
    var saves = 0
    override fun load() = memory
    override fun save(memory: LearnMemory) { this.memory = memory; saves++ }
}

/** An app "works" unless its text says `broken:<test id>` (that element shows 700, or n for `broken:<test id>:n`) or `crash` (an error at the start). */
class FakeDriver(var msPerCheck: Long = 100) : AppDriver {
    val loaded = ArrayList<AppBundle>()
    var ran = 0
    /** This phone measures a wrong value in the element with this id, whatever the app does. */
    var lie: String? = null
    var users = 0
    /** Toli is not in front on this phone: the driver throws as WebAppDriver does, and the phone says so in its status. */
    var away = false
    /** Judges a check by its own steps, before the app text does; null leaves it to the app text. */
    var judge: (Check) -> CheckResult? = { null }
    private fun shown() { if (away) throw NoScreen() }
    private var text = ""
    private suspend fun <T> alone(ms: Long, block: () -> T): T {
        check(++users == 1) { "two users of one screen" }
        try { delay(ms); return block() } finally { users-- }
    }
    override suspend fun load(bundle: AppBundle) = alone(50) { shown(); loaded += bundle; text = bundle.files.values.joinToString("\n"); LoadReport(50, errors()) }
    private fun errors() = if ("crash" in text) listOf("TypeError: x is undefined") else emptyList()
    override suspend fun run(check: Check) = alone(msPerCheck) {
        shown()
        ran++
        judge(check)?.let { return@alone Outcome(it, "shot of ${check.id}".encodeToByteArray(), errors()) }
        fun wrong(id: String) = "broken:$id" in text || id == lie
        val bad = check.steps.indexOfFirst { s -> s is Step.ExpectNumber && wrong(s.target) || s is Step.ExpectVisible && wrong(s.target) }
        val expected = (check.steps.getOrNull(bad) as? Step.ExpectNumber)?.value?.toString() ?: "visible"
        val target = (check.steps.getOrNull(bad) as? Step.ExpectNumber)?.target ?: (check.steps.getOrNull(bad) as? Step.ExpectVisible)?.target
        val got = target?.let { Regex("broken:${Regex.escape(it)}:(\\d+)").find(text)?.groupValues?.get(1) } ?: "700"
        Outcome(if (bad < 0) CheckResult(check.id, true, ms = msPerCheck) else CheckResult(check.id, false, bad, expected, got), "shot of ${check.id}".encodeToByteArray(), errors())
    }
    override suspend fun screenshot() = "final $text".encodeToByteArray()
    override suspend fun metrics() = Metrics(loadMs = 50, thermalStatus = 1)
}

enum class Ask { CHECKS, RECOMPUTE, BUILD, CHANGE, FIX, REVIEW }
val ModelRequest.kind: Ask get() = when (system) {
    Prompts.CHECKS -> Ask.CHECKS
    Prompts.RECOMPUTE -> Ask.RECOMPUTE
    Prompts.BUILD -> Ask.BUILD
    Prompts.CHANGE -> Ask.CHANGE
    Prompts.FIX -> Ask.FIX
    Prompts.REVIEW -> Ask.REVIEW
    else -> fail("unknown prompt")
}
/** Which strategy a fix request carries. -1 is the self-repair. */
val ModelRequest.strategy: Int get() = Prompts.STRATEGIES.indexOfFirst { it in messages[0].text }

class ScriptModel(override val name: String, private val msPerPiece: Long = 20, override val local: Boolean = false, val answer: (ModelRequest) -> String) : ModelClient {
    val asked = ArrayList<ModelRequest>()
    var finished = 0
    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
        asked += req
        val text = answer(req)
        for (piece in text.chunked(40)) { delay(msPerPiece); emit(ModelDelta.Text(piece)) }
        emit(ModelDelta.End(outputTokens = text.length / 4))
        finished++
    }
}

/** The reviewer's answer that the app, not the check, is wrong. */
const val APP_WRONG = """{"verdict":"app","reason":"The check is sound; the app shows the wrong value."}"""

const val REQUEST = "Split expenses for my hostel and remember the list"
/** Stands in a check that always passes, so it must never reach a model that writes code. */
const val SECRET = "4321.5"
val CHECKS = """{"ui":[{"id":"amount","kind":"number","purpose":"amount"},{"id":"add","kind":"button","purpose":"adds it"},{"id":"row","kind":"row","purpose":"one expense"},{"id":"total","kind":"text","purpose":"sum"},{"id":"each","kind":"text","purpose":"share of one person"}],
"checks":[{"title":"Adds a row","why":"expenses","steps":[{"t":"type","target":"amount","text":"900"},{"t":"tap","target":"add"},{"t":"expectVisible","target":"row"}]},
{"title":"Shows the total","why":"Split expenses","steps":[{"t":"type","target":"amount","text":"900"},{"t":"tap","target":"add"},{"t":"expectNumber","target":"total","value":"900*2-900+50-50"}]},
{"title":"Splits it","why":"Split expenses for my hostel","steps":[{"t":"type","target":"amount","text":"8643"},{"t":"tap","target":"add"},{"t":"expectNumber","target":"each","value":$SECRET}]},
{"title":"Keeps the list","why":"remember the list","steps":[{"t":"type","target":"amount","text":"5"},{"t":"tap","target":"add"},{"t":"reload"},{"t":"expectVisible","target":"row"}]}]}"""

/** Every element the checks of these tests use, with its test id, so that no repair is needed for a missing one. */
const val PAGE = "<html><head></head><body><input data-testid=\"amount\"><button data-testid=\"add\">Add</button><ul><li data-testid=\"row\"></li></ul>" +
    "<p data-testid=\"total\"></p><p data-testid=\"each\"></p><button data-testid=\"theme\">Blue</button></body></html>"
fun app(js: String, page: String = PAGE) = "TITLE: Hostel split\nPLAN:\n- Add expenses\n- Split them\n=== index.html\n$page\n=== style.css\nbody{}\n=== app.js\n$js\n=== END"
fun patch(find: String, replace: String, note: String = "fixed") = "NOTE: $note\n=== app.js\n<<<<<<< FIND\n$find\n=======\n$replace\n>>>>>>> REPLACE\n=== END"

/** The usual answers. [first] is the first app.js, [fix] answers a fix request. */
fun script(first: String = "good()", fix: (ModelRequest) -> String = { patch(first, "good()") }): (ModelRequest) -> String = { req ->
    when (req.kind) {
        Ask.CHECKS -> CHECKS
        Ask.RECOMPUTE -> """{"answers":[]}"""
        Ask.BUILD -> app(first)
        Ask.CHANGE -> patch("good()", "good()\nblue()")
        Ask.FIX -> fix(req)
        Ask.REVIEW -> APP_WRONG
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class Rig(private val test: TestScope) {
    val net = FakeNet(test.backgroundScope)
    val phones = LinkedHashMap<NodeId, Phone>()
    val now: Long get() = test.currentTime

    inner class Phone(val id: NodeId, val store: MemoryStore, var model: ScriptModel?, var ram: Int, private val limits: Limits, reach: (NodeId) -> Member? = { null }, val learn: MemoryLearnStore? = null) {
        val driver = FakeDriver()
        var thermal = 0
        var headroom: Float? = null
        var battery = 80
        /** A model with its own timing, for the tests that need one. Used instead of [model] when set. */
        var other: ModelClient? = null
        /** What the phone says in its status. Follows the driver unless a test makes the status late. */
        var inFront: () -> Boolean = { !driver.away }
        val link = FakeLink(net, id)
        private val job = Job(test.backgroundScope.coroutineContext[Job])
        val engine = CrewEngine(
            id, link, store, driver, { other ?: model }, { NodeStatus(id, "Phone $id", "X1", ram, ram / 2, battery, false, thermal, headroom, foreground = inFront()) },
            { test.currentTime }, CoroutineScope(test.backgroundScope.coroutineContext + job), limits, io = EmptyCoroutineContext, reach = reach, learning = learn,
        )
        val state get() = engine.state.value
        fun view(job: String): JobView = state.jobs[job] ?: JobView(job)
        fun log(job: String) = store.read(job)
        fun events(job: String) = log(job).map { it.event }

        /** The app process dies. The others notice at once when [sessionsEnd], else only by its silence. */
        fun kill(sessionsEnd: Boolean) {
            job.cancel()
            phones.keys.filter { it != id }.forEach { if (sessionsEnd) net.cut(id, it) else net.silent += setOf(id, it) }
            store.dead = true
            net.links.remove(id)
        }
    }

    fun phone(id: NodeId, model: ScriptModel? = null, ram: Int = 8_000, store: MemoryStore = MemoryStore(), limits: Limits = Limits(), reach: (NodeId) -> Member? = { null }, learn: MemoryLearnStore? = null) =
        Phone(id, store, model, ram, limits, reach, learn).also { phones[id] = it; it.engine.start() }

    fun connectAll() { val ids = phones.keys.toList(); for (i in ids.indices) for (j in i + 1..ids.lastIndex) net.connect(ids[i], ids[j]) }

    suspend fun until(what: String, limitMs: Long = 60 * 60_000L, ok: () -> Boolean) {
        val end = test.currentTime + limitMs
        while (!ok()) {
            if (test.currentTime > end) fail("never happened: $what\n" + phones.values.joinToString("\n") { p -> "${p.id}: lead=${p.state.lead} term=${p.state.term} waiting=${p.state.waiting} " + p.state.jobs.values.joinToString { v -> v.log.joinToString(" ") { "${it.seq}/${it.term}${it.node}:${it.event::class.simpleName}" } } })
            delay(20)
        }
    }

    suspend fun settled(lead: NodeId, vararg others: NodeId) = until("$lead leads") { (others.toList() + lead).all { phones.getValue(it).state.lead == lead } && phones.getValue(lead).state.phones.all { it.status != null } && phones.getValue(lead).state.phones.size == others.size + 1 }

    /** What must hold for every log of every phone, whatever happened. Returns how many entries were looked at. */
    fun checkLogs(vararg alive: NodeId): Int {
        val authors = HashMap<Pair<String, Int>, NodeId>()
        var seen = 0
        for (p in alive.map { phones.getValue(it) }) for (job in p.store.jobs()) {
            var v = JobView(job)
            for (e in p.store.read(job)) {
                assertNull(v.refuses(e), "${p.id} ${e.seq}")
                v += e
                assertEquals(authors.getOrPut(job to e.term) { e.node }, e.node, "two Leads wrote in term ${e.term}")
                seen++
            }
        }
        assertTrue(seen > 0)
        return seen
    }
}

inline fun <reified T : JobEvent> List<JobEvent>.all(): List<T> = filterIsInstance<T>()
fun List<JobEvent>.names() = map { it::class.simpleName }

fun CoroutineScope.launchCollect(link: FakeLink, take: (CrewMsg) -> Unit) = launch { link.inbox.collect { take(it.msg) } }
