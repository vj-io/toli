package dev.toli.core.job

import dev.toli.core.Hash
import dev.toli.core.NodeId

enum class JobPhase { CHECKS, PLAN, BUILD, PROVE, FIX, DONE, STOPPED }

/** Model work for the current request. Log events carry no token counts, so tokens read back from a log are an estimate. */
data class Spent(val calls: Int = 0, val tokens: Int = 0) {
    fun add(calls: Int, tokens: Int) = Spent(this.calls + calls, this.tokens + tokens)
}

/** Rough token count of a text: four characters each. */
fun tokensIn(text: String): Int = (text.length + 3) / 4

data class Race(
    val round: Int,
    val from: Hash,
    val lanes: List<Lane>,
    val built: Map<Int, JobEvent.Built> = emptyMap(),
    val proofs: Map<Int, Proof> = emptyMap(),
    val kept: JobEvent.FixKept? = null,
)

/**
 * Everything known about a job, folded from its log and from nothing else.
 *
 * A second [JobEvent.Pinned] in the same log is a follow-up request. When it repeats the last request of a stopped job
 * it is a retry: checks and code stay, rounds and budget start again. When every check was taken out, a retry writes new ones.
 */
data class JobView(
    val id: String,
    val log: List<LogEntry> = emptyList(),
    val requests: List<JobEvent.Pinned> = emptyList(),
    val ui: List<UiId> = emptyList(),
    val checks: List<Check> = emptyList(),
    val disputed: Set<String> = emptySet(),
    val title: String = "",
    val plan: List<String> = emptyList(),
    val versions: Map<Hash, AppBundle> = emptyMap(),
    val current: Hash? = null,
    val checksReady: Boolean = false,
    val planned: Boolean = false,
    val built: Boolean = false,
    /** The one self-repair after a start-up error has been used. It shows in the log as a second build of round 0. */
    val repaired: Boolean = false,
    val races: List<Race> = emptyList(),
    val proofs: List<Proof> = emptyList(),
    /** Index of the first proof that belongs to the current request or retry. */
    val freshFrom: Int = 0,
    val done: Hash? = null,
    /** The version of the newest Done. It stays when a later change or test run fails, so that app can still be opened, shared and added to the home screen. */
    val proven: Hash? = null,
    val stopped: String? = null,
    val spent: Spent = Spent(),
    val theme: Theme = Theme(),
    /** The current version is a hand edit that the crew has not changed. A repeated request clears it. */
    val handmade: Boolean = false,
    /** The GitHub repo this job is linked to, "" when not linked. */
    val repo: String = "",
    /** GitHub's initial commit, counted as known. */
    val base: String = "",
    /** The phone that talks to GitHub for this job. */
    val githubPhone: NodeId? = null,
    /** History row number to the GitHub commit it is on. Stays after [JobEvent.Unlinked]. */
    val commits: Map<Int, String> = emptyMap(),
    val pageUrl: String = "",
    /** The house rules of the newest request. A request sent without rules clears them. */
    val rules: String = "",
    /** Checks the Lead's model has judged in this job, whatever it found. None is judged twice. */
    val reviewed: Set<String> = emptySet(),
) {
    val request: String get() = requests.lastOrNull()?.request.orEmpty()
    val lang: String get() = requests.lastOrNull()?.lang ?: "en"
    val over: Boolean get() = done != null || stopped != null
    /** The highest check number any check list in this job's log ever used, so that a number is never given twice. */
    val highestId: Int get() = log.maxOfOrNull { e ->
        when (val ev = e.event) { is JobEvent.ChecksReady -> ev.checks; is JobEvent.ChecksSet -> ev.checks; else -> emptyList() }
            .maxOfOrNull { it.id.removePrefix("c").toIntOrNull() ?: 0 } ?: 0
    } ?: 0
    /** New checks may be set on any ended job that has code, also when it never had checks ready. */
    val checksChangeable: Boolean get() = over && built
    /** A finished app with code, which a person may change by hand: its code, or its checks. */
    val changeable: Boolean get() = over && built && checksReady
    val live: List<Check> get() = checks.filter { it.id !in disputed }
    val race: Race? get() = races.lastOrNull()?.takeIf { it.kept == null }
    val bundle: AppBundle? get() = current?.let { versions[it] }
    val startedAt: Long get() = log.firstOrNull()?.at ?: 0
    val endedAt: Long? get() = log.lastOrNull { it.event is JobEvent.Done || it.event is JobEvent.Stopped }?.at?.takeIf { over }

    val phase: JobPhase get() = when {
        done != null -> JobPhase.DONE
        stopped != null -> JobPhase.STOPPED
        !checksReady -> JobPhase.CHECKS
        !built -> if (planned) JobPhase.BUILD else JobPhase.PLAN
        races.isNotEmpty() || current?.let { proofOf(it) } != null -> JobPhase.FIX
        else -> JobPhase.PROVE
    }

    /** The newest verdict on [version] that tested exactly the live checks. */
    fun proofOf(version: Hash): Proof? {
        val ids = live.mapTo(HashSet()) { it.id }
        return proofs.drop(freshFrom).lastOrNull { p -> p.version == version && p.results.mapTo(HashSet()) { it.checkId } == ids }
    }

    /** True when the log proves [version]: the newest proof of that exact version that covers every live check has passed. */
    fun isProven(version: Hash): Boolean {
        val ids = live.map { it.id }
        return checksReady && built && version == current && ids.isNotEmpty() &&
            proofs.drop(freshFrom).lastOrNull { p -> p.version == version && p.results.mapTo(HashSet()) { it.checkId }.containsAll(ids) }?.pass == true
    }

    operator fun plus(e: LogEntry): JobView {
        val v = copy(log = log + e)
        return when (val ev = e.event) {
            is JobEvent.Pinned -> {
                val again = v.copy(races = emptyList(), repaired = false, handmade = false, freshFrom = proofs.size, done = null, stopped = null, spent = Spent(), rules = ev.rules)
                if (stopped != null && ev.hash == requests.last().hash) again.copy(checksReady = checksReady && live.isNotEmpty())
                else again.copy(requests = requests + ev, checksReady = false, planned = false, built = false)
            }
            is JobEvent.ChecksReady -> v.copy(
                ui = ev.ui, checks = ev.checks, checksReady = true,
                spent = spent.add(2, ev.checks.sumOf { c -> tokensIn(c.toString()) }),
            )
            is JobEvent.Planned -> v.copy(title = ev.title, plan = ev.steps, planned = true)
            is JobEvent.Built -> {
                val w = v.copy(versions = versions + (ev.version to ev.bundle), spent = spent.add(1, ev.bundle.files.values.sumOf(::tokensIn)))
                if (ev.round == 0) w.copy(current = ev.version, built = true, repaired = built)
                else w.withRace { it.copy(built = it.built + (ev.lane to ev)) }
            }
            is JobEvent.Proved -> {
                val caught = ev.proof.results.filterNot { it.pass }.mapTo(HashSet()) { it.checkId }
                v.copy(
                    proofs = proofs + ev.proof,
                    checks = checks.map { if (it.id in caught) it.copy(source = "regression") else it },
                    // A finished app that fails a later test run is no longer proven. Nothing is fixed until the user asks.
                    done = done.takeIf { ev.proof.pass },
                    stopped = if (done != null && !ev.proof.pass) "It passed before, but the newest test run did not." else stopped,
                ).withRace { r -> r.copy(proofs = r.proofs + r.built.filterValues { it.version == ev.proof.version }.mapValues { ev.proof }) }
            }
            is JobEvent.RaceStarted -> v.copy(races = races + Race(ev.round, ev.from, ev.lanes))
            is JobEvent.FixKept -> v.withRace { it.copy(kept = ev) }.copy(current = ev.version)
            // An open race loses its reason: what is left of the checks may pass as it is.
            is JobEvent.Disputed -> v.copy(disputed = disputed + ev.checkId, stopped = null, races = races.filter { it.kept != null })
            is JobEvent.LeadChanged -> v
            is JobEvent.Done -> v.copy(done = ev.version, proven = ev.version, stopped = null)
            is JobEvent.Stopped -> v.copy(stopped = ev.why)
            is JobEvent.Styled -> v.copy(theme = ev.theme.safe())
            // A new link starts from what that repository holds; the commits and the page of an earlier one are not its own.
            is JobEvent.Linked -> v.copy(repo = ev.repo, base = ev.base, githubPhone = ev.by, commits = emptyMap(), pageUrl = "")
            // The commits and the page stay known: they are on GitHub whether or not this job is still linked.
            is JobEvent.Unlinked -> v.copy(repo = "", githubPhone = null)
            is JobEvent.Pushed -> v.copy(commits = commits + (ev.n to ev.commit))
            is JobEvent.Published -> v.copy(pageUrl = ev.url)
            // The edit is the new current version, tested from scratch. No start-up repair of a hand edit.
            is JobEvent.Edited -> v.copy(
                versions = versions + (ev.version to ev.bundle), current = ev.version, built = true, handmade = true, repaired = true,
                races = emptyList(), freshFrom = proofs.size, done = null, stopped = null, spent = Spent(),
            )
            // Old proofs never prove the new checks; the crew tests the same code again and fixes it where it fails. No start-up repair of unchanged code.
            is JobEvent.ChecksSet -> v.copy(
                ui = ev.ui, checks = ev.checks, checksReady = true, disputed = emptySet(), handmade = false, repaired = true,
                races = emptyList(), freshFrom = proofs.size, done = null, stopped = null, spent = Spent(),
            )
            // A wrong check keeps its id, so old proofs would still seem to cover it: they no longer count, and the fix rounds start again. The budget does not.
            is JobEvent.CheckReviewed -> if (!ev.checkWrong) v.copy(reviewed = reviewed + ev.old.id) else v.copy(
                reviewed = reviewed + ev.old.id, ui = ui + ev.ui,
                checks = if (ev.new == null) checks else checks.map { if (it.id == ev.old.id) ev.new else it },
                disputed = if (ev.new == null) disputed + ev.old.id else disputed,
                races = emptyList(), freshFrom = proofs.size, repaired = true,
            )
        }
    }

    private fun withRace(change: (Race) -> Race) = if (race == null) this else copy(races = races.dropLast(1) + change(races.last()))
}
