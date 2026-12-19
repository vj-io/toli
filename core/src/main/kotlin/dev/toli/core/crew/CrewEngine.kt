package dev.toli.core.crew

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.agent.Agent
import dev.toli.core.agent.AgentFailure
import dev.toli.core.agent.NO_REVIEW
import dev.toli.core.agent.Prompts
import dev.toli.core.agent.ReplyReader
import dev.toli.core.agent.expects
import dev.toli.core.agent.keepIds
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.Lane
import dev.toli.core.job.LearnMemory
import dev.toli.core.job.Learned
import dev.toli.core.job.LearnStore
import dev.toli.core.job.raceOutcomes
import dev.toli.core.job.Limits
import dev.toli.core.job.LogEntry
import dev.toli.core.job.LogStore
import dev.toli.core.job.MAX_BUNDLE_BYTES
import dev.toli.core.job.MAX_CHECKS
import dev.toli.core.job.MAX_REQUEST
import dev.toli.core.job.MAX_RULES
import dev.toli.core.job.MAX_TERM
import dev.toli.core.job.Metrics
import dev.toli.core.job.NO_MODEL
import dev.toli.core.job.NO_SCREEN
import dev.toli.core.job.Next
import dev.toli.core.job.Proof
import dev.toli.core.job.Race
import dev.toli.core.job.Spent
import dev.toli.core.job.Step
import dev.toli.core.job.Theme
import dev.toli.core.job.UiId
import dev.toli.core.job.addable
import dev.toli.core.job.bestOf
import dev.toli.core.job.extend
import dev.toli.core.job.genesis
import dev.toli.core.job.nextStep
import dev.toli.core.job.CHECKS_NOT_TAKEN
import dev.toli.core.job.CHECKS_WHILE_RUNNING
import dev.toli.core.job.LAST_CHECK
import dev.toli.core.job.EDIT_NOT_TAKEN
import dev.toli.core.job.EDIT_WHILE_RUNNING
import dev.toli.core.job.IDS_ADDED
import dev.toli.core.job.styled
import dev.toli.core.job.problem
import dev.toli.core.job.refuses
import dev.toli.core.job.tokensIn
import dev.toli.core.job.winner
import dev.toli.core.link.CrewLink
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.Inbound
import dev.toli.core.link.Member
import dev.toli.core.link.PeerGone
import dev.toli.core.link.PeerLink
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelRequest
import dev.toli.core.model.OneTask
import dev.toli.core.prove.AppDriver
import dev.toli.core.prove.NoScreen
import dev.toli.core.prove.prove
import dev.toli.core.ToliJson
import dev.toli.core.sha256
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

/**
 * The same engine runs on every phone. One of them leads: it alone appends to job logs, decides the next step and hands out work.
 * All others copy the log, so each of them can go on from the last entry when the Lead disappears.
 *
 * All state is confined to one coroutine at a time; public functions may be called from any thread and return at once.
 * [driver] switches to its own thread. Model streams are collected on [io].
 */
class CrewEngine(
    val self: NodeId,
    private val link: CrewLink,
    private val store: LogStore,
    private val driver: AppDriver,
    private val models: () -> ModelClient?,
    private val myStatus: () -> NodeStatus,
    private val clock: () -> Long,
    scope: CoroutineScope,
    private val limits: Limits = Limits(),
    /** A Lead that is silent this long has lost the lead. */
    private val leaseMs: Long = 6_000,
    private val beatMs: Long = 1_500,
    private val io: CoroutineContext = Dispatchers.IO,
    /** How to reach a phone, for the roster. The link layer knows; the engine only passes it on. */
    private val reach: (NodeId) -> Member? = { null },
    /** Where this phone keeps what it learned about fix strategies. Null: no learning, lanes get strategies round robin. */
    private val learning: LearnStore? = null,
) {
    private val confined = ((scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher) ?: Dispatchers.Default).limitedParallelism(1)
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + confined)

    private val _state = MutableStateFlow(EngineState(self, self))
    val state: StateFlow<EngineState> = _state.asStateFlow()

    // Jobs
    private val views = LinkedHashMap<String, JobView>()
    /** Jobs that wait for the user of this phone, and why. */
    private val paused = HashMap<String, String>()
    /** What the user of this phone wants from the Lead and has not yet seen in the log. */
    private val pending = ArrayList<LogEntry>()
    /** Jobs whose entries other phones have received from here. */
    private val told = HashSet<String>()
    /** Proofs this phone made since it started. Each also leaves a [mark] in the store, for after a restart. */
    private val made = HashSet<Proof>()
    /** Finished jobs to test once more. */
    private val again = LinkedHashSet<String>()

    // Crew
    private var term = 0
    private var lead: NodeId = self
    /** Phones that lost a role while tired, see [assignRoles]. Every phone follows it from the rosters, so a new Lead knows it too. */
    private var resting: Set<NodeId> = emptySet()
    private var roles: Map<NodeId, List<Role>> = emptyMap()
        set(value) { resting = restingAfter(resting, statuses, field, value); field = value }
    private var members: List<Member> = emptyList()
    private val statuses = HashMap<NodeId, NodeStatus>()
    private val heard = HashMap<NodeId, Long>()
    private val left = HashSet<NodeId>()
    private var known: Map<NodeId, PeerLink> = emptyMap()
    /** Log lengths other phones announced while the crew has no Lead. */
    private val claims = HashMap<NodeId, MutableMap<String, Int>>()
    private var lease: Job? = null
    private var election: Job? = null

    // Leading
    private class Busy(val job: String, val work: Job)
    private var driving: Job? = null
    private var busy: Busy? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val spent = HashMap<String, Spent>()
    private val tries = HashMap<String, Int>()
    private val shunned = HashSet<NodeId>()
    private val waiting = HashMap<String, String>()
    /** Finished jobs whose log this Lead asked for because a wish came from a line it does not hold. */
    private val fetched = HashSet<String>()
    /** Why this phone could not store a wish, by job. Shown as waiting until an entry of that job is stored. A wish the log refuses is not kept here. */
    private val unstored = HashMap<String, String>()

    // Working
    private val running = HashMap<String, Pair<NodeId, Job>>()
    private var lent = 0
    /** Open requests from this Lead that another phone may answer with the Lead's model, per phone. Only these phones may borrow it. */
    private val lending = HashMap<NodeId, Int>()
    /** Questions for this phone's model, per phone that asked, since this engine started. A phone that asked any while it wrote the checks borrowed them. */
    private val lentTo = HashMap<NodeId, Int>()
    private val screen = Mutex()
    private var showJob: Job? = null
    private var showing: Shown? = null
    /** The code on screen. Set to null when the step ends, which also drops a late [codeLater]. */
    private var code: LiveCode? = null
        set(value) { field = value; if (value == null) codeLater = codeLater?.let { it.cancel(); null } }
    private var codeAt = 0L
    private var codeNext: LiveCode? = null
    private var codeLater: Job? = null
    private val partial = HashMap<Hash, Pair<NodeId, List<CheckResult>>>()
    /** Versions this phone is testing or has sent out for testing. */
    private val proving = HashSet<Hash>()
    private val outboxes = HashMap<NodeId, Channel<suspend () -> Unit>>()
    /** What this phone learned about fix strategies, with the crew's rows merged in. */
    private var memory = LearnMemory()

    // ---- For the user of this phone ----

    fun start() {
        scope.launch { load() }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { link.inbox.collect { attempt { receive(it) } } }
        scope.launch { link.peers.collect { peersChanged(it) } }
        scope.launch { while (true) { beat(); delay(beatMs) } }
    }

    /** Pins a request and returns the job's id. The job shows up in [state] once the Lead has it. */
    fun ask(request: String, lang: String, rules: String = ""): String = UUID.randomUUID().toString().also { propose(it, pin(request, lang, rules)) }

    /** Changes a finished, stopped or running app. Its checks stay unless the new request contradicts them. */
    fun change(job: String, request: String, rules: String = "") { scope.launch { views[job]?.let { want(job, pin(request, it.lang, rules)) } } }

    /** Goes on with a stopped job: the same checks and code, new rounds, new budget. [rules] are the house rules as they are now; without them the job's own stay. */
    fun retry(job: String, rules: String? = null) {
        scope.launch {
            if (paused.remove(job) != null) wake.trySend(Unit)
            views[job]?.takeIf { it.stopped != null }?.let { want(job, it.requests.last().copy(rules = bound(rules ?: it.rules))) }
        }
    }

    fun stop(job: String) = propose(job, JobEvent.Stopped("You stopped it."))

    /** Takes a check out of the job. The log keeps who said so and why. */
    fun dispute(job: String, checkId: String, reason: String) = propose(job, JobEvent.Disputed(checkId, reason.take(500), self))

    /** Asks for another look. It never interrupts or restarts work; the phone showing the app changes at once. */
    fun style(job: String, theme: Theme) = propose(job, JobEvent.Styled(theme.safe(), self))

    /** The GitHub facts of a job are wishes like [style]: any phone sends them, the Lead appends them, no work is interrupted. */
    fun link(job: String, repo: String, base: String) = propose(job, JobEvent.Linked(repo, self, base))
    fun unlink(job: String) = propose(job, JobEvent.Unlinked(self))
    fun pushed(job: String, n: Int, version: Hash, commit: String) = propose(job, JobEvent.Pushed(n, version, commit))
    fun published(job: String, url: String) = propose(job, JobEvent.Published(url))

    /** Makes [bundle] the current version of a finished app, for a hand edit or a restore. The crew tests it and leaves it as it is. The current version changes nothing. */
    fun edit(job: String, bundle: AppBundle, note: String, from: String = "") = change(job) { if (it.current == bundle.hash) null else JobEvent.Edited(bundle.hash, bundle, self, note.take(500), from) }

    /** Replaces the checks of a finished app by hand. Checks that did not change keep their ids. The crew tests the app against them and fixes it where it fails. The same checks change nothing. */
    fun setChecks(job: String, ui: List<UiId>, checks: List<Check>) = change(job) { v ->
        val kept = keepIds(v.checks, checks, v.highestId)
        if (v.ui == ui && v.checks == kept && v.disputed.isEmpty()) null else JobEvent.ChecksSet(self, ui, kept, "By hand")
    }

    /** A wish is final against the version it was made from: while the job runs, nothing is sent and this phone shows why. */
    private fun change(job: String, wish: (JobView) -> JobEvent?) {
        scope.launch {
            val view = views[job] ?: return@launch
            val event = wish(view) ?: return@launch
            if (!view.mayChange(event)) { unstored[job] = "This could not be saved: ${whileRunning(event)}"; publish(); return@launch }
            want(job, event)
        }
    }

    private fun JobView.mayChange(event: JobEvent) = if (event is JobEvent.ChecksSet) checksChangeable else changeable
    private fun whileRunning(event: JobEvent) = if (event is JobEvent.ChecksSet) CHECKS_WHILE_RUNNING else EDIT_WHILE_RUNNING
    private fun notTaken(event: JobEvent) = if (event is JobEvent.ChecksSet) CHECKS_NOT_TAKEN else EDIT_NOT_TAKEN

    /** The job as it was after its first [step] log entries, for dragging back through it. */
    fun viewAt(job: String, step: Int): JobView? = state.value.jobs[job]?.let { it.log.take(step.coerceAtLeast(0)).fold(JobView(job)) { v, e -> v + e } }

    /** Tests the finished app again: every live check, on the current Prover, without a model. A failure is recorded and shown; it starts no fixes. */
    fun proveAgain(job: String) { scope.launch { views[job]?.takeIf { it.over }?.current?.let { want(job, JobEvent.Done(it)) } } }

    /** Tells the crew goodbye. Close the link sessions afterwards. Unfinished jobs stay with the crew; [retry] takes one up again here. */
    fun leave() {
        scope.launch {
            val crew = sessions()
            crew.forEach { post(it, CrewMsg.Leave("left")) }
            left += crew
            views.values.filterNot { it.over }.forEach { paused[it.id] = "You left the crew that was working on this." }
            takeLead(term, sync = false)
        }
    }

    /** A screenshot named in a proof, from this phone or from another one. */
    suspend fun blob(hash: Hash): ByteArray? = withContext(confined) {
        store.blob(hash) ?: sessions().filter(::present).firstNotNullOfOrNull { node ->
            attempt { call(node, CrewMsg.BlobWant(newId(), hash), 20_000).second }.getOrNull()?.takeIf { keepBlob(it, hash) }
        }
    }

    private fun bound(rules: String) = rules.trim().take(MAX_RULES)

    private fun pin(request: String, lang: String, rules: String = ""): JobEvent.Pinned {
        val text = request.trim().take(MAX_REQUEST)
        require(text.isNotEmpty()) { "The request is empty" }
        return JobEvent.Pinned(text, sha256(text), lang.take(35), bound(rules))
    }

    private fun propose(job: String, event: JobEvent) { scope.launch { want(job, event) } }

    /**
     * Only the Lead appends. On any other phone the wish travels as an entry without a place (`seq` -1) until the Lead has put it in the log.
     * `prev` is the last entry this phone knows, empty for a new job. A wish for `Done` asks for a new test run; it is never appended as it is.
     */
    private fun want(job: String, event: JobEvent) {
        if (unstored.remove(job) != null) publish() // A new wish replaces the old refusal.
        val wish = LogEntry(job, -1, term, clock(), self, views[job]?.log?.last()?.hash.orEmpty(), event)
        if (lead == self) return grant(self, wish)
        if (event !is JobEvent.Stopped || views[job]?.over != true) pending += wish // Stopping a new test run leaves no trace in the log, so it is said once.
        post(lead, CrewMsg.Log(listOf(wish)))
    }

    private fun grant(from: NodeId, wish: LogEntry) {
        val event = wish.event
        val view = views[wish.job]
        // The app is from before we met. Its log comes first; the wish is sent again. A finished job takes from another phone only what it did there
        // alone (see merge), so there the log is asked for once per lead; when that brings nothing, the wish applies to this copy.
        if (wish.prev.isNotEmpty() && view?.log?.none { it.hash == wish.prev } != false && (view == null || !view.over || fetched.add(wish.job))) {
            post(from, CrewMsg.LogWant(wish.job, view?.log?.size ?: 0))
            return
        }
        if ((event is JobEvent.Linked && event.by != from) || (event is JobEvent.Unlinked && event.by != from)) return // A phone speaks only for itself.
        if (view != null && granted(wish, view)) return
        when (event) {
            is JobEvent.Done -> { if (view?.over == true && event.version == view.current) again += wish.job; wake.trySend(Unit); return }
            is JobEvent.Stopped -> if (again.remove(wish.job)) return interrupt(wish.job)
            is JobEvent.Pinned -> if (views.values.all { it.over }) raise(term + 1) // Work in progress outranks an idle phone that joins later.
            is JobEvent.Disputed -> if (view != null && view.live.none { it.id != event.checkId }) { // The app is always tested against something: a person cannot take out the last check, however many taps or phones ask at once.
                if (from == self) { unstored[wish.job] = "This could not be saved: $LAST_CHECK"; publish() }
                return
            }
            is JobEvent.Edited, is JobEvent.ChecksSet -> {
                if (event is JobEvent.Edited && event.version == view?.current || event is JobEvent.ChecksSet && event.ui == view?.ui && event.checks == view?.checks && view.disputed.isEmpty()) return // Nothing changes.
                // The sender saw an older version. A `prev` we do not hold counts as moved.
                val moved = view != null && (wish.prev.isNotEmpty() && view.log.none { it.hash == wish.prev } ||
                    (if (wish.prev.isEmpty()) view.log.drop(1) else view.log.dropWhile { it.hash != wish.prev }.drop(1))
                        .any { it.event is JobEvent.Built || it.event is JobEvent.Edited || it.event is JobEvent.ChecksSet || it.event is JobEvent.Pinned || event is JobEvent.ChecksSet && it.event is JobEvent.Disputed })
                if (view == null || !view.mayChange(event) || moved) {
                    if (from == self) { unstored[wish.job] = "This could not be saved: ${if (moved) notTaken(event) else whileRunning(event)}"; publish() }
                    return
                }
            }
            is JobEvent.Styled -> {} // Only the stage is shown again; no work is interrupted.
            is JobEvent.Linked, is JobEvent.Unlinked, is JobEvent.Pushed, is JobEvent.Published -> {} // Facts about GitHub; no work is interrupted.
            else -> return
        }
        if (attempt { append(wish.job, event, wish.at) }.onFailure { if (it !is Refused && from == self) { unstored[wish.job] = "This could not be saved: ${it.message}"; publish() } }.isFailure) return
        if (event is JobEvent.Styled) return views.getValue(wish.job).current?.let { present(wish.job, it) } ?: Unit
        if (event.isGithub()) return
        paused -= wish.job
        if (event is JobEvent.Disputed && views.getValue(wish.job).done != null) again += wish.job // The finished app is tested on what is left.
        interrupt(wish.job)
    }

    /** True when the log holds what was asked for, or went past it: a late second tap on "stop" must not stop the retry. */
    private fun granted(wish: LogEntry, view: JobView): Boolean {
        val since = if (wish.prev.isEmpty()) view.log.drop(1) else view.log.dropWhile { it.hash != wish.prev }.drop(1)
        return view.log.any { it.at == wish.at && it.event == wish.event } || since.map { it.event }.any {
            when (val w = wish.event) {
                is JobEvent.Done -> it is JobEvent.Proved
                is JobEvent.Stopped -> it is JobEvent.Stopped || it is JobEvent.Done || it is JobEvent.Pinned
                is JobEvent.Pinned -> it is JobEvent.Pinned && it.hash == w.hash
                is JobEvent.Disputed -> it is JobEvent.Disputed && it.checkId == w.checkId
                is JobEvent.Edited -> it is JobEvent.Edited && it.version == w.version
                is JobEvent.ChecksSet -> it is JobEvent.ChecksSet && it.ui == w.ui && it.checks == w.checks
                is JobEvent.Linked, is JobEvent.Unlinked, is JobEvent.Pushed, is JobEvent.Published -> it == w
                else -> false
            }
        }
    }

    private fun remind() {
        pending.filter { (it.event is JobEvent.Edited || it.event is JobEvent.ChecksSet) && clock() - it.at > WISH_MS }.also { lost ->
            lost.forEach { unstored[it.job] = "This could not be saved: ${notTaken(it.event)}" }
            if (lost.isNotEmpty()) publish()
        }
        pending.removeAll { it.event !is JobEvent.Pinned && clock() - it.at > WISH_MS }
        pending.forEach { post(lead, CrewMsg.Log(listOf(it))) }
    }

    private fun JobEvent.isGithub() = this is JobEvent.Linked || this is JobEvent.Unlinked || this is JobEvent.Pushed || this is JobEvent.Published

    private fun interrupt(job: String) {
        busy?.takeIf { it.job == job }?.work?.cancel()
        wake.trySend(Unit)
    }

    // ---- Job log ----

    private fun load() {
        learning?.let { l -> memory = attempt { l.load() }.getOrNull() ?: LearnMemory() }
        for (job in store.jobs()) {
            var view = JobView(job)
            for (e in attempt { store.read(job) }.getOrElse { emptyList() }) {
                // A term this high can only come from a phone that tried to use up the range (see MAX_JUMP). The job ends before it.
                if (view.refuses(e) != null || e.term > MAX_TERM - MAX_JUMP) { if (e.seq > 0) attempt { store.truncate(job, view.log.size) }; break }
                view += e
            }
            if (view.log.isNotEmpty()) views[job] = view
            learn(view.log) // a race closed just before a crash, or with a build that did not learn yet
        }
        val last = views.values.filterNot { it.over }.map { it.log.last() }.maxByOrNull { it.at }
        if (last == null || last.node == self) takeLead(last?.term ?: 0, sync = false)
        else { // Another phone was leading. It may still be.
            term = last.term
            lead = last.node
            renewLease()
        }
    }

    /** The only place where this phone writes a new entry. [refuses] guards it, so `Done` needs its proof here too. */
    private fun append(job: String, event: JobEvent, at: Long = clock()) {
        check(lead == self) { "only the Lead appends" }
        val view = views[job] ?: JobView(job)
        val last = view.log.lastOrNull()
        if (last != null && last.node != self && last.term >= term) raise(last.term + 1) else if (last != null && last.term > term) raise(last.term)
        val entry = LogEntry(job, view.log.size, term, at, self, last?.hash ?: genesis(job), event)
        view.refuses(entry)?.let { throw Refused(it) }
        try { store.append(job, listOf(entry)) } catch (e: Exception) { // Full storage, for example. Leave no half-recorded step behind.
            attempt { store.truncate(job, entry.seq) }
            throw e
        }
        views[job] = view + entry
        if (event is JobEvent.Proved) partial -= event.proof.version
        if (event is JobEvent.FixKept) learn(views.getValue(job).log)
        if (event !is JobEvent.Styled && !event.isGithub()) { tries -= job; shunned.clear() } // A theme tap is no progress and no reason to forget past failures.
        unstored -= job
        sessions().forEach { sendLog(it, listOf(entry)) }
        publish()
    }

    private fun receiveLog(from: NodeId, entries: List<LogEntry>) {
        val job = entries.firstOrNull()?.job ?: return
        if (entries.size > 1_000 || entries.any { it.job != job }) return
        if (lead == self) {
            if (entries.size == 1 && entries[0].seq == -1) return grant(from, entries[0])
            if (merge(from, job, entries, mayTruncate = false)) {
                (sessions() - from).forEach { post(it, CrewMsg.Log(entries)) }
                interrupt(job)
            }
        } else if (from == lead || election?.isActive == true) merge(from, job, entries, mayTruncate = from == lead)
    }

    /** Adds what is new in [entries]. Where they differ from ours, ours goes, but only for the current Lead. True when something changed. */
    private fun merge(from: NodeId, job: String, entries: List<LogEntry>, mayTruncate: Boolean): Boolean {
        val mine = views[job]?.log.orEmpty()
        val first = entries[0].seq
        if (first < 0) return false
        if (first > mine.size) { post(from, CrewMsg.LogWant(job, mine.size)); return false }
        val fresh = entries.dropWhile { mine.getOrNull(it.seq)?.hash == it.hash }
        val at = fresh.firstOrNull()?.seq ?: return false
        if (at < mine.size && !mayTruncate) return false
        if (fresh.any { it.term > term + MAX_JUMP }) return false
        // Entries are not signed, so this is what a phone can still check: only the Lead adds to a finished job (the others send
        // wishes), and nothing in this phone's name goes in that this phone did not write or prove. One exception: a member that
        // worked on the finished job alone, as its own Lead, brings those lines back after our last one. Every line must be its own,
        // every proof made by itself; otherwise ours stays and its lines go. (A member could get the same by claiming the lead.)
        if (from != lead && views[job]?.over == true && (from !in statuses || fresh.any { it.node != from || (it.event as? JobEvent.Proved)?.proof?.by.let { by -> by != null && by != from } })) return false
        if (fresh.any { it.node == self || (it.event as? JobEvent.Proved)?.proof?.let { p -> p.by == self && !madeHere(p) } == true }) return false
        if (at > 0 && fresh[0].prev != mine.getOrNull(at - 1)?.hash) { // We parted earlier than this.
            if (first > 0 && mayTruncate) post(from, CrewMsg.LogWant(job, 0))
            return false
        }
        val shared = mine.take(at).fold(JobView(job)) { v, e -> v + e }
        val view = shared.extend(fresh).getOrElse { return false }
        if (at < mine.size) store.truncate(job, at)
        try { store.append(job, fresh) } catch (e: Exception) { // Back to what is surely stored. The next entry shows the gap and fetches the rest.
            if (at > 0) views[job] = shared else views -= job
            attempt { store.truncate(job, at) }
            throw e
        }
        views[job] = view
        unstored -= job // Only the Lead appends, so on the other phones a refusal goes when the job moves on.
        pending.removeAll { it.job == job && granted(it, view) }
        fresh.forEach { (it.event as? JobEvent.Proved)?.let { p -> partial -= p.proof.version } }
        publish()
        return true
    }

    /** "I have everything before [CrewMsg.LogWant.fromSeq]." Answers with the rest, and with the entry before it so that a fork shows. */
    private fun receiveLogWant(from: NodeId, m: CrewMsg.LogWant) {
        claims.getOrPut(from) { HashMap() }.let { if (it.size < 100) it[m.job] = m.fromSeq.coerceIn(0, 100_000) }
        val mine = views[m.job]?.log.orEmpty()
        if (m.fromSeq > mine.size && (lead == self || election?.isActive == true)) post(from, CrewMsg.LogWant(m.job, mine.size))
        sendLog(from, mine.drop((minOf(m.fromSeq, mine.size) - 1).coerceAtLeast(0)))
    }

    /** In parts, because the link limits the size of one message. */
    private fun sendLog(to: NodeId, entries: List<LogEntry>) {
        told += (entries.firstOrNull() ?: return).job
        var part = ArrayList<LogEntry>()
        var size = 0
        for (e in entries) {
            val more = ((e.event as? JobEvent.Built)?.bundle ?: (e.event as? JobEvent.Edited)?.bundle)?.files?.values?.sumOf { it.length } ?: 10_000
            if (part.isNotEmpty() && size + more > MAX_PART) { post(to, CrewMsg.Log(part)); part = ArrayList(); size = 0 }
            part += e
            size += more
        }
        post(to, CrewMsg.Log(part))
    }

    /** Jobs the crew knows about. Apps that this phone finished alone stay private. After a restart only the log can tell. */
    private fun JobView.shared() = !over || id in told || log.any { e ->
        e.node != self || when (val ev = e.event) {
            is JobEvent.ChecksReady -> ev.by != self
            is JobEvent.Proved -> ev.proof.by != self
            is JobEvent.LeadChanged -> true
            else -> false
        }
    }

    // ---- Crew: status, roles, lead ----

    private fun sessions(): List<NodeId> = link.peers.value.keys.filter { it != self && it !in left }
    private fun present(node: NodeId) = node == self || (node in link.peers.value && node !in left && heard[node].let { it != null && clock() - it <= leaseMs })
    private fun nameOf(node: NodeId) = statuses[node]?.name ?: known[node]?.name ?: "A phone"
    private fun here() = statuses.filterKeys(::present)

    private fun status(): NodeStatus {
        val model = myModel()
        return myStatus().copy(node = self, brain = model?.name, brainIsLocal = model?.local == true, learned = memory.learned.takeIf { learning != null }, leadRttMs = if (lead == self) null else link.peers.value[lead]?.rttMs)
    }

    private fun beat() {
        statuses[self] = status()
        val up = link.peers.value.values.filter { it.up && it.node !in left }.map { it.node }
        up.forEach { post(it, CrewMsg.Status(statuses.getValue(self))) }
        if (lead == self) {
            if (here().size == 1 && views.values.all { it.over }) term = 0
            if (busy == null) rebalance()
        }
        if (lead == self) up.forEach { post(it, roster()) } else remind()
        wake.trySend(Unit)
        publish()
    }

    private fun roster() = CrewMsg.Roster(term, lead, members, roles)

    private fun peersChanged(now: Map<NodeId, PeerLink>) {
        val gone = known.keys - now.keys
        val new = now.keys - known.keys
        val leader = nameOf(lead)
        known = now
        for (node in gone) {
            outboxes.remove(node)?.cancel()
            statuses -= node; heard -= node; left -= node; claims -= node
            running.values.filter { it.first == node }.forEach { it.second.cancel() }
        }
        new.forEach { node -> statuses[self]?.let { post(node, CrewMsg.Status(it)) } }
        if (new.isNotEmpty()) fetched.clear() // A phone that comes back may bring lines again.
        if (lead in gone) elect("$leader left")
        wake.trySend(Unit)
        publish()
    }

    private suspend fun receive(m: Inbound) {
        if (m.from == self || m.from in left || m.from !in link.peers.value) return
        heard[m.from] = clock()
        when (val msg = m.msg) {
            is CrewMsg.Status -> if (msg.status.node == m.from) {
                msg.status.learned?.let(::hear)
                val new = statuses.put(m.from, msg.status) == null
                if (new && lead == self) {
                    if (busy == null) rebalance()
                    post(m.from, roster())
                    views.values.filterNot { it.over }.forEach { sendLog(m.from, it.log) }
                }
                giveWay()
            }
            is CrewMsg.Roster -> receiveRoster(m.from, msg)
            is CrewMsg.Leave -> {
                left += m.from
                members = members.filterNot { it.node == m.from } // A roster that still named it would make every phone trust it again.
                running.values.filter { it.first == m.from }.forEach { it.second.cancel() }
                if (lead == m.from) elect("${nameOf(m.from)} left")
                wake.trySend(Unit)
            }
            is CrewMsg.Log -> receiveLog(m.from, msg.entries)
            is CrewMsg.LogWant -> receiveLogWant(m.from, msg)
            is CrewMsg.Show -> if (m.from == lead) show(msg)
            is CrewMsg.Checked -> checked(m.from, msg, m.blob)
            is CrewMsg.Cancel -> running[msg.re]?.takeIf { it.first == m.from }?.second?.cancel()
            is CrewMsg.Request -> work(m.from, msg)
            is CrewMsg.Reply -> {} // The link hands replies to whoever asked.
        }
    }

    /** A Lead speaks for itself, or names its successor. Anything else is not a roster. */
    private fun receiveRoster(from: NodeId, m: CrewMsg.Roster) {
        if (m.term !in term..minOf(term + MAX_JUMP, MAX_TERM) || (m.lead != from && from != lead)) return
        when {
            m.lead == lead && lead != self -> { election?.cancel(); term = m.term; roles = m.roles; members = m.members; renewLease() }
            m.term > term -> if (m.lead == self) { roles = m.roles; takeLead(m.term, sync = true) } else follow(m)
            lead == self -> statuses[from]?.let { if (outranks(statuses[self] ?: status(), it)) raise(term + 1) } // Two Leads in one term: the stronger goes on in a new one.
        }
    }

    private fun raise(to: Int) {
        term = to
        sessions().forEach { post(it, roster()) }
    }

    private fun follow(m: CrewMsg.Roster) {
        election?.cancel(); driving?.cancel(); busy = null
        running.values.filter { it.first != m.lead }.forEach { it.second.cancel() }
        lead = m.lead; term = m.term; roles = m.roles; members = m.members
        claims.clear(); shunned.clear(); tries.clear(); waiting.clear(); again.clear()
        renewLease()
        views.values.filter { it.shared() }.forEach { post(lead, CrewMsg.LogWant(it.id, it.log.size)) }
        remind()
        publish()
    }

    private fun renewLease() {
        lease?.cancel()
        lease = scope.launch { delay(leaseMs); elect("${nameOf(lead)} stopped answering") }
    }

    /** The phone with the longest logs takes over; with equal logs the higher node id. Announcing a length also fetches what is missing. */
    private fun elect(why: String) {
        if (lead == self || election?.isActive == true) return
        lease?.cancel()
        val lost = lead
        heard -= lost // Not here until it speaks again.
        election = scope.launch {
            val open = views.values.filterNot { it.over }
            val mine = open.sumOf { it.log.size }
            val others = sessions() - lost
            for (node in others) for (v in open) post(node, CrewMsg.LogWant(v.id, v.log.size))
            delay(ELECTION_MS)
            val better = others.filter(::present).any { node -> compareValuesBy(node, self, { if (it == self) mine else claims[it]?.values?.sum() ?: 0 }, { it }) > 0 }
            if (better) delay(leaseMs) // It should have claimed by then.
            takeLead(term + 1, sync = false, why)
        }
    }

    private fun takeLead(newTerm: Int, sync: Boolean, why: String = "") {
        election?.cancel(); lease?.cancel(); driving?.cancel(); busy = null
        running.values.filter { it.first != self }.forEach { it.second.cancel() }
        term = newTerm
        lead = self
        claims.clear(); shunned.clear(); tries.clear(); fetched.clear()
        statuses[self] = status()
        roles = roles.mapValues { it.value - Role.LEAD }.let { it + (self to it[self].orEmpty() + Role.LEAD) }
        roles = assignRoles(here().values, roles, resting).takeIf { Role.LEAD in it[self].orEmpty() } ?: roles
        driving = scope.launch {
            if (sync) { // The phone that handed over may still be sending its last entries.
                views.values.filter { it.shared() }.forEach { v -> sessions().forEach { post(it, CrewMsg.LogWant(v.id, v.log.size)) } }
                delay(ELECTION_MS)
            }
            for (v in views.values.filterNot { it.over || it.id in paused }) {
                val last = v.log.last()
                if (last.node != self && (last.event as? JobEvent.LeadChanged)?.to != self) attempt { append(v.id, JobEvent.LeadChanged(last.node, self, why.ifEmpty { "${nameOf(last.node)} is not here" })) }
            }
            pending.toList().also { pending.clear() }.forEach { grant(self, it) }
            beat()
            drive()
        }
    }

    /** Assigns roles again and hands the lead over when another phone should have it. Not while a step is running. */
    private fun rebalance() {
        statuses[self] = status()
        val next = assignRoles(here().values, roles, resting)
        members = here().keys.mapNotNull(reach)
        val to = next.entries.first { Role.LEAD in it.value }.key
        if (to == self) { roles = next; return }
        val me = statuses.getValue(self)
        val why = when { // Board.kt reads the two endings that mean this phone was tired.
            myModel() == null -> "${nameOf(to)} has a model"
            me.hot -> "${nameOf(self)} is hot"
            me.lowBattery -> "${nameOf(self)} is low on battery"
            else -> "${nameOf(to)} has a cloud model"
        }
        for (v in views.values.filterNot { it.over }) attempt { append(v.id, JobEvent.LeadChanged(self, to, why)) }
        val handover = CrewMsg.Roster(term + 1, to, members, next)
        sessions().forEach { post(it, handover) }
        follow(handover)
    }

    /** A slow step of a model on this phone is given up when a phone with a cloud model can lead. [drive] then hands the lead over. */
    private fun giveWay() {
        val job = busy?.job ?: return
        if (lead != self || myModel()?.local != true) return
        val next = assignRoles(here().values, roles, resting).entries.first { Role.LEAD in it.value }.key
        if (next != self && statuses[next]?.brainIsLocal == false) interrupt(job)
    }

    private fun crew(): Crew = if (lead == self) Crew(self, roles, here() - shunned) else Crew(lead, roles, statuses.filterKeys { it in roles || it == self })

    // ---- Leading: log, next step, do it, log ----

    private suspend fun drive() {
        while (true) {
            rebalance()
            currentCoroutineContext().ensureActive()
            val crew = crew()
            waiting.clear()
            again.removeAll { views[it]?.over != true }
            var todo: Pair<JobView, Next>? = again.firstOrNull()?.let { views.getValue(it) }?.let { it to Next.Prove(it.current!!, crew.holder(Role.PROVER), null) }
            if (todo != null && crew.phones[crew.holder(Role.PROVER)]?.foreground == false) { waiting[todo.first.id] = NO_SCREEN; todo = null }
            for (v in views.values.filterNot { it.over }.sortedBy { v -> v.log.last { it.event is JobEvent.Pinned }.at }) {
                val next = paused[v.id]?.let { Next.Wait(it) } ?: nextStep(v, crew, limits, spentOn(v), memory.learned.prior().takeIf { learning != null })
                if (next is Next.Wait) waiting[v.id] = next.why else if (todo == null) todo = v to next
            }
            publish()
            val (view, next) = todo ?: run<Nothing?> { wake.receive(); null } ?: continue
            val result = supervisorScope {
                val work = async { perform(view, next, crew) }
                busy = Busy(view.id, work)
                attempt(alsoCancelled = true) { work.await() }
            }
            currentCoroutineContext().ensureActive()
            busy = null
            code = null
            result.exceptionOrNull()?.let { if (it !is CancellationException) failed(view.id, it) }
        }
    }

    private suspend fun failed(job: String, e: Throwable) {
        if (views[job]?.over != false && job !in again) return
        val node = (e as? PeerGone)?.node ?: (e as? WorkerFailed)?.node ?: (e as? NoScreen)?.node
        if (node != null && node != self) shunned += node // This step runs here next time.
        if (e is PeerGone) return
        if (e is NoScreen) return delay(1_000) // Nothing is wrong with the app.
        val count = (tries[job] ?: 0) + 1
        tries[job] = count
        when {
            count < MAX_TRIES && (e as? ModelError)?.retryable != false -> delay(1_000L * count)
            again.remove(job) -> tries -= job // The old verdict stays.
            else -> attempt { append(job, JobEvent.Stopped(plain(e))) }.onFailure { paused[job] = "This phone cannot store the next step: ${it.message}" }
        }
    }

    private suspend fun perform(view: JobView, next: Next, crew: Crew) {
        when (next) {
            is Next.WriteChecks -> writeChecks(view, next.by)
            Next.Build -> build(view)
            is Next.Prove -> prove(view, next, crew)
            is Next.StartRace -> append(view.id, JobEvent.RaceStarted(next.round, next.from, next.lanes))
            is Next.RunRace -> race(view, next.race, crew)
            is Next.Keep -> keep(view.id, next.kept)
            is Next.Finish -> finish(view.id, next.version)
            is Next.Stop -> append(view.id, JobEvent.Stopped(next.why))
            is Next.Review -> review(view, next)
            is Next.Wait, Next.Nothing -> {}
        }
    }

    private suspend fun writeChecks(view: JobView, by: NodeId) {
        val asked = lentTo[by] ?: 0
        val ms = if (ownChecks(statuses[by], statuses[lead])) OWN_CHECKS_MS else THINK_MS
        val reply = call(by, CrewMsg.WriteChecks(newId(), view.id, view.request, view.lang), ms).first as? CrewMsg.ChecksWritten
        if (reply == null || reply.error != null) throw WorkerFailed(by, reply?.error ?: "no checks")
        // Borrowed checks were counted as each question was answered, so a phone that asked any during this call borrowed them.
        // This reads what was lent, not statuses: the phone's model can come up or go away while it writes.
        // Own-model checks count as 2 calls plus their tokens, an estimate: per-app cost counts only cloud calls, so the miss is 1 to 2 local calls against the call budget, never money; exact counts need a schema change.
        if (by != self && (lentTo[by] ?: 0) == asked) charge(view.id, 2, tokensIn(reply.checks.toString()))
        // Old checks are taken from our own log, new ones only when they are complete.
        val ui = (view.ui + reply.ui).distinctBy { it.id }
        val kept = view.live.filter { old -> reply.checks.any { it.id == old.id } }
        var number = view.highestId
        val fresh = reply.checks.filter { c -> view.checks.none { it.id == c.id } && usable(c, ui) }.map { it.copy(id = "c${++number}", source = "request") }
        if (fresh.isEmpty()) throw WorkerFailed(by, "The checks cannot be used.")
        val count = kept.size + fresh.size
        if (count > MAX_CHECKS) return append(view.id, JobEvent.Stopped("This app would have $count checks, and $MAX_CHECKS is the most. Mark some checks as wrong, or start a new app."))
        for (old in view.live - kept.toSet()) append(view.id, JobEvent.Disputed(old.id, "The new request replaces it.", by))
        append(view.id, JobEvent.ChecksReady(by, ui, kept + fresh, reply.model.take(200), reply.ms))
    }

    /**
     * The Lead's own model judges each check that every fix failed the same way, once in the job. A check it finds wrong is put right (or taken out)
     * in the log, before and after side by side; anything else, also an answer that cannot be used, is logged too and the crew stops as before.
     */
    private suspend fun review(view: JobView, next: Next.Review) {
        val model = myModel() ?: throw ModelError(NO_MODEL, retryable = true)
        val name = model.name.take(200)
        for ((check, result) in next.checks) {
            val now = views.getValue(view.id)
            val old = now.live.firstOrNull { it.id == check.id } ?: continue
            val verdict = try { agent(model, view.id).review(now.requests.map { it.request }, now.ui, old, result) } catch (e: Exception) { if (e is AgentFailure || e is ModelError) null else throw e } // stop as before, with the words that point to the Checks screen
            val added = verdict?.ui.orEmpty().takeIf { addable(it, now.ui) }
            val new = verdict?.steps?.let { old.copy(steps = it, source = "request") }?.takeIf { it.steps != old.steps && added != null && usable(it, now.ui + added) }
            val event = when {
                verdict == null || verdict.checkWrong && verdict.steps != null && new == null -> JobEvent.CheckReviewed(old, null, false, NO_REVIEW, self, name)
                verdict.checkWrong && new == null && now.live.size <= 1 -> JobEvent.CheckReviewed(old, null, false, LAST_CHECK, self, name)
                else -> JobEvent.CheckReviewed(old, new, verdict.checkWrong, verdict.reason, self, name, if (new == null) emptyList() else added.orEmpty())
            }
            append(view.id, event)
        }
    }

    private fun usable(check: Check, ui: List<UiId>): Boolean {
        val ids = ui.mapTo(HashSet()) { it.id }
        return check.steps.any { it.expects } && check.steps.all { s -> targetOf(s)?.let { it.substringBefore('#') in ids } ?: true }
    }

    private suspend fun build(view: JobView) {
        val model = myModel() ?: throw ModelError(NO_MODEL, retryable = true)
        val from = clock()
        val base = view.bundle
        var planned = view.planned
        var shown = 0
        fun plan(title: String, steps: List<String>) {
            if (planned) return
            planned = true
            append(view.id, JobEvent.Planned(title.ifBlank { view.title.ifBlank { view.request.take(40) } }, steps, model.name, clock() - from))
        }
        val draft = agent(model, view.id).build(view.requests.map { it.request }, view.lang, view.ui, base, view.rules) { reply ->
            if (reply.file != null) plan(reply.title, reply.plan.toList())
            if (base == null && reply.files.size > shown && "index.html" in reply.files) {
                shown = reply.files.size
                val half = AppBundle(reply.files.toMap())
                if (half.problem() == null) present(CrewMsg.Show(view.id, half.hash, half, partial = true, theme = view.theme))
            }
            writing(view.id, reply)
        }
        plan(draft.title, draft.plan)
        append(view.id, JobEvent.Built(draft.bundle.hash, draft.bundle, self, if (base == null) "First version" else "Changed as asked", model.name, clock() - from))
    }

    private suspend fun prove(view: JobView, next: Next.Prove, crew: Crew) {
        if (next.smokeOn != null) {
            val errors = proof(next.smokeOn, view, next.version, emptyList()).consoleErrors
            // Only code no test has seen: a retry tests the kept version as it is, and a repair would put a rewrite in its place.
            val missing = if (view.proofs.any { it.version == next.version }) emptyList() else Prompts.missingIds(view.ui, view.live, view.versions.getValue(next.version))
            if ((errors.isNotEmpty() || missing.isNotEmpty()) && repair(view, next.version, errors, missing)) return
        } else present(view.id, next.version)
        append(view.id, JobEvent.Proved(proof(next.by, view, next.version, view.live)))
        if (again.remove(view.id) && views.getValue(view.id).let { it.done == null && it.isProven(next.version) }) finish(view.id, next.version)
    }

    /** The one function that ends a job as done. The log refuses it unless the newest covering proof of [version] passed. */
    private fun finish(job: String, version: Hash) {
        append(job, JobEvent.Done(version))
        present(job, version)
    }

    /**
     * The one self-repair, of errors at the start and of every test id the checks need that the app lacks, in one call.
     * False when the model has no answer; then the proof shows the problem and the fix rounds get it.
     */
    private suspend fun repair(view: JobView, version: Hash, errors: List<String>, missing: List<UiId>): Boolean {
        val model = myModel() ?: return false
        val from = clock()
        val strategy = listOfNotNull(Prompts.REPAIR_STRATEGY.takeIf { errors.isNotEmpty() }, Prompts.IDS_STRATEGY.takeIf { missing.isNotEmpty() }).joinToString(" ")
        val draft = try {
            agent(model, view.id).fix(view.requests.map { it.request }, view.lang, view.ui, view.versions.getValue(version), emptyList(), errors, strategy, view.rules, missing) { writing(view.id, it) }
        } catch (_: AgentFailure) { return false }
        val note = if (errors.isEmpty()) IDS_ADDED else "Repaired an error at the start."
        append(view.id, JobEvent.Built(draft.bundle.hash, draft.bundle, self, "$note ${draft.note}".trim(), model.name, clock() - from))
        return true
    }

    private suspend fun proof(node: NodeId, view: JobView, version: Hash, checks: List<Check>): Proof {
        val ask = CrewMsg.Prove(newId(), view.id, version, views.getValue(view.id).versions.getValue(version), checks, views.getValue(view.id).theme)
        val (reply, shot) = testing(version, node, checks) { call(node, ask, PROVE_MS) }
        if ((reply as? CrewMsg.ProofMade)?.error == NoScreen.WORDS) throw NoScreen(node)
        val proof = (reply as? CrewMsg.ProofMade)?.proof ?: throw WorkerFailed(node, (reply as? CrewMsg.ProofMade)?.error ?: "no proof")
        if (proof.by != node || proof.version != version || proof.results.map { it.checkId } != checks.map { it.id }) throw WorkerFailed(node, "The proof is for something else.")
        proof.shot?.let { if (shot != null) keepBlob(shot, it) }
        return proof
    }

    /** Live results of [version] count while [block] runs. They stay until the proof is in the log, or go when there will be none. */
    private suspend fun <T> testing(version: Hash, by: NodeId, checks: List<Check>, block: suspend () -> T): T {
        proving += version
        if (checks.isNotEmpty()) partial[version] = by to emptyList()
        publish()
        try { return block() } catch (e: Throwable) { partial -= version; throw e } finally { proving -= version }
    }

    /** Runs the lanes side by side, lanes of one phone one after the other. The first pass ends it. */
    private suspend fun race(view: JobView, race: Race, crew: Crew) {
        val failures = ArrayList<Throwable>()
        coroutineScope {
            val over = CompletableDeferred<Unit>()
            val phones = race.lanes.filter { it.lane !in race.proofs }.groupBy { if (it.node in crew.phones && crew.canThink(it.node)) it.node else self }
            val runners = phones.map { (node, lanes) ->
                launch {
                    val passed = lanes.any { lane -> attempt { lane(view, race, lane, node) }.onFailure { failures += it }.getOrDefault(false) }
                    if (passed) over.complete(Unit)
                }
            }
            launch { runners.joinAll(); over.complete(Unit) }
            over.await()
            coroutineContext.cancelChildren()
        }
        val now = views.getValue(view.id)
        val open = now.race ?: return
        // A model that answered with nothing useful has used its turn. The next round asks it differently. Any other trouble is tried again.
        if (open.proofs.isEmpty() && failures.none { it is AgentFailure }) throw failures.firstOrNull() ?: AgentFailure("No phone could write a fix.")
        keep(view.id, now.winner(open) ?: now.bestOf(open, self))
    }

    private suspend fun lane(view: JobView, race: Race, lane: Lane, node: NodeId): Boolean {
        val version = race.built[lane.lane]?.version ?: run {
            // No proof since a review added elements: the app lacks them, and the lane is told which (missing ids) rather than old results of changed checks.
            val before = view.proofs.drop(view.freshFrom).lastOrNull { it.version == race.from }
            val failed = before?.results.orEmpty().filter { r -> !r.pass && view.live.any { it.id == r.checkId } }
            val ask = CrewMsg.TryFix(
                newId(), view.id, race.round, lane.lane, lane.strategy, view.requests.joinToString("\n\nThen: ") { it.request }, view.ui,
                view.versions.getValue(race.from), before?.copy(results = failed) ?: Proof(race.from, self, "", emptyList(), Metrics(0)),
                if (before == null) view.live else view.live.filter { c -> failed.any { it.checkId == c.id } }, view.rules,
            )
            val reply = call(node, ask, THINK_MS).first as? CrewMsg.FixTried
            val bundle = reply?.bundle ?: throw WorkerFailed(node, reply?.error ?: "no fix")
            bundle.problem()?.let { throw WorkerFailed(node, "The fix cannot be used: $it.") }
            if (bundle.hash == race.from) throw AgentFailure(reply.note)
            chargeFor(view, node, true, 1, bundle.files.values.sumOf(::tokensIn))
            append(view.id, JobEvent.Built(bundle.hash, bundle, node, reply.note.take(300), reply.model.take(200), reply.ms, race.round, lane.lane))
            bundle.hash
        }
        val proof = proof(node, view, version, view.live)
        append(view.id, JobEvent.Proved(proof))
        return proof.pass
    }

    private fun keep(job: String, kept: JobEvent.FixKept) {
        append(job, kept)
        present(job, kept.version)
    }

    private fun present(job: String, version: Hash) = views.getValue(job).let { present(CrewMsg.Show(job, version, it.versions.getValue(version), theme = it.theme)) }
    private fun present(m: CrewMsg.Show) { crew().holder(Role.STAGE).let { if (it == self) show(m) else post(it, m) } }

    // ---- Model use ----

    private fun budget(view: JobView) = "${view.id} ${view.log.indexOfLast { it.event is JobEvent.Pinned || it.event is JobEvent.ChecksSet || it.event is JobEvent.Edited }}" // each of them gives a fresh budget (see JobView)
    private fun spentOn(view: JobView) = spent.getOrPut(budget(view)) { view.spent }
    private fun charge(job: String, calls: Int, tokens: Int) { views[job]?.let { spent[budget(it)] = spentOn(it).add(calls, tokens) } }

    /**
     * True when [node] works with the Lead's model: it has none, or it has one on the phone and the Lead's is the one to use.
     * In a [race] the Lead uses its own model too, so there only a cloud model is shared.
     * Checks (not a [race]) are written with the phone's own model under a cloud Lead ([ownChecks]): they are independent of the code,
     * and the phone's own model works. Under a Lead whose model is on its phone too, the Lead's model writes them, as the stronger one.
     * Both phones decide this from models and who leads, never from heat or battery, so in a race the Lead counts what the other phone used.
     * For checks the Lead counts from what it lent during the call, because the other phone's model can change while it writes.
     */
    private fun borrows(node: NodeId, race: Boolean): Boolean {
        val own = statuses[node]
        val lender = statuses[lead]
        return node != lead && lender?.brain != null && (own?.brain == null || own.brainIsLocal && !(race && lender.brainIsLocal) && (race || !ownChecks(own, lender)))
    }

    /** Work another phone did with its own model. Borrowed thinking was counted when it was lent. */
    private fun chargeFor(view: JobView, node: NodeId, race: Boolean, calls: Int, tokens: Int) { if (node != self && !borrows(node, race)) charge(view.id, calls, tokens) }

    /** A fresh view of this phone's model for each piece of work, so the model name in its events is the one that did that work. */
    private fun myModel(): ModelClient? = models()?.let(::OneTask)

    private fun agent(model: ModelClient, job: String) = Agent(model, io) { calls, tokens -> if (lead == self) charge(job, calls, tokens) }

    private fun model(race: Boolean): ModelClient =
        if (borrows(self, race)) Borrowed(statuses[lead]?.brain.orEmpty()) else myModel() ?: throw ModelError(NO_MODEL, retryable = true)

    /** The Lead's model, used from here. The key stays on the Lead. */
    private inner class Borrowed(override val name: String) : ModelClient {
        override val local = false
        override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
            val reply = withContext(confined) { call(lead, CrewMsg.Think(newId(), req.system, req.messages, req.temperature, req.maxTokens, req.json), THINK_MS).first } as? CrewMsg.Thought
            if (reply == null || reply.error != null) throw ModelError(reply?.error ?: "The Lead did not answer.", retryable = true)
            emit(ModelDelta.Text(reply.text))
            emit(ModelDelta.End())
        }
    }

    /** Every change of the code redraws the screens, so it changes at most every [CODE_MS]; a pause in the writing still shows the newest piece. */
    private fun writing(job: String, reply: ReplyReader) {
        if (reply.file == null) return
        codeNext = LiveCode(job, reply.file.orEmpty(), reply.tail())
        if (codeLater != null) return
        val wait = codeAt + CODE_MS - clock()
        if (wait <= 0) showCode() else codeLater = scope.launch { delay(wait); codeLater = null; showCode() }
    }

    private fun showCode() {
        codeAt = clock()
        code = codeNext
        publish()
    }

    // ---- Working for the Lead. The Lead's own work takes the same way, without the link. ----

    private suspend fun call(to: NodeId, req: CrewMsg.Request, timeoutMs: Long): Pair<CrewMsg.Reply, ByteArray?> {
        if (to == self) return serve(self, req)
        if (!present(to)) throw PeerGone(to)
        val lends = req is CrewMsg.WriteChecks || req is CrewMsg.TryFix
        if (lends) lending[to] = (lending[to] ?: 0) + 1
        try { return supervisorScope {
            val asked = async { flush(to); link.ask(to, req, null, timeoutMs) }
            val watch = launch { while (present(to)) delay(beatMs); asked.cancel() }
            val answer = attempt(alsoCancelled = true) { asked.await() } // The link tells the other phone when we stop waiting.
            watch.cancel()
            currentCoroutineContext().ensureActive()
            val got = answer.getOrElse { throw PeerGone(to) } // Gone, silent or too slow. Either way this step goes to another phone.
            (got.msg as? CrewMsg.Reply ?: throw WorkerFailed(to, "an unexpected answer")) to got.blob
        } } finally { if (lends) lending.compute(to) { _, n -> n?.minus(1)?.takeIf { it > 0 } } }
    }

    private fun work(from: NodeId, req: CrewMsg.Request) {
        val allowed = when (req) {
            is CrewMsg.WriteChecks, is CrewMsg.Prove, is CrewMsg.TryFix -> from == lead
            is CrewMsg.Think -> lead == self && from in statuses
            is CrewMsg.BlobWant -> from in statuses
        }
        if (!allowed && from !in statuses) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val (reply, blob) = if (allowed) attempt { serve(from, req) }.getOrElse { refusal(req, plain(it)) to null } else refusal(req, "This phone follows another Lead.") to null
                if (req is CrewMsg.Think) lentTo[from] = (lentTo[from] ?: 0) + 1 // before the answer is sent, so before any checks built on it arrive
                post(from, reply, blob)
            } finally {
                running -= req.id
                if (busy == null) { val shown = code != null; code = null; if (shown) publish() } // Setting it also drops a late update.
            }
        }
        running[req.id] = from to job
        job.start()
    }

    private suspend fun serve(from: NodeId, req: CrewMsg.Request): Pair<CrewMsg.Reply, ByteArray?> {
        val since = clock()
        return when (req) {
            is CrewMsg.WriteChecks -> {
                // The checks come from this phone's own copy of the pinned request.
                if (views[req.job]?.request != req.request) {
                    post(from, CrewMsg.LogWant(req.job, views[req.job]?.log?.size ?: 0))
                    withTimeoutOrNull(leaseMs) { while (views[req.job]?.request != req.request) delay(50) } ?: throw AgentFailure("The request did not arrive.")
                }
                val view = views.getValue(req.job)
                val model = model(race = false)
                val draft = agent(model, req.job).writeChecks(view.requests.map { it.request }, view.ui, view.live)
                val checks = view.live.filter { it.id !in draft.drop } + draft.checks.mapIndexed { i, c -> c.copy(id = "new${i + 1}") }
                CrewMsg.ChecksWritten(req.id, draft.ui, checks, model.name, clock() - since) to null
            }
            is CrewMsg.Prove -> {
                req.bundle.problem()?.let { throw AgentFailure("The app cannot be run: $it.") }
                if (req.bundle.hash != req.version) throw AgentFailure("The app does not match its version.")
                val me = status()
                showJob?.cancel()
                val proof = testing(req.version, self, req.checks) {
                    screen.withLock {
                        showing = Shown(req.job, req.version, false)
                        driver.prove(styled(req.bundle, req.theme.safe()), req.checks, self, me.device, req.version, store::putBlob) { result, shot ->
                            val news = CrewMsg.Checked(req.job, req.version, result)
                            checked(self, news, null)
                            sessions().forEach { post(it, news, shot.takeIf { _ -> it == lead }) }
                        }
                    }
                }
                made += proof
                attempt { store.putBlob(mark(proof)) } // before the Lead can log it, so that a restart in between does not disown it
                CrewMsg.ProofMade(req.id, proof) to proof.shot?.let(store::blob)
            }
            is CrewMsg.TryFix -> {
                req.bundle.problem()?.let { throw AgentFailure("The app cannot be changed: $it.") }
                val model = model(race = true)
                val failed = req.failure.results.mapNotNull { r -> req.checks.firstOrNull { it.id == r.checkId }?.let { it to r } }
                try {
                    val missing = Prompts.missingIds(req.ui, req.checks, req.bundle)
                    val draft = agent(model, req.job).fix(listOf(req.request), views[req.job]?.lang ?: "en", req.ui, req.bundle, failed, req.failure.consoleErrors, req.strategy, bound(req.rules), missing) { writing(req.job, it) }
                    CrewMsg.FixTried(req.id, draft.bundle, draft.note, model.name, clock() - since) to null
                } catch (e: AgentFailure) { // The unchanged app says: tried, and nothing useful came out.
                    CrewMsg.FixTried(req.id, req.bundle, e.message.orEmpty(), model.name, clock() - since) to null
                }
            }
            is CrewMsg.Think -> {
                if (from !in lending) throw AgentFailure("This phone has no work from the Lead that needs a model.")
                if (req.system.length + req.messages.sumOf { it.text.length } > MAX_THINK) throw AgentFailure("The question is too long.")
                if (lent >= MAX_LENT) throw AgentFailure("The Lead's model is busy.")
                val model = myModel() ?: throw AgentFailure(NO_MODEL)
                lent++
                try {
                    val answer = agent(model, busy?.job.orEmpty()).ask(ModelRequest(req.system, req.messages, req.temperature, req.maxTokens.coerceIn(1, 16_000), req.json, borrowed = true))
                    if (answer.cutOff) throw AgentFailure("The answer is too long for this model.")
                    CrewMsg.Thought(req.id, answer.text, model.name) to null
                } finally { lent-- }
            }
            is CrewMsg.BlobWant -> store.blob(req.hash).let { CrewMsg.BlobHere(req.id, req.hash, it != null) to it }
        }
    }

    private fun refusal(req: CrewMsg.Request, why: String): CrewMsg.Reply = when (req) {
        is CrewMsg.WriteChecks -> CrewMsg.ChecksWritten(req.id, error = why)
        is CrewMsg.Prove -> CrewMsg.ProofMade(req.id, error = why)
        is CrewMsg.TryFix -> CrewMsg.FixTried(req.id, error = why)
        is CrewMsg.Think -> CrewMsg.Thought(req.id, error = why)
        is CrewMsg.BlobWant -> CrewMsg.BlobHere(req.id, req.hash, false)
    }

    private fun show(m: CrewMsg.Show) {
        if (m.bundle.problem() != null || m.bundle.hash != m.version) return
        showJob?.cancel()
        showJob = scope.launch {
            screen.withLock {
                showing = Shown(m.job, m.version, m.partial)
                publish()
                attempt { driver.load(styled(m.bundle, m.theme.safe())) } // Half-written apps may well fail to load.
            }
        }
    }

    private fun checked(from: NodeId, m: CrewMsg.Checked, shot: ByteArray?) {
        val view = views[m.job] ?: return
        if (view.live.none { it.id == m.result.checkId } || (m.version !in proving && view.proofOf(m.version) != null)) return
        m.result.shot?.let { if (shot != null) keepBlob(shot, it) }
        val before = partial[m.version]?.takeIf { it.first == from }?.second.orEmpty()
        partial[m.version] = from to before.filter { it.checkId != m.result.checkId } + m.result
        publish()
    }

    private fun keepBlob(bytes: ByteArray, hash: Hash): Boolean =
        bytes.size <= MAX_BLOB && bytes.decodeToString(0, minOf(bytes.size, MADE.length)) != MADE && sha256(bytes) == hash && attempt { store.putBlob(bytes) }.isSuccess

    /** A blob that says this phone made [proof]. [keepBlob] takes none from another phone, so only this phone can leave one. */
    private fun mark(proof: Proof) = (MADE + sha256(ToliJson.encodeToString(Proof.serializer(), proof))).encodeToByteArray()
    private fun madeHere(proof: Proof) = proof in made || store.blob(sha256(mark(proof))) != null

    // ---- Plumbing ----

    /** Sends in order without making anyone here wait. A slow or lost phone holds up only its own queue. */
    private fun post(to: NodeId, msg: CrewMsg, blob: ByteArray? = null) = enqueue(to) { link.send(to, msg, blob) }

    private suspend fun flush(to: NodeId) { CompletableDeferred<Unit>().also { done -> enqueue(to) { done.complete(Unit) } }.await() }

    private fun enqueue(to: NodeId, item: suspend () -> Unit) {
        if (to == self || to !in link.peers.value) return
        outboxes.getOrPut(to) {
            Channel<suspend () -> Unit>(Channel.UNLIMITED).also { box -> scope.launch { for (send in box) attempt { send() } } }
        }.trySend(item)
    }

    private fun newId() = UUID.randomUUID().toString()

    // ---- Learning which fix strategy works (job/Learn.kt) ----

    /** Counts the races this phone closed in [log] that it has not counted yet, and keeps the result. */
    private fun learn(log: List<LogEntry>) {
        val store = learning ?: return
        val next = memory.record(self, raceOutcomes(log, self))
        if (next != memory) { memory = next; attempt { store.save(next) } }
    }

    /** Merges the counts a crew phone sent: federated aggregation, max per origin phone, so hearing them again changes nothing. */
    private fun hear(theirs: Learned) {
        val store = learning ?: return
        val merged = memory.learned.merge(theirs.clean(Prompts.STRATEGIES.toSet()), self)
        if (merged != memory.learned) { memory = memory.copy(learned = merged); attempt { store.save(memory) } }
    }

    /** The score's last picks, and how often they differed from the real roles. Shown and logged only; roles still come from [assignRoles]. */
    private var shadow: Shadow? = null
    private var shadowSeen: Pair<Map<NodeId, List<Role>>, Map<NodeId, List<Role>>>? = null
    private var shadowDiffers = 0

    private fun shadow(crew: Crew) {
        val next = shadowRoles(crew.phones.values, shadow?.roles ?: roles, resting) // the score's own holders, as if it decided
        val seen = next.roles to roles
        if (seen != shadowSeen && next.differs(roles)) shadowDiffers++ // once per new disagreement, not once per heartbeat
        shadowSeen = seen
        shadow = next
    }

    private fun publish() {
        val crew = crew()
        shadow(crew)
        val open = views.values.filterNot { it.over || it.id in paused }.minByOrNull { v -> v.log.last { it.event is JobEvent.Pinned }.at }
        val next = open?.let { nextStep(it, crew, limits) }
        val nodes = listOf(self) + link.peers.value.keys.filter { it != self && it !in left }.sorted()
        _state.value = EngineState(
            self, lead, term,
            nodes.map { PhoneState(it, nameOf(it), roles[it].orEmpty(), statuses[it], known[it], doing(it, crew, next, open)) },
            members, views.toMap(), waiting + unstored, code, showing, partial.toMap(), memory.learned.takeIf { learning != null }, shadow, shadowDiffers,
        )
    }

    private fun doing(node: NodeId, crew: Crew, next: Next?, job: JobView?): Doing = when {
        node != self && !present(node) -> Doing.AWAY
        next is Next.WriteChecks && next.by == node -> Doing.CHECKS
        next is Next.Build && node == lead -> Doing.CODE
        next is Next.Prove && next.by == node || partial.values.any { it.first == node } -> Doing.TEST
        next is Next.RunRace && next.race.lanes.any { it.node == node && it.lane !in next.race.proofs } -> Doing.FIX
        next is Next.Wait && node == lead -> Doing.WAIT
        job?.current != null && crew.holder(Role.STAGE) == node -> Doing.SHOW
        else -> Doing.READY
    }

    private class WorkerFailed(val node: NodeId, message: String) : Exception(message)
    /** The log does not take this entry. */
    private class Refused(why: String) : IllegalStateException(why)

    private fun plain(e: Throwable): String = when (e) {
        is ModelError, is AgentFailure, is WorkerFailed, is NoScreen -> e.message.orEmpty()
        else -> "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
    }.take(300)

    private companion object {
        const val ELECTION_MS = 400L
        const val THINK_MS = 15 * 60_000L
        /**
         * How long the Lead waits for checks another phone writes with its own model ([ownChecks]); then it writes them itself.
         * The slowest seen took 148 s: Gemma E2B on the OnePlus CPU (bench/results/2026-12-18-mtp-gpu-32791ac, cpu-on-kharcha-11-1).
         * E4B runs at about half that speed, so about 300 s; 8 minutes leaves about 1.6 times that. Revisit after the two-phone run.
         */
        const val OWN_CHECKS_MS = 8 * 60_000L
        const val PROVE_MS = 3 * 60_000L
        const val WISH_MS = 60_000L
        const val MAX_TRIES = 3
        const val MAX_LENT = 2
        /** At most 4 changes of the code on screen a second. 60 ms (16 a second) made the screens redraw the whole crew that often. */
        const val CODE_MS = 250L
        /** Characters in one borrowed question. The largest app, a reply about as long and the instructions fit with room to spare. */
        const val MAX_THINK = 4 * MAX_BUNDLE_BYTES
        const val MAX_BLOB = 4_000_000
        const val MAX_PART = 1_000_000
        const val MADE = "toli-made-proof:"
        /**
         * How far above this phone's term a received entry or roster may be. Honest terms grow by one per election or new request,
         * and the Lead starts again from 0 when it is alone and idle. Without a limit, one message with the highest term made
         * every later entry too old for the gate, for good, because the term is kept in the log.
         */
        const val MAX_JUMP = 1_000
    }
}

private fun targetOf(step: Step): String? = when (step) {
    is Step.Tap -> step.target
    is Step.Type -> step.target
    is Step.Select -> step.target
    is Step.ExpectText -> step.target
    is Step.ExpectNumber -> step.target
    is Step.ExpectVisible -> step.target
    is Step.ExpectHidden -> step.target
    is Step.ExpectCount -> step.target
    is Step.Wait, Step.Reload -> null
}

/** Like runCatching, but lets cancellation through unless told otherwise. */
private inline fun <T> attempt(alsoCancelled: Boolean = false, block: () -> T): Result<T> =
    runCatching(block).onFailure { if (it is CancellationException && !alsoCancelled) throw it }
