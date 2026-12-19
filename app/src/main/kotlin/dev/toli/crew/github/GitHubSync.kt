package dev.toli.crew.github

import dev.toli.core.Hash
import dev.toli.core.ToliJson
import dev.toli.core.crew.EngineState
import dev.toli.core.github.GitHubApi
import dev.toli.core.github.GitHubError
import dev.toli.core.github.Head
import dev.toli.core.github.Pull
import dev.toli.core.github.commitMessage
import dev.toli.core.github.pullAction
import dev.toli.core.github.repoFiles
import dev.toli.core.github.toPush
import dev.toli.core.job.AppBundle
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.MAX_REQUEST
import dev.toli.core.job.Proof
import dev.toli.core.job.VersionRow
import dev.toli.core.job.history
import dev.toli.core.sha256
import dev.toli.crew.ui.phoneName
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

private const val POLL_MS = 60_000L
private const val FIRST_BACKOFF_MS = 30_000L
private const val MAX_BACKOFF_MS = 600_000L
private const val ACK_STEP_MS = 100L
private const val ACK_STEPS = 100
private const val MAX_ANCESTORS = 100
/** The status of a laptop commit while the crew tests it. Read on GitHub, so English only. */
private const val PENDING = "Testing on the phones"
/** The status of a laptop commit whose test run ended without a proof: stopped by hand, or an error. Read on GitHub, so English only. */
private const val UNTESTED = "The phones did not finish testing it"
private const val TOO_MANY = "GitHub has more than 100 commits Toli has not seen. Push them as one, or link a new repository."
private const val GONE = "GitHub cannot find this repository. If it was deleted, unlink the app and link it again."
private const val REFUSED = "GitHub refused this token for the repository. It needs the Contents, Commit statuses, Issues, Pull requests and Pages permissions; sign in again with them."
private const val HEAD_TRIES = 3
private const val HEAD_RETRY_MS = 2_000L
private const val LINKED_WAIT_MS = 30_000L
private const val PAGE_STEP_MS = 10_000L
/** At 0, 10, ..., 180 s: GitHub gets three minutes to build a page. */
private const val PAGE_READS = 19

/** Who may turn an issue into a model request (Review Focus 5): the owner, a member of the owner's organisation, a collaborator. */
private val TRUSTED = setOf("OWNER", "MEMBER", "COLLABORATOR")
/** What Toli says on an issue. Read on GitHub, so English only. */
private const val STARTED = "Toli is working on this: the crew changes the app and tests it on the phones."
private const val REPLACED = "A newer request on the phones replaced this change before it passed its checks, so there is no pull request."
/** Why a job's issues are not answered, shown on the phone. Only the issues of the token or repository wait; commits go on. */
private const val ISSUES_REFUSED = "GitHub does not let this token read or answer the repository's issues. To have issues labelled toli answered, sign in again with the Issues and Pull requests permissions."
private const val ISSUE_GONE = "GitHub cannot find the issue Toli was answering: it was deleted or moved to another repository. Toli goes on with the next issue."
private const val GAVE_UP = "GitHub refused Toli's answer to an issue three times, so Toli gave up on that issue and goes on with the next one."
private const val CLOSED = "Toli did not make this change and will not work on this issue any more: the app was finished again on the phones without a new run of this request. There is no pull request. To ask again, open a new issue labelled toli."
private const val ISSUE_WAITS = "An issue's pull request waits: no version of the app from before its change is on GitHub yet."
private const val BRANCH_TAKEN = "A branch for an issue already exists on GitHub with other changes, so Toli opened no pull request for that issue and goes on with the next one."
/** A 422 GitHub gives an issue call this often ends the issue; it may pass by itself, a refusal to open a pull request with no changes never does. */
private const val ISSUE_TRIES = 3
private val WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

/**
 * An issue taken into a job, with the repository and first commit it came from. [at] is the job's log size when its request [text] was sent
 * and [request] its hash; [branch] and [pull] are kept as soon as GitHub made them, so a try after a failure goes on from there. [stop] is
 * the log index of the Stopped whose reason is on the issue, [tries] the 422s GitHub gave.
 */
@Serializable
private class Taken(
    val job: String, val link: String, val issue: Int, val at: Int, val request: Hash, val text: String,
    var branch: String = "", var pull: Int = 0, var done: Boolean = false, var stop: Int = -1, var tries: Int = 0,
)

/** The note for a refusal that will not pass by itself: a repository GitHub cannot find, or a token without a permission. */
private fun noteOf(e: Exception) = when {
    e is GitHubError.NotFound -> GONE
    e is GitHubError.Failed && e.status == 403 -> REFUSED
    else -> null
}

/** A repository name from an app's title: lowercase letters, digits, dots, underscores and single dashes, at most 100 characters. */
fun repoName(title: String): String =
    title.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").replace(Regex("-+"), "-").trim('-').take(100).trim('-').ifEmpty { "toli-app" }

/** Creates the app's private repository and returns its full name. A name already taken gets -2, then -3, up to -9. */
suspend fun makeRepo(api: GitHubApi, title: String): String {
    val name = repoName(title)
    for (i in 1..9) {
        try {
            return api.createRepo(if (i == 1) name else name.take(98).trimEnd('-') + "-$i")
        } catch (e: GitHubError.Invalid) {
            if (i < 9 && "already exists" in e.message.orEmpty()) continue else throw e
        }
    }
    error("not reached")
}

/**
 * Links a job to a new private repository named after the app. The repository made for a job is remembered until its Linked is in
 * the log, so a lost answer or a second tap links that one instead of making another.
 */
class Linker(
    private val state: StateFlow<EngineState>,
    private val link: (job: String, full: String, base: String) -> Unit,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private val made = HashMap<String, String>()
    private val busy = HashSet<String>()

    /** Returns when the Linked is in the log, or after [LINKED_WAIT_MS]. A linked job, or one being linked, is left alone. Throws GitHub's refusal. */
    suspend fun link(api: GitHubApi, job: String, title: String) {
        val view = state.value.jobs[job] ?: return
        if (view.repo.isNotEmpty() || !busy.add(job)) return
        try {
            // A repository the job was linked to once holds its old history, however late that Linked came: a new one is made.
            val full = made[job]?.takeIf { m -> view.log.none { (it.event as? JobEvent.Linked)?.repo == m } } ?: makeRepo(api, title).also { made[job] = it }
            link(job, full, firstCommit(api, full))
            repeat((LINKED_WAIT_MS / ACK_STEP_MS).toInt()) {
                if (state.value.jobs[job]?.repo == full) return
                wait(ACK_STEP_MS)
            }
        } finally {
            busy.remove(job)
        }
    }

    /** On sign-out and on a new sign-in: a repository made with another account is never linked. */
    fun forget() = made.clear()

    /** The first commit of a repository just made; an answer lost on the way is asked for again. */
    private suspend fun firstCommit(api: GitHubApi, full: String): String {
        for (i in 1..HEAD_TRIES) {
            try {
                return checkNotNull(api.head(full)).sha
            } catch (e: GitHubError) {
                if (i == HEAD_TRIES) throw e
            }
            wait(HEAD_RETRY_MS)
        }
        error("not reached")
    }
}

/** What a tap on Publish came to. The address itself reaches the screen as the job's Published entry. */
sealed interface Publish {
    data object Done : Publish
    /** GitHub would not turn Pages on. [words] are GitHub's own; the person can turn Pages on at github.com. */
    data class Refused(val words: String) : Publish
    /** GitHub did not finish building the page within three minutes; a later tap finds it. */
    data object NotBuilt : Publish
    /** The job is not one this phone may publish, it changed or was unlinked meanwhile, or the phone signed out: nothing more was sent. */
    data object Stopped : Publish
}

/**
 * A job this phone may publish: linked from this phone (Ruling G11: that phone talks to GitHub), not published yet, and its newest version
 * proved and on GitHub. Pages serves main's head, so that is what the page shows.
 */
fun publishable(view: JobView, self: String): Boolean =
    view.githubPhone == self && view.repo.isNotEmpty() && view.pageUrl.isEmpty() && view.history().lastOrNull()?.let { it.version == view.done && it.n in view.commits } == true

/**
 * Puts a job's app on GitHub Pages from its private repository. Toli never makes a repository public (Ruling G33): any refusal is
 * GitHub's answer. Before each call, and before the address is recorded, the job must still be [publishable] from this phone and linked
 * to the same repository, and the phone signed in with the same token; otherwise nothing more is sent.
 */
class Publisher(
    private val state: StateFlow<EngineState>,
    /** This phone's client; null once signed out. */
    private val client: () -> GitHubApi?,
    private val published: (job: String, url: String) -> Unit,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun publish(job: String): Publish {
        val api = client() ?: return Publish.Stopped
        val full = state.value.jobs[job]?.repo ?: return Publish.Stopped
        fun still() = client() === api && state.value.let { e -> e.jobs[job]?.takeIf { publishable(it, e.self) }?.repo == full }
        if (!still()) return Publish.Stopped
        try {
            api.enablePages(full)
        } catch (e: GitHubError.Conflict) {
            // Pages is on already: its page is read below.
        } catch (e: GitHubError) {
            // Only GitHub's own refusal; a lost connection, the request limit or a refused sign-in goes to the caller's notice.
            if (e is GitHubError.Invalid || e is GitHubError.NotFound || e is GitHubError.Failed && e.status in 400..499) return Publish.Refused(e.message.orEmpty())
            throw e
        }
        repeat(PAGE_READS) { i ->
            if (i > 0) wait(PAGE_STEP_MS)
            if (!still()) return Publish.Stopped // unlinked, changed or signed out: nothing more is sent
            val page = api.pages(full)
            if (page.status == "built") {
                if (!still()) return Publish.Stopped // it changed while GitHub answered
                published(job, page.url)
                return Publish.Done
            }
        }
        return Publish.NotBuilt
    }
}

/**
 * Mirrors every job this phone linked to GitHub: each history row becomes one commit on the one before it, and each row's newest proof
 * a commit status. It writes only on a head the log knows, and never twice for one row: a commit whose Pushed did not reach the log is
 * found again from GitHub's head ([pullAction]). It runs on a change of a linked job and every minute while Toli is in front.
 * A commit made on a laptop comes back as a hand edit once the job is over; a refused one gets a failure status saying why.
 * An open issue labelled toli by the owner or a collaborator becomes a change request on a finished job, answered with a pull request.
 */
class GitHubSync(
    private val state: StateFlow<EngineState>,
    private val pushed: (job: String, n: Int, version: Hash, commit: String) -> Unit,
    /** Sends a laptop commit to the crew as a hand edit made [from] that commit. */
    private val edit: (job: String, bundle: AppBundle, note: String, from: String) -> Unit,
    /** Sends an issue to the crew as a change request, the way a person's own change is sent. */
    private val change: (job: String, request: String) -> Unit,
    /** Null while this phone is signed out. */
    private val client: () -> GitHubApi?,
    private val foreground: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    /** The issues taken, as [save] last wrote them (GitHubStore on the phone), so a restart keeps them. */
    stored: String = "",
    private val save: (String) -> Unit = {},
) {
    private val _notes = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Why a linked job is not mirrored, in English, by job. */
    val notes: StateFlow<Map<String, String>> = _notes.asStateFlow()

    /** A head that gave no Record: not read again while it, whether the job is over, and its log stay the same. */
    // The log size too: an edit's row can be appended and proved within one pass, leaving [over] as it was, yet that row is what turns the head into a Record.
    private class Held(val sha: String, val over: Boolean, val log: Int)

    /** When a job that failed is tried again, and the back-off after that. */
    private class Retry(val at: Long, val next: Long)

    private val heads = HashMap<String, Head>()
    private val held = HashMap<String, Held>()
    private val retry = HashMap<String, Retry>()
    /** The repository and first commit each job's state above belongs to. */
    private val linkOf = HashMap<String, String>()
    /** Jobs whose statuses GitHub refused for good, with the note to keep showing; asked again only with a new token. */
    private val refused = HashMap<String, String>()
    private var token: GitHubApi? = null
    // ponytail: in memory, so a restart posts each status once more; GitHub keeps the newest of a context.
    private val posted = HashSet<Pair<String, Proof>>()
    /** Statuses without a proof that GitHub took, as "repository sha description": a laptop edit's pending or last one, a refused head. */
    private val told = HashSet<String>()
    /** The newest refused head of each job: the repository and first commit it was read from, the head, and the reason its failure status gives. */
    private val refusal = HashMap<String, Triple<String, String, String>>()
    /** Every issue taken, kept with [save]. */
    private val taken: MutableList<Taken> = runCatching { ToliJson.decodeFromString(ListSerializer(Taken.serializer()), stored) }.getOrNull().orEmpty().toMutableList()
    /** Issues taken by this start of the app: their request may still be on its way to the Lead. */
    private val sent = HashSet<Taken>()
    /** When each job's issues were last listed. */
    private val listed = HashMap<String, Long>()
    /** Why a job's issues are not answered; shown while no other note is. [ISSUES_REFUSED] stays until a new sign-in or link, the others until the issues are read again. */
    private val issueNote = HashMap<String, String>()

    /** Runs until GitHub refuses the token. A job that fails waits on its own, so it never holds up another. */
    suspend fun run() = coroutineScope {
        val wake = Channel<Unit>(Channel.CONFLATED)
        launch { state.map { e -> mine(e).map { it.id to it.log.size } }.distinctUntilChanged().collect { wake.send(Unit) } }
        launch { while (true) { wait(POLL_MS); if (foreground()) wake.send(Unit) } }
        try {
            while (true) {
                wake.receive()
                forgetStale()
                if (mine(state.value).isEmpty()) continue
                val api = client() ?: continue
                if (api !== token) { token = api; refused.clear(); issueNote.clear() } // a new sign-in may have the permission
                for (job in mine(state.value)) {
                    val last = retry[job.id]
                    if (last != null && clock() < last.at) continue
                    try {
                        val main = mirror(api, job.id)
                        statuses(api, job.id)
                        retry.remove(job.id)
                        if (main != null) issues(api, job.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: GitHubError.Unauthorized) {
                        throw e
                    } catch (e: Exception) {
                        noteOf(e)?.let { say(job.id, it) }
                        val backoff = last?.next ?: FIRST_BACKOFF_MS
                        // A reset time behind this phone's clock waits the first back-off, so a clock that is ahead cannot make it ask again at once.
                        val ms = if (e is GitHubError.RateLimited) maxOf(e.resetAt * 1000 - clock(), FIRST_BACKOFF_MS) else backoff
                        retry[job.id] = Retry(clock() + ms, if (e is GitHubError.RateLimited) backoff else minOf(backoff * 2, MAX_BACKOFF_MS))
                        launch { wait(ms); wake.send(Unit) }
                    }
                }
            }
        } catch (e: GitHubError.Unauthorized) {
            coroutineContext.cancelChildren()
        }
    }

    /** Drops what is known of a job that is no longer linked here, or is linked to a new repository, so it starts afresh. */
    private fun forgetStale() {
        val now = mine(state.value).associate { it.id to "${it.repo} ${it.base}" }
        val stale = (linkOf.keys + retry.keys + refused.keys + heads.keys + held.keys + _notes.value.keys).filter { linkOf[it] != now[it] }
        for (job in stale) { retry.remove(job); refused.remove(job); heads.remove(job); held.remove(job); refusal.remove(job); issueNote.remove(job) }
        _notes.update { it - stale.toSet() }
        linkOf.clear()
        linkOf.putAll(now)
    }

    /** Only a linked job has a GitHub phone. */
    private fun mine(e: EngineState) = e.jobs.values.filter { it.githubPhone == e.self }
    private fun known(view: JobView) = view.commits.values.toSet() + view.base
    private fun say(job: String, text: String?) = _notes.update { m -> (text ?: issueNote[job]).let { if (it == null) m - job else m + (job to it) } }
    private fun link(view: JobView) = "${view.repo} ${view.base}"
    /** Before a write: the job is still linked to this repository and base, and [api] is still this phone's client (not signed out, not signed in anew). */
    private fun current(api: GitHubApi, view: JobView) = client() === api && mine(state.value).any { it.id == view.id && link(it) == link(view) }
    private fun tell(job: String, note: String?) { if (note == null) issueNote.remove(job) else issueNote[job] = note; say(job, refused[job]) }

    /** Returns main's head once every row Toli sends is on it and in the log; null while something is still on its way. */
    private suspend fun mirror(api: GitHubApi, job: String): String? {
        var view = state.value.jobs[job] ?: return null
        val head = readHead(api, job, view.repo)
        if (head !in known(view)) {
            held[job]?.let { if (it.sha == head && it.over == view.over && it.log == view.log.size) return null }
            val pull = pull(api, view, head)
            // Unlinked, linked anew, or the job started or ended while GitHub answered: nothing of this head is taken.
            if (mine(state.value).none { it.id == job && it.repo == view.repo && it.base == view.base && it.over == view.over }) return null
            when (pull) {
                is Pull.Record -> if (!acked(job, pull.n, view.history().first { it.n == pull.n }.version, pull.commit)) return null
                // The crew tests it like any hand edit; a wish the Lead does not take is not sent again until the job changes.
                is Pull.Edit -> { say(job, refused[job]); edit(job, pull.bundle, pull.note, pull.from); held[job] = Held(head, view.over, view.log.size); return null }
                is Pull.Refuse -> { say(job, pull.reason); refusal[job] = Triple("${view.repo} ${view.base}", head, pull.reason); held[job] = Held(head, view.over, view.log.size); return null }
                Pull.Nothing -> { held[job] = Held(head, view.over, view.log.size); return null } // the job runs; looked at again when it is over
            }
            view = state.value.jobs[job] ?: return null // with the Pushed just recorded, so that row is not sent again
        }
        say(job, refused[job])
        var parent = head
        for (row in toPush(view, skip(view))) {
            if (!current(api, view)) return null // unlinked or signed out while GitHub answered
            val phone = phone(view, row)
            val sha = try { api.write(view.repo, "main", parent, repoFiles(view, row, phone), commitMessage(row, phone)) } catch (e: GitHubError.Moved) { return null } // the next pass reads the head again
            if (!acked(job, row.n, row.version, sha)) return null
            parent = sha
        }
        return parent
    }

    /** The head of main. A 304 answer (the ETag still matches) means it is the one read last, so the cache needs no clearing. */
    private suspend fun readHead(api: GitHubApi, job: String, full: String): String {
        val last = heads[job]
        val now = api.head(full, "main", last?.etag) ?: return checkNotNull(last).sha
        heads[job] = now
        return now.sha
    }

    /** What a head the log does not know means ([pullAction]). A history too long to search (Ruling G22) and files Toli cannot import (G14) are refused too. */
    private suspend fun pull(api: GitHubApi, view: JobView, head: String): Pull {
        val info = api.commit(view.repo, head)
        val ancestors = api.ancestors(view.repo, head, MAX_ANCESTORS)
        if (ancestors.size >= MAX_ANCESTORS && ancestors.none { it in known(view) }) return Pull.Refuse(TOO_MANY)
        val files = try { api.files(view.repo, info.tree) } catch (e: GitHubError.Unsupported) { return Pull.Refuse(e.reason) }
        return pullAction(view, info, ancestors, files, skip(view))
    }

    /** Sends the wish and waits a little for the Lead to append it. A lost one is found again from GitHub's head on a later pass. */
    private suspend fun acked(job: String, n: Int, version: Hash, commit: String): Boolean {
        pushed(job, n, version, commit)
        repeat(ACK_STEPS) {
            if (state.value.jobs[job]?.commits?.get(n) == commit) return true
            wait(ACK_STEP_MS)
        }
        return false
    }

    /**
     * The name of the phone that made the row, for the commit's Toli-Phone line: its name in the crew, else the device of its proof (here
     * first, then in any job), named as the evidence card names it. The id only when no name is known: a phone that left the crew and proved nothing.
     */
    private fun phone(view: JobView, row: VersionRow): String {
        state.value.phones.firstOrNull { it.node == row.by }?.let { return it.name }
        val proof = view.proofs.firstOrNull { it.by == row.by } ?: state.value.jobs.values.firstNotNullOfOrNull { v -> v.proofs.firstOrNull { it.by == row.by } }
        return proof?.let { phoneName(it.device) } ?: state.value.members.firstOrNull { it.node == row.by }?.name ?: row.by
    }

    /**
     * The newest proof of each row on GitHub, once, as the commit's status; a laptop edit gets `pending` until its proof comes, or an
     * error if its run ends without one, and a refused head one failure. A status never holds up the commits: one GitHub refuses for
     * good is not asked again, and one lost on the way is tried on the next pass.
     */
    private suspend fun statuses(api: GitHubApi, job: String) {
        if (job in refused) return
        val view = mine(state.value).firstOrNull { it.id == job } ?: return
        suspend fun post(sha: String, kind: String, text: String): Boolean = if (!current(api, view)) false else try {
            api.status(view.repo, sha, kind, text)
            true
        } catch (e: GitHubError) {
            noteOf(e)?.let { refused[job] = it; say(job, it) }
            false // a refused token or a lost answer shows on the next call, which the mirror makes too
        }
        /** A status without a proof, once in each repository; false when it did not reach GitHub. */
        suspend fun once(sha: String, kind: String, text: String): Boolean {
            val key = "${view.repo} $sha $text"
            if (key in told) return true
            if (!post(sha, kind, text)) return false
            told += key
            return true
        }
        // Only to the link it was read from: a relink while GitHub answered skips the re-check in the mirror.
        refusal[job]?.let { (link, sha, why) -> if (link == "${view.repo} ${view.base}" && !once(sha, "failure", why)) return }
        // A laptop edit is on its commit before its Pushed lands, if it came after the newest link: an older one's commit is in another repository (G20).
        val linked = view.log.indexOfLast { it.event is JobEvent.Linked }
        val older = view.copy(log = view.log.subList(0, linked + 1)).history().size
        for (row in view.history()) {
            val commit = view.commits[row.n] ?: row.from.takeIf { it.isNotEmpty() && row.n > older } ?: continue
            // A laptop row counts only what came after its Edited, so it is pending until the crew tests it: an older proof of that version may hold other checks.
            val after = if (row.from.isEmpty()) emptyList() else view.log.drop(view.log.indexOfFirst { (it.event as? JobEvent.Edited)?.from == row.from })
            val proofs = if (row.from.isEmpty()) view.proofs else after.mapNotNull { (it.event as? JobEvent.Proved)?.proof }
            val proof = proofs.lastOrNull { it.version == row.version }
            if (proof == null) {
                // Its run has ended at a Stopped, or at a Done of a newer request's code; then it is never pending again.
                val ended = after.any { it.event is JobEvent.Done || it.event is JobEvent.Stopped }
                if (row.from == commit && !(if (ended) once(commit, "error", UNTESTED) else once(commit, "pending", PENDING))) return
                continue
            }
            if (commit to proof in posted) continue
            if (!post(commit, if (proof.pass) "success" else "failure", proved(proof))) return
            posted += commit to proof
        }
    }

    private fun proved(proof: Proof) = "${proof.results.count { it.pass }} of ${proof.results.size} checks proved on ${proof.device}"

    private fun keep() = save(ToliJson.encodeToString(ListSerializer(Taken.serializer()), taken))
    private fun rows(view: JobView, upTo: Int) = view.copy(log = view.log.subList(0, upTo)).history().size

    /**
     * Where an issue's request is in the log, and where its run ended: at a Done, a Stopped or another request; null while it runs.
     * The same request sent again by a later start of the app is the same run, and so is a Try again after a Stopped, unless a Done or
     * another request came first. Null while the request is not in the log.
     */
    private fun runOf(view: JobView, t: Taken): Pair<Int, Int?>? {
        val log = view.log
        val pin = (t.at until log.size).firstOrNull { (log[it].event as? JobEvent.Pinned)?.hash == t.request } ?: return null
        var i = pin + 1
        while (i < log.size) {
            when (val e = log[i].event) {
                is JobEvent.Done -> return pin to i
                is JobEvent.Pinned -> if (e.hash != t.request) return pin to i
                is JobEvent.Stopped -> {
                    val next = (i + 1 until log.size).firstOrNull { log[it].event.let { n -> n is JobEvent.Done || n is JobEvent.Pinned } }
                    if (next == null || (log[next].event as? JobEvent.Pinned)?.hash != t.request) return pin to i
                    i = next
                }
                else -> {}
            }
            i++
        }
        return pin to null
    }

    /** The rows made for this job's issues in its current repository, from each request to the end of its run (or on, while it runs). They reach main only through the pull request. */
    private fun skip(view: JobView): Set<Int> = taken.filter { it.job == view.id && it.link == link(view) }.flatMapTo(HashSet()) { t ->
        val (pin, end) = runOf(view, t) ?: return@flatMapTo emptyList()
        (rows(view, pin) + 1)..rows(view, end?.plus(1) ?: view.log.size)
    }

    /**
     * The issues of a job fail on their own: a token without their permissions shows its note and holds up no commit; GitHub not finding
     * the issue, or refusing an answer [ISSUE_TRIES] times, ends it with a note. Anything else waits the job's back-off.
     */
    private suspend fun issues(api: GitHubApi, job: String) {
        if (issueNote[job] == ISSUES_REFUSED) return // asked again after a new sign-in or link
        try {
            answer(api, job)
        } catch (e: GitHubError) {
            if (e is GitHubError.Failed && e.status == 403) return tell(job, ISSUES_REFUSED)
            val view = mine(state.value).firstOrNull { it.id == job } ?: throw e
            val t = taken.firstOrNull { it.job == job && it.link == link(view) && !it.done } ?: throw e
            when {
                lost(e) -> end(t, ISSUE_GONE)
                e is GitHubError.Invalid && ++t.tries >= ISSUE_TRIES -> end(t, GAVE_UP)
                else -> { keep(); throw e }
            }
        }
    }

    /** GitHub cannot find the issue: deleted (404, 410), or moved to another repository (301). */
    private fun lost(e: GitHubError) = e is GitHubError.NotFound || e is GitHubError.Failed && e.status in setOf(301, 410)

    private fun end(t: Taken, note: String?) {
        t.done = true
        keep()
        if (note != null) tell(t.job, note)
    }

    /**
     * Takes an open issue labelled toli, opened by the owner, a member or a collaborator, into a finished job as a change request, one at a
     * time, and answers it: a pull request of the version its run ended with, on the commit its run started from (Ruling G38), or a
     * comment saying why there is none. Unlinked or linked anew while GitHub answers: nothing more is sent.
     */
    private suspend fun answer(api: GitHubApi, job: String) {
        val view = mine(state.value).firstOrNull { it.id == job } ?: return
        val link = link(view)
        fun gone() = !current(api, view)
        val t = taken.firstOrNull { it.job == job && it.link == link && !it.done } ?: return take(api, view, link, ::gone)
        val (pin, end) = runOf(view, t) ?: run {
            // Lost with an earlier start of the app, or not yet in this phone's copy of the log: sent again once by each start, never taken again.
            if (t !in sent && view.done != null) { sent += t; change(job, t.text) }
            return
        }
        val last = end?.let { view.log[it] } ?: return // the crew is working on it
        val done = last.event as? JobEvent.Done
        if (done == null) {
            val why = (last.event as? JobEvent.Stopped)?.why
            if (why == null) {
                api.comment(view.repo, t.issue, REPLACED)
                return end(t, null)
            }
            if (t.stop != end) {
                api.comment(view.repo, t.issue, "The crew stopped before the change passed its checks, so there is no pull request. Why: $why")
                t.stop = end
                keep()
            }
            // A Try again of this request goes on with the issue (runOf); once the job is finished again it is over.
            if (view.log.drop(end + 1).any { it.event is JobEvent.Done }) {
                api.comment(view.repo, t.issue, CLOSED) // once: the issue is done after it, and `done` is kept
                end(t, null)
            }
            return
        }
        val name = "toli/issue-${t.issue}"
        if (t.branch.isEmpty()) {
            val row = view.history().last { it.version == done.version }
            val phone = phone(view, row)
            val files = repoFiles(view, row, phone)
            // A start row that is only on another issue's branch, or on none, walks back to the newest earlier row on GitHub (Ruling G40).
            val parent = (rows(view, pin) downTo 1).firstNotNullOfOrNull { view.commits[it] } ?: return tell(job, ISSUE_WAITS)
            if (issueNote[job] == ISSUE_WAITS) tell(job, null)
            val made = try { api.head(view.repo, name)?.sha } catch (e: GitHubError.NotFound) { null }
            if (gone()) return
            if (made != null) {
                // A branch made by a try whose answer was lost is the one to use; one with other changes is not Toli's to open.
                val c = api.commit(view.repo, made)
                val same = c.parents == listOf(parent) && try { api.files(view.repo, c.tree) == files } catch (e: GitHubError.Unsupported) { false }
                if (!same) return end(t, BRANCH_TAKEN)
            }
            t.branch = made ?: api.write(view.repo, name, parent, files, commitMessage(row, phone), newBranch = true)
            keep()
            if (gone()) return
        }
        if (t.pull == 0) {
            val proof = view.log.subList(pin, end).mapNotNull { (it.event as? JobEvent.Proved)?.proof }.last { it.version == done.version }
            val passed = proof.results.map { r -> view.checks.firstOrNull { it.id == r.checkId }?.title ?: r.checkId }
            // The evidence card links to the status, so it is on the branch's commit before the pull request opens.
            api.status(view.repo, t.branch, "success", proved(proof))
            if (gone()) return
            val body = listOf(
                "Fixes #${t.issue}", "Tested on the phones: ${proved(proof)}, ${WHEN.format(Instant.ofEpochMilli(last.at))}.",
                passed.joinToString("\n") { "- $it" }, "Commit status: https://github.com/${view.repo}/commit/${t.branch}",
            )
            t.pull = try {
                api.pull(view.repo, name, "Fixes #${t.issue}", body.joinToString("\n\n"))
            } catch (e: GitHubError.Invalid) {
                // Opened by a try whose answer was lost: GitHub links it to the issue already.
                if ("already exists" !in e.message.orEmpty()) throw e
                return end(t, null)
            }
            keep()
            if (gone()) return
        }
        api.comment(view.repo, t.issue, "Toli opened #${t.pull} with this change, tested on the phones.")
        end(t, null)
    }

    /** Only a finished job takes a request: a running one would be interrupted, a stopped one waits for the person. The list is read at most once a minute. */
    private suspend fun take(api: GitHubApi, view: JobView, link: String, gone: () -> Boolean) {
        if (view.done == null || listed[view.id]?.let { clock() - it < POLL_MS } == true) return
        listed[view.id] = clock()
        val open = api.issues(view.repo)
        issueNote.remove(view.id) // GitHub let this token read them
        val issue = open.filter { it.association in TRUSTED && taken.none { t -> t.link == link && t.issue == it.number } }.minByOrNull { it.number } ?: return
        fun finished() = !gone() && state.value.jobs[view.id]?.done != null
        if (!finished()) return
        try { api.comment(view.repo, issue.number, STARTED) } catch (e: GitHubError) { if (lost(e)) return else throw e } // gone before it was taken
        if (!finished()) return
        // The same words a person would type, cut as CrewEngine cuts a request, so its Pinned is found by its hash.
        val request = "#${issue.number} ${issue.title}\n\n${issue.body}".trim().take(MAX_REQUEST).trim()
        taken += Taken(view.id, link, issue.number, state.value.jobs.getValue(view.id).log.size, sha256(request), request).also { sent += it }
        keep()
        change(view.id, request)
    }
}
