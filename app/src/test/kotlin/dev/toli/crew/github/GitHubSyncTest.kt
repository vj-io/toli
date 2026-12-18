package dev.toli.crew.github

import dev.toli.core.Hash
import dev.toli.core.crew.Doing
import dev.toli.core.crew.EngineState
import dev.toli.core.crew.PhoneState
import dev.toli.core.github.CommitInfo
import dev.toli.core.github.GitHubApi
import dev.toli.core.github.GitHubError
import dev.toli.core.github.Head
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
private const val REFUSED = "GitHub refused this token for the repository. It needs the Contents, Commit statuses and Pages permissions; sign in again with them."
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
    /** Commits made after the initial one, oldest first. */
    val written: List<String> get() = commits.keys.drop(1)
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
        call("write")
        if (parent != head) throw GitHubError.Moved()
        return add(parent, files, message)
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
    /** Like CrewEngine.edit: the current version changes nothing, and only a finished app takes an edit. */
    fun edit(job: String, bundle: AppBundle, note: String, from: String) {
        edits += note to from
        val v = view(job)
        if (!refuseEdits && v.current != bundle.hash && v.changeable) add(JobEvent.Edited(bundle.hash, bundle, SELF, note.take(500), from), job)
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
    private fun sync(crew: Crew, client: () -> GitHubApi? = { repo }) = GitHubSync(crew.state, crew::pushed, crew::edit, client, { inFront }, { time.now }, time::wait)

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
            assertEquals("each poll is one head read", List(5) { "head" }, repo.calls.drop(calls).map { it.second })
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
}
