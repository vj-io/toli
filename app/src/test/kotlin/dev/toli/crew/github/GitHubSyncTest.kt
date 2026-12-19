package dev.toli.crew.github

import dev.toli.core.Hash
import dev.toli.core.crew.Doing
import dev.toli.core.crew.EngineState
import dev.toli.core.crew.PhoneState
import dev.toli.core.github.CommitInfo
import dev.toli.core.github.GitHubApi
import dev.toli.core.github.GitHubError
import dev.toli.core.github.Head
import dev.toli.core.github.Issue
import dev.toli.core.github.Pages
import dev.toli.core.github.commitMessage
import dev.toli.core.github.repoFiles
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.EDIT_FAILED
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.LogEntry
import dev.toli.core.job.MAX_REQUEST
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.job.Theme
import dev.toli.core.job.UiId
import dev.toli.core.job.genesis
import dev.toli.core.job.history
import dev.toli.core.sha256
import dev.toli.core.translated
import dev.toli.crew.Local
import dev.toli.crew.Samples
import dev.toli.crew.crewUi
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.VoiceUi
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.coroutines.resume

private const val SELF = "me"
private const val J = "j1"
private const val FULL = "octo/counter"
private const val PENDING = "Testing on the phones"
private const val UNTESTED = "The phones did not finish testing it"
private const val DIVERGED = "GitHub has commits Toli does not know. Toli only takes commits made on top of its own."
private const val TOO_MANY = "GitHub has more than 100 commits Toli has not seen. Push them as one, or link a new repository."
private const val GONE = "GitHub cannot find this repository. If it was deleted, unlink the app and link it again."
private const val REFUSED = "GitHub refused this token for the repository. It needs the Contents, Commit statuses, Issues, Pull requests and Pages permissions; sign in again with them."
private const val STARTED = "Toli is working on this: the crew changes the app and tests it on the phones."
private const val CLOSED = "Toli did not make this change and will not work on this issue any more: the app was finished again on the phones without a new run of this request. There is no pull request. To ask again, open a new issue labelled toli."
private const val STOPPED = "The crew stopped before the change passed its checks, so there is no pull request. Why: "
private const val REPLACED = "A newer request on the phones replaced this change before it passed its checks, so there is no pull request."
private fun opened(n: Int) = "Toli opened #$n with this change, tested on the phones."
private const val ISSUES_REFUSED = "GitHub does not let this token read or answer the repository's issues. To have issues labelled toli answered, sign in again with the Issues and Pull requests permissions."
private const val ISSUE_GONE = "GitHub cannot find the issue Toli was answering: it was deleted or moved to another repository. Toli goes on with the next issue."
private const val GAVE_UP = "GitHub refused Toli's answer to an issue three times, so Toli gave up on that issue and goes on with the next one."
private const val BRANCH_TAKEN = "A branch for an issue already exists on GitHub with other changes, so Toli opened no pull request for that issue and goes on with the next one."
private const val K = "j2"
private const val OTHER = "octo/timer"
private const val PAGE = "https://octo.github.io/counter/"

/** Virtual time for runBlocking: [wait] parks a coroutine until [pass] moves the clock to its end. No real clock is read. */
private class Time {
    var now = 1_800_000_000_000L
    private val sleepers = ArrayList<Pair<Long, CancellableContinuation<Unit>>>()

    suspend fun wait(ms: Long) = suspendCancellableCoroutine { c -> sleepers += now + ms to c }

    /** Lets everything run that can, then wakes the earliest sleepers, until [ms] have passed. */
    suspend fun pass(ms: Long) {
        val end = now + ms
        while (true) {
            settle()
            sleepers.removeAll { !it.second.isActive }
            now = sleepers.minOfOrNull { it.first }?.takeIf { it <= end } ?: break
            sleepers.filter { it.first <= now }.forEach { sleepers.remove(it); it.second.resume(Unit) }
        }
        now = end
        settle()
    }

    private suspend fun settle() = repeat(300) { yield() }
}

/** One GitHub repository in memory that answers as GitHub does: a write whose parent is not the head is Moved. Its commits are numbered from [first]. */
private class Repo(private val time: Time, val root: String = "0".repeat(40), private val first: Int = 0) : GitHubApi {
    class Commit(val parent: String?, val files: Map<String, String>, val message: String)
    val commits = linkedMapOf(root to Commit(null, mapOf("README.md" to "# counter\n"), "Initial commit"))
    var head = root
    /** Every call in order, with the virtual time it was made at. */
    val calls = ArrayList<Pair<Long, String>>()
    val statuses = ArrayList<String>()
    val taken = HashSet<String>()
    /** Head reads answered 304, because the ETag sent still matched. */
    var notModified = 0
    /** Asked after each call is counted: the error to throw instead of answering. */
    var fail: (String) -> GitHubError? = { null }

    fun count(kind: String) = calls.count { it.second == kind }
    /** Commits on main after the initial one, oldest first. */
    val written: List<String> get() = generateSequence(head) { commits.getValue(it).parent }.toList().reversed().drop(1)
    /** A commit made on GitHub, not by Toli. */
    fun push(files: Map<String, String>, message: String): String = add(head, files, message)

    private fun add(parent: String, files: Map<String, String>, message: String) =
        "%040x".format(first + commits.size).also { commits[it] = Commit(parent, files, message); head = it }
    private fun call(kind: String) { calls += time.now to kind; fail(kind)?.let { throw it } }
    private fun tag(sha: String) = "\"$sha\""

    override suspend fun createRepo(name: String, private: Boolean): String {
        call("create $name")
        if (name in taken) throw GitHubError.Invalid("Repository creation failed. name already exists on this account")
        taken += name
        return "octo/$name"
    }
    override suspend fun head(full: String, branch: String, etag: String?): Head? {
        if (branch != "main") { call("head $branch"); return Head(branches[branch] ?: throw GitHubError.NotFound(), null) }
        call("head")
        if (etag == tag(head)) { notModified++; return null }
        return Head(head, tag(head))
    }
    override suspend fun commit(full: String, sha: String): CommitInfo {
        call("commit")
        val c = commits[sha] ?: throw GitHubError.NotFound()
        return CommitInfo(sha, listOfNotNull(c.parent), "t$sha", c.message)
    }
    override suspend fun ancestors(full: String, sha: String, max: Int): List<String> {
        call("ancestors")
        return generateSequence(commits.getValue(sha).parent) { commits.getValue(it).parent }.take(max).toList()
    }
    override suspend fun files(full: String, treeSha: String): Map<String, String> { call("files"); return commits.getValue(treeSha.removePrefix("t")).files }
    override suspend fun write(full: String, branch: String, parent: String, files: Map<String, String>, message: String, newBranch: Boolean): String {
        if (newBranch) {
            call("branch $branch")
            // unverified: GitHub's words for a ref that exists, recorded nowhere
            if (branch in branches) throw GitHubError.Invalid("Reference already exists")
            return "%040x".format(first + commits.size).also { commits[it] = Commit(parent, files, message); branches[branch] = it; lostBranch(branch) }
        }
        call("write")
        check(branch == "main")
        if (parent != head) throw GitHubError.Moved()
        return add(parent, files, message)
    }

    /** Branches other than main, by name. */
    val branches = HashMap<String, String>()
    /** Asked after a branch is made: GitHub made it, then the answer was lost. */
    var lostBranch: (String) -> Unit = {}
    /** The open issues labelled toli, as GitHub lists them. */
    val issues = ArrayList<Issue>()
    /** Every comment, as issue number to text. */
    val comments = ArrayList<Pair<Int, String>>()
    class PullRequest(val number: Int, val head: String, val title: String, val body: String, val base: String)
    val pulls = ArrayList<PullRequest>()
    /** Merges a pull request on GitHub: a commit on main with the branch's files. */
    fun merge(branch: String): String = push(commits.getValue(branches.getValue(branch)).files, "Merge pull request from $branch")
    override suspend fun issues(full: String, label: String): List<Issue> { call("issues"); return issues.toList() }
    override suspend fun comment(full: String, number: Int, body: String) { call("comment"); comments += number to body }
    override suspend fun pull(full: String, head: String, title: String, body: String, base: String): Int {
        call("pull")
        return (100 + pulls.size).also { pulls += PullRequest(it, head, title, body, base) }
    }
    override suspend fun status(full: String, sha: String, state: String, description: String) { call("status"); statuses += "$sha $state $description" }

    var pagesOn = false
    /** The build status of each Pages read in turn; the last one repeats. */
    var builds: List<String?> = listOf("built")
    private var reads = 0
    override suspend fun enablePages(full: String): String {
        call("enablePages")
        if (pagesOn) throw GitHubError.Conflict()
        pagesOn = true
        return PAGE
    }
    override suspend fun pages(full: String): Pages {
        call("pages")
        if (!pagesOn) throw GitHubError.NotFound()
        return Pages(PAGE, builds[minOf(reads++, builds.size - 1)])
    }
}

/** Several repositories behind one token. */
private class Hub(private val repos: Map<String, Repo>) : GitHubApi {
    override suspend fun createRepo(name: String, private: Boolean): String = error("not used")
    override suspend fun head(full: String, branch: String, etag: String?) = repos.getValue(full).head(full, branch, etag)
    override suspend fun commit(full: String, sha: String) = repos.getValue(full).commit(full, sha)
    override suspend fun ancestors(full: String, sha: String, max: Int) = repos.getValue(full).ancestors(full, sha, max)
    override suspend fun files(full: String, treeSha: String) = repos.getValue(full).files(full, treeSha)
    override suspend fun write(full: String, branch: String, parent: String, files: Map<String, String>, message: String, newBranch: Boolean) =
        repos.getValue(full).write(full, branch, parent, files, message, newBranch)
    override suspend fun status(full: String, sha: String, state: String, description: String) = repos.getValue(full).status(full, sha, state, description)
    override suspend fun enablePages(full: String): String = error("not used")
    override suspend fun pages(full: String): Pages = error("not used")
    override suspend fun issues(full: String, label: String) = repos.getValue(full).issues(full, label)
    override suspend fun comment(full: String, number: Int, body: String) = repos.getValue(full).comment(full, number, body)
    override suspend fun pull(full: String, head: String, title: String, body: String, base: String) = repos.getValue(full).pull(full, head, title, body, base)
}

/** The engine as the sync sees it: the Lead appends each wish at once, unless [lose] says it was lost on the way. [wishes] are job [J]'s. */
private class Crew(view: JobView, phones: List<PhoneState> = emptyList(), more: List<JobView> = emptyList()) {
    val state = MutableStateFlow(EngineState(SELF, SELF, phones = phones, jobs = mapOf(J to view) + more.associateBy { it.id }))
    val view: JobView get() = state.value.jobs.getValue(J)
    fun view(job: String): JobView = state.value.jobs.getValue(job)
    val wishes = ArrayList<Pair<Int, String>>()
    var lose: (Int) -> Boolean = { false }
    /** How the Lead's append comes back: at once, or later. */
    var deliver: (() -> Unit) -> Unit = { it() }

    fun pushed(job: String, n: Int, version: Hash, commit: String) {
        if (job != J) return add(JobEvent.Pushed(n, version, commit), job)
        wishes += n to commit
        if (!lose(n)) deliver { add(JobEvent.Pushed(n, version, commit)) }
    }

    fun add(event: JobEvent, job: String = J) = state.update { it.copy(jobs = it.jobs + (job to it.jobs.getValue(job).plus(event))) }

    /** Every edit asked for, as note to commit. */
    val edits = ArrayList<Pair<String, String>>()
    /** The Lead takes no edit, as when the app moved on meanwhile. */
    var refuseEdits = false
    /** The crew's whole run of an edit (tested, done) ends before the sync looks again, as on a phone whose pass was busy. */
    var finishAtOnce = false
    /** Like CrewEngine.edit: the current version changes nothing, and only a finished app takes an edit. */
    fun edit(job: String, bundle: AppBundle, note: String, from: String) {
        edits += note to from
        val v = view(job)
        if (!refuseEdits && v.current != bundle.hash && v.changeable) add(JobEvent.Edited(bundle.hash, bundle, SELF, note.take(500), from), job)
        if (!refuseEdits && finishAtOnce && v.current != bundle.hash && v.changeable) { add(proved(bundle), job); add(JobEvent.Done(bundle.hash), job) }
    }

    /** Every change request sent, as job to request. */
    val changes = ArrayList<Pair<String, String>>()
    /** The change requests the Lead loses, as when the app is closed before the wish reaches it. */
    var loseChanges = false
    /** Like CrewEngine.change: the request, trimmed and cut to MAX_REQUEST as pin() does, is a Pinned on the job, running or not. */
    fun change(job: String, request: String) {
        changes += job to request
        val text = request.trim().take(MAX_REQUEST)
        if (!loseChanges) add(JobEvent.Pinned(text, sha256(text)), job)
    }
}

private operator fun JobView.plus(event: JobEvent) = this + LogEntry(id, log.size, 0, 100L + log.size, "a", log.lastOrNull()?.hash ?: genesis(id), event)

private val checks = (1..4).map { Check("c$it", "check $it", steps = listOf(Step.ExpectVisible("a$it"))) }
private val apps = (1..6).map { AppBundle(mapOf("index.html" to "<html><head><title>t</title></head><body>v$it</body></html>", "app.js" to "// v$it")) }
private fun proved(b: AppBundle, ok: Boolean = true) = JobEvent.Proved(Proof(b.hash, "a", "OnePlus 10T", checks.map { CheckResult(it.id, ok) }, Metrics(1)))

/** Rows 1 (the first build) to 5 (four hand edits), with proofs of versions 1 (passed), 3 (failed) and 5 (passed), linked by [by] to [full], whose first commit is [base]. */
private fun five(base: String, done: Boolean = true, by: String = SELF, id: String = J, full: String = FULL, linked: Boolean = true): JobView = (listOf(
    JobEvent.Pinned("make a counter", sha256("make a counter")),
    JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1),
    JobEvent.Planned("Counter", listOf("one"), "m", 1),
    JobEvent.Built(apps[0].hash, apps[0], "a", "first build", "m1", 1),
    proved(apps[0]),
    JobEvent.Edited(apps[1].hash, apps[1], "a", "edit 2"),
    JobEvent.Edited(apps[2].hash, apps[2], "a", "edit 3"),
    proved(apps[2], ok = false),
    JobEvent.Edited(apps[3].hash, apps[3], "a", "edit 4"),
    JobEvent.Edited(apps[4].hash, apps[4], "a", "edit 5"),
    proved(apps[4]),
) + listOfNotNull(if (done) JobEvent.Done(apps[4].hash) else null, if (linked) JobEvent.Linked(full, by, base) else null)).fold(JobView(id)) { v, e -> v + e }

/** [five] with rows 1 to [upTo] on GitHub. */
private fun onGitHub(base: String, upTo: Int = 5, by: String = SELF): JobView = five(base, by = by).let { v -> v.history().take(upTo).fold(v) { w, r -> w + JobEvent.Pushed(r.n, r.version, "%040x".format(r.n)) } }

class GitHubSyncTest {
    private val time = Time()
    private val repo = Repo(time)

    private var inFront = true
    /** The issue record as the phone keeps it between starts. */
    private var stored = ""
    private fun sync(crew: Crew, client: () -> GitHubApi? = { repo }) = GitHubSync(crew.state, crew::pushed, crew::edit, crew::change, client, { inFront }, { time.now }, time::wait, stored) { stored = it }

    /** Runs one sync for [ms] of virtual time, then stops it the way a phone that is switched off does. */
    private suspend fun CoroutineScope.runFor(crew: Crew, ms: Long, client: () -> GitHubApi? = { repo }) {
        val job = launch { sync(crew, client).run() }
        time.pass(ms)
        job.cancel()
    }

    private fun allOnGitHub(crew: Crew) = assertEquals((1..5).associateWith { repo.written[it - 1] }, crew.view.commits)

    @Test fun fiveRowsBecomeFiveCommitsInOrderEachOnTheOneBefore() {
        val crew = Crew(five(repo.root), listOf(PhoneState("a", "Galaxy A17", emptyList(), null, null, Doing.READY))) // the phone that made the rows is in the crew
        runBlocking { runFor(crew, 1_000) }
        val rows = crew.view.history()
        assertEquals(5, repo.written.size)
        repo.written.forEachIndexed { i, sha ->
            val c = repo.commits.getValue(sha)
            assertEquals("parent of commit ${i + 1}", if (i == 0) repo.root else repo.written[i - 1], c.parent)
            assertEquals(commitMessage(rows[i], "Galaxy A17"), c.message)
            assertEquals(repoFiles(crew.view, rows[i], "Galaxy A17"), c.files)
        }
        allOnGitHub(crew)
        assertEquals(5, repo.count("write"))
    }

    @Test fun aFailureAfterTheThirdCommitIsTriedAgainLaterWithCommitsFourAndFiveOnly() {
        val crew = Crew(five(repo.root))
        repo.fail = { if (it == "write" && repo.count("write") == 4) GitHubError.Failed(0, "The connection to GitHub was lost.") else null }
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(29_000)
            assertEquals(3, repo.written.size)
            time.pass(2_000)
            job.cancel()
        }
        assertEquals(5, repo.written.size)
        assertEquals(6, repo.count("write"))
        assertEquals((1..5).toList(), crew.wishes.map { it.first })
        allOnGitHub(crew)
        assertEquals(repo.written[2], repo.commits.getValue(repo.written[3]).parent)
        assertTrue("a phone no longer in the crew is named by its proof", "Toli-Phone: OnePlus 10T" in repo.commits.getValue(repo.written[0]).message)
    }

    /** The rows are by "a", which is not in the crew now and proved nothing in this job: its name is what another job's proof of it says, as the evidence card shows it. */
    @Test fun aPhoneThatMadeRowsButProvedNothingHereIsNamedByItsProofInAnotherJobNotByItsId() {
        val other = JobView("j2") + JobEvent.Proved(Proof(apps[0].hash, "a", "OnePlus 10T 5G (OnePlus CPH2413)", checks.map { CheckResult(it.id, true) }, Metrics(1)))
        val crew = Crew(five(repo.root), more = listOf(other))
        crew.state.update { it.copy(jobs = it.jobs + (J to it.jobs.getValue(J).let { v -> v.copy(proofs = v.proofs.map { p -> p.copy(by = "b") }) })) }
        runBlocking { runFor(crew, 1_000) }
        assertEquals(5, repo.written.size)
        assertTrue(repo.commits.getValue(repo.written[0]).message, "Toli-Phone: OnePlus 10T 5G\n" in repo.commits.getValue(repo.written[0]).message + "\n")
    }

    @Test fun aProofsDeviceNameLosesItsMakerAndModelSuffixInTheTrailer() {
        val crew = Crew(five(repo.root))
        crew.state.update { it.copy(jobs = it.jobs + (J to it.jobs.getValue(J).let { v -> v.copy(proofs = v.proofs.map { p -> p.copy(device = "OnePlus 10T 5G (OnePlus CPH2413)") }) })) }
        runBlocking { runFor(crew, 1_000) }
        assertTrue(repo.commits.getValue(repo.written[0]).message, "Toli-Phone: OnePlus 10T 5G\n" in repo.commits.getValue(repo.written[0]).message + "\n")
    }

    @Test fun aLostPushedAfterCommitThreeIsRecordedFromGitHubsHeadNotWrittenAgain() {
        val crew = Crew(five(repo.root))
        var lost = 0
        crew.lose = { n -> (n == 3 && lost < 2).also { if (it) lost++ } } // the write's wish, then the Record's at once after it
        runBlocking {
            runFor(crew, 30_000) // the wishes for row 3 never reach the Lead, then the phone stops before the next poll
            assertEquals(3, repo.written.size)
            assertEquals(setOf(1, 2), crew.view.commits.keys)
            runFor(crew, 1_000) // a new start knows only the log and GitHub
        }
        assertEquals(5, repo.written.size)
        assertEquals(5, repo.count("write"))
        allOnGitHub(crew)
        assertEquals(List(3) { 3 to repo.written[2] }, crew.wishes.filter { it.first == 3 })
    }

    @Test fun aWishLostTwiceIsFoundAgainAtTheNextPollsWithoutARestart() {
        val crew = Crew(five(repo.root))
        var lost = 0
        crew.lose = { n -> (n == 3 && lost < 2).also { if (it) lost++ } } // the write's wish, then the first Record's
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(30_000)
            assertEquals("nothing is written on a head the log does not know", 3, repo.count("write"))
            time.pass(31_000) // the poll at one minute
            job.cancel()
        }
        assertEquals(5, repo.count("write"))
        allOnGitHub(crew)
        assertEquals(List(3) { 3 to repo.written[2] }, crew.wishes.filter { it.first == 3 })
    }

    @Test fun eachRowWaitsForTheLeadToAppendItsPushedEvenWhenOtherEntriesComeFirst() {
        val crew = Crew(five(repo.root))
        runBlocking {
            crew.deliver = { append ->
                crew.add(JobEvent.Styled(Theme(), "a")) // another entry of the job overtakes the Pushed
                launch { time.wait(300); append() } // the Lead is another phone
            }
            runFor(crew, 10_000)
        }
        assertEquals(5, repo.count("write"))
        allOnGitHub(crew)
        assertEquals("no row is recorded twice", (1..5).toList(), crew.wishes.map { it.first })
        assertEquals("GitHub's head is not read back while a Pushed is on its way", 0, repo.count("commit"))
    }

    @Test fun aMovedRefUpdateIsWrittenAgainOnTheHeadReadAfterIt() {
        val crew = Crew(five(repo.root))
        repo.fail = { if (it == "write" && repo.count("write") == 2) GitHubError.Moved() else null }
        runBlocking { runFor(crew, 1_000) } // not a failure: no back-off
        assertEquals(5, repo.written.size)
        assertEquals(6, repo.count("write"))
        val kinds = repo.calls.map { it.second }
        val moved = kinds.withIndex().filter { it.value == "write" }[1].index
        assertTrue("the head is read again after Moved: $kinds", "head" in kinds.drop(moved + 1).takeWhile { it != "write" })
        assertEquals(repo.written[0], repo.commits.getValue(repo.written[1]).parent)
        allOnGitHub(crew)
    }

    @Test fun unauthorizedStopsTheLoopWithoutTryingAgain() {
        val crew = Crew(five(repo.root))
        repo.fail = { GitHubError.Unauthorized() }
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(3_600_000)
            assertTrue("run returned", job.isCompleted)
        }
        assertEquals(listOf("head"), repo.calls.map { it.second })
    }

    @Test fun eachRowsNewestProofIsPostedOnceAsAStatus() {
        val crew = Crew(five(repo.root))
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(5 * 60_000) // five more polls
            val c = repo.written
            assertEquals(
                listOf("${c[0]} success 4 of 4 checks proved on OnePlus 10T", "${c[2]} failure 0 of 4 checks proved on OnePlus 10T", "${c[4]} success 4 of 4 checks proved on OnePlus 10T"),
                repo.statuses,
            )
            crew.add(proved(apps[4], ok = false)) // tested again, and it failed
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(4, repo.statuses.size)
        assertEquals("${repo.written[4]} failure 0 of 4 checks proved on OnePlus 10T", repo.statuses.last())
        assertTrue("polls send the ETag and get 304: ${repo.notModified}", repo.notModified >= 5)
    }

    @Test fun anUnlinkDuringAPassPostsNoStatus() {
        val crew = Crew(five(repo.root))
        crew.deliver = { append -> append(); if (crew.view.commits.size == 5) crew.add(JobEvent.Unlinked(SELF)) }
        runBlocking { runFor(crew, 1_000) }
        assertEquals(5, repo.written.size)
        assertEquals(emptyList<String>(), repo.statuses)
    }

    // review F2: row 1's status is posted, the token goes while GitHub answers; the other two are not posted
    @Test fun aSignOutInsideAStatusPostsNoMoreStatuses() {
        val crew = Crew(five(repo.root))
        var out = false
        repo.fail = { if (it == "status") out = true; null }
        runBlocking { runFor(crew, 1_000) { if (out) null else repo } }
        assertEquals(1, repo.statuses.size)
    }

    @Test fun aRateLimitWaitsUntilGitHubsResetTime() {
        val crew = Crew(five(repo.root))
        val start = time.now
        repo.fail = {
            when {
                it != "head" -> null
                repo.count("head") == 1 -> GitHubError.RateLimited(start / 1000 + 95)
                repo.count("head") == 2 -> GitHubError.RateLimited(start / 1000 + 80) // behind this phone's clock by then
                else -> null
            }
        }
        runBlocking { runFor(crew, 200_000) }
        assertEquals(listOf(0L, 95, 125), repo.calls.filter { it.second == "head" }.take(3).map { (it.first - start) / 1000 })
        assertEquals(5, repo.written.size)
    }

    @Test fun failuresBackOffFromThirtySecondsDoublingToTenMinutes() {
        val crew = Crew(five(repo.root))
        repo.fail = { if (it == "head") GitHubError.Failed(503, "GitHub answered 503.") else null }
        val s = sync(crew)
        runBlocking { val job = launch { s.run() }; time.pass(40 * 60_000); job.cancel() }
        assertEquals(listOf(30L, 60, 120, 240, 480, 600, 600), repo.calls.map { it.first }.zipWithNext { a, b -> (b - a) / 1000 })
        assertEquals("a failure that may pass by itself shows no note", emptyMap<String, String>(), s.notes.value)
    }

    @Test fun aSuccessStartsTheBackOffAtThirtySecondsAgain() {
        val crew = Crew(five(repo.root))
        val start = time.now
        var down = true
        repo.fail = { if (it == "head" && down) GitHubError.Failed(503, "GitHub answered 503.") else null }
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(45_000); down = false // failed at 0 s and 30 s; the try at 90 s works
            time.pass(155_000); down = true // from 200 s on it fails again: first at the poll at 240 s
            time.pass(100_000)
            job.cancel()
        }
        assertEquals(5, repo.written.size)
        assertEquals(listOf(240L, 270), repo.calls.filter { it.second == "head" && it.first > start + 200_000 }.map { (it.first - start) / 1000 }.take(2))
    }

    @Test fun moreThanAHundredUnknownCommitsAreRefusedWithTheirOwnSentenceAndReadOnce() {
        repeat(101) { repo.push(mapOf("index.html" to "laptop $it"), "laptop $it") }
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        runBlocking { val job = launch { s.run() }; time.pass(5 * 60_000); job.cancel() }
        assertEquals(TOO_MANY, s.notes.value[J])
        assertEquals(listOf("${repo.head} failure $TOO_MANY"), repo.statuses)
        assertEquals(0, repo.count("write"))
        assertEquals(1, repo.count("commit"))
        assertTrue(crew.view.commits.isEmpty())
    }

    /** The app of version 5 with app.js changed on a laptop. */
    private val laptopApp = AppBundle(apps[4].files + ("app.js" to "// laptop"))
    /** A commit made on a laptop on GitHub's head: the files of Toli's newest row, changed by [change]. */
    private fun laptop(crew: Crew, message: String = "Change the label", change: (Map<String, String>) -> Map<String, String> = { it + ("app.js" to "// laptop") }) =
        repo.push(change(repoFiles(crew.view, crew.view.history().last(), "Laptop")), message)
    private fun statusesOf(sha: String) = repo.statuses.filter { it.startsWith("$sha ") }

    @Test(timeout = 20_000) fun aLaptopCommitOnTheNewestPushedOneIsTestedAsAnEditWithPendingThenSuccess() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew, "Change the label\n\nThe button said Add.")
            time.pass(60_000) // the next poll
            assertEquals(listOf("Change the label (from GitHub ${sha.take(7)})" to sha), crew.edits)
            val row = crew.view.history().last()
            assertEquals(6, row.n)
            assertEquals(laptopApp.hash, row.version)
            assertEquals(sha, row.from)
            assertEquals("at once", listOf("$sha pending $PENDING"), statusesOf(sha))
            crew.add(proved(laptopApp)) // the crew's test run
            time.pass(1_000)
            assertEquals(listOf("$sha pending $PENDING", "$sha success 4 of 4 checks proved on OnePlus 10T"), statusesOf(sha))
            crew.add(JobEvent.Done(laptopApp.hash))
            time.pass(1_000)
            val calls = repo.calls.size
            val notModified = repo.notModified
            time.pass(5 * 60_000)
            assertEquals("each poll is one head read, besides the issue list", List(5) { "head" }, repo.calls.drop(calls).map { it.second }.filter { it != "issues" })
            assertEquals("sent with If-None-Match and answered 304", 5, repo.notModified - notModified)
            job.cancel()
        }
        assertEquals(sha, crew.view.commits[6])
        assertEquals("nothing is written on the laptop's commit", 5, repo.count("write"))
        assertEquals(2, statusesOf(sha).size)
    }

    @Test(timeout = 20_000) fun aLaptopEditThatFailsItsChecksGetsAFailureStatusAndIsRecorded() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew)
            time.pass(60_000)
            crew.add(proved(laptopApp, ok = false))
            crew.add(JobEvent.Stopped(EDIT_FAILED)) // the crew does not rewrite a hand edit
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(listOf("$sha pending $PENDING", "$sha failure 0 of 4 checks proved on OnePlus 10T"), statusesOf(sha))
        assertEquals(sha, crew.view.commits[6])
    }

    @Test(timeout = 20_000) fun aLaptopCommitWithTheCurrentVersionIsRecordedWithoutAnEdit() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew, "Merge pull request #1") { it } // the same files in a new commit
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(emptyList<Pair<String, String>>(), crew.edits)
        assertEquals(5, crew.view.history().size)
        assertEquals(sha, crew.view.commits[5])
        assertEquals("the version's own proof, not a new test", listOf("$sha success 4 of 4 checks proved on OnePlus 10T"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aLaptopCommitWithoutIndexHtmlGetsAFailureStatusWithTheReasonAndNoEdit() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        lateinit var sha: String
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            sha = laptop(crew, "Remove the page") { it - "index.html" }
            time.pass(60_000)
            assertEquals(listOf("$sha failure index.html is missing"), statusesOf(sha))
            assertEquals("index.html is missing", s.notes.value[J])
            assertEquals(emptyList<Pair<String, String>>(), crew.edits)
            assertEquals(5, crew.view.history().size)
            crew.add(JobEvent.Linked(FULL, SELF, repo.head)) // the way out: linked again, from what GitHub holds now
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(null, s.notes.value[J])
        assertEquals("every row is sent again on the laptop's commit", sha, repo.commits.getValue(repo.written[6]).parent)
        assertEquals(5, crew.view.commits.size)
    }

    @Test(timeout = 20_000) fun aRefusedCommitGetsOneFailureStatusEvenWhenItIsReadAgainAfterTheJobRan() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew, "Remove the page") { it - "index.html" }
            time.pass(5 * 60_000) // five polls
            assertEquals("read once while nothing changes", 1, repo.count("files"))
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 6")) // a hand edit on a phone: the job runs, then ends
            time.pass(1_000)
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash))
            time.pass(60_000)
            job.cancel()
        }
        assertEquals("read again after the job ran", 3, repo.count("files"))
        assertEquals(listOf("$sha failure index.html is missing"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aFixedCommitOnARefusedOneTakesTheNoteAwayWhenItsEditIsSent() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            laptop(crew, "Remove the page") { it - "index.html" }
            time.pass(60_000)
            assertEquals("index.html is missing", s.notes.value[J])
            val fixed = laptop(crew, "Put the page back")
            time.pass(60_000)
            assertEquals(fixed, crew.view.history().last().from)
            assertEquals("while the crew tests it", null, s.notes.value[J])
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aLaptopCommitWhileTheJobRunsGetsPendingOnlyWhenItsEditStarts() {
        val crew = Crew(five(repo.root, done = false))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000) // rows 1 to 5 are written while the job runs
            sha = laptop(crew)
            time.pass(5 * 60_000)
            assertEquals(emptyList<Pair<String, String>>(), crew.edits)
            assertEquals(emptyList<String>(), statusesOf(sha))
            crew.add(JobEvent.Done(apps[4].hash))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(sha, crew.view.history().last().from)
        assertEquals(listOf("$sha pending $PENDING"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun anUnlinkWhileGitHubSendsTheLaptopsFilesTakesNoEdit() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew)
            repo.fail = { if (it == "files") crew.add(JobEvent.Unlinked(SELF)); null }
            time.pass(60_000)
            job.cancel()
        }
        assertEquals("the files were read", 1, repo.count("files"))
        assertEquals(emptyList<Pair<String, String>>(), crew.edits)
        assertEquals(emptyList<String>(), statusesOf(sha))
    }

    /** A laptop commit whose files GitHub is sending when the job is linked anew with [relink]: the edits the crew was asked for. */
    private fun editsAfterARelinkDuringTheFiles(relink: JobEvent.Linked): List<Pair<String, String>> {
        val crew = Crew(five(repo.root))
        val hub = Hub(mapOf(FULL to repo, OTHER to Repo(time)))
        runBlocking {
            val job = launch { sync(crew, { hub }).run() }
            time.pass(1_000)
            laptop(crew)
            repo.fail = { if (it == "files" && repo.count("files") == 1) { crew.add(JobEvent.Unlinked(SELF)); crew.add(relink) }; null }
            time.pass(60_000)
            job.cancel()
        }
        assertTrue("the files were read", repo.count("files") >= 1)
        return crew.edits
    }

    @Test(timeout = 20_000) fun aRelinkToAnotherRepositoryWhileGitHubSendsTheLaptopsFilesTakesNoEdit() {
        assertEquals(emptyList<Pair<String, String>>(), editsAfterARelinkDuringTheFiles(JobEvent.Linked(OTHER, SELF, repo.root)))
    }

    @Test(timeout = 20_000) fun aRelinkToTheSameNameMadeAgainWhileGitHubSendsTheLaptopsFilesTakesNoEdit() {
        assertEquals(emptyList<Pair<String, String>>(), editsAfterARelinkDuringTheFiles(JobEvent.Linked(FULL, SELF, "1".repeat(40))))
    }

    @Test(timeout = 20_000) fun aLaptopEditTheLeadDoesNotTakeIsNotSentAgainAtEachPoll() {
        val crew = Crew(five(repo.root))
        crew.refuseEdits = true
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            laptop(crew)
            time.pass(5 * 60_000)
            job.cancel()
        }
        assertEquals(1, crew.edits.size)
        assertEquals(1, repo.count("files"))
    }

    @Test(timeout = 20_000) fun aRefusalOrPendingStatusLostOnTheWayIsPostedAgain() {
        val crew = Crew(five(repo.root))
        var lose = false
        repo.fail = { if (it == "status" && lose) { lose = false; GitHubError.Failed(0, "The connection to GitHub was lost.") } else null }
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            val refused = laptop(crew, "Remove the page") { it - "index.html" }
            lose = true
            time.pass(60_000)
            assertFalse("the failure status was lost", lose)
            assertEquals(emptyList<String>(), statusesOf(refused))
            time.pass(60_000) // the next poll
            assertEquals(listOf("$refused failure index.html is missing"), statusesOf(refused))
            val fixed = laptop(crew, "Put the page back")
            lose = true
            time.pass(60_000) // the edit is sent, its pending status is lost, and the pass the Edited wakes posts it
            assertFalse("the pending status was lost", lose)
            assertEquals(listOf("$fixed pending $PENDING"), statusesOf(fixed))
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aLaptopEditFromAnOlderRepositoryGetsNoStatusOnItsCommitInTheNewOne() {
        val other = Repo(time, root = "1".repeat(40), first = 0x100) // commits of two repositories never share a sha
        val crew = Crew(five(repo.root))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew, { hub }).run() }
            time.pass(1_000)
            sha = laptop(crew)
            time.pass(60_000) // taken as row 6, and its pending status is on the old repository
            crew.add(JobEvent.Unlinked(SELF))
            crew.lose = { n -> n == 6 } // row 6's Pushed in the new repository never reaches the Lead
            crew.add(JobEvent.Linked(OTHER, SELF, other.root))
            time.pass(15_000) // past the ten seconds the lost Pushed is waited for
            crew.add(proved(laptopApp)) // its test run ends after the new link
            time.pass(1_000)
            job.cancel()
        }
        assertEquals("row 6 goes to the new repository too (G20)", 6, other.written.size)
        assertEquals(null, crew.view.commits[6])
        assertEquals("rows 1, 3 and 5, nothing on the old repository's commit", 3, other.statuses.size)
    }

    @Test(timeout = 20_000) fun aRefusalNotPostedYetIsNotPostedToTheRepositoryLinkedAfterIt() {
        val other = Repo(time, root = "1".repeat(40), first = 0x100)
        val crew = Crew(five(repo.root))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        runBlocking {
            val job = launch { sync(crew, { hub }).run() }
            time.pass(1_000)
            laptop(crew, "Remove the page") { it - "index.html" }
            repo.fail = { if (it == "status") GitHubError.Failed(0, "The connection to GitHub was lost.") else null }
            time.pass(60_000) // refused; its failure status is lost on the way
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(OTHER, SELF, other.root))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(5, other.written.size)
        assertEquals("rows 1, 3 and 5 only", 3, other.statuses.size)
        assertTrue(other.statuses.none { "index.html is missing" in it })
    }

    /** The statuses naming a refused commit, whose own status was lost, after [relink] lands while GitHub answers the next head read. */
    private fun refusalStatusesAfterARelinkDuringTheHeadRead(relink: JobEvent.Linked, other: Repo): List<String> {
        val crew = Crew(five(repo.root))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        var relinked = false
        lateinit var sha: String
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            sha = laptop(crew, "Remove the page") { it - "index.html" }
            repo.fail = { if (it == "status") GitHubError.Failed(0, "The connection to GitHub was lost.") else null }
            time.pass(60_000) // refused; its failure status is lost on the way
            assertEquals("index.html is missing", s.notes.value[J])
            assertEquals(emptyList<String>(), statusesOf(sha))
            repo.fail = { if (it == "head" && !relinked) { relinked = true; crew.add(JobEvent.Unlinked(SELF)); crew.add(relink) }; null }
            time.pass(60_000) // the next poll starts on the old link; the relink lands while GitHub answers the head read
            job.cancel()
        }
        assertTrue("the relink happened inside the head read", relinked)
        return (repo.statuses + other.statuses).filter { "index.html is missing" in it }
    }

    @Test(timeout = 20_000) fun aRefusalNotPostedYetIsNotPostedToARepositoryLinkedWhileGitHubAnswersTheHead() {
        val other = Repo(time, root = "1".repeat(40), first = 0x100)
        assertEquals(emptyList<String>(), refusalStatusesAfterARelinkDuringTheHeadRead(JobEvent.Linked(OTHER, SELF, other.root), other))
        assertEquals("rows went to the new repository", 5, other.written.size)
    }

    @Test(timeout = 20_000) fun aRefusalNotPostedYetIsNotPostedToTheSameNameMadeAgainWhileGitHubAnswersTheHead() {
        assertEquals(emptyList<String>(), refusalStatusesAfterARelinkDuringTheHeadRead(JobEvent.Linked(FULL, SELF, "1".repeat(40)), Repo(time)))
    }

    @Test(timeout = 20_000) fun theSameRefusedHeadInANewlyLinkedRepositoryGetsItsOwnFailureStatus() {
        val other = Repo(time) // the same history as repo, so its head is the same commit, as after a push of one branch to both
        repeat(3) { repo.push(mapOf("index.html" to "elsewhere $it"), "elsewhere $it"); other.push(mapOf("index.html" to "elsewhere $it"), "elsewhere $it") }
        assertEquals(repo.head, other.head)
        val crew = Crew(five("f".repeat(40)))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            assertEquals(listOf("${repo.head} failure $DIVERGED"), repo.statuses)
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(OTHER, SELF, "e".repeat(40)))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(DIVERGED, s.notes.value[J])
        assertEquals(listOf("${other.head} failure $DIVERGED"), other.statuses)
    }

    @Test(timeout = 20_000) fun aRelinkWhileGitHubSendsTheFilesOfACommitOfTheCurrentVersionRecordsNothing() {
        val crew = Crew(five(repo.root))
        val other = Repo(time, root = "1".repeat(40), first = 0x100)
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        var fired = false
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew, { hub }).run() }
            time.pass(1_000)
            sha = laptop(crew, "Merge pull request #1") { it } // a Record, not an edit
            repo.fail = { if (it == "files" && !fired) { fired = true; crew.add(JobEvent.Unlinked(SELF)); crew.add(JobEvent.Linked(OTHER, SELF, other.root)) }; null }
            time.pass(60_000)
            job.cancel()
        }
        assertTrue("relinked inside the files read", fired)
        assertTrue("the old repository's commit is not recorded in the new link, commits=${crew.view.commits}", sha !in crew.view.commits.values)
        assertEquals("every row goes to the new repository", 5, other.written.size)
    }

    @Test(timeout = 20_000) fun aPhoneEditLandingWhileGitHubSendsTheFilesSendsNoEditIntoTheRunningJob() {
        val crew = Crew(five(repo.root))
        var fired = false
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            laptop(crew)
            repo.fail = { if (it == "files" && !fired) { fired = true; crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 6")) }; null }
            time.pass(60_000)
            job.cancel()
        }
        assertTrue("the phone edit landed inside the files read", fired)
        assertFalse("the job runs", crew.view.over)
        assertEquals(emptyList<Pair<String, String>>(), crew.edits)
    }

    @Test(timeout = 20_000) fun aLaptopCommitThatGoesBackToAnOlderVersionIsPendingUntilTheCrewTestsItAgain() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = repo.push(repoFiles(crew.view, crew.view.history()[2], "Laptop"), "Go back to version 3")
            time.pass(60_000)
            assertEquals("not the proof version 3 had before", listOf("$sha pending $PENDING"), statusesOf(sha))
            crew.add(proved(apps[2])) // the crew's test run of the laptop's commit
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(sha, crew.view.history().last().from)
        assertEquals(apps[2].hash, crew.view.history().last().version)
        assertEquals(listOf("$sha pending $PENDING", "$sha success 4 of 4 checks proved on OnePlus 10T"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aLaptopEditWhoseRunEndsWithoutAProofGetsOneErrorStatusRatherThanStayingPending() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew)
            time.pass(60_000)
            assertEquals(listOf("$sha pending $PENDING"), statusesOf(sha))
            crew.add(JobEvent.Stopped("You stopped it.")) // stopped by hand, or an error in the run: no proof comes
            time.pass(5 * 60_000) // five polls
            job.cancel()
        }
        assertEquals(sha, crew.view.commits[6])
        assertEquals("posted once", listOf("$sha pending $PENDING", "$sha error $UNTESTED"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aLaptopRowWhoseRunEndedKeepsItsErrorStatusThroughARestartAndALaterRun() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val a = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew)
            time.pass(60_000)
            assertEquals(listOf("$sha pending $PENDING"), statusesOf(sha))
            a.cancel() // the app is killed while the crew tests the laptop's commit
            crew.add(JobEvent.Stopped("You stopped it."))
            val b = launch { sync(crew).run() } // the app starts again, with nothing in memory
            time.pass(1_000)
            assertEquals("$sha error $UNTESTED", statusesOf(sha).last())
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7")) // a hand edit on a phone runs as row 7
            time.pass(1_000)
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash))
            time.pass(5 * 60_000)
            b.cancel()
        }
        assertEquals(7, crew.view.commits.size)
        assertEquals("never pending again", listOf("$sha pending $PENDING", "$sha error $UNTESTED"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aLaptopRowWhoseRunANewRequestReplacedGetsItsErrorStatusWhenThatRunEnds() {
        val crew = Crew(five(repo.root))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew)
            time.pass(60_000)
            assertEquals(listOf("$sha pending $PENDING"), statusesOf(sha))
            // A new request while the crew tests the laptop's commit (CrewEngine.change): the crew writes new code, tests it and finishes.
            crew.add(JobEvent.Pinned("make it count down", sha256("make it count down")))
            crew.add(JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1))
            crew.add(JobEvent.Built(apps[5].hash, apps[5], "a", "count down", "m1", 1))
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash))
            time.pass(5 * 60_000)
            job.cancel()
        }
        assertEquals(sha, crew.view.commits[6])
        assertEquals("no Stopped, and never a proof of its own", listOf("$sha pending $PENDING", "$sha error $UNTESTED"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aLaptopCommitOnAJobStoppedBeforeItIsPendingWhileTheCrewTestsIt() {
        val crew = Crew(five(repo.root, done = false))
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            crew.add(JobEvent.Stopped("You stopped it.")) // the person stops the crew, then fixes the app on a laptop
            time.pass(1_000)
            sha = laptop(crew, "Fix it by hand")
            time.pass(60_000)
            assertEquals(listOf("$sha pending $PENDING"), statusesOf(sha))
            crew.add(proved(laptopApp))
            crew.add(JobEvent.Done(laptopApp.hash))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(listOf("$sha pending $PENDING", "$sha success 4 of 4 checks proved on OnePlus 10T"), statusesOf(sha))
    }

    @Test(timeout = 20_000) fun aRefusalStatusGitHubRefusesForGoodIsTheLastStatusAsked() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        var lose = false
        var forbidden = false
        repo.fail = { when { it != "status" -> null; forbidden -> GitHubError.Failed(403, "Resource not accessible by personal access token"); lose -> { lose = false; GitHubError.Failed(0, "The connection to GitHub was lost.") }; else -> null } }
        var before = 0
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            laptop(crew, "Remove the page") { it - "index.html" }
            lose = true
            time.pass(60_000) // refused; its failure status is lost on the way
            assertFalse(lose)
            forbidden = true
            before = repo.count("status")
            crew.add(proved(apps[4], ok = false)) // a new test run of version 5: its status is due too
            time.pass(5 * 60_000)
            job.cancel()
        }
        assertEquals(REFUSED, s.notes.value[J])
        assertEquals("the refusal's, and none after GitHub refused the token", 1, repo.count("status") - before)
    }

    @Test(timeout = 20_000) fun aLaptopEditsLastStatusGitHubRefusesForGoodIsTheLastStatusAsked() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        var lose = false
        var forbidden = false
        repo.fail = { when { it != "status" -> null; forbidden -> GitHubError.Failed(403, "Resource not accessible by personal access token"); lose -> GitHubError.Failed(0, "The connection to GitHub was lost."); else -> null } }
        var before = 0
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            val sha = laptop(crew)
            time.pass(60_000)
            lose = true
            crew.add(JobEvent.Stopped("You stopped it.")) // its last status is lost on the way
            time.pass(1_000)
            assertEquals(sha, crew.view.commits[6])
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7")) // a hand edit on a phone, sent as row 7
            time.pass(1_000)
            assertEquals(7, crew.view.commits.size)
            lose = false
            forbidden = true
            before = repo.count("status")
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash)) // row 6's last status and row 7's are both due
            time.pass(5 * 60_000)
            job.cancel()
        }
        assertEquals(REFUSED, s.notes.value[J])
        assertEquals("row 6's, and none after GitHub refused the token", 1, repo.count("status") - before)
    }

    @Test fun everyGitHubNoteTheSamplesShowHasItsHindi() {
        val items = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values-hi/said.xml")).getElementsByTagName("item")
        val hindi = List(items.length) { items.item(it).textContent }
        val notes = Samples.all.values.flatMap { it.state.github.notes.values }
        assertTrue("the samples show a note", notes.isNotEmpty())
        assertEquals(emptyList<String>(), notes.filter { n -> translated(n, hindi).none { it in 'ऀ'..'ॿ' } })
    }

    @Test(timeout = 20_000) fun aLaptopEditWhoseRunEndsBeforeTheNextLookIsRecordedAndTheNextPhoneRowGoesOnTopOfIt() {
        val crew = Crew(five(repo.root)).also { it.finishAtOnce = true }
        lateinit var sha: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            sha = laptop(crew)
            time.pass(60_000) // the edit is taken, tested and done within the one pass: the job is over before and after it
            assertEquals(listOf("Change the label (from GitHub ${sha.take(7)})" to sha), crew.edits)
            time.pass(60_000)
            assertEquals("Pushed for row 6 with the laptop's commit", sha, crew.view.commits[6])
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7")) // a seventh row on a phone
            crew.add(JobEvent.Done(apps[5].hash))
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(sha, crew.view.commits[6])
        assertEquals("row 7 is written on top of the laptop's commit", sha, repo.commits.getValue(repo.written[6]).parent)
        assertEquals(repo.written[6], crew.view.commits[7])
        assertEquals(6, repo.count("write"))
    }

    @Test(timeout = 20_000) fun aLaptopCommitWinsOverAPhoneRowNotSentYetWhichIsLeftOffGitHub() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        lateinit var sha: String
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            sha = laptop(crew)
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 6")) // a sixth row on a phone, not sent yet
            crew.add(JobEvent.Done(apps[5].hash))
            time.pass(1_000)
            crew.add(proved(laptopApp))
            crew.add(JobEvent.Done(laptopApp.hash))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(null, s.notes.value[J])
        assertEquals(sha, crew.view.history()[6].from)
        assertEquals("row 6 is below the newest commit and has none: Not sent to GitHub", (1..5).associateWith { repo.written[it - 1] } + (7 to sha), crew.view.commits)
        assertEquals(5, repo.count("write"))
        val c = repo.written
        assertEquals(
            "row 6 has no commit, so it gets no status",
            listOf("${c[0]} success 4 of 4 checks proved on OnePlus 10T", "${c[2]} failure 0 of 4 checks proved on OnePlus 10T", "${c[4]} success 4 of 4 checks proved on OnePlus 10T", "$sha pending $PENDING", "$sha success 4 of 4 checks proved on OnePlus 10T"),
            repo.statuses,
        )
    }

    @Test(timeout = 20_000) fun aHistoryWithoutACommitToliKnowsGetsAFailureStatusWithTheReason() {
        repeat(3) { repo.push(mapOf("index.html" to "elsewhere $it"), "elsewhere $it") }
        val crew = Crew(five("f".repeat(40))) // linked to a first commit this repository does not have
        val s = sync(crew)
        runBlocking { val job = launch { s.run() }; time.pass(1_000); job.cancel() }
        assertEquals(DIVERGED, s.notes.value[J])
        assertEquals(listOf("${repo.head} failure $DIVERGED"), repo.statuses)
        assertEquals(0, repo.count("write"))
        assertEquals(emptyList<Pair<String, String>>(), crew.edits)
    }

    @Test fun pollsRunOnlyWhileToliIsInFront() {
        val crew = Crew(five(repo.root))
        inFront = false
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            val before = repo.count("head")
            time.pass(5 * 60_000)
            assertEquals("no poll in the background", before, repo.count("head"))
            inFront = true
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(5, repo.written.size)
        assertTrue(repo.notModified >= 1)
    }

    @Test(timeout = 20_000) fun aHundredLaptopCommitsOnAKnownOneAreTakenAsOneEditRatherThanTooMany() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            repeat(99) { repo.push(mapOf("index.html" to "laptop $it"), "laptop $it") }
            repo.push(mapOf("index.html" to "laptop 99"), "laptop 99") // the 100th; its 100th ancestor is Toli's commit 5
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(null, s.notes.value[J])
        assertEquals(listOf("laptop 99 (from GitHub ${repo.head.take(7)})" to repo.head), crew.edits)
    }

    @Test(timeout = 20_000) fun filesToliCannotReadGetAFailureStatusWithTheReason() {
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        repo.push(mapOf("link" to "x"), "a symbolic link")
        repo.fail = { if (it == "files") GitHubError.Unsupported("link is a symbolic link.") else null }
        runBlocking { val job = launch { s.run() }; time.pass(5 * 60_000); job.cancel() }
        assertEquals("link is a symbolic link.", s.notes.value[J])
        assertEquals(listOf("${repo.head} failure link is a symbolic link."), repo.statuses)
        assertEquals(0, repo.count("write"))
        assertEquals(1, repo.count("files"))
        assertEquals(emptyList<Pair<String, String>>(), crew.edits)
    }

    @Test fun aHeadSkippedWhileTheJobRunsIsLookedAtAgainWhenItEnds() {
        val crew = Crew(five(repo.root, done = false))
        var lost = false
        crew.lose = { n -> (n == 3 && !lost).also { if (it) lost = true } }
        runBlocking {
            runFor(crew, 20_000) // rows 1 to 3 are written while the job still runs; the wish for row 3 is lost
            val job = launch { sync(crew).run() } // a new start: GitHub's head is not in the log, and the job is not over
            time.pass(5 * 60_000)
            assertEquals(setOf(1, 2), crew.view.commits.keys)
            assertEquals("read once before the stop and once after the new start, not at each poll", 2, repo.count("files"))
            crew.add(JobEvent.Done(apps[4].hash))
            time.pass(1_000)
            job.cancel()
        }
        allOnGitHub(crew)
        assertEquals(5, repo.count("write"))
    }

    @Test fun aJobLinkedByAnotherPhoneOrWithoutATokenIsLeftAlone() {
        var asked = 0
        runBlocking {
            runFor(Crew(five(repo.root, by = "other")), 120_000, client = { asked++; repo })
            assertEquals("no job of this phone: the token is not even read", 0, asked)
            runFor(Crew(five(repo.root)), 120_000, client = { asked++; null })
        }
        assertTrue(asked > 0)
        assertEquals(emptyList<Pair<Long, String>>(), repo.calls)
    }

    @Test fun aRepositoryIsNamedAfterTheApp() {
        assertEquals("hostel-splitter", repoName("Hostel splitter"))
        assertEquals("tip-calc", repoName("  Tip -- Calc!! "))
        assertEquals("v1.2_beta", repoName("V1.2_beta"))
        assertEquals("toli-app", repoName("हिसाब किताब"))
        assertEquals("x".repeat(100), repoName("x".repeat(150)))
        assertEquals("x".repeat(100), repoName("  " + "x".repeat(150))) // the start is cleaned before the name is cut
        assertEquals("x".repeat(99), repoName("x".repeat(99) + " y"))
    }

    @Test fun aTakenNameGetsTheNextNumberAndTheFirstCommitIsTheBase() {
        repo.taken += listOf("counter", "counter-2")
        assertEquals("octo/counter-3", runBlocking { makeRepo(repo, "Counter") })
        assertEquals(listOf("create counter", "create counter-2", "create counter-3"), repo.calls.map { it.second })
        repo.taken += "x".repeat(100)
        assertEquals("octo/" + "x".repeat(98) + "-2", runBlocking { makeRepo(repo, "x".repeat(150)) }) // still at most 100 characters
    }

    @Test fun nineTakenNamesOrAnotherRefusalEndTheTry() {
        repo.taken += listOf("counter") + (2..9).map { "counter-$it" }
        assertThrows(GitHubError.Invalid::class.java) { runBlocking { makeRepo(repo, "Counter") } }
        assertEquals(9, repo.calls.size)
        repo.calls.clear()
        repo.fail = { GitHubError.Invalid("Repository creation failed. name is invalid") }
        assertThrows(GitHubError.Invalid::class.java) { runBlocking { makeRepo(repo, "Other") } }
        assertEquals(1, repo.calls.size)
    }

    @Test fun aForbiddenStatusStopsNeitherTheCommitsNorAnotherJob() {
        val other = Repo(time)
        repo.fail = { if (it == "status") GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
        val crew = Crew(five(repo.root), more = listOf(five(other.root, id = K, full = OTHER)))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        runBlocking { val job = launch { s.run() }; time.pass(10 * 60_000); job.cancel() }
        assertEquals("the second job's commits", 5, other.written.size)
        assertEquals(5, repo.written.size)
        assertEquals("a refused status is not asked again with the same token", 1, repo.count("status"))
        assertEquals(REFUSED, s.notes.value[J])
        assertEquals(3, other.statuses.size) // versions 1, 3 and 5 have a proof
        assertEquals((1..5).associateWith { other.written[it - 1] }, crew.view(K).commits)
        assertEquals(null, s.notes.value[K])
    }

    @Test fun aNewSignInTriesTheRefusedStatusesAgain() {
        var forbidden = true
        repo.fail = { if (it == "status" && forbidden) GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
        val crew = Crew(five(repo.root))
        var api: GitHubApi = Hub(mapOf(FULL to repo))
        val s = sync(crew, { api })
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            assertEquals(REFUSED, s.notes.value[J])
            forbidden = false // the person gives the token the permission
            time.pass(60_000)
            assertEquals(1, repo.count("status"))
            api = Hub(mapOf(FULL to repo)) // and signs in again: a new client
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(3, repo.statuses.size) // versions 1, 3 and 5 have a proof
        assertEquals(null, s.notes.value[J])
    }

    @Test fun aDeletedRepositoryShowsItsNoteAndBacksOffAloneWhileOtherJobsSync() {
        val other = Repo(time)
        val start = time.now
        repo.fail = { if (it == "head") GitHubError.NotFound() else null }
        val crew = Crew(five(repo.root), more = listOf(five(other.root, id = K, full = OTHER)))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        runBlocking { val job = launch { s.run() }; time.pass(10 * 60_000); job.cancel() }
        assertEquals("the second job's commits", 5, other.written.size)
        assertEquals(GONE, s.notes.value[J])
        assertEquals(listOf(0L, 30, 90, 210, 450), repo.calls.map { (it.first - start) / 1000 })
        assertEquals((1..5).associateWith { other.written[it - 1] }, crew.view(K).commits)
    }

    @Test fun aJobRelinkedAfterADeletedRepositoryMirrorsTheNewOneWithNoStaleNote() {
        val other = Repo(time)
        repo.fail = { if (it == "head") GitHubError.NotFound() else null }
        val crew = Crew(five(repo.root))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        runBlocking {
            val job = launch { s.run() }
            time.pass(5 * 60_000) // tried at 0, 30, 90 and 210 s; the next try would be at 450 s
            assertEquals(GONE, s.notes.value[J])
            crew.add(JobEvent.Unlinked(SELF)) // the person does what the note says
            crew.add(JobEvent.Linked(OTHER, SELF, other.root))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals((1..5).associateWith { other.written[it - 1] }, crew.view.commits)
        assertEquals(null, s.notes.value[J])
        assertEquals(3, other.statuses.size)
    }

    @Test fun aJobRelinkedToARepositoryMadeAgainUnderTheSameNameStartsAfresh() {
        val repos = mutableMapOf(FULL to repo)
        repo.fail = { if (it == "head") GitHubError.NotFound() else null }
        val crew = Crew(five(repo.root))
        val hub = Hub(repos)
        val s = sync(crew, { hub })
        val again = Repo(time, root = "1".repeat(40)) // deleted on GitHub and made again: a new first commit
        again.fail = { if (it == "head" && again.count("head") == 1) GitHubError.Failed(503, "GitHub answered 503.") else null }
        runBlocking {
            val job = launch { s.run() }
            time.pass(5 * 60_000)
            assertEquals(GONE, s.notes.value[J])
            repos[FULL] = again
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(FULL, SELF, again.root))
            time.pass(1_000)
            assertEquals("asked at once, not at the old back-off", 1, again.count("head"))
            assertEquals("the old repository's note is gone", null, s.notes.value[J])
            time.pass(60_000) // the new repository's own first back-off: 30 s
            job.cancel()
        }
        assertEquals((1..5).associateWith { again.written[it - 1] }, crew.view.commits)
    }

    @Test fun aJobRelinkedAfterARefusedStatusPostsTheNewRepositorysStatuses() {
        val other = Repo(time)
        repo.fail = { if (it == "status") GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
        val crew = Crew(five(repo.root))
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            assertEquals(REFUSED, s.notes.value[J])
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(OTHER, SELF, other.root)) // a repository the token may write statuses to
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(5, other.written.size)
        assertEquals(3, other.statuses.size)
        assertEquals(null, s.notes.value[J])
    }

    @Test fun aStatusOnARepositoryGitHubCannotFindShowsItsNoteAndIsNotAskedAgain() {
        repo.fail = { if (it == "status") GitHubError.NotFound() else null }
        val crew = Crew(five(repo.root))
        val s = sync(crew)
        runBlocking { val job = launch { s.run() }; time.pass(10 * 60_000); job.cancel() }
        assertEquals(5, repo.written.size)
        assertEquals(1, repo.count("status"))
        assertEquals(GONE, s.notes.value[J])
    }

    @Test fun aLinkedThatArrivesAfterTheWaitStillMakesTheNextLinkANewRepository() {
        val crew = Crew(five(repo.root, linked = false))
        val sent = ArrayList<String>()
        val l = linker(crew, lead = false, sent = sent)
        runBlocking {
            launch { l.link(repo, J, "Counter") }
            time.pass(60_000) // the wait ends before the Linked arrives
            crew.add(JobEvent.Linked("octo/counter", SELF, repo.root)) // late
            crew.add(JobEvent.Unlinked(SELF))
            launch { l.link(repo, J, "Counter") }
            time.pass(60_000)
        }
        assertEquals("the old repository holds the old history", listOf("octo/counter", "octo/counter-2"), sent)
    }

    @Test fun aSignOutForgetsTheRepositoryMade() {
        val crew = Crew(five(repo.root, linked = false))
        val sent = ArrayList<String>()
        val l = linker(crew, lead = false, sent = sent)
        runBlocking {
            launch { l.link(repo, J, "Counter") }
            time.pass(60_000)
            l.forget() // signed out, or signed in to another account
            launch { l.link(repo, J, "Counter") }
            time.pass(60_000)
        }
        assertEquals(listOf("octo/counter", "octo/counter-2"), sent)
    }

    private fun linker(crew: Crew, lead: Boolean = true, sent: MutableList<String> = ArrayList()) =
        Linker(crew.state, { job, full, base -> sent += full; if (lead) crew.add(JobEvent.Linked(full, SELF, base), job) }, time::wait)

    @Test fun aLostAnswerToTheFirstHeadIsAskedAgainAndLinksTheSameRepository() {
        val crew = Crew(five(repo.root, linked = false))
        repo.fail = { if (it == "head" && repo.count("head") == 1) GitHubError.Failed(0, "The connection to GitHub was lost.") else null }
        var result: Result<Unit>? = null
        runBlocking { launch { result = runCatching { linker(crew).link(repo, J, "Counter") } }; time.pass(10_000) }
        assertTrue("$result", result!!.isSuccess)
        assertEquals("octo/counter", crew.view.repo)
        assertEquals(repo.root, crew.view.base)
        assertEquals(listOf("create counter", "head", "head"), repo.calls.map { it.second })
        assertEquals("asked again two seconds later", 2_000L, repo.calls[2].first - repo.calls[1].first)
        runBlocking { linker(crew).link(repo, J, "Counter") } // a linked job is left alone
        assertEquals(3, repo.calls.size)
    }

    @Test fun aTapAfterLostAnswersLinksTheRepositoryAlreadyMade() {
        val crew = Crew(five(repo.root, linked = false))
        repo.fail = { if (it == "head" && repo.count("head") <= 3) GitHubError.Failed(0, "The connection to GitHub was lost.") else null }
        val l = linker(crew)
        var first: Result<Unit>? = null
        runBlocking {
            launch { first = runCatching { l.link(repo, J, "Counter") } }
            time.pass(10_000)
            assertTrue("three lost answers end the first tap: $first", first!!.isFailure)
            assertEquals("", crew.view.repo)
            launch { l.link(repo, J, "Counter") }
            time.pass(10_000)
        }
        assertEquals("octo/counter", crew.view.repo)
        assertEquals(listOf("create counter", "head", "head", "head", "head"), repo.calls.map { it.second })
    }

    @Test fun aTapBeforeTheLinkedArrivesMakesNothingNew() {
        val crew = Crew(five(repo.root, linked = false))
        val sent = ArrayList<String>()
        val l = linker(crew, lead = false, sent = sent) // a helper phone: the Lead appends the Linked later
        runBlocking {
            val first = launch { l.link(repo, J, "Counter") }
            time.pass(1_000)
            assertTrue("the first tap waits for the Linked", first.isActive)
            l.link(repo, J, "Counter") // a second tap meanwhile
            time.pass(60_000)
            assertTrue("and stops waiting after a while", first.isCompleted)
            launch { l.link(repo, J, "Counter") } // a tap after that
            time.pass(1_000)
            crew.add(JobEvent.Linked("octo/counter", SELF, repo.root))
            time.pass(1_000)
            assertEquals(listOf("create counter"), repo.calls.map { it.second }.filter { it.startsWith("create") })
            crew.add(JobEvent.Unlinked(SELF)) // unlinked; a new link makes a new repository
            launch { l.link(repo, J, "Counter") }
            time.pass(60_000)
        }
        assertEquals(listOf("octo/counter", "octo/counter", "octo/counter-2"), sent)
    }

    /** This phone's client while it publishes; null once signed out. */
    private var signedIn: GitHubApi? = repo

    /** Publishes job [J] for [ms] of virtual time: what it came to, or null while it still runs. */
    private fun publish(crew: Crew, ms: Long = 600_000, during: suspend () -> Unit = {}): Result<Publish>? {
        var out: Result<Publish>? = null
        runBlocking {
            val job = launch { out = runCatching { Publisher(crew.state, { signedIn }, { job, url -> published += "$job $url" }, time::wait).publish(J) } }
            during()
            time.pass(ms)
            job.cancel()
        }
        return out
    }
    private val published = ArrayList<String>()
    private fun pageReads(from: Long) = repo.calls.filter { it.second == "pages" }.map { it.first - from }
    /** A sixth version, edited by hand and on GitHub, that no test has proved yet. */
    private fun Crew.editedAndPushed() { add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 6")); add(JobEvent.Pushed(6, apps[5].hash, "%040x".format(6))) }

    @Test(timeout = 20_000) fun aProvedJobIsPublishedFromItsPrivateRepositoryOnceGitHubHasBuiltThePage() {
        val start = time.now
        repo.builds = listOf(null, "building", "built")
        assertEquals(Publish.Done, publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(listOf("$J $PAGE"), published)
        assertEquals(listOf("enablePages", "pages", "pages", "pages"), repo.calls.map { it.second })
        assertEquals("read at once, then every ten seconds", listOf(0L, 10_000L, 20_000L), pageReads(start))
    }

    @Test(timeout = 20_000) fun aPageBuiltAtThreeMinutesIsStillPublished() {
        val start = time.now
        repo.builds = List(18) { "building" } + "built"
        assertEquals(Publish.Done, publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(listOf("$J $PAGE"), published)
        assertEquals((0..18).map { it * 10_000L }, pageReads(start))
    }

    @Test(timeout = 20_000) fun aPageNotBuiltWithinThreeMinutesIsLeftForALaterTap() {
        val start = time.now
        repo.builds = List(19) { "building" } + "built"
        assertEquals(Publish.NotBuilt, publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(emptyList<String>(), published)
        assertEquals("the last read is at three minutes", (0..18).map { it * 10_000L }, pageReads(start))
    }

    @Test(timeout = 20_000) fun aRefusalToTurnPagesOnEndsWithGitHubsOwnWordsAndSendsNothingMore() {
        repo.fail = { if (it == "enablePages") GitHubError.Invalid("refused by GitHub") else null }
        assertEquals(Publish.Refused("refused by GitHub"), publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(listOf("enablePages"), repo.calls.map { it.second })
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun pagesThatAreOnAlreadyAreReadAndPublished() {
        repo.pagesOn = true // GitHub answers 409
        assertEquals(Publish.Done, publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(listOf("enablePages", "pages"), repo.calls.map { it.second })
        assertEquals(listOf("$J $PAGE"), published)
    }

    @Test(timeout = 20_000) fun aForbiddenPagesCallIsARefusalWithGitHubsOwnWords() {
        repo.fail = { if (it == "enablePages") GitHubError.Failed(403, "Resource not accessible by personal access token") else null } // a token without the Pages permission
        assertEquals(Publish.Refused("Resource not accessible by personal access token"), publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(listOf("enablePages"), repo.calls.map { it.second })
    }

    @Test(timeout = 20_000) fun aLostConnectionARateLimitASignInRefusalOrAServerErrorIsNotARefusalToTurnPagesOn() {
        val errors = listOf(
            GitHubError.Failed(0, "The connection to GitHub was lost."), GitHubError.RateLimited(0), GitHubError.Unauthorized(),
            GitHubError.Failed(399, "GitHub moved this repository."), GitHubError.Failed(500, "GitHub answered 500."),
        )
        for (e in errors) {
            repo.calls.clear()
            repo.fail = { if (it == "enablePages") e else null }
            assertEquals("$e reaches the Could not publish notice", e, publish(Crew(onGitHub(repo.root)))?.exceptionOrNull())
            assertEquals(listOf("enablePages"), repo.calls.map { it.second })
        }
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun aRepositoryGitHubCannotFindOrABadRequestIsARefusalWithGitHubsOwnWords() {
        for (e in listOf(GitHubError.NotFound(), GitHubError.Failed(400, "Problems parsing JSON"), GitHubError.Failed(499, "Client closed request"))) {
            repo.fail = { if (it == "enablePages") e else null }
            assertEquals(Publish.Refused(e.message.orEmpty()), publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        }
    }

    @Test(timeout = 20_000) fun anUnlinkWhileGitHubTurnsPagesOnSendsNothingMore() {
        val crew = Crew(onGitHub(repo.root))
        repo.fail = { if (it == "enablePages") crew.add(JobEvent.Unlinked(SELF)); null }
        assertEquals(Publish.Stopped, publish(crew)?.getOrThrow())
        assertEquals(listOf("enablePages"), repo.calls.map { it.second })
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun aNewerVersionNotProvedYetStopsThePublishWhileGitHubBuilds() {
        repo.builds = listOf("building", "built")
        val crew = Crew(onGitHub(repo.root))
        assertEquals(Publish.Stopped, publish(crew, during = { time.pass(5_000); crew.editedAndPushed() })?.getOrThrow())
        assertEquals(listOf("enablePages", "pages"), repo.calls.map { it.second })
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun aNewerVersionThatArrivesWhileGitHubAnswersIsNotRecordedAsThePage() {
        val crew = Crew(onGitHub(repo.root))
        repo.fail = { if (it == "pages") crew.editedAndPushed(); null }
        assertEquals(Publish.Stopped, publish(crew)?.getOrThrow())
        assertEquals(listOf("enablePages", "pages"), repo.calls.map { it.second })
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun aJobRelinkedToAnotherRepositoryWhileGitHubBuildsIsNotPublishedFromTheOldOne() {
        repo.builds = listOf("building", "built")
        val crew = Crew(onGitHub(repo.root))
        val relinked = suspend {
            time.pass(5_000)
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(OTHER, SELF, repo.root))
            crew.view.history().forEach { r -> crew.add(JobEvent.Pushed(r.n, r.version, "%040x".format(r.n))) }
        }
        assertEquals(Publish.Stopped, publish(crew, during = relinked)?.getOrThrow())
        assertEquals(listOf("enablePages", "pages"), repo.calls.map { it.second })
        assertEquals(emptyList<String>(), published)
        assertTrue("the relinked job is publishable, so only the repository tells them apart", publishable(crew.view, SELF))
    }

    @Test(timeout = 20_000) fun aJobLinkedFromAnotherPhoneIsNotPublishedFromThisOne() {
        assertEquals(Publish.Stopped, publish(Crew(onGitHub(repo.root, by = "other")))?.getOrThrow())
        assertEquals(emptyList<Pair<Long, String>>(), repo.calls)
        assertEquals(emptyList<String>(), published)
    }

    @Test fun publishIsOfferedOnlyOnThePhoneThatLinkedTheJob() {
        fun offered(view: JobView) = crewUi(Crew(view).state.value, Local(open = J), BrainUi.None, VoiceUi()) { "" }.job?.canPublish
        assertEquals(true, offered(onGitHub(repo.root)))
        assertEquals(false, offered(onGitHub(repo.root, by = "other")))
    }

    @Test(timeout = 20_000) fun aSignOutWhileGitHubBuildsThePageSendsNothingMore() {
        val start = time.now
        repo.builds = listOf("building")
        assertEquals(Publish.Stopped, publish(Crew(onGitHub(repo.root)), during = { time.pass(15_000); signedIn = null })?.getOrThrow())
        assertEquals(listOf(0L, 10_000L), pageReads(start))
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun aNewSignInWhileGitHubBuildsThePageSendsNothingMoreWithEitherToken() {
        repo.builds = listOf("building")
        val other = Repo(time)
        assertEquals(Publish.Stopped, publish(Crew(onGitHub(repo.root)), during = { time.pass(15_000); signedIn = other })?.getOrThrow())
        assertEquals(listOf("enablePages", "pages", "pages"), repo.calls.map { it.second })
        assertEquals(emptyList<Pair<Long, String>>(), other.calls)
    }

    @Test(timeout = 20_000) fun aPhoneThatIsSignedOutPublishesNothing() {
        signedIn = null
        assertEquals(Publish.Stopped, publish(Crew(onGitHub(repo.root)))?.getOrThrow())
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun anUnlinkWhileGitHubBuildsThePageSendsNothingMore() {
        repo.builds = listOf("building")
        val crew = Crew(onGitHub(repo.root))
        assertEquals(Publish.Stopped, publish(crew, during = { time.pass(25_000); crew.add(JobEvent.Unlinked(SELF)) })?.getOrThrow())
        assertEquals(listOf("enablePages", "pages", "pages", "pages"), repo.calls.map { it.second })
        assertEquals(emptyList<String>(), published)
    }

    @Test(timeout = 20_000) fun aJobThatIsNotReadyToPublishSendsNothing() {
        assertEquals(Publish.Stopped, publish(Crew(five(repo.root)))?.getOrThrow())
        assertEquals(emptyList<Pair<Long, String>>(), repo.calls)
    }

    @Test fun onlyALinkedJobWhoseNewestVersionIsProvedAndOnGitHubIsPublished() {
        val ready = onGitHub(repo.root)
        assertTrue(publishable(ready, SELF))
        assertFalse("no row on GitHub", publishable(five(repo.root), SELF))
        assertFalse("the newest row is not on GitHub", publishable(onGitHub(repo.root, upTo = 4), SELF))
        assertFalse("published already", publishable(ready + JobEvent.Published(PAGE), SELF))
        assertFalse("unlinked", publishable(ready + JobEvent.Unlinked(SELF), SELF))
        assertFalse("its newest test run failed", publishable(ready + proved(apps[4], ok = false), SELF))
        val edited = ready + JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 6")
        assertFalse("a newer version is not proved", publishable(edited + JobEvent.Pushed(6, apps[5].hash, "%040x".format(6)), SELF))
        assertFalse("linked from another phone", publishable(onGitHub(repo.root, by = "other"), SELF))
    }

    // ---- Task 8: issues become requests ----

    /** Versions the crew makes for an issue: the page gains a Clear button. */
    private val fixes = (7..9).map { AppBundle(mapOf("index.html" to "<html><head><title>t</title></head><body>v$it <button>Clear</button></body></html>", "app.js" to "// v$it")) }
    private fun issue(n: Int, by: String = "OWNER", title: String = "Add a Clear button", body: String = "A button that empties every field.") = Issue(n, title, body, by)
    private fun requestOf(i: Issue) = "#${i.number} ${i.title}\n\n${i.body}"
    private val branch3 = "toli/issue-3"

    /** The crew's run for a change: checks and a plan, then [builds] (a build, then its self-repair, each a row), a proof of the last, then Done, or [stopped]. Time passes after each entry, so the sync sees every row as it comes. */
    private suspend fun answers(crew: Crew, builds: List<AppBundle>, stopped: String? = null) {
        val run = listOf(
            JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1),
            JobEvent.Planned("Counter", listOf("one"), "m", 1),
        ) + builds.map { JobEvent.Built(it.hash, it, "a", "build", "m1", 1) } + proved(builds.last(), ok = stopped == null) +
            (if (stopped == null) JobEvent.Done(builds.last().hash) else JobEvent.Stopped(stopped))
        for (e in run) { crew.add(e); time.pass(1_000) }
    }

    /** Issue 3 taken and answered with a pull request of [builds].last(); the sync is left running. */
    private suspend fun CoroutineScope.answered(crew: Crew, builds: List<AppBundle> = listOf(fixes[0])) = launch { sync(crew).run() }.also {
        time.pass(1_000)
        answers(crew, builds)
        time.pass(1_000)
    }

    @Test(timeout = 20_000) fun anOwnersIssueOnAFinishedJobBecomesAChangeAnsweredWithAPullRequestOfTheVersionThatPassed() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        var atPull = emptyList<String>()
        repo.fail = { if (it == "pull") atPull = repo.statuses.toList(); null }
        lateinit var main: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            main = repo.head
            assertEquals(listOf(3 to STARTED), repo.comments)
            assertEquals(listOf(J to requestOf(issue(3))), crew.changes)
            answers(crew, listOf(fixes[0], fixes[1])) // rows 6 and 7
            time.pass(1_000)
            job.cancel()
        }
        assertEquals("nothing of the issue is on main", main, repo.head)
        assertEquals(5, repo.written.size)
        assertEquals(setOf(1, 2, 3, 4, 5), crew.view.commits.keys)
        val row = crew.view.history().last()
        assertEquals(7, row.n)
        val c = repo.commits.getValue(repo.branches.getValue(branch3))
        assertEquals("on main's head", main, c.parent)
        assertEquals(repoFiles(crew.view, row, "OnePlus 10T"), c.files)
        assertEquals(commitMessage(row, "OnePlus 10T"), c.message)
        val pr = repo.pulls.single()
        assertEquals(listOf(branch3, "main", "Fixes #3"), listOf(pr.head, pr.base, pr.title))
        assertTrue(pr.body, pr.body.startsWith("Fixes #3\n\n"))
        assertTrue(pr.body, "Tested on the phones: 4 of 4 checks proved on OnePlus 10T, 1 Jan 1970, 00:00 UTC." in pr.body) // the Done's time
        assertTrue(pr.body, checks.all { "- ${it.title}\n" in pr.body + "\n" })
        assertEquals(listOf(3 to STARTED, 3 to opened(pr.number)), repo.comments)
        val sha = repo.branches.getValue(branch3)
        assertEquals("a success status on the branch's commit, before the pull request", listOf("$sha success 4 of 4 checks proved on OnePlus 10T"), atPull.filter { it.startsWith("$sha ") })
        assertTrue(pr.body, "Commit status: https://github.com/$FULL/commit/$sha" in pr.body)
    }

    @Test(timeout = 20_000) fun anIssueWhoseChangeStopsGetsTheReasonAndNoPullRequest() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]), stopped = "It still failed after 3 rounds of fixes.")
            time.pass(3 * 60_000)
            job.cancel()
            runFor(crew, 2 * 60_000) // a new start says nothing more
        }
        assertEquals(listOf(3 to STARTED, 3 to STOPPED + "It still failed after 3 rounds of fixes."), repo.comments)
        assertEquals(0, repo.count("pull"))
        assertTrue(repo.branches.isEmpty())
        assertEquals(5, repo.written.size)
    }

    /** Review Focus 5: an issue's text becomes a model request, so only the owner's, a member's or a collaborator's is taken. */
    @Test(timeout = 20_000) fun issuesByStrangersOrContributorsAreIgnored() {
        val crew = Crew(five(repo.root))
        repo.issues += listOf("NONE", "CONTRIBUTOR", "FIRST_TIME_CONTRIBUTOR", "FIRST_TIMER", "MANNEQUIN", "", "owner").mapIndexed { i, who -> issue(i + 1, by = who) }
        runBlocking { runFor(crew, 5 * 60_000) }
        assertTrue("the list was read", repo.count("issues") >= 5)
        assertEquals(emptyList<Pair<Int, String>>(), repo.comments)
        assertEquals(emptyList<Pair<String, String>>(), crew.changes)
        assertEquals("nothing is kept", "", stored)
    }

    @Test(timeout = 20_000) fun anIssueByTheOwnerAMemberOrACollaboratorIsTakenAndAStrangersOlderOneIsNot() {
        for (who in listOf("OWNER", "MEMBER", "COLLABORATOR")) {
            val r = Repo(time)
            stored = ""
            val crew = Crew(five(r.root))
            r.issues += listOf(issue(1, by = "NONE"), issue(2, by = "CONTRIBUTOR"), issue(4, by = who))
            runBlocking { runFor(crew, 1_000) { r } }
            assertEquals(who, listOf(4 to STARTED), r.comments)
            assertEquals(who, listOf(J to requestOf(issue(4))), crew.changes)
        }
    }

    @Test(timeout = 20_000) fun oneIssueAtATimePerJob() {
        val crew = Crew(five(repo.root))
        val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
        repo.issues += listOf(issue(3), reset)
        repo.fail = { if (it == "pull") GitHubError.Failed(0, "The connection to GitHub was lost.") else null }
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]))
            time.pass(3 * 60_000) // the job is finished, and issue 3 waits for its pull request
            assertEquals(listOf(J to requestOf(issue(3))), crew.changes)
            repo.fail = { null }
            time.pass(45_000) // the pull request opens when the back-off has passed
            assertEquals(1, repo.pulls.size)
            assertEquals(1, crew.changes.size)
            time.pass(60_000) // the next poll takes issue 4
            job.cancel()
        }
        assertEquals(listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
        assertEquals("the branch is made once", 1, repo.count("branch $branch3"))
        assertEquals("and read once, before it was made", 1, repo.count("head $branch3"))
        assertEquals(1, repo.pulls.size)
        assertTrue("the Done's time, not the pull request's", "1 Jan 1970, 00:00 UTC." in repo.pulls.single().body)
    }

    @Test(timeout = 20_000) fun anAnsweredIssueIsNotTakenAgainAlsoAfterARestart() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3) // it stays open until the pull request is merged
        runBlocking {
            answered(crew).let { time.pass(5 * 60_000); it.cancel() }
            val before = repo.count("issues")
            runFor(crew, 5 * 60_000) // a new start, with what the phone kept
            assertTrue("the list was read again", repo.count("issues") > before)
        }
        assertEquals(listOf(J to requestOf(issue(3))), crew.changes)
        assertEquals(2, repo.comments.size)
        assertEquals(1, repo.pulls.size)
    }

    @Test(timeout = 20_000) fun theRowsOfAnIssueStayOffMainThroughARestartWhileItsChangeRuns() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        lateinit var main: String
        runBlocking {
            val a = launch { sync(crew).run() }
            time.pass(1_000)
            main = repo.head
            crew.add(JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1))
            crew.add(JobEvent.Built(fixes[0].hash, fixes[0], "a", "build", "m1", 1)) // row 6
            crew.add(proved(fixes[0], ok = false))
            time.pass(1_000)
            assertEquals(5, repo.written.size)
            a.cancel() // the app is closed while the crew works
            val b = launch { sync(crew).run() }
            time.pass(1_000)
            crew.add(JobEvent.Built(fixes[1].hash, fixes[1], "a", "repair", "m1", 1)) // row 7
            time.pass(1_000)
            crew.add(proved(fixes[1]))
            crew.add(JobEvent.Done(fixes[1].hash))
            time.pass(1_000)
            b.cancel()
        }
        assertEquals(main, repo.head)
        assertEquals(5, repo.written.size)
        assertEquals(repoFiles(crew.view, crew.view.history().last(), "OnePlus 10T"), repo.commits.getValue(repo.branches.getValue(branch3)).files)
        assertTrue("the proof of the version that passed", "4 of 4 checks proved" in repo.pulls.single().body)
    }

    @Test(timeout = 20_000) fun aPhoneEditWhileThePullRequestIsOpenGoesToMainWithTheIssuesChange() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        lateinit var main: String
        val edit = AppBundle(fixes[0].files + ("app.js" to "// edited on a phone")) // made from the issue's version
        runBlocking {
            val job = answered(crew)
            main = repo.head
            assertEquals(1, repo.pulls.size)
            crew.add(JobEvent.Edited(edit.hash, edit, "a", "edit 7"))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(6, repo.written.size)
        val c = repo.commits.getValue(repo.head)
        assertEquals(repo.written[4], c.parent)
        assertEquals(main, c.parent)
        assertEquals(repoFiles(crew.view, crew.view.history().first { it.n == 7 }, "OnePlus 10T"), c.files)
        assertTrue("<button>Clear</button>" in c.files.getValue("index.html"))
        assertEquals("row 6 is only on the issue's branch", setOf(1, 2, 3, 4, 5, 7), crew.view.commits.keys)
    }

    @Test(timeout = 20_000) fun aMergedPullRequestIsRecordedWithoutAnEdit() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        lateinit var merge: String
        runBlocking {
            val job = answered(crew)
            merge = repo.merge(branch3)
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(emptyList<Pair<String, String>>(), crew.edits)
        assertEquals(merge, crew.view.commits[6])
        assertEquals("nothing is written to main", 5, repo.count("write"))
        assertEquals(listOf("$merge success 4 of 4 checks proved on OnePlus 10T"), statusesOf(merge))
    }

    @Test(timeout = 20_000) fun anIssueWaitsWhileTheJobRunsOrIsStoppedAndIsTakenOnceItIsFinished() {
        val crew = Crew(five(repo.root, done = false))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(2 * 60_000)
            assertEquals("not asked while the job runs", 0, repo.count("issues"))
            crew.add(JobEvent.Stopped("You stopped it."))
            time.pass(2 * 60_000)
            assertEquals("nor while it is stopped", 0, repo.count("issues"))
            crew.add(JobEvent.Done(apps[4].hash))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(listOf(J to requestOf(issue(3))), crew.changes)
    }

    @Test(timeout = 20_000) fun aNewRequestDuringTheIssuesChangeEndsItWithACommentAndThePersonsRowsGoToMain() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            crew.add(JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1))
            crew.add(JobEvent.Built(fixes[0].hash, fixes[0], "a", "build", "m1", 1)) // row 6, for the issue
            time.pass(1_000)
            crew.add(JobEvent.Pinned("make it count down", sha256("make it count down"))) // the person's own request
            time.pass(1_000)
            answers(crew, listOf(fixes[1])) // row 7
            time.pass(2 * 60_000)
            job.cancel()
        }
        assertEquals(listOf(3 to STARTED, 3 to REPLACED), repo.comments)
        assertEquals(0, repo.count("pull"))
        assertTrue(repo.branches.isEmpty())
        assertEquals(setOf(1, 2, 3, 4, 5, 7), crew.view.commits.keys)
        assertEquals(listOf(J to requestOf(issue(3))), crew.changes)
    }

    @Test(timeout = 20_000) fun aBranchWhoseAnswerWasLostIsTheOneThePullRequestIsOpenedFrom() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        var lost = false
        repo.lostBranch = { if (!lost) { lost = true; throw GitHubError.Failed(0, "The connection to GitHub was lost.") } }
        runBlocking { answered(crew).let { time.pass(60_000); it.cancel() } }
        assertEquals(1, repo.count("branch $branch3"))
        assertEquals(branch3, repo.pulls.single().head)
        assertEquals(opened(repo.pulls.single().number), repo.comments.last().second)
    }

    @Test(timeout = 20_000) fun aPullRequestThatIsOpenAlreadyEndsTheIssueWithoutAnotherComment() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        // unverified: GitHub's words for a second pull request from one branch, recorded nowhere
        repo.fail = { if (it == "pull") GitHubError.Invalid("Validation Failed A pull request already exists for octo:toli/issue-3.") else null }
        runBlocking {
            answered(crew).let { time.pass(3 * 60_000); it.cancel() }
            runFor(crew, 2 * 60_000) // a new start
        }
        assertEquals("asked once", 1, repo.count("pull"))
        assertEquals(listOf(3 to STARTED), repo.comments)
    }

    // review F2: the pass writes row 1, and the link or the token goes while GitHub answers; row 2 must not be written
    @Test(timeout = 20_000) fun anUnlinkInsideAWriteStopsTheRestOfThePass() {
        val crew = Crew(five(repo.root))
        var cut = false
        repo.fail = { if (it == "write" && !cut) { cut = true; crew.add(JobEvent.Unlinked(SELF)) }; null }
        runBlocking { runFor(crew, 1_000) }
        assertTrue(cut)
        assertEquals(1, repo.count("write"))
    }

    @Test(timeout = 20_000) fun aSignOutInsideAWriteStopsTheRestOfThePass() {
        val crew = Crew(five(repo.root))
        var out = false
        repo.fail = { if (it == "write" && !out) out = true; null }
        runBlocking { runFor(crew, 1_000) { if (out) null else repo } }
        assertTrue(out)
        assertEquals(1, repo.count("write"))
    }

    @Test(timeout = 20_000) fun anUnlinkWhileGitHubAnswersSendsNothingMore() {
        for (kind in listOf("issues", "comment", "head $branch3", "branch $branch3", "status", "pull")) {
            val r = Repo(time)
            stored = ""
            val crew = Crew(five(r.root))
            r.issues += issue(3)
            var unlinked = false
            r.fail = { if (it == kind && !unlinked && (kind != "status" || r.branches.isNotEmpty())) { unlinked = true; crew.add(JobEvent.Unlinked(SELF)) }; null }
            runBlocking {
                val job = launch { sync(crew) { r }.run() }
                time.pass(1_000)
                if (crew.view.repo.isNotEmpty()) answers(crew, listOf(fixes[0]))
                time.pass(3 * 60_000)
                job.cancel()
            }
            assertTrue(kind, unlinked)
            assertEquals(kind, kind, r.calls.last().second)
            if (kind != "comment") assertEquals(kind, if (kind == "issues") emptyList() else listOf(J to requestOf(issue(3))), crew.changes)
            else assertEquals(kind, emptyList<Pair<String, String>>(), crew.changes)
        }
    }

    @Test(timeout = 20_000) fun aChangeLostWithTheAppIsSentAgainAndARequestSentTwiceIsOneRun() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        crew.loseChanges = true
        runBlocking {
            runFor(crew, 3 * 60_000) // the wish never reaches the Lead; this start does not send it again
            assertEquals(1, crew.changes.size)
            assertEquals(1, repo.comments.size)
            crew.loseChanges = false
            val job = launch { sync(crew).run() } // a new start
            time.pass(61_000)
            assertEquals(2, crew.changes.size)
            crew.add(JobEvent.Pinned(requestOf(issue(3)), sha256(requestOf(issue(3))))) // the first wish after all, late
            time.pass(1_000)
            answers(crew, listOf(fixes[0]))
            time.pass(1_000)
            job.cancel()
        }
        assertEquals("sent again, not taken again", listOf(3 to STARTED, 3 to opened(repo.pulls.single().number)), repo.comments)
    }

    @Test(timeout = 20_000) fun anIssueWaitsWhileALaptopCommitIsNotTakenIn() {
        val crew = Crew(five(repo.root))
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            laptop(crew)
            crew.refuseEdits = true // the Lead does not take it yet
            repo.issues += issue(3)
            time.pass(3 * 60_000)
            job.cancel()
        }
        assertEquals("the laptop's commit was sent", 1, crew.edits.size)
        assertEquals(emptyList<Pair<String, String>>(), crew.changes)
        assertEquals(emptyList<Pair<Int, String>>(), repo.comments)
    }

    @Test(timeout = 20_000) fun anIssuesBranchWaitsWhileALaptopCommitOnMainIsNotTakenIn() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            laptop(crew) // while the crew works on the issue
            crew.refuseEdits = true
            answers(crew, listOf(fixes[0]))
            time.pass(3 * 60_000)
            job.cancel()
        }
        assertEquals("the laptop's commit was sent", 1, crew.edits.size)
        assertTrue(repo.branches.isEmpty())
        assertEquals(0, repo.count("pull"))
    }

    @Test(timeout = 20_000) fun aForbiddenIssueListShowsTheTokenNoteAndHoldsUpNoCommit() {
        val crew = Crew(five(repo.root))
        repo.fail = { if (it == "issues") GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            assertEquals(ISSUES_REFUSED, s.notes.value[J])
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 6"))
            time.pass(1_000)
            assertEquals("at once, with no back-off", 6, repo.written.size)
            assertEquals("still shown", ISSUES_REFUSED, s.notes.value[J])
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aLongIssueIsCutAsAPersonsRequestIsAndItsChangeIsStillAnswered() {
        val crew = Crew(five(repo.root))
        val long = issue(3, body = "Make it so. ".repeat(500))
        repo.issues += long
        runBlocking { answered(crew).cancel() }
        assertEquals(listOf(J to requestOf(long).take(MAX_REQUEST).trim()), crew.changes)
        assertEquals(1, repo.pulls.size)
    }

    @Test(timeout = 20_000) fun theIssueListIsAskedAtMostOnceAMinuteWhileAnotherJobsEntriesWakeTheSync() {
        val other = Repo(time, first = 1000)
        val crew = Crew(five(repo.root), more = listOf(five(other.root, id = K, full = OTHER, done = false)))
        runBlocking {
            val hub = Hub(mapOf(FULL to repo, OTHER to other)) // one client, as Controller keeps one
            val job = launch { sync(crew) { hub }.run() }
            repeat(10) { crew.add(JobEvent.Styled(Theme(), "a"), K); time.pass(1_000) }
            assertEquals(1, repo.count("issues"))
            time.pass(60_000)
            assertEquals(2, repo.count("issues"))
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aRestoredVersionWhosePushWasNotHeardIsTakenBackAsItsOwnRowNotTheIssuesRow() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        var lost = false
        runBlocking {
            val job = answered(crew, listOf(fixes[0], fixes[1])) // rows 6 and 7, on the issue's branch
            crew.lose = { n -> n == 8 && !lost.also { lost = true } } // GitHub took row 8; its answer never reached the Lead
            crew.add(JobEvent.Edited(fixes[0].hash, fixes[0], "a", "Restored version 6")) // row 8, with the version of issue row 6
            crew.add(proved(fixes[0]))
            crew.add(JobEvent.Done(fixes[0].hash)) // the crew tested it again
            time.pass(15_000)
            time.pass(60_000) // the next poll finds row 8's commit on main (G23)
            job.cancel()
        }
        assertTrue(lost)
        assertEquals(6, repo.written.size)
        assertEquals(mapOf(8 to repo.head), crew.view.commits.filterKeys { it > 5 })
        assertEquals("row 8 is not written again", 6, repo.count("write"))
    }

    @Test(timeout = 20_000) fun aPersonsEarlierRequestInTheIssuesWordsIsNotTakenForTheIssuesRun() {
        val crew = Crew(five(repo.root))
        val i = issue(3)
        crew.add(JobEvent.Pinned(requestOf(i), sha256(requestOf(i)))) // typed on a phone before the issue was opened
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0])) // row 6, the person's
            time.pass(1_000)
            assertEquals(6, repo.written.size)
            repo.issues += i
            time.pass(2 * 60_000) // taken at a later poll
            assertEquals(listOf(J to requestOf(i)), crew.changes)
            time.pass(60_000)
            assertTrue("no answer before the crew ran", repo.branches.isEmpty())
            answers(crew, listOf(fixes[1])) // row 7
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(repoFiles(crew.view, crew.view.history().last(), "OnePlus 10T"), repo.commits.getValue(repo.branches.getValue(branch3)).files)
        assertEquals(6, repo.written.size)
    }

    @Test(timeout = 20_000) fun aNewRepositoryGetsTheIssuesRowsTakesItsOwnIssue3AndShowsNoNoteOfTheOldOne() {
        val other = Repo(time, root = "1".repeat(40), first = 0x100)
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        val reset = issue(3, title = "Add a Reset button", body = "Back to zero.")
        other.issues += reset
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        val s = sync(crew, { hub })
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0])) // row 6, on the old repository's branch
            time.pass(1_000)
            assertEquals(1, repo.pulls.size)
            repo.fail = { if (it == "issues") GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
            time.pass(60_000)
            assertEquals(ISSUES_REFUSED, s.notes.value[J])
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(OTHER, SELF, other.root))
            time.pass(1_000)
            assertEquals("row 6 goes to the new repository's main", 6, other.written.size)
            assertEquals("the old repository's note is gone", null, s.notes.value[J])
            time.pass(60_000)
            job.cancel()
        }
        assertEquals(listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
        assertEquals(listOf(3 to STARTED), other.comments)
    }

    @Test(timeout = 20_000) fun aPullRequestAndItsCommentThatFailAreTriedAgainFromWhereTheyStoppedAlsoAfterARestart() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        val lost = GitHubError.Failed(0, "The connection to GitHub was lost.")
        repo.fail = { if (it == "pull" && repo.count("pull") == 1 || it == "comment" && repo.count("comment") in 2..3) lost else null }
        runBlocking {
            answered(crew).cancel() // the branch is made, the pull request fails, and the app is closed
            val b = launch { sync(crew).run() } // a new start: the pull request opens; its comment fails
            time.pass(61_000) // and fails again at the next poll
            b.cancel()
            assertEquals(1, repo.pulls.size)
            runFor(crew, 1_000) // another start: the comment
        }
        assertEquals("the branch is read and made once", listOf(1, 1), listOf(repo.count("head $branch3"), repo.count("branch $branch3")))
        assertEquals(2, repo.count("pull"))
        assertEquals(1, repo.pulls.size)
        assertEquals(listOf(3 to STARTED, 3 to opened(100)), repo.comments)
    }

    @Test(timeout = 20_000) fun aPullRequestGitHubRefusesForAnotherReasonIsAskedAgainAndTheIssueStaysOpen() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        repo.fail = { if (it == "pull" && repo.count("pull") == 1) GitHubError.Invalid("Validation Failed") else null }
        runBlocking { answered(crew).let { time.pass(60_000); it.cancel() } }
        assertEquals(2, repo.count("pull"))
        assertEquals(listOf(3 to STARTED, 3 to opened(repo.pulls.single().number)), repo.comments)
    }

    @Test(timeout = 20_000) fun aRequestTypedWhileGitHubListsTheIssuesKeepsThemWaiting() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        var typed = false
        repo.fail = { if (it == "issues" && !typed) { typed = true; crew.add(JobEvent.Pinned("make it count down", sha256("make it count down"))) }; null }
        runBlocking { runFor(crew, 3 * 60_000) }
        assertTrue(typed)
        assertEquals(emptyList<Pair<Int, String>>(), repo.comments)
        assertEquals(emptyList<Pair<String, String>>(), crew.changes)
    }

    @Test(timeout = 20_000) fun theIssuesBranchIsMadeOnTheCommitItsRunStartedFromAlsoWhenAPhoneEditReachedMainFirst() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        val edit = AppBundle(fixes[0].files + ("app.js" to "// edited on a phone"))
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            crew.add(JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1))
            crew.add(JobEvent.Built(fixes[0].hash, fixes[0], "a", "build", "m1", 1)) // row 6, for the issue
            crew.add(proved(fixes[0]))
            time.pass(1_000)
            crew.add(JobEvent.Done(fixes[0].hash))
            crew.add(JobEvent.Edited(edit.hash, edit, "a", "edit 7")) // before the sync looks again
            time.pass(1_000)
            job.cancel()
        }
        assertEquals(6, repo.written.size)
        val c = repo.commits.getValue(repo.branches.getValue(branch3))
        assertEquals("G38: so the pull request does not take the edit out again", repo.written[4], c.parent)
        assertEquals("the version that passed, not the edit", repoFiles(crew.view, crew.view.history().first { it.n == 6 }, "OnePlus 10T"), c.files)
    }

    @Test(timeout = 20_000) fun aTokenGitHubNoLongerKnowsWhenItListsTheIssuesStopsTheLoop() {
        val crew = Crew(five(repo.root))
        repo.fail = { if (it == "issues") GitHubError.Unauthorized() else null }
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(60_000)
            assertTrue("run returned", job.isCompleted)
        }
    }

    @Test(timeout = 20_000) fun aForbiddenIssueListShowsItsNoteAtOnceAndIsAskedAgainOnlyAfterANewSignIn() {
        val crew = Crew(five(repo.root))
        var api: GitHubApi = Hub(mapOf(FULL to repo))
        runBlocking {
            runFor(crew, 2 * 60_000) { api } // every row is on GitHub
            repo.fail = { if (it == "issues") GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
            val s = sync(crew, { api })
            val job = launch { s.run() } // a new start with nothing to send: nothing wakes the sync before the next poll
            time.pass(1_000)
            assertEquals(ISSUES_REFUSED, s.notes.value[J])
            repo.fail = { null } // the person gives the token the permission
            val asked = repo.count("issues")
            time.pass(2 * 60_000)
            assertEquals("not asked again with the same token, as refused statuses are not", asked, repo.count("issues"))
            assertEquals(ISSUES_REFUSED, s.notes.value[J])
            api = Hub(mapOf(FULL to repo)) // a new sign-in
            time.pass(61_000)
            assertEquals(null, s.notes.value[J])
            assertTrue(repo.count("issues") > asked)
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aNewSignInTakesTheIssueNoteAwayWhileTheJobRuns() {
        val crew = Crew(five(repo.root))
        repo.fail = { if (it == "issues") GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
        var api: GitHubApi = Hub(mapOf(FULL to repo))
        val s = sync(crew, { api })
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            assertEquals(ISSUES_REFUSED, s.notes.value[J])
            crew.add(JobEvent.Pinned("make it count down", sha256("make it count down"))) // the job runs, so its issues are not listed
            repo.fail = { null }
            api = Hub(mapOf(FULL to repo)) // signed in again, with the Issues permission
            time.pass(60_000)
            assertEquals(null, s.notes.value[J])
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aRelinkWhileGitHubAnswersSendsNothingMoreToTheOldRepository() {
        for (kind in listOf("comment", "head $branch3", "branch $branch3", "status", "pull")) {
            val r = Repo(time)
            val o = Repo(time, root = "1".repeat(40), first = 0x100)
            val hub = Hub(mapOf(FULL to r, OTHER to o))
            stored = ""
            val crew = Crew(five(r.root))
            r.issues += issue(3)
            var relinked = false
            r.fail = { if (it == kind && !relinked && (kind != "status" || r.branches.isNotEmpty())) { relinked = true; crew.add(JobEvent.Unlinked(SELF)); crew.add(JobEvent.Linked(OTHER, SELF, o.root)) }; null }
            runBlocking {
                val job = launch { sync(crew) { hub }.run() }
                time.pass(1_000)
                if (kind != "comment") answers(crew, listOf(fixes[0]))
                time.pass(3 * 60_000)
                job.cancel()
            }
            assertTrue(kind, relinked)
            assertEquals(kind, kind, r.calls.last().second)
            if (kind == "comment") assertEquals(kind, emptyList<Pair<String, String>>(), crew.changes)
        }
    }

    @Test(timeout = 20_000) fun anIssueWhoseRepositoryWasReplacedDuringItsRunIsNotAnsweredInTheNewOne() {
        val other = Repo(time, root = "1".repeat(40), first = 0x100)
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        runBlocking {
            val job = launch { sync(crew, { hub }).run() }
            time.pass(1_000)
            assertEquals(1, crew.changes.size)
            crew.add(JobEvent.Unlinked(SELF))
            crew.add(JobEvent.Linked(OTHER, SELF, other.root)) // while the crew works on the issue
            time.pass(1_000)
            answers(crew, listOf(fixes[0]))
            time.pass(2 * 60_000)
            job.cancel()
        }
        assertTrue(other.branches.isEmpty())
        assertEquals(0, other.count("pull"))
        assertEquals(emptyList<Pair<Int, String>>(), other.comments)
        assertEquals("row 6 goes to the new repository like any row", 6, other.written.size)
    }

    // ---- Task 8 fix round 1 ----

    @Test(timeout = 20_000) fun aLaptopCommitOnMainDuringTheIssuesRunIsKeptByThePullRequest() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        lateinit var lap: String
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            assertEquals(1, crew.changes.size)
            lap = laptop(crew) // a collaborator pushes from a laptop while the crew works on the issue
            answers(crew, listOf(fixes[0])) // row 6, Done; the laptop commit is then taken in as row 7
            time.pass(1_000)
            crew.add(proved(laptopApp))
            crew.add(JobEvent.Done(laptopApp.hash)) // the crew tests the laptop's edit
            time.pass(61_000)
            job.cancel()
        }
        assertEquals("the laptop commit stays main's head", lap, repo.head)
        val br = repo.commits.getValue(repo.branches.getValue(branch3))
        assertEquals("on the commit the issue's run started from (G38)", repo.written[4], br.parent)
        assertFalse("so the pull request merges three ways and keeps the laptop's change", lap in generateSequence(br.parent) { repo.commits.getValue(it).parent })
        assertEquals(repoFiles(crew.view, crew.view.history().first { it.n == 6 }, "OnePlus 10T"), br.files)
        assertEquals(1, repo.pulls.size)
    }

    /** Ruling G40: a start row that is only on another issue's branch is walked back to the newest row on GitHub. */
    @Test(timeout = 20_000) fun anIssueWhoseRunStartedFromAnotherIssuesUnmergedVersionIsBranchedFromTheNewestRowOnGitHub() {
        val crew = Crew(five(repo.root))
        val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
        repo.issues += listOf(issue(3), reset)
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0])) // row 6, for issue 3: its pull request opens
            time.pass(61_000) // issue 4 is taken
            assertEquals(listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
            answers(crew, listOf(fixes[1])) // row 7, made from row 6, which is only on issue 3's branch
            time.pass(61_000)
            job.cancel()
        }
        val br = repo.commits.getValue(repo.branches.getValue("toli/issue-4"))
        assertEquals("row 5's commit, not waiting for issue 3's merge", repo.written[4], br.parent)
        assertEquals(repoFiles(crew.view, crew.view.history().first { it.n == 7 }, "OnePlus 10T"), br.files)
        assertEquals(2, repo.pulls.size)
        assertEquals(null, s.notes.value[J])
    }

    @Test(timeout = 20_000) fun theIssueAfterOneGivenUpIsBranchedFromTheNewestRowOnGitHubAndAnswered() {
        val crew = Crew(five(repo.root))
        val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
        repo.issues += listOf(issue(3), reset)
        repo.fail = { if (it == "pull" && repo.pulls.isEmpty()) GitHubError.Invalid("Validation Failed No commits between main and toli/issue-3") else null }
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0])) // row 6: issue 3 is given up after three refusals, so row 6 has no commit
            time.pass(100_000)
            assertEquals(GAVE_UP, s.notes.value[J])
            repo.fail = { null }
            time.pass(61_000) // issue 4 is taken
            assertEquals(listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
            answers(crew, listOf(fixes[1])) // row 7, started from row 6
            time.pass(61_000)
            job.cancel()
        }
        assertEquals(setOf(1, 2, 3, 4, 5), crew.view.commits.keys)
        val br = repo.commits.getValue(repo.branches.getValue("toli/issue-4"))
        assertEquals("row 5's commit, the newest earlier row on GitHub", repo.written[4], br.parent)
        assertEquals(repoFiles(crew.view, crew.view.history().first { it.n == 7 }, "OnePlus 10T"), br.files)
        assertEquals("toli/issue-4", repo.pulls.single().head)
        assertEquals(opened(repo.pulls.single().number), repo.comments.last { it.first == 4 }.second)
    }

    @Test(timeout = 20_000) fun aFailingPullRequestWaitsTheJobsBackOffWhileAnotherJobKeepsLogging() {
        val other = Repo(time, first = 1000)
        val crew = Crew(five(repo.root), more = listOf(five(other.root, id = K, full = OTHER, done = false)))
        repo.issues += issue(3)
        repo.fail = { if (it == "pull") GitHubError.Failed(502, "Bad gateway") else null }
        val hub = Hub(mapOf(FULL to repo, OTHER to other))
        runBlocking {
            val job = launch { sync(crew) { hub }.run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]))
            time.pass(1_000)
            val before = repo.count("pull")
            repeat(60) { crew.add(JobEvent.Styled(Theme(), "a"), K); time.pass(1_000) }
            assertTrue("pull requests asked in the minute: ${repo.count("pull") - before}", repo.count("pull") - before <= 2)
            job.cancel()
        }
    }

    @Test(timeout = 20_000) fun aPullRequestGitHubForbidsShowsTheIssuesNoteAndIsNotAskedAgainBeforeANewSignIn() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        var forbidden = true
        repo.fail = { if (it == "pull" && forbidden) GitHubError.Failed(403, "Resource not accessible by personal access token") else null }
        var api: GitHubApi = Hub(mapOf(FULL to repo))
        val s = sync(crew, { api })
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]))
            time.pass(1_000)
            assertEquals(ISSUES_REFUSED, s.notes.value[J])
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7"))
            time.pass(1_000)
            assertEquals("commits go on at once", 6, repo.written.size)
            forbidden = false // the person gives the token the permission
            time.pass(5 * 60_000)
            assertEquals("asked once", 1, repo.count("pull"))
            api = Hub(mapOf(FULL to repo)) // and signs in again
            time.pass(61_000)
            job.cancel()
        }
        assertEquals(1, repo.pulls.size)
        assertEquals(null, s.notes.value[J])
    }

    @Test(timeout = 20_000) fun anIssueGoneFromGitHubEndsWithItsNoteAndTheNextIssueIsTaken() {
        val cases = listOf<Pair<String, GitHubError>>(
            "comment" to GitHubError.Failed(410, "This issue was deleted"), // the opened comment
            "pull" to GitHubError.Failed(301, "GitHub moved this repository."), // moved to another repository
            "pull" to GitHubError.NotFound(),
        )
        for ((kind, error) in cases) {
            val r = Repo(time)
            stored = ""
            val crew = Crew(five(r.root))
            val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
            r.issues += listOf(issue(3), reset)
            r.fail = { if (it == kind && (kind != "comment" || r.count("comment") == 2)) error else null }
            val s = sync(crew) { r }
            val what = "$kind ${error.message}"
            runBlocking {
                val job = launch { s.run() }
                time.pass(1_000)
                answers(crew, listOf(fixes[0]))
                time.pass(1_000)
                assertEquals(what, ISSUE_GONE, s.notes.value[J])
                time.pass(61_000)
                job.cancel()
            }
            assertEquals(what, listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
            assertEquals(what, 1, r.count(kind) - (if (kind == "comment") 2 else 0))
        }
    }

    @Test(timeout = 20_000) fun aPullRequestGitHubRefusesThreeTimesIsGivenUpWithANoteAndTheNextIssueIsTaken() {
        val crew = Crew(five(repo.root))
        val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
        repo.issues += listOf(issue(3), reset)
        repo.fail = { if (it == "pull" && repo.pulls.isEmpty()) GitHubError.Invalid("Validation Failed No commits between main and toli/issue-3") else null }
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]))
            time.pass(100_000) // tried at once, then after 30 s and 60 s of back-off
            assertEquals(3, repo.count("pull"))
            assertEquals(GAVE_UP, s.notes.value[J])
            time.pass(61_000)
            job.cancel()
        }
        assertEquals(3, repo.count("pull"))
        assertEquals(listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
    }

    @Test(timeout = 20_000) fun theRefusalsOfAPullRequestAreCountedAcrossARestart() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        repo.fail = { if (it == "pull") GitHubError.Invalid("Validation Failed No commits between main and toli/issue-3") else null }
        runBlocking {
            answered(crew).let { time.pass(40_000); it.cancel() } // refused twice, then the app is closed
            assertEquals(2, repo.count("pull"))
            val s = sync(crew)
            val b = launch { s.run() } // a new start: the third refusal ends the issue
            time.pass(1_000)
            assertEquals(GAVE_UP, s.notes.value[J])
            time.pass(5 * 60_000)
            b.cancel()
        }
        assertEquals(3, repo.count("pull"))
    }

    @Test(timeout = 20_000) fun anIssueDeletedBeforeToliCommentsIsLeftOutWithoutTheRepositorysNote() {
        val crew = Crew(five(repo.root))
        val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
        repo.issues += listOf(issue(3), reset)
        repo.fail = { if (it == "comment" && repo.issues.any { i -> i.number == 3 }) { repo.issues.removeIf { i -> i.number == 3 }; GitHubError.NotFound() } else null }
        val s = sync(crew)
        runBlocking {
            val job = launch { s.run() }
            time.pass(1_000)
            assertEquals(null, s.notes.value[J])
            time.pass(61_000)
            job.cancel()
        }
        assertEquals(listOf(J to requestOf(reset)), crew.changes)
    }

    @Test(timeout = 20_000) fun aBranchSomeoneElseMadeIsNotUsedAndTheIssueEndsWithANote() {
        val row6 = { crew: Crew -> repoFiles(crew.view, crew.view.history().first { it.n == 6 }, "OnePlus 10T") }
        val row5 = { crew: Crew -> repoFiles(crew.view, crew.view.history().first { it.n == 5 }, "OnePlus 10T") }
        // Each is made when Toli first reads the branch: on a parent, with files, and whether GitHub serves those files.
        val cases = listOf<Triple<String, (Crew, Repo) -> Pair<String, Map<String, String>>, Boolean>>(
            Triple("by hand from main", { c, r -> r.written[3] to row5(c) }, true),
            Triple("the row's files on another commit", { c, r -> r.written[3] to row6(c) }, true),
            Triple("other files on the commit the run started from", { c, r -> r.written[4] to row5(c) + ("notes.txt" to "mine") }, true),
            Triple("files Toli does not import", { c, r -> r.written[4] to row6(c) }, false),
        )
        for ((what, make, served) in cases) {
            val r = Repo(time)
            stored = ""
            val crew = Crew(five(r.root))
            r.issues += issue(3)
            val foreign = "f".repeat(40)
            r.fail = {
                if (it == "head $branch3" && foreign !in r.commits) make(crew, r).let { (parent, files) -> r.commits[foreign] = Repo.Commit(parent, files, "by hand"); r.branches[branch3] = foreign }
                if (it == "files" && !served) GitHubError.Unsupported("logo.png is not a text file.") else null
            }
            val s = sync(crew) { r }
            runBlocking {
                val job = launch { s.run() }
                time.pass(1_000)
                answers(crew, listOf(fixes[0]))
                time.pass(1_000)
                assertEquals(what, BRANCH_TAKEN, s.notes.value[J])
                time.pass(61_000)
                job.cancel()
            }
            assertEquals(what, 0, r.count("branch $branch3"))
            assertEquals(what, 0, r.count("pull"))
            assertEquals(what, foreign, r.branches[branch3])
            assertEquals(what, listOf(3 to STARTED), r.comments)
        }
    }

    @Test(timeout = 20_000) fun aTryAgainOfTheIssuesRequestAfterItStoppedGoesOnWithTheIssue() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]), stopped = "It still failed after 3 rounds of fixes.") // row 6
            time.pass(61_000)
            assertEquals(listOf(3 to STARTED, 3 to STOPPED + "It still failed after 3 rounds of fixes."), repo.comments)
            val text = requestOf(issue(3))
            crew.add(JobEvent.Pinned(text, sha256(text))) // the person taps Try again: CrewEngine.retry sends the issue's request again
            crew.add(JobEvent.Built(fixes[1].hash, fixes[1], "a", "repair", "m1", 1)) // row 7
            time.pass(1_000)
            assertEquals("row 7 stays off main", 5, repo.written.size)
            crew.add(proved(fixes[1]))
            crew.add(JobEvent.Done(fixes[1].hash))
            time.pass(61_000)
            job.cancel()
        }
        assertEquals(5, repo.written.size)
        assertEquals(repoFiles(crew.view, crew.view.history().first { it.n == 7 }, "OnePlus 10T"), repo.commits.getValue(repo.branches.getValue(branch3)).files)
        assertEquals(opened(repo.pulls.single().number), repo.comments.last().second)
    }

    @Test(timeout = 20_000) fun aHandEditAfterTheIssueStoppedEndsTheIssueAndGoesToMain() {
        val crew = Crew(five(repo.root))
        val reset = issue(4, title = "Add a Reset button", body = "Back to zero.")
        repo.issues += listOf(issue(3), reset)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]), stopped = "It still failed after 3 rounds of fixes.") // row 6
            time.pass(1_000)
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7")) // the person's own
            time.pass(61_000)
            assertEquals("the stopped issue still waits", listOf(J to requestOf(issue(3))), crew.changes)
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash)) // the crew tests the edit: the job is finished again
            time.pass(2 * 60_000)
            job.cancel()
        }
        assertEquals(setOf(1, 2, 3, 4, 5, 7), crew.view.commits.keys)
        assertEquals(listOf(3 to STARTED, 3 to STOPPED + "It still failed after 3 rounds of fixes.", 3 to CLOSED, 4 to STARTED), repo.comments)
        assertEquals(0, repo.count("pull"))
        assertEquals("the next issue is taken", listOf(J to requestOf(issue(3)), J to requestOf(reset)), crew.changes)
    }

    @Test(timeout = 20_000) fun aStoppedIssueThatEndsBecauseTheJobFinishedAgainGetsOneClosingCommentAlsoAcrossRestarts() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]), stopped = "It still failed after 3 rounds of fixes.") // row 6
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7"))
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash)) // finished again without a run of the request
            time.pass(3 * 60_000)
            job.cancel()
            runFor(crew, 3 * 60_000) // a new start says nothing more
        }
        assertEquals(listOf(3 to STARTED, 3 to STOPPED + "It still failed after 3 rounds of fixes.", 3 to CLOSED), repo.comments)
        assertEquals(0, repo.count("pull"))
    }

    @Test(timeout = 20_000) fun theIssuesTextTypedAgainAfterItsStoppedRunEndedIsTheJobsOwnRun() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        runBlocking {
            val job = launch { sync(crew).run() }
            time.pass(1_000)
            answers(crew, listOf(fixes[0]), stopped = "It still failed after 3 rounds of fixes.") // row 6
            crew.add(JobEvent.Edited(apps[5].hash, apps[5], "a", "edit 7"))
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash)) // finished again: the issue is over
            time.pass(61_000)
            val text = requestOf(issue(3))
            crew.add(JobEvent.Pinned(text, sha256(text))) // the same words, typed by the person
            crew.add(JobEvent.Built(fixes[1].hash, fixes[1], "a", "build", "m1", 1)) // row 8
            crew.add(proved(fixes[1]))
            crew.add(JobEvent.Done(fixes[1].hash))
            time.pass(61_000)
            job.cancel()
        }
        assertEquals(setOf(1, 2, 3, 4, 5, 7, 8), crew.view.commits.keys)
        assertEquals(0, repo.count("pull"))
    }

    @Test(timeout = 20_000) fun aLostRequestIsSentAgainOnlyOnceTheJobIsFinished() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        crew.loseChanges = true
        runBlocking {
            runFor(crew, 2_000) // taken; its request never reaches the Lead
            crew.loseChanges = false
            crew.add(JobEvent.Pinned("make it count down", sha256("make it count down"))) // the person's own request runs
            val b = launch { sync(crew).run() } // a new start
            time.pass(61_000)
            assertEquals("not sent into a running job", 1, crew.changes.size)
            crew.add(JobEvent.Built(apps[5].hash, apps[5], "a", "build", "m1", 1))
            crew.add(proved(apps[5]))
            crew.add(JobEvent.Done(apps[5].hash))
            time.pass(61_000)
            b.cancel()
        }
        assertEquals(listOf(J to requestOf(issue(3)), J to requestOf(issue(3))), crew.changes)
        assertEquals(listOf(3 to STARTED), repo.comments)
    }

    @Test(timeout = 20_000) fun anIssuesRequestNotYetInThisPhonesCopyAtAFreshStartKeepsItsRecordAndItsRowsOffMain() {
        val crew = Crew(five(repo.root))
        repo.issues += issue(3)
        crew.loseChanges = true // the Lead's entries have not reached this phone's copy of the log
        runBlocking {
            runFor(crew, 2_000) // the change is sent; the app is closed
            val b = launch { sync(crew).run() } // a new start: the request is sent again, and the Lead, which has it, adds nothing
            time.pass(61_000)
            assertEquals("once by this start, not at every pass", 2, crew.changes.size)
            val text = requestOf(issue(3))
            crew.add(JobEvent.Pinned(text, sha256(text))) // the Lead's entries arrive: the issue's run
            crew.add(JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1))
            crew.add(JobEvent.Built(fixes[0].hash, fixes[0], "a", "build", "m1", 1)) // row 6
            time.pass(1_000)
            assertEquals("row 6 stays off main", 5, repo.written.size)
            crew.add(proved(fixes[0]))
            crew.add(JobEvent.Done(fixes[0].hash))
            time.pass(61_000)
            b.cancel()
        }
        assertEquals("sent again once, never taken again", listOf(J to requestOf(issue(3)), J to requestOf(issue(3))), crew.changes)
        assertEquals(listOf(3 to STARTED, 3 to opened(repo.pulls.single().number)), repo.comments)
        assertEquals(5, repo.written.size)
    }
}
