package dev.toli.crew

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.mapNotNull
import android.content.Context
import dev.toli.core.crew.EngineState
import dev.toli.core.crew.LaneState
import dev.toli.core.crew.PhoneState
import dev.toli.core.agent.Prompts
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.history
import dev.toli.crew.github.publishable
import dev.toli.core.model.AppCost
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.CheckRow
import dev.toli.crew.ui.CrewUiState
import dev.toli.crew.ui.JobRow
import dev.toli.crew.ui.JobUi
import dev.toli.crew.ui.LaneUi
import dev.toli.crew.ui.PairingUi
import dev.toli.crew.ui.Phase
import dev.toli.crew.ui.PhoneUi
import dev.toli.crew.ui.VersionUi
import dev.toli.crew.ui.VoiceUi
import dev.toli.crew.ui.firstEndAfter
import dev.toli.crew.ui.lastRequestAt

/** The few sentences the controller writes itself. A test passes its own. */
fun interface LaneWords { fun of(state: LaneState): String }

class Words(private val context: Context) : LaneWords {
    override fun of(state: LaneState) = context.getString(
        when (state) {
            LaneState.THINKING -> R.string.lane_thinking
            LaneState.TESTING -> R.string.lane_testing
            LaneState.FAILED -> R.string.lane_failed
            LaneState.PASSED -> R.string.lane_passed
            LaneState.CANCELLED -> R.string.lane_cancelled
        },
    )
}

/** Everything on screen, from the engine's state and what only this phone knows. Pure. */
fun crewUi(e: EngineState, local: Local, brain: BrainUi, voice: VoiceUi, costs: Map<String, AppCost> = emptyMap(), words: LaneWords): CrewUiState {
    val lender = e.phones.firstOrNull { it.node == e.lead && it.node != e.self }?.takeIf { it.status?.brain != null }
    return CrewUiState(
        self = e.self,
        selfName = e.phones.firstOrNull()?.name.orEmpty(),
        phones = e.phones.map { it.ui(e) },
        lead = e.lead,
        brain = if (brain == BrainUi.None && lender != null) BrainUi.Ready(lender.status?.brain.orEmpty(), lender.status?.brainIsLocal == true, lender.name) else brain,
        pairing = (local.pairing as? PairingUi.Showing)?.copy(joined = e.phones.drop(1).map { it.name }) ?: local.pairing,
        job = local.open?.let { e.jobs[it] }?.ui(e, local.replay, words)?.copy(cost = costs[local.open], load = local.loads[local.open]),
        history = e.jobs.values.sortedByDescending { it.startedAt }.map { it.row(it.id in local.examples) },
        voice = voice,
        notice = local.notice,
        rules = local.rules,
        github = local.github,
        photo = local.photo,
        webView = local.webView,
        learned = e.learned?.best(Prompts.STRATEGIES),
    )
}

private fun PhoneState.ui(e: EngineState) = PhoneUi(
    node, name, node == e.self, roles, status, link?.path, link?.rttMs, link?.moves ?: 0, doing.text,
    why = roles.mapNotNull { r -> e.shadow?.fits?.get(node)?.get(r)?.let { r to it.top } }.toMap(),
    wouldBe = e.shadow?.roles?.get(node)?.takeIf { it.toSet() != roles.toSet() },
)

/** The shadow log's lines: one when the real roles or the score's picks change, none when only a score moves. */
internal fun Flow<EngineState>.shadowLines(): Flow<String> =
    distinctUntilChangedBy { e -> e.shadow?.roles?.filterValues { it.isNotEmpty() } to e.phones.associate { it.node to it.roles } }.mapNotNull(::shadowLine)

/**
 * One line for the log in shadow mode: the real roles, the roles the score would give with each pick's score and top factor, and
 * how often the two differed. Null without a score. Example: "real LEAD=a STAGE,PROVER=b | score LEAD=b 0.86 SPEED, STAGE,PROVER=a 0.61 INDEPENDENCE | differs yes, 1 so far"
 */
internal fun shadowLine(e: EngineState): String? {
    val shadow = e.shadow ?: return null
    val names = e.phones.associate { it.node to it.name }
    val real = e.phones.filter { it.roles.isNotEmpty() }.joinToString(", ") { "${it.roles.joinToString(",")}=${it.name}" }
    val score = shadow.roles.filterValues { it.isNotEmpty() }.entries.sortedBy { it.key }.joinToString(", ") { (node, roles) ->
        val fit = shadow.fits[node]?.get(roles.first())
        "${roles.joinToString(",")}=${names[node] ?: node}" + (fit?.let { " %.2f %s".format(java.util.Locale.ROOT, it.score, it.top) } ?: "")
    }
    return "real $real | score $score | differs ${if (shadow.differs(e.phones.associate { it.node to it.roles })) "yes" else "no"}, ${e.shadowDiffers} so far"
}

/**
 * The job this phone's model most likely works for: the one the Lead's loop takes first (not over, not waiting, oldest request).
 * ponytail: a guess from the state, not a tag on the call; exact while one job runs at a time, which is how the Lead works.
 */
internal fun EngineState.working(): String? =
    jobs.values.filter { !it.over && it.id !in waiting }.minByOrNull { v -> v.log.lastOrNull { it.event is JobEvent.Pinned }?.at ?: Long.MAX_VALUE }?.id

/** The title, or the start of the request until there is one. */
private val JobView.name get() = title.ifBlank { if (request.length <= 60) request else request.take(60).substringBeforeLast(' ') + "…" }

private fun JobView.row(example: Boolean): JobRow {
    val results = current?.let { proofOf(it) }?.results.orEmpty()
    return JobRow(id, name, Phase.valueOf(phase.name), startedAt, results.count { it.pass }, live.size, example)
}

/** With [replay] set, the job as it was after that many log entries. */
private fun JobView.ui(now: EngineState, replay: Int?, words: LaneWords): JobUi {
    val step = replay?.coerceIn(1, log.size)
    val view = if (step == null) this else log.take(step).fold(JobView(id)) { v, entry -> v + entry }
    val e = if (step == null) now else now.copy(jobs = mapOf(id to view), partial = emptyMap(), code = null, waiting = emptyMap())
    val names = log.mapNotNull { (it.event as? dev.toli.core.job.JobEvent.Proved)?.proof }.associate { it.by to it.device } + now.phones.associate { it.node to it.name }
    val code = e.code?.takeIf { it.job == id }
    val since = lastRequestAt(view.log)
    return JobUi(
        id = id, request = view.request, requestHash = view.requests.lastOrNull()?.hash.orEmpty(), title = view.title, phase = Phase.valueOf(view.phase.name),
        plan = view.plan, writing = code?.tail.orEmpty(), writingFile = code?.file.orEmpty(),
        checks = e.checks(id).map { CheckRow(it.check, it.running, it.result, it.by?.let(names::get)) },
        version = view.current, proven = view.proven, round = view.races.lastOrNull()?.round ?: 0,
        lanes = e.lanes(id).map { LaneUi(it.lane, names[it.lane.node].orEmpty(), words.of(it.state), it.passed, it.of, it.kept) },
        proofs = view.proofs, log = log, why = view.stopped ?: e.waiting[id], startedAt = since, endedAt = view.endedAt?.let { firstEndAfter(view.log, since) ?: it }, replay = step, theme = view.theme,
        history = view.history().map { VersionUi(it.n, it.version, it.note, it.model, it.at, it.passed, it.of, view.versions[it.version]?.files.orEmpty()) }, files = view.bundle?.files.orEmpty(), freshFrom = view.freshFrom, ui = view.ui,
        repo = view.repo, commits = view.commits, pageUrl = view.pageUrl, canPublish = publishable(view, now.self),
        // From the job as it is, not as replayed: a save goes to the job as it is, and the engine decides on that.
        changeable = changeable, checksChangeable = checksChangeable,
    )
}
