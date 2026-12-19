package dev.toli.core.job

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.agent.Prompts
import dev.toli.core.crew.Crew
import dev.toli.core.crew.Role
import dev.toli.core.crew.ownChecks
import dev.toli.core.crew.tired

/** Most model work one request may cause. */
data class Limits(val calls: Int = 40, val outputTokens: Int = 200_000)

/** What the Lead does next. */
sealed interface Next {
    data class WriteChecks(val by: NodeId) : Next
    data object Build : Next
    /** [smokeOn] loads the app first and may trigger the one self-repair. Null when that chance is used or no longer useful. */
    data class Prove(val version: Hash, val by: NodeId, val smokeOn: NodeId?) : Next
    data class StartRace(val round: Int, val from: Hash, val lanes: List<Lane>) : Next
    data class RunRace(val race: Race) : Next
    data class Keep(val kept: JobEvent.FixKept) : Next
    data class Finish(val version: Hash) : Next
    data class Stop(val why: String) : Next
    /** Before the crew stops: the Lead's own model judges each of these checks, which every fix failed the same way, with what the phone measured. */
    data class Review(val checks: List<Pair<Check, CheckResult>>) : Next
    /** Nothing can happen until something changes, for example a phone with a model joins. */
    data class Wait(val why: String) : Next
    data object Nothing : Next
}

const val NO_MODEL = "No phone here has a model. Add one, or bring a phone that has one."
const val NO_SCREEN = "Open Toli on the phone that tests, so that it can test the app."
const val EDIT_WHILE_RUNNING = "Wait until the crew has finished, then change the code."
const val EDIT_NOT_TAKEN = "The crew did not take your change, because the app moved on or could not be reached. Open the code again and save it once more."
const val CHECKS_WHILE_RUNNING = "Wait until the crew has finished, then change the checks."
const val CHECKS_NOT_TAKEN = "The crew did not take your new checks, because the app moved on or could not be reached. Open the checks again and save them once more."
const val LAST_CHECK = "The app must keep at least one check, so the last one cannot be removed."
const val EDIT_FAILED = "Your change did not pass every check. Change it again, or tap Try again to let the crew fix it."
const val OUT_OF_BUDGET = "The limit for model use on one request was reached."
/** How the note of a start-up repair begins when the app had no error, only missing test ids. The trace reads it back. */
const val IDS_ADDED = "Added the names the checks look for."

/**
 * The Lead's next move. Pure: the same log, crew, spending and [prior] always give the same answer, on every phone.
 * [prior] is what the crew learned about fix strategies (see Learn.kt); null hands them out round robin, as before learning.
 */
fun nextStep(view: JobView, crew: Crew, limits: Limits = Limits(), spent: Spent = view.spent, prior: Map<String, Arm>? = null): Next {
    val broke = spent.calls >= limits.calls || spent.tokens >= limits.outputTokens
    fun thinking(node: NodeId, step: Next) = when {
        broke -> Next.Stop(OUT_OF_BUDGET)
        !crew.canThink(node) -> Next.Wait(NO_MODEL)
        else -> step
    }
    if (view.over || view.log.isEmpty()) return Next.Nothing
    if (!view.checksReady) {
        // A tired Prover would run its own model on the phone for a minute or more: the cloud Lead writes the checks instead. One that borrows still writes them.
        val by = crew.holder(Role.PROVER).let { p -> if (crew.phones[p]?.tired == true && ownChecks(crew.phones[p], crew.phones[crew.lead])) crew.lead else p }
        return thinking(by, Next.WriteChecks(by))
    }
    if (!view.built) return thinking(crew.lead, Next.Build)
    if (view.live.isEmpty()) return Next.Stop("Every check was removed, so nothing can prove this app.")

    if (view.handmade && view.races.isEmpty() && view.proofOf(view.current!!)?.pass == false) return Next.Stop(EDIT_FAILED) // The crew does not rewrite a hand edit unless asked.

    view.race?.let { race ->
        view.winner(race)?.let { return Next.Keep(it) }
        val canFix = !broke && lanes(crew, race.round).isNotEmpty()
        return when {
            race.lanes.any { it.lane !in race.proofs && (it.lane in race.built || canFix) } -> Next.RunRace(race)
            race.proofs.isNotEmpty() -> Next.Keep(view.bestOf(race, crew.lead))
            broke -> Next.Stop(OUT_OF_BUDGET)
            else -> Next.Wait(NO_MODEL)
        }
    }

    val version = view.current!!
    if (view.isProven(version)) return Next.Finish(version)
    // A review just added elements the app was never asked for: testing it again would only show they are missing, so a fix round builds them first.
    if (view.proofOf(version) == null && view.log.takeLastWhile { it.event is JobEvent.CheckReviewed }.any { (it.event as JobEvent.CheckReviewed).ui.isNotEmpty() } &&
        Prompts.missingIds(view.ui, view.live, view.versions.getValue(version)).isNotEmpty()
    ) lanes(crew, 1, prior, "${view.id}|1|$version").takeIf { it.isNotEmpty() && !broke }?.let { return Next.StartRace(1, version, it) }
    if (view.proofOf(version) == null) {
        if (crew.phones[crew.holder(Role.PROVER)]?.foreground == false) return Next.Wait(NO_SCREEN)
        val smoke = !view.repaired && view.races.isEmpty() && !broke && crew.phones[crew.lead]?.brain != null
        return Next.Prove(version, crew.holder(Role.PROVER), crew.holder(Role.STAGE).takeIf { smoke })
    }
    val same = view.stuckChecks(view.races)
    val worn = view.races.size >= MAX_ROUNDS
    // At the last round, a round that tested nothing does not hide what the others measured (round 2 of the tuition register, 19 December).
    val doubtful = same.ifEmpty { if (worn) view.stuckChecks(view.races.filter { it.proofs.isNotEmpty() }).ifEmpty { view.failedInEveryRound() } else emptyList() }.filter { it.first.id !in view.reviewed }
    if (doubtful.isNotEmpty() && !broke && crew.phones[crew.lead]?.brain != null) return Next.Review(doubtful)
    same.firstOrNull()?.let { (check, result) -> return Next.Stop(stuck(check, result)) }
    if (worn) return Next.Stop("$MAX_ROUNDS rounds of fixes did not pass every check.")
    val lanes = lanes(crew, view.races.size + 1, prior, "${view.id}|${view.races.size + 1}|$version")
    return when {
        broke -> Next.Stop(OUT_OF_BUDGET)
        lanes.isEmpty() -> Next.Wait(NO_MODEL)
        else -> Next.StartRace(view.races.size + 1, version, lanes)
    }
}

/**
 * The live checks that every tested fix of the last two rounds of [of], and the version kept, failed with the same expected and measured values:
 * fixing the app once more would not change them. None while a value changes or a round tested nothing. Values nobody knows are not the same.
 */
fun JobView.stuckChecks(of: List<Race>): List<Pair<Check, CheckResult>> {
    val rounds = of.takeLast(2)
    if (rounds.size < 2 || rounds.any { it.proofs.isEmpty() }) return emptyList()
    val proofs = rounds.flatMap { it.proofs.values } + listOfNotNull(current?.let(::proofOf)) // fixes that broke what the kept version does name nothing
    return live.mapNotNull { check ->
        val seen = proofs.map { p -> p.results.firstOrNull { it.checkId == check.id } }
        val first = seen[0]?.takeIf { !it.pass && it.expected != null && it.got != null }
        if (first != null && seen.all { it != null && !it.pass && it.expected == first.expected && it.got == first.got }) check to first else null
    }
}

/**
 * The live checks that the kept version fails with known expected and measured values, that fixes in at least two rounds failed the same way,
 * and that no round's fixes all passed. A fix that broke the app differently does not hide them (round 2 of the second tuition register, 19 December).
 */
fun JobView.failedInEveryRound(): List<Pair<Check, CheckResult>> {
    val tested = races.filter { it.proofs.isNotEmpty() }
    val now = current?.let(::proofOf) ?: return emptyList()
    fun CheckResult?.same(r: CheckResult) = this != null && !pass && expected == r.expected && got == r.got
    return live.mapNotNull { check ->
        val r = now.results.firstOrNull { it.checkId == check.id }?.takeIf { !it.pass && it.expected != null && it.got != null } ?: return@mapNotNull null
        fun Proof.result() = results.firstOrNull { it.checkId == check.id }
        val rounds = tested.count { race -> race.proofs.values.any { it.result().same(r) } }
        if (rounds >= 2 && tested.none { race -> race.proofs.values.all { it.result()?.pass == true } }) check to r else null
    }
}

private fun stuck(check: Check, r: CheckResult) =
    "Every fix in two rounds failed the check “${check.title.take(100)}” the same way. Expected: ${r.expected.orEmpty().take(120)}. Measured: ${r.got.orEmpty().take(120)}. If the check is wrong, change it on the Checks screen. If not, tap Try again."

/**
 * One lane per phone that can think, each with its own strategy. A phone alone gets two, run one after the other.
 * With [prior], strategies come from a Thompson draw seeded by [seed] and the counts, so every phone with the same counts gets the
 * same lanes; the RaceStarted line then records them, and a takeover reads them from the log instead of drawing again.
 */
fun lanes(crew: Crew, round: Int, prior: Map<String, Arm>? = null, seed: String = ""): List<Lane> {
    val able = crew.phones.values.filter { crew.canThink(it.node) && (it.node != crew.lead || it.brain != null) }
    val nodes = able.filterNot { it.tired }.ifEmpty { able }.map { it.node }.sortedWith(compareBy({ it != crew.lead }, { it })).take(MAX_LANES)
    val all = Prompts.STRATEGIES
    val order = if (prior == null) List(all.size) { all[(it + round - 1) % all.size] } else thompson(all, prior, seedOf(seed, prior))
    return (if (nodes.size == 1) nodes + nodes else nodes).mapIndexed { i, node -> Lane(i, node, order[i % order.size]) }
}

/** The passing candidate with the smallest change, or null while none passes. */
fun JobView.winner(race: Race): JobEvent.FixKept? = race.lanes
    .filter { lane -> race.proofs[lane.lane]?.let { p -> p.pass && p.results.map { it.checkId }.containsAll(live.map { it.id }) } == true }
    .minWithOrNull(compareBy({ changeSize(versions.getValue(race.from), race.built.getValue(it.lane).bundle) }, { it.lane }))
    ?.let { JobEvent.FixKept(race.round, race.built.getValue(it.lane).version, it.lane, it.node) }

/** The version to go on from when no candidate passed. Lane -1 means every candidate was worse than what we had. */
fun JobView.bestOf(race: Race, lead: NodeId): JobEvent.FixKept {
    val ids = live.mapTo(HashSet()) { it.id }
    fun score(p: Proof?) = if (p == null) -1 else p.results.count { it.pass && it.checkId in ids } * 1_000 - p.consoleErrors.size.coerceAtMost(999)
    val best = race.lanes.filter { it.lane in race.proofs }.maxWithOrNull(
        compareBy({ score(race.proofs[it.lane]) }, { -changeSize(versions.getValue(race.from), race.built.getValue(it.lane).bundle) }, { -it.lane }),
    )
    return if (best == null || score(race.proofs[best.lane]) < score(proofOf(race.from))) JobEvent.FixKept(race.round, race.from, -1, lead)
    else JobEvent.FixKept(race.round, race.built.getValue(best.lane).version, best.lane, best.node)
}

/** Characters on lines that only one of the two versions has. */
fun changeSize(a: AppBundle, b: AppBundle): Int = (a.files.keys + b.files.keys).sumOf { name ->
    val left = a.files[name].orEmpty().lines().groupingBy { it }.eachCount()
    val right = b.files[name].orEmpty().lines().groupingBy { it }.eachCount()
    (left.keys + right.keys).sumOf { line -> kotlin.math.abs((left[line] ?: 0) - (right[line] ?: 0)) * (line.length + 1) }
}
