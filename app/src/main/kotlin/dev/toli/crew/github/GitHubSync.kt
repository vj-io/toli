package dev.toli.crew.github

import dev.toli.core.Hash
import dev.toli.core.crew.EngineState
import dev.toli.core.github.GitHubApi
import dev.toli.core.github.GitHubError
import dev.toli.core.github.Head
import dev.toli.core.github.Pull
import dev.toli.core.github.commitMessage
import dev.toli.core.github.pullAction
import dev.toli.core.github.repoFiles
import dev.toli.core.github.toPush
import dev.toli.core.job.JobView
import dev.toli.core.job.Proof
import dev.toli.core.job.VersionRow
import dev.toli.core.job.history
import kotlinx.coroutines.CancellationException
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

private const val POLL_MS = 60_000L
private const val FIRST_BACKOFF_MS = 30_000L
private const val MAX_BACKOFF_MS = 600_000L
private const val ACK_STEP_MS = 100L
private const val ACK_STEPS = 100
private const val MAX_ANCESTORS = 100
private const val NOT_TAKEN = "GitHub has changes Toli does not take yet"
private const val TOO_MANY = "GitHub has more than 100 commits Toli has not seen. Push them as one, or link a new repository."

/** A repository name from an app's title: lowercase letters, digits, dots, underscores and single dashes, at most 100 characters. */
fun repoName(title: String): String =
    title.lowercase().replace(Regex("[^a-z0-9._-]+"), "-").replace(Regex("-+"), "-").trim('-').take(100).trim('-').ifEmpty { "toli-app" }

/** Creates the app's private repository and returns its full name and its first commit. A name already taken gets -2, then -3, up to -9. */
suspend fun linkRepo(api: GitHubApi, title: String): Pair<String, String> {
    val name = repoName(title)
    for (i in 1..9) {
        val full = try {
            api.createRepo(if (i == 1) name else name.take(98).trimEnd('-') + "-$i")
        } catch (e: GitHubError.Invalid) {
            if (i < 9 && "already exists" in e.message.orEmpty()) continue else throw e
        }
        return full to checkNotNull(api.head(full)).sha
    }
    error("not reached")
}

/**
 * Mirrors every job this phone linked to GitHub: each history row becomes one commit on the one before it, and each row's newest proof
 * a commit status. It writes only on a head the log knows, and never twice for one row: a commit whose Pushed did not reach the log is
 * found again from GitHub's head ([pullAction]). It runs on a change of a linked job and every minute while Toli is in front.
 */
class GitHubSync(
    private val state: StateFlow<EngineState>,
    private val pushed: (job: String, n: Int, version: Hash, commit: String) -> Unit,
    /** Null while this phone is signed out. */
    private val client: () -> GitHubApi?,
    private val foreground: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private val _notes = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Why a linked job is not mirrored, in English, by job. */
    val notes: StateFlow<Map<String, String>> = _notes.asStateFlow()

    /** A head that gave no Record: not read again while it, and whether the job is over, stay the same. */
    private class Held(val sha: String, val over: Boolean)

    private val heads = HashMap<String, Head>()
    private val held = HashMap<String, Held>()
    // ponytail: in memory, so a restart posts each status once more; GitHub keeps the newest of a context.
    private val posted = HashSet<Pair<String, Proof>>()

    /** Runs until GitHub refuses the token. */
    suspend fun run() = coroutineScope {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val watch = launch { state.map { e -> mine(e).map { it.id to it.log.size } }.distinctUntilChanged().collect { wake.send(Unit) } }
        val tick = launch { while (true) { wait(POLL_MS); if (foreground()) wake.send(Unit) } }
        var backoff = FIRST_BACKOFF_MS
        while (true) {
            wake.receive()
            if (mine(state.value).isEmpty()) continue
            val api = client() ?: continue
            try {
                for (job in mine(state.value)) {
                    mirror(api, job.id)
                    statuses(api, job.id)
                }
                backoff = FIRST_BACKOFF_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: GitHubError.Unauthorized) {
                break
            } catch (e: Exception) {
                // A reset time behind this phone's clock waits the first back-off, so a clock that is ahead cannot make it ask again at once.
                wait(if (e is GitHubError.RateLimited) maxOf(e.resetAt * 1000 - clock(), FIRST_BACKOFF_MS) else backoff.also { backoff = minOf(it * 2, MAX_BACKOFF_MS) })
                wake.trySend(Unit)
            }
        }
        watch.cancel()
        tick.cancel()
    }

    /** Only a linked job has a GitHub phone. */
    private fun mine(e: EngineState) = e.jobs.values.filter { it.githubPhone == e.self }
    private fun known(view: JobView) = view.commits.values.toSet() + view.base
    private fun say(job: String, text: String?) = _notes.update { if (text == null) it - job else it + (job to text) }

    private suspend fun mirror(api: GitHubApi, job: String) {
        var view = state.value.jobs[job] ?: return
        val head = readHead(api, job, view.repo)
        if (head !in known(view)) {
            held[job]?.let { if (it.sha == head && it.over == view.over) return }
            when (val pull = pull(api, view, head)) {
                is Pull.Record -> if (!acked(job, pull.n, view.history().first { it.n == pull.n }.version, pull.commit)) return
                is Pull.Refuse -> { say(job, pull.reason); held[job] = Held(head, view.over); return }
                else -> { held[job] = Held(head, view.over); return } // Nothing: the job runs; looked at again when it is over
            }
            view = state.value.jobs[job] ?: return // with the Pushed just recorded, so that row is not sent again
        }
        say(job, null)
        var parent = head
        for (row in toPush(view)) {
            val phone = phone(view, row)
            val sha = try { api.write(view.repo, "main", parent, repoFiles(view, row, phone), commitMessage(row, phone)) } catch (e: GitHubError.Moved) { return } // the next pass reads the head again
            if (!acked(job, row.n, row.version, sha)) return
            parent = sha
        }
    }

    /** The head of main. A 304 answer (the ETag still matches) means it is the one read last, so the cache needs no clearing. */
    private suspend fun readHead(api: GitHubApi, job: String, full: String): String {
        val last = heads[job]
        val now = api.head(full, "main", last?.etag) ?: return checkNotNull(last).sha
        heads[job] = now
        return now.sha
    }

    /** What a head the log does not know means. Until laptop edits come back, an edit or a refusal stops the mirror with a note. */
    private suspend fun pull(api: GitHubApi, view: JobView, head: String): Pull {
        val info = api.commit(view.repo, head)
        val ancestors = api.ancestors(view.repo, head, MAX_ANCESTORS)
        val files = try { api.files(view.repo, info.tree) } catch (e: GitHubError.Unsupported) { null }
        return when (val pull = files?.let { pullAction(view, info, ancestors, it) }) {
            is Pull.Record -> pull
            Pull.Nothing -> Pull.Nothing
            else -> Pull.Refuse(if (ancestors.size >= MAX_ANCESTORS && ancestors.none { it in known(view) }) TOO_MANY else NOT_TAKEN)
        }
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

    /** The name of the phone that made the row, for the commit's Toli-Phone line. */
    private fun phone(view: JobView, row: VersionRow) =
        state.value.phones.firstOrNull { it.node == row.by }?.name ?: view.proofs.firstOrNull { it.by == row.by }?.device ?: row.by

    /** The newest proof of each row on GitHub, once, as the commit's status. */
    private suspend fun statuses(api: GitHubApi, job: String) {
        val view = mine(state.value).firstOrNull { it.id == job } ?: return
        for (row in view.history()) {
            val commit = view.commits[row.n] ?: continue
            val proof = view.proofs.lastOrNull { it.version == row.version } ?: continue
            if (commit to proof in posted) continue
            api.status(view.repo, commit, if (proof.pass) "success" else "failure", "${proof.results.count { it.pass }} of ${proof.results.size} checks proved on ${proof.device}")
            posted += commit to proof
        }
    }
}
