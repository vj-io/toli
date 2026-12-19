package dev.toli.core.job

import dev.toli.core.Hash
import dev.toli.core.ToliJson
import dev.toli.core.agent.expects
import dev.toli.core.sha256

const val MAX_ROUNDS = 3
const val MAX_LANES = 3
const val MAX_TERM = 1_000_000_000
const val MAX_REQUEST = 4_000
const val MAX_RULES = 400
const val MAX_BUNDLE_BYTES = 200_000
const val MAX_CHECKS = 40
const val MAX_UI = 100
/** Most elements one check review may add. */
const val MAX_ADDED_UI = 5
private val uiId = Regex("[a-z0-9]+(-[a-z0-9]+)*")
private val uiKinds = setOf("input", "number", "date", "select", "checkbox", "button", "text", "row")

/** True when [added] may join [ui]: few, each id new and in the form the checks prompt asks for, with a kind and a purpose. */
fun addable(added: List<UiId>, ui: List<UiId>): Boolean = added.size <= MAX_ADDED_UI && added.distinctBy { it.id }.size == added.size &&
    added.all { a -> a.id.length <= 60 && uiId.matches(a.id) && ui.none { it.id == a.id } && a.kind in uiKinds && a.purpose.isNotBlank() && a.purpose.length <= 300 }
private const val MAX_FILES = 20
private const val MAX_EVENT_CHARS = 128_000
private val jobId = Regex("[A-Za-z0-9_-]{1,64}")
private val fileName = Regex("[a-z0-9._-]+")
private val repoName = Regex("[A-Za-z0-9-]+/[A-Za-z0-9._-]{1,100}")
private val commitId = Regex("[0-9a-f]{40}")
private const val MAX_URL = 300

/** An https address with a host, and no whitespace or control character anywhere. */
private fun pageUrl(url: String): Boolean =
    url.none { it.isWhitespace() || it.isISOControl() } && runCatching { java.net.URI(url) }.getOrNull()?.let { it.scheme == "https" && !it.host.isNullOrEmpty() } == true

/** What the first entry of a log points back to. Binds the chain to its job. */
fun genesis(job: String): Hash = sha256(job)

/** Null when the bundle may be stored and run. */
fun AppBundle.problem(): String? = when {
    "index.html" !in files -> "index.html is missing"
    files.size > MAX_FILES -> "more than $MAX_FILES files"
    files.keys.any { !fileName.matches(it) || it.length > 64 || it.startsWith(".") } -> "a file name is not allowed"
    files.values.sumOf { it.encodeToByteArray().size } > MAX_BUNDLE_BYTES -> "the app is larger than ${MAX_BUNDLE_BYTES / 1000} KB"
    else -> null
}

/** Null when [bundle] may be sent as an edit: at most 200 KB, and it has `index.html`. */
fun editProblem(bundle: AppBundle): String? = bundle.problem()

/**
 * The only gate into a job log. Entries written here and entries received from other phones both pass it.
 * Null means [e] may follow; otherwise the reason it may not.
 */
fun JobView.refuses(e: LogEntry): String? {
    val last = log.lastOrNull()
    return when {
        e.job != id || !jobId.matches(id) -> "wrong job"
        e.seq != log.size -> "entry ${e.seq} cannot follow ${log.size - 1}"
        e.prev != (last?.hash ?: genesis(id)) -> "the chain is broken"
        e.term !in (last?.term ?: 0)..MAX_TERM -> "the term is old"
        last != null && e.term == last.term && e.node != last.node -> "two Leads in one term"
        last == null && e.event !is JobEvent.Pinned -> "a job starts with its request"
        else -> refuses(e.event, e.node)
    }
}

private fun JobView.refuses(ev: JobEvent, author: String): String? {
    fun unless(ok: Boolean, why: String) = if (ok) null else why
    if (ev !is JobEvent.Built && ev !is JobEvent.Edited && ToliJson.encodeToString(JobEvent.serializer(), ev).length > MAX_EVENT_CHARS) return "the entry is too large"
    val afterTheEnd = when (ev) {
        is JobEvent.Pinned -> true
        is JobEvent.Disputed -> done == null || live.size > 1 // A finished app keeps one check at least; it is tested again.
        is JobEvent.Done -> done == null
        is JobEvent.Styled -> true
        is JobEvent.Linked, is JobEvent.Unlinked, is JobEvent.Pushed, is JobEvent.Published -> true // GitHub facts touch no work.
        is JobEvent.Edited -> true // Refused below unless the job has ended.
        is JobEvent.ChecksSet -> true // Refused below unless the job has ended.
        is JobEvent.Proved -> ev.proof.version == current && ev.proof.results.map { it.checkId }.toSet() == live.map { it.id }.toSet() // tested again
        else -> false
    }
    if (over && !afterTheEnd) return "the job has ended"
    return when (ev) {
        is JobEvent.Pinned -> unless(
            ev.request.isNotBlank() && ev.request.length <= MAX_REQUEST && ev.lang.length <= 35 && ev.hash == sha256(ev.request),
            "the request does not match its hash",
        ) ?: unless(ev.rules.length <= MAX_RULES, "the house rules are too long")
        is JobEvent.ChecksReady -> unless(
            !checksReady && ev.checks.isNotEmpty() && ev.checks.size <= MAX_CHECKS && ev.ui.size <= MAX_UI &&
                ev.checks.distinctBy { it.id }.size == ev.checks.size && ev.checks.all { it.steps.size in 1..40 },
            "the checks are not usable",
        )
        is JobEvent.Planned -> unless(checksReady && !built, "a plan comes after the checks and before the code")
        is JobEvent.Built -> when {
            !checksReady -> "code before checks"
            ev.version != ev.bundle.hash -> "the version does not match the files"
            ev.note.length > 2_000 || ev.model.length > 200 -> "the entry is too large"
            ev.round == 0 -> unless(races.isEmpty() && !repaired, "round 0 is finished")
            else -> race.let { r -> unless(r != null && r.round == ev.round && r.lanes.any { it.lane == ev.lane } && ev.lane !in r.built, "no such lane") }
        } ?: ev.bundle.problem()
        is JobEvent.Proved -> unless(ev.proof.version in versions && ev.proof.results.isNotEmpty(), "a proof of an unknown version")
        is JobEvent.RaceStarted -> unless(
            built && race == null && ev.round == races.size + 1 && ev.round <= MAX_ROUNDS && ev.from == current &&
                ev.lanes.size in 1..MAX_LANES && ev.lanes.distinctBy { it.lane }.size == ev.lanes.size,
            "no race can start here",
        )
        is JobEvent.FixKept -> race.let { r ->
            unless(r != null && r.round == ev.round && (ev.version == r.from || r.built[ev.lane]?.version == ev.version), "no such candidate")
        }
        is JobEvent.Disputed -> unless(live.any { it.id == ev.checkId }, "no such check")
        is JobEvent.LeadChanged -> unless(author == ev.to || author == ev.from, "only a Lead changes the Lead")
        is JobEvent.Done -> unless(isProven(ev.version), "no proof covers this version")
        is JobEvent.Edited -> when {
            !changeable -> "an edit needs a finished app"
            ev.version != ev.bundle.hash -> "the version does not match the files"
            ev.note.length > 2_000 -> "the entry is too large"
            ev.from.isNotEmpty() && !commitId.matches(ev.from) -> "the commit is not a commit id"
            else -> editProblem(ev.bundle)
        }
        is JobEvent.ChecksSet -> when {
            !checksChangeable -> "an edit needs a finished app"
            ev.note.length > 2_000 -> "the entry is too large"
            ev.checks.isEmpty() || ev.checks.size > MAX_CHECKS || ev.ui.size > MAX_UI || ev.checks.distinctBy { it.id }.size != ev.checks.size ||
                ev.checks.any { c -> c.steps.size !in 1..40 || c.steps.any { it.target()?.substringBefore('#') !in (ev.ui.map { u -> u.id } + null) } } -> "the checks are not usable"
            else -> null
        }
        is JobEvent.CheckReviewed -> when {
            ev.old.id in reviewed -> "this check was judged already"
            live.none { it == ev.old } -> "no such check"
            ev.reason.length > 500 || ev.model.length > 200 -> "the entry is too large"
            !ev.checkWrong -> unless(ev.new == null && ev.ui.isEmpty(), "only a wrong check is changed")
            ev.new == null -> unless(ev.ui.isEmpty(), "only a changed check adds elements") ?: unless(live.size > 1, LAST_CHECK)
            !addable(ev.ui, ui) -> "the elements are not usable"
            ev.new.id != ev.old.id || ev.new.steps.size !in 1..40 || ev.new.steps.none { it.expects } ||
                ev.new.steps.any { it.target()?.substringBefore('#') !in ((ui + ev.ui).map { u -> u.id } + null) } -> "the checks are not usable"
            else -> null
        }
        is JobEvent.Stopped, is JobEvent.Styled -> null
        is JobEvent.Linked -> when {
            repo.isNotEmpty() -> "the job is linked to GitHub already"
            !repoName.matches(ev.repo) || ev.repo.substringAfter('/').all { it == '.' } -> "not a GitHub repository name"
            ev.base.isNotEmpty() && !commitId.matches(ev.base) -> "the commit is not a commit id"
            else -> null
        }
        is JobEvent.Unlinked -> unless(repo.isNotEmpty(), "the job is not linked to GitHub")
        is JobEvent.Pushed -> when {
            repo.isEmpty() -> "the job is not linked to GitHub"
            !commitId.matches(ev.commit) -> "the commit is not a commit id"
            else -> unless(history().getOrNull(ev.n - 1)?.version == ev.version, "no such version")
        }
        is JobEvent.Published -> when {
            repo.isEmpty() -> "the job is not linked to GitHub"
            else -> unless(ev.url.length <= MAX_URL && pageUrl(ev.url), "the page address is not usable")
        }
    }
}

/** Adds [entries] in order, or returns the reason the first bad one is refused. */
fun JobView.extend(entries: List<LogEntry>): Result<JobView> {
    var v = this
    for (e in entries) {
        v.refuses(e)?.let { return Result.failure(IllegalArgumentException(it)) }
        v += e
    }
    return Result.success(v)
}

internal fun Step.target(): String? = when (this) {
    is Step.Tap -> target
    is Step.Type -> target
    is Step.Select -> target
    is Step.ExpectText -> target
    is Step.ExpectNumber -> target
    is Step.ExpectVisible -> target
    is Step.ExpectHidden -> target
    is Step.ExpectCount -> target
    is Step.Wait, Step.Reload -> null
}
