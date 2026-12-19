package dev.toli.crew.ui

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.crew.Doing
import dev.toli.core.crew.Role
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Proof
import dev.toli.core.prove.Strength

// What the screens read out of the state. Pure functions; the debug gallery checks them (screen "selfcheck").

enum class Screen { HOME, BOARD, STAGE, PROVER, FINISHED }

val Phase.ended get() = this == Phase.DONE || this == Phase.STOPPED

val CrewUiState.me: PhoneUi? get() = phones.firstOrNull { it.isSelf }

/** A phone that has not been given a role yet works alone, so it leads. */
val CrewUiState.leads: Boolean get() = lead == null || lead == self || me?.roles.isNullOrEmpty()

fun screenFor(s: CrewUiState): Screen {
    val job = s.job ?: return Screen.HOME
    val roles = s.me?.roles.orEmpty()
    return when {
        job.replay != null -> Screen.FINISHED // only a finished job can be dragged back, whatever phase it shows
        !s.leads && roles == listOf(Role.STAGE) -> Screen.STAGE
        job.phase.ended -> Screen.FINISHED
        job.phase == Phase.PROVE && (Role.PROVER in roles || roles.isEmpty()) -> Screen.PROVER
        !s.leads && Role.STAGE in roles && job.version != null -> Screen.STAGE
        else -> Screen.BOARD
    }
}

fun faceOf(row: CheckRow): Face = when {
    row.running -> Face.WORK
    row.result == null -> Face.WAIT
    row.result.pass -> Face.FIXED
    else -> Face.PROBLEM
}

fun proved(rows: List<CheckRow>) = rows.count { faceOf(it) == Face.FIXED }

/**
 * Two columns. A wide tile takes a whole row; the narrow ones around it close up, so that no row has a hole except the last.
 * Returns the rows as indices into [wide].
 */
fun pack(wide: List<Boolean>): List<List<Int>> {
    val rows = mutableListOf<MutableList<Int>>()
    var open: MutableList<Int>? = null // a row with one narrow tile, waiting for its neighbour
    wide.forEachIndexed { i, w ->
        val half = open
        when {
            w -> rows += mutableListOf(i)
            half != null -> { half += i; open = null }
            else -> mutableListOf(i).let { rows += it; open = it }
        }
    }
    return rows
}

/** What the engine says this phone is doing. It arrives as the engine's own English words. */
fun told(p: PhoneUi): Doing? = Doing.entries.firstOrNull { it.text == p.doing }

/** The phones that are working right now: as the engine tells it, or, for an earlier step of a job, as its phase lets us know. */
fun workers(s: CrewUiState): List<NodeId> {
    val job = s.job ?: return emptyList()
    if (job.replay == null && s.phones.any { told(it) != null }) return s.phones.filter { told(it) in setOf(Doing.CHECKS, Doing.CODE, Doing.TEST, Doing.FIX) && !it.away }.map { it.node }
    if (s.stuck && job.phase != Phase.PROVE) return emptyList()
    fun having(role: Role) = s.phones.filter { role in it.roles }.map { it.node }
    val now = when (job.phase) {
        Phase.CHECKS -> having(Role.PROVER)
        Phase.PLAN, Phase.BUILD -> listOfNotNull(s.lead)
        Phase.PROVE -> having(Role.PROVER)
        Phase.FIX -> job.lanes.filter { l -> l.passed == null && job.lanes.none { it.kept } }.map { it.lane.node }.distinct().ifEmpty { listOfNotNull(s.lead) }
        Phase.DONE, Phase.STOPPED -> return emptyList()
    }
    return now.ifEmpty { listOf(s.self) }.filter { n -> s.phones.none { it.node == n && it.away } }
}

/** The phone that has to write has nothing to write with. Testing goes on without a model. */
val CrewUiState.stuck: Boolean get() = leads && (brain is BrainUi.Failed || brain == BrainUi.None)

/** A phone of the crew that cannot be reached at the moment. */
val PhoneUi.away get() = !isSelf && path == null

/** The role a phone is acting in during [phase]; its first role when the phase needs none of its roles. */
fun roleNow(roles: List<Role>, phase: Phase?): Role? = when (phase) {
    Phase.CHECKS, Phase.PROVE -> Role.PROVER
    Phase.PLAN, Phase.BUILD -> Role.LEAD
    else -> null
}?.takeIf { it in roles } ?: roles.firstOrNull()

/** Where work moved when the working phones changed from [old] to [new]. With nobody working any more, the result goes back to the lead. */
fun moves(old: List<NodeId>, new: List<NodeId>, lead: NodeId?): List<Pair<NodeId, NodeId>> {
    val to = new.ifEmpty { listOfNotNull(lead) }
    if (old.isEmpty() || to.isEmpty()) return emptyList()
    return (to.filter { it !in old }.map { old.first() to it } + old.filter { it !in to }.map { it to to.first() }).distinct()
}

/** [before] and [after] are screenshots of the same check, failed and fixed. */
class Bug(val check: String, val title: String, val expected: String?, val got: String?, val before: Hash?, val after: Hash?)

/** Checks the Lead's model found wrong and put right or took out, oldest first. */
fun checksRepaired(job: JobUi): List<JobEvent.CheckReviewed> = job.log.mapNotNull { (it.event as? JobEvent.CheckReviewed)?.takeIf { r -> r.checkWrong } }

/** The deliberate breakages of the final proved version, when the checks ran on at least one broken copy. */
fun strengthShown(job: JobUi): Strength? =
    if (!isProved(job)) null else finalProofs(job).firstNotNullOfOrNull { it.strength }?.takeIf { it.tried > 0 }

/** Checks that failed on an earlier version and pass on the final one. A check that was wrong caught no bug. */
fun bugsFixed(job: JobUi): List<Bug> {
    // ponytail: a repaired check never shows as a bug fixed, also when it failed again after its repair and a fix made it pass; split the proofs at the repair if that is seen.
    val wrong = checksRepaired(job).mapTo(HashSet()) { it.old.id }
    val last = job.proofs.filter { it.version == job.version }.flatMap { p -> p.results.map { it to p.shot } }.filter { it.first.pass && it.first.checkId !in wrong }.associateBy { it.first.checkId }
    val titles = job.checks.associate { it.check.id to it.check.title }
    return job.proofs.filter { it.version != job.version }.flatMap { p -> p.results.map { it to p.shot } }
        .filter { (r, _) -> !r.pass && r.checkId in last }.distinctBy { it.first.checkId }
        .map { (r, shot) -> Bug(r.checkId, titles[r.checkId] ?: r.checkId, r.expected, r.got, r.shot ?: shot, last.getValue(r.checkId).let { it.first.shot ?: it.second }) }
}

/**
 * One proof per phone for the version on the card, newest last. A failed test run that a later run passed again no longer counts,
 * also when the phone that failed it has left: the engine judges by the newest run, and so does the card.
 */
fun finalProofs(job: JobUi): List<Proof> {
    val all = job.proofs.drop(job.freshFrom).filter { it.version == job.version } // proofs from before the checks changed do not count
    val lastFailed = all.indexOfLast { !it.pass }
    return (if (lastFailed in 0 until all.lastIndex) all.drop(lastFailed + 1) else all).associateBy { it.by }.values.toList()
}

/** The newest accessibility measurement of the version on the card, from the proofs that count. Null when none was measured. */
fun a11yOf(job: JobUi): dev.toli.core.prove.A11y? = finalProofs(job).lastOrNull { it.a11y != null }?.a11y

/** Whether this phone runs the checks. Two phones of one model often have the same name, so the engine's word counts before the name does. */
fun testsHere(job: JobUi, phones: List<PhoneUi>): Boolean {
    val self = phones.firstOrNull { it.isSelf } ?: return true
    val by = job.checks.firstNotNullOfOrNull { it.by }
    return told(self)?.let { it == Doing.TEST } ?: (by == null || by == self.name)
}

/** "Proved" is shown only when this exact version was tested and the newest proof of every phone that tested it since its last failure passed. */
fun isProved(job: JobUi): Boolean = job.phase == Phase.DONE && finalProofs(job).let { p -> p.isNotEmpty() && p.all { it.pass } }

/** A finished app whose checks are running once more. */
val JobUi.testingAgain get() = phase.ended && replay == null && checks.any { it.running }

/** Index of the first line that does not follow from the line before it, or null when the chain is whole. */
fun brokenAt(log: List<LogEntry>): Int? =
    (1 until log.size).firstOrNull { log[it].prev != log[it - 1].hash || log[it].seq != log[it - 1].seq + 1 }

/** A proof names its phone as "Name (maker and model)". People know the name. */
fun phoneName(device: String) = device.replace(Regex(" \\([^()]*\\)$"), "").ifBlank { device }

fun short(hash: Hash) = hash.take(7)

fun number(v: Double): String = v.toBigDecimal().stripTrailingZeros().toPlainString()

/** When the newest request came in. A change or "Go on" starts the count again, so an example app that is days old does not show days. */
fun lastRequestAt(log: List<LogEntry>): Long = log.lastOrNull { it.event is JobEvent.Pinned }?.at ?: log.firstOrNull()?.at ?: 0

/** The first end after [since]. A later "Test again" does not make the job take longer. */
fun firstEndAfter(log: List<LogEntry>, since: Long): Long? = log.firstOrNull { it.at >= since && (it.event is JobEvent.Done || it.event is JobEvent.Stopped) }?.at

/** "add-expense#2" reads as "add expense 2". */
fun plainId(id: String) = id.replace(Regex("[-_#]+"), " ").trim()

fun isDevanagari(text: String) = text.any { it in 'ऀ'..'ॿ' }

/** What a replay step means for the controller: near the end is now. */
fun replayStep(step: Int, total: Int): Int? = step.takeIf { it < total * 0.95f }
