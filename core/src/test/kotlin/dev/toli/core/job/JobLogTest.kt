package dev.toli.core.job

import dev.toli.core.crew.Crew
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.Role
import dev.toli.core.crew.assignRoles
import dev.toli.core.sha256
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun status(id: String, brain: String? = "m") = NodeStatus(id, id, "X", 8_000, 4_000, 80, false, 0, brain = brain)
private fun crew(vararg phones: NodeStatus): Crew = assignRoles(phones.toList()).let { roles ->
    Crew(roles.entries.first { Role.LEAD in it.value }.key, roles, phones.associateBy { it.node })
}

class JobLogTest {
    private val c1 = Check("c1", "one", steps = listOf(Step.ExpectVisible("a")))
    private val c2 = Check("c2", "two", steps = listOf(Step.ExpectVisible("b")))
    private fun app(text: String) = AppBundle(mapOf("index.html" to text))
    private val v0 = app("zero")

    private fun pinned(text: String = "make it") = JobEvent.Pinned(text, sha256(text))
    private fun checks(vararg c: Check) = JobEvent.ChecksReady("a", emptyList(), c.toList(), "m", 1)
    private fun built(b: AppBundle, round: Int = 0, lane: Int = 0) = JobEvent.Built(b.hash, b, "a", "", "m", 1, round, lane)
    private fun proof(b: AppBundle, vararg ok: Pair<String, Boolean>, errors: List<String> = emptyList()) =
        JobEvent.Proved(Proof(b.hash, "a", "X", ok.map { CheckResult(it.first, it.second) }, Metrics(1), errors))
    private fun JobView.next(ev: JobEvent, term: Int = 0, node: String = "a") = LogEntry(id, log.size, term, 5, node, log.lastOrNull()?.hash ?: genesis(id), ev)
    private fun JobView.add(vararg events: JobEvent) = events.fold(this) { v, ev -> v.next(ev).let { e -> assertNull(v.refuses(e), "$ev"); v + e } }
    private val start = JobView("j1")
    private val ready = start.add(pinned(), checks(c1, c2))

    @Test fun `Done is refused without a passing proof of that version and every live check`() {
        val both = arrayOf("c1" to true, "c2" to true)
        fun refusal(v: JobView, b: AppBundle = v0) = v.refuses(v.next(JobEvent.Done(b.hash)))
        assertNotNull(refusal(start.add(pinned())))
        assertNotNull(refusal(ready))
        val code = ready.add(built(v0))
        assertNotNull(refusal(code), "no proof")
        assertNotNull(refusal(code.add(proof(v0, "c1" to true))), "one check is missing")
        assertNotNull(refusal(code.add(proof(v0, "c1" to true, "c2" to false))), "one check failed")
        assertNotNull(refusal(code.add(proof(v0, *both, errors = listOf("boom")))), "console error")
        assertNotNull(refusal(code.add(proof(v0, *both), built(app("repaired")))), "the proof is for the version before")
        assertNotNull(refusal(code.add(proof(v0, *both)), app("other")), "another version")
        assertNull(refusal(code.add(proof(v0, *both))), "this one is proven")
        val changed = code.add(proof(v0, *both), JobEvent.Done(v0.hash), pinned("now blue"))
        assertNotNull(refusal(changed), "an old proof does not cover a new request")
        assertNull(refusal(code.add(JobEvent.Disputed("c2", "wrong", "a"), proof(v0, "c1" to true))), "a disputed check no longer counts")
        assertNotNull(refusal(code.add(JobEvent.Disputed("c1", "", "a"), JobEvent.Disputed("c2", "", "a"))), "no checks, no proof")
    }

    @Test fun `forged or misplaced entries are refused`() {
        val good = ready.next(built(v0))
        assertNull(ready.refuses(good))
        val bad = mapOf(
            "sequence" to good.copy(seq = 5), "chain" to good.copy(prev = sha256("x")), "job" to good.copy(job = "j2"),
            "second Lead in the term" to good.copy(node = "b"),
            "hash of the files" to ready.next(built(v0).copy(version = sha256("x"))),
            "file name" to ready.next(built(AppBundle(v0.files + ("../evil.js" to "")))), "hidden file" to ready.next(built(AppBundle(v0.files + (".." to "")))),
            "no page" to ready.next(built(AppBundle(mapOf("app.js" to "1")))), "size" to ready.next(built(app("क".repeat(70_000)))),
            "checks twice" to ready.next(checks(c1)), "race before code" to ready.next(JobEvent.RaceStarted(1, v0.hash, listOf(Lane(0, "a", "s")))),
            "unknown check" to ready.next(JobEvent.Disputed("c9", "", "a")), "huge text" to ready.next(JobEvent.Stopped("x".repeat(200_000))),
        )
        bad.forEach { (name, e) -> assertNotNull(ready.refuses(e), name) }
        assertNotNull(ready.refuses(good.copy(term = -1))); assertNotNull(ready.refuses(good.copy(term = Int.MAX_VALUE, node = "b")))
        assertNotNull((ready + ready.next(JobEvent.LeadChanged("a", "b", ""), 3, "b")).let { it.refuses(it.next(built(v0), 2, "a")) }, "old term")
        assertNotNull(start.refuses(start.next(checks(c1))), "a job starts with its request")
        assertNotNull(start.refuses(start.next(pinned().copy(hash = sha256("other")))))
        assertNotNull(JobView("../x").let { it.refuses(it.next(pinned())) })
        assertNotNull(start.add(pinned()).let { it.refuses(it.next(built(v0))) }, "code before checks")
        val ended = ready.add(JobEvent.Stopped("x"))
        assertNotNull(ended.refuses(ended.next(built(v0))))
    }

    @Test fun `styled changes only the theme`() {
        val both = arrayOf("c1" to true, "c2" to true)
        val done = ready.add(built(v0), proof(v0, *both), JobEvent.Done(v0.hash))
        val after = done.add(JobEvent.Styled(Theme("blue"), "b"))
        assertEquals("blue", after.theme.accent)
        assertEquals(Theme(), done.theme)
        assertEquals(done.done, after.done); assertEquals(done.current, after.current)
        assertEquals(done.proofs, after.proofs); assertEquals(JobPhase.DONE, after.phase)
        assertNull(start.add(pinned()).let { it.refuses(it.next(JobEvent.Styled(Theme("rose"), "a"))) }, "a theme can be asked for at any time")
    }

    private fun edited(b: AppBundle, note: String = "By hand") = JobEvent.Edited(b.hash, b, "b", note)
    private val both = arrayOf("c1" to true, "c2" to true)
    private val finished = ready.add(built(v0), proof(v0, *both), JobEvent.Done(v0.hash))

    @Test fun `edit makes a new current version and reopens the job`() {
        val v1 = app("by hand")
        val after = finished.add(edited(v1))
        assertEquals(v1.hash, after.current); assertEquals(v1, after.versions[v1.hash]); assertEquals(v0, after.versions[v0.hash])
        assertNull(after.done); assertNull(after.stopped)
        assertTrue(after.handmade && after.repaired && after.built)
        assertEquals(JobPhase.PROVE, after.phase)
        assertEquals(v0.hash, after.proven, "the app that was proven can still be opened")
        assertEquals(Next.Prove(v1.hash, "a", null), nextStep(after, solo), "the edit is tested, with no start-up repair")
        assertEquals(Next.Finish(v1.hash), nextStep(after.add(proof(v1, *both)), solo))
        assertEquals(JobPhase.DONE, after.add(proof(v1, *both), JobEvent.Done(v1.hash)).phase)
        assertFalse(finished.handmade)
    }

    @Test fun `an edit is admitted only when the job has ended, with its files`() {
        val v1 = app("by hand")
        val running = ready.add(built(v0))
        assertNotNull(running.refuses(running.next(edited(v1))), "refused while the job runs")
        assertNull(finished.refuses(finished.next(edited(v1))))
        assertNull(ready.add(built(v0), JobEvent.Stopped("x")).let { it.refuses(it.next(edited(v1))) }, "a stopped job may be edited")
        assertNotNull(ready.add(JobEvent.Stopped("x")).let { it.refuses(it.next(edited(v1))) }, "no code yet")
        assertNotNull(finished.refuses(finished.next(edited(v1).copy(version = sha256("x")))), "the version must be the files' hash")
        assertNotNull(finished.refuses(finished.next(edited(AppBundle(mapOf("app.js" to "1"))))), "no index.html")
        assertEquals("the app is larger than 200 KB", finished.refuses(finished.next(edited(app("x".repeat(201_000))))), "over 200 KB, by the 200 KB rule")
        assertNull(finished.refuses(finished.next(edited(app("x".repeat(150_000))))), "150 KB is more than an ordinary entry may hold, but an app may be that large")
        assertNotNull(finished.refuses(finished.next(edited(v1, "n".repeat(3_000)))))
    }

    private val sha = "a".repeat(40)
    private val sha2 = "b".repeat(40)

    @Test fun `github events fold into the view`() {
        val linked = finished.add(JobEvent.Linked("owner/repo", "b", sha2))
        assertEquals("owner/repo", linked.repo); assertEquals("b", linked.githubPhone); assertEquals(sha2, linked.base)
        val pushed = linked.add(JobEvent.Pushed(1, v0.hash, sha), JobEvent.Published("https://owner.github.io/repo/"))
        assertEquals(mapOf(1 to sha), pushed.commits); assertEquals("https://owner.github.io/repo/", pushed.pageUrl)
        val unlinked = pushed.add(JobEvent.Unlinked("b"))
        assertEquals("", unlinked.repo); assertNull(unlinked.githubPhone)
        assertEquals(mapOf(1 to sha), unlinked.commits); assertEquals(pushed.pageUrl, unlinked.pageUrl)
        assertEquals(JobPhase.DONE, unlinked.phase, "GitHub events touch no phase")
        assertEquals("", finished.repo); assertTrue(finished.commits.isEmpty())
    }

    @Test fun `linking again starts with nothing from the old repository`() {
        val a = finished.add(JobEvent.Linked("owner/a", "b", sha2), JobEvent.Pushed(1, v0.hash, sha), JobEvent.Published("https://owner.github.io/a/"), JobEvent.Unlinked("b"))
        val b = a.add(JobEvent.Linked("owner/b", "a"))
        assertEquals("owner/b", b.repo); assertEquals("a", b.githubPhone)
        assertTrue(b.commits.isEmpty(), "no commit of the other repository"); assertEquals("", b.pageUrl); assertEquals("", b.base)
        assertEquals(mapOf(1 to sha), a.commits, "unlinking alone keeps them")
        assertEquals(sha, finished.add(JobEvent.Linked("owner/c", "a", sha)).base)
    }

    @Test fun `a real v0_2_0 log with edits still decodes and folds as it did`() {
        val dir = java.nio.file.Files.createTempDirectory("v020").toFile()
        try {
            val job = "ee4f59f9-492e-48da-9c84-a53cdbcd1e2d"
            val text = checkNotNull(javaClass.getResource("/v020-edited-job.jsonl")) { "the captured log is missing" }.readText()
            java.io.File(dir, "jobs").mkdirs()
            java.io.File(dir, "jobs/$job.jsonl").writeText(text)
            val entries = dev.toli.core.store.FileLogStore(dir).read(job)
            assertEquals(21, entries.size)
            assertEquals(3, entries.count { it.event is JobEvent.Edited })
            assertTrue(entries.none { (it.event as? JobEvent.Edited)?.from?.isNotEmpty() == true })
            val view = JobView(job).extend(entries).getOrThrow() // every prev is the hash of the line before, as the phones wrote them
            assertEquals(JobPhase.DONE, view.phase)
            assertEquals(3, view.history().count { it.note != "" && it.model == "" }, "the edits are rows")
            assertTrue(entries.none { "\"from\":\"\"" in dev.toli.core.ToliJson.encodeToString(LogEntry.serializer(), it) && it.event is JobEvent.Edited }, "an empty from is not written")
        } finally { dir.deleteRecursively() }
    }

    @Test fun `github events are admitted by their rules, also after the end`() {
        fun refusal(v: JobView, ev: JobEvent) = v.refuses(v.next(ev))
        assertNull(refusal(finished, JobEvent.Linked("owner/repo", "b")))
        assertNull(refusal(finished, JobEvent.Linked("My-Org/a.b_c-d", "b", sha)))
        listOf("owner/.", "owner/..", "owner", "owner/", "/repo", "a/b/c", "o wner/repo", "owner/re po", "o_wner/repo", "owner/" + "r".repeat(101)).forEach {
            assertNotNull(refusal(finished, JobEvent.Linked(it, "b")), it)
        }
        assertNotNull(refusal(finished, JobEvent.Linked("owner/repo", "b", "abc")), "base is 40 hex or empty")
        assertNotNull(refusal(finished, JobEvent.Linked("owner/repo", "b", "G".repeat(40))))
        val linked = finished.add(JobEvent.Linked("owner/repo", "b"))
        assertNotNull(refusal(linked, JobEvent.Linked("owner/other", "a")), "a second link while linked")
        assertNull(refusal(linked, JobEvent.Pushed(1, v0.hash, sha)))
        assertNotNull(refusal(linked, JobEvent.Pushed(0, v0.hash, sha)), "n is 1..history size")
        assertNotNull(refusal(linked, JobEvent.Pushed(-1, v0.hash, sha)))
        assertNotNull(refusal(linked, JobEvent.Pushed(2, v0.hash, sha)))
        assertNotNull(refusal(linked, JobEvent.Pushed(1, sha2, sha)), "version must be the row's")
        assertNotNull(refusal(linked, JobEvent.Pushed(1, v0.hash, "abc")))
        assertNotNull(refusal(finished, JobEvent.Pushed(1, v0.hash, sha)), "not linked")
        assertNull(refusal(linked, JobEvent.Published("https://owner.github.io/repo/")))
        assertNotNull(refusal(linked, JobEvent.Published("http://owner.github.io/repo/")))
        listOf("https://", "https:// ", "https://a b.io/", "https://owner.github.io/re\npo", "https://owner.github.io/\u0007", "https:///path", "https://owner.github.io/a b", "ftp://x.io/").forEach {
            assertNotNull(refusal(linked, JobEvent.Published(it)), it)
        }
        assertNotNull(refusal(linked, JobEvent.Published("https://" + "x".repeat(293))), "301 characters")
        assertNull(refusal(linked, JobEvent.Published("https://" + "x".repeat(292))), "300 characters")
        assertNotNull(refusal(finished, JobEvent.Published("https://owner.github.io/repo/")), "not linked")
        assertNull(refusal(linked, JobEvent.Unlinked("b")))
        assertNotNull(refusal(finished, JobEvent.Unlinked("b")), "not linked")
        assertNotNull(refusal(linked.add(JobEvent.Unlinked("b")), JobEvent.Unlinked("b")))
        assertNull(refusal(linked.add(JobEvent.Unlinked("b")), JobEvent.Linked("owner/again", "a")), "link again after unlinking")
        assertNull(refusal(ready.add(built(v0)), JobEvent.Linked("owner/repo", "b")), "also while the job runs")
        assertNull(refusal(finished, edited(app("x")).copy(from = sha)))
        assertNull(refusal(finished, edited(app("x")).copy(from = "")))
        assertNotNull(refusal(finished, edited(app("x")).copy(from = "abc")))
        assertNotNull(refusal(finished, edited(app("x")).copy(from = "A".repeat(40))), "lower-case hex only")
    }

    private val ui2 = listOf(UiId("a", "text", ""), UiId("b", "text", ""))
    private val n1 = Check("c1", "new one", steps = listOf(Step.ExpectVisible("a")))
    private fun set(vararg c: Check, ui: List<UiId> = ui2, note: String = "By hand") = JobEvent.ChecksSet("b", ui, c.toList(), note)

    @Test fun `new checks replace the old ones and the crew tests the app against them`() {
        val disputed = finished.add(JobEvent.Disputed("c2", "wrong", "a"), proof(v0, "c1" to true))
        assertEquals(setOf("c2"), disputed.disputed)
        val after = disputed.add(set(n1))
        assertEquals(listOf(n1), after.checks); assertEquals(ui2, after.ui); assertEquals(emptySet(), after.disputed)
        assertNull(after.done); assertNull(after.stopped); assertFalse(after.handmade)
        assertEquals(v0.hash, after.current); assertEquals(v0.hash, after.proven, "the app that was proven can still be opened")
        assertNull(after.proofOf(v0.hash), "an old proof never proves the new checks")
        assertEquals(JobPhase.PROVE, after.phase)
        assertEquals(Next.Prove(v0.hash, "a", null), nextStep(after, solo))
        // The old code fails the new checks: the crew fixes it.
        val failed = after.add(proof(v0, "c1" to false))
        assertIs<Next.StartRace>(nextStep(failed, solo))
        assertEquals(Next.Finish(v0.hash), nextStep(after.add(proof(v0, "c1" to true)), solo))
    }

    @Test fun `a review changes one check once, keeps its id, never takes out the last one, and old proofs stop counting`() {
        val ui = listOf(UiId("a", "button", ""), UiId("b", "text", ""))
        val failing = start.add(pinned(), JobEvent.ChecksReady("a", ui, listOf(c1, c2), "m", 1), built(v0), proof(v0, "c1" to true, "c2" to false))
        val c2now = failing.live.single { it.id == "c2" } // a failed check is marked as a regression
        val right = c2now.copy(steps = listOf(Step.Tap("a"), Step.ExpectVisible("b")), source = "request")
        fun review(v: JobView, old: Check = c2now, new: Check? = right, wrong: Boolean = true) = v.refuses(v.next(JobEvent.CheckReviewed(old, new, wrong, "it never tapped a", "a", "m")))
        assertNull(review(failing))
        val repaired = failing.add(JobEvent.CheckReviewed(c2now, right, true, "it never tapped a", "a", "m"))
        assertEquals(right, repaired.live.single { it.id == "c2" })
        assertNull(repaired.proofOf(v0.hash), "the proof of the old check does not cover the new one")
        assertEquals(Next.Prove(v0.hash, "a", null), nextStep(repaired, crew(status("a"))), "the same version is tested again, without a start-up repair")
        assertNotNull(review(repaired, right), "a check is judged once in a job")
        assertNotNull(review(failing.add(JobEvent.CheckReviewed(c2now, null, false, "the app is wrong", "a", "m"))), "also when it was found sound")
        assertNotNull(review(failing, c2), "the old check must be the live one")
        assertNotNull(review(failing, new = right.copy(id = "c9")), "the same id")
        assertNotNull(review(failing, new = right.copy(steps = listOf(Step.Tap("a"), Step.ExpectVisible("zzz")))), "only ids of the ui")
        assertNotNull(review(failing, new = right.copy(steps = listOf(Step.Tap("a")))), "it still expects something")
        assertNotNull(review(failing, wrong = false), "a sound check is not changed")
        assertNull(review(failing, new = null), "a wrong check may go while another stays")
        val alone = failing.add(JobEvent.Disputed("c1", "x", "a"))
        assertEquals(LAST_CHECK, review(alone, new = null), "never the last check")
        assertNotNull(review(failing.add(JobEvent.Stopped("x"))), "not after the end")
        // Elements a review adds: new ids in the usual form, at most 5, only with a changed check.
        val add = UiId("add-c", "button", "adds c")
        val needs = right.copy(steps = listOf(Step.Tap("add-c"), Step.ExpectVisible("b")))
        fun adding(new: Check?, vararg added: UiId, wrong: Boolean = true) = failing.refuses(failing.next(JobEvent.CheckReviewed(c2now, new, wrong, "r", "a", "m", added.toList())))
        assertNull(adding(needs, add))
        assertEquals(listOf("a", "b", "add-c"), failing.add(JobEvent.CheckReviewed(c2now, needs, true, "r", "a", "m", listOf(add))).ui.map { it.id })
        assertNotNull(adding(needs), "a step on an element nobody added")
        assertNotNull(adding(right.copy(steps = listOf(Step.Tap("a"), Step.ExpectVisible("b"))), add.copy(id = "a")), "an added id is new")
        assertNotNull(adding(needs, add.copy(id = "Add C")), "in the usual form")
        assertNotNull(adding(needs, add, *Array(5) { add.copy(id = "x$it") }), "at most 5")
        assertNotNull(adding(null, add), "only a changed check adds elements")
        assertNotNull(adding(null, add, wrong = false), "not a sound check")
    }

    @Test fun `a phone that does not know an event type cannot read the entry`() {
        // Why a new event type needs every phone of a crew on the same Toli: ignoreUnknownKeys covers fields, not types.
        kotlin.test.assertFailsWith<kotlinx.serialization.SerializationException> { dev.toli.core.ToliJson.decodeFromString(JobEvent.serializer(), """{"t":"fromTheFuture"}""") }
    }

    @Test fun `checks set on a stopped job reopen it and clear the spending`() {
        val stopped = ready.add(built(v0), JobEvent.Stopped("budget"))
        assertTrue(stopped.add(set(n1)).let { it.stopped == null && it.spent == Spent() && it.races.isEmpty() })
    }

    @Test fun `new checks are admitted only on an ended job with usable checks`() {
        fun refusal(v: JobView, e: JobEvent) = v.refuses(v.next(e))
        val running = ready.add(built(v0))
        assertNotNull(refusal(running, set(n1)), "refused while the job runs")
        assertNotNull(refusal(ready.add(JobEvent.Stopped("x")), set(n1)), "no code yet")
        assertNull(refusal(finished, set(n1)))
        assertNull(refusal(ready.add(built(v0), JobEvent.Stopped("x")), set(n1)), "a stopped job may take new checks")
        assertNotNull(refusal(finished, set()), "at least one check")
        assertNotNull(refusal(finished, set(Check("c1", "t", steps = listOf(Step.ExpectVisible("zzz"))))), "a target outside ui")
        assertNotNull(refusal(finished, set(Check("c1", "t", steps = listOf(Step.Tap("a"), Step.ExpectVisible("zzz#2"))))), "also with a row number")
        assertNull(refusal(finished, set(Check("c1", "t", steps = listOf(Step.Wait(10), Step.Reload, Step.Tap("a"), Step.ExpectCount("b#2", 1))))), "waits and reloads have no target")
        assertNotNull(refusal(finished, set(n1, n1)), "one id twice")
        fun many(n: Int) = Array(n) { Check("c${it + 1}", "t", steps = listOf(Step.ExpectVisible("a"))) }
        assertNull(refusal(finished, set(*many(40))))
        assertNotNull(refusal(finished, set(*many(41))), "more than 40 checks")
        assertNull(refusal(finished, set(Check("c1", "t", steps = List(40) { Step.ExpectVisible("a") }))))
        assertNotNull(refusal(finished, set(Check("c1", "t", steps = List(41) { Step.ExpectVisible("a") }))), "more than 40 steps")
        assertNotNull(refusal(finished, set(Check("c1", "t", steps = emptyList()))), "a check without steps")
        assertNull(refusal(finished, set(n1, note = "n".repeat(2_000))))
        assertNotNull(refusal(finished, set(n1, note = "n".repeat(2_001))), "note too long")
    }

    @Test fun `the highest check number counts every check list the log ever held`() {
        val c3 = Check("c3", "three", steps = listOf(Step.ExpectVisible("a")))
        val c7 = Check("c7", "seven", steps = listOf(Step.ExpectVisible("a")))
        assertEquals(0, start.highestId)
        assertEquals(2, ready.highestId)
        val after = finished.add(set(c3, c7), proof(v0, "c3" to true, "c7" to true), JobEvent.Done(v0.hash), set(n1))
        assertEquals(listOf(n1), after.checks)
        assertEquals(7, after.highestId, "a check that went away still used its number")
    }

    @Test fun `new checks are admitted on an ended job with code even when no checks were ever ready`() {
        val odd = JobView("j1").add(pinned()).let { v -> v.copy(log = v.log, built = true, stopped = "x") }
        assertEquals(false, odd.checksReady)
        assertNull(odd.refuses(odd.next(set(n1))), "the spec: over and built")
        val after = odd + odd.next(set(n1))
        assertTrue(after.checksReady && after.stopped == null)
        assertNotNull(odd.refuses(odd.next(edited(app("x")))), "an edit still needs checks")
    }

    @Test fun `new checks on a hand-edited job with a race clear the hand edit and the race`() {
        val v1 = app("by hand")
        val raced = finished.add(edited(v1), proof(v1, "c1" to true, "c2" to false), JobEvent.RaceStarted(1, v1.hash, listOf(Lane(0, "a", "s"))), JobEvent.Stopped("x"))
        assertTrue(raced.handmade && raced.races.isNotEmpty())
        val after = raced.add(set(n1))
        assertFalse(after.handmade); assertEquals(emptyList(), after.races)
    }

    @Test fun `more than 100 ui ids are refused`() {
        fun uis(n: Int) = List(n) { UiId("e$it", "text", "") }
        assertNull(finished.refuses(finished.next(set(n1, ui = uis(100) + UiId("a", "text", "")).let { it.copy(ui = it.ui.takeLast(100)) })))
        assertNotNull(finished.refuses(finished.next(set(n1, ui = uis(100) + UiId("a", "text", "")))), "101 ids")
    }

    @Test fun `a proof of the edited version is admitted and an old proof is not`() {
        val v1 = app("by hand")
        val after = finished.add(edited(v1))
        assertNull(after.refuses(after.next(proof(v1, *both))))
        assertTrue(after.add(proof(v1, *both)).isProven(v1.hash))
        assertNull(after.add(proof(v0, *both)).let { it.proofOf(v1.hash) }, "a proof of the version before does not count")
    }

    @Test fun `failing handmade version stops`() {
        val v1 = app("by hand")
        val failed = finished.add(edited(v1), proof(v1, "c1" to true, "c2" to false))
        assertEquals(Next.Stop(EDIT_FAILED), nextStep(failed, solo))
        assertEquals(Next.Prove(v1.hash, "a", null), nextStep(finished.add(edited(v1)), solo), "not before it was tested")
        assertIs<Next.StartRace>(nextStep(ready.add(built(v0), proof(v0, "c1" to true, "c2" to false)), solo), "a crew version still gets its race")
    }

    @Test fun `a failing edit stops even after a fix was kept`() {
        val v1 = app("fixed"); val v2 = app("by hand")
        val kept = ready.add(
            built(v0), proof(v0, "c1" to true, "c2" to false), JobEvent.RaceStarted(1, v0.hash, listOf(Lane(0, "a", "s"))),
            built(v1, 1, 0), proof(v1, *both), JobEvent.FixKept(1, v1.hash, 0, "a"), JobEvent.Done(v1.hash),
        )
        assertEquals(1, kept.races.size, "a race exists before the edit")
        val failed = kept.add(edited(v2), proof(v2, "c1" to true, "c2" to false))
        assertTrue(failed.races.isEmpty())
        assertEquals(Next.Stop(EDIT_FAILED), nextStep(failed, solo))
    }

    @Test fun `try again after a failed edit starts a race`() {
        val v1 = app("by hand")
        val stopped = finished.add(edited(v1), proof(v1, "c1" to true, "c2" to false), JobEvent.Stopped(EDIT_FAILED))
        assertTrue(stopped.handmade)
        val again = stopped.add(stopped.requests.last())
        assertFalse(again.handmade); assertEquals(v1.hash, again.current)
        val tested = again.add(proof(v1, "c1" to true, "c2" to false))
        val race = assertIs<Next.StartRace>(nextStep(tested, solo))
        assertEquals(v1.hash, race.from, "the crew fixes the edited version")
    }

    @Test fun `editProblem names what is wrong with a bundle`() {
        assertNull(editProblem(app("fine")))
        assertNotNull(editProblem(app("x".repeat(201_000))), "201 KB")
        assertNotNull(editProblem(AppBundle(mapOf("app.js" to "1"))), "no index.html")
    }

    @Test fun `a real v0_1_0 log still decodes and folds as it did`() {
        val dir = java.nio.file.Files.createTempDirectory("v010").toFile()
        try {
            val job = "53aca544-573a-4c13-9263-7b4c738175e3"
            val text = checkNotNull(javaClass.getResource("/v010-job.jsonl")) { "the captured log is missing" }.readText()
            java.io.File(dir, "jobs").mkdirs()
            java.io.File(dir, "jobs/$job.jsonl").writeText(text)
            val entries = dev.toli.core.store.FileLogStore(dir).read(job)
            assertEquals(6, entries.size)
            assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "Proved", "Done"), entries.map { it.event::class.simpleName })
            val view = JobView(job).extend(entries).getOrThrow()
            assertEquals(JobPhase.DONE, view.phase)
            val built = entries.map { it.event }.filterIsInstance<JobEvent.Built>().single()
            assertEquals(built.version, view.current)
            assertEquals(1, view.proofs.size)
            assertTrue(view.proofs.single().results.isNotEmpty() && view.proofs.single().pass)
            assertEquals(Theme(), view.theme)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `house rules are the newest request's rules, and a retry with other rules is still a retry`() {
        fun pin(text: String, rules: String) = JobEvent.Pinned(text, sha256(text), rules = rules)
        val stopped = start.add(pin("make it", "Labels in Hindi."), checks(c1)).let { it.add(JobEvent.Stopped("You stopped it.")) }
        assertEquals("Labels in Hindi.", stopped.rules)
        val retry = stopped.add(pin("make it", "Metric units."))
        assertEquals(1, retry.requests.size, "the same request again is a retry")
        assertEquals("Metric units.", retry.rules)
        val change = retry.add(pin("now blue", ""))
        assertEquals(2, change.requests.size)
        assertEquals("", change.rules, "a request without rules clears them")
    }

    @Test fun `a request with too long house rules is refused`() {
        fun refusal(rules: String) = start.next(JobEvent.Pinned("make it", sha256("make it"), rules = rules)).let { start.refuses(it) }
        assertNull(refusal("x".repeat(MAX_RULES)))
        assertNotNull(refusal("x".repeat(MAX_RULES + 1)))
    }

    @Test fun `an entry without house rules is stored as before`() {
        val e = start.next(pinned())
        assertFalse("\"rules\"" in dev.toli.core.ToliJson.encodeToString(LogEntry.serializer(), e))
        assertTrue("\"rules\":\"Metric.\"" in dev.toli.core.ToliJson.encodeToString(LogEntry.serializer(), start.next(JobEvent.Pinned("make it", sha256("make it"), rules = "Metric."))))
    }

    @Test fun `a real v0_2_0 log written before house rules still folds with every hash`() {
        val dir = java.nio.file.Files.createTempDirectory("v020").toFile()
        try {
            val job = "ee4f59f9-492e-48da-9c84-a53cdbcd1e2d"
            val text = checkNotNull(javaClass.getResource("/v020-edited-job.jsonl")) { "the captured log is missing" }.readText()
            java.io.File(dir, "jobs").mkdirs()
            java.io.File(dir, "jobs/$job.jsonl").writeText(text)
            val entries = dev.toli.core.store.FileLogStore(dir).read(job)
            assertEquals(text.lines().count { it.isNotBlank() }, entries.size)
            assertTrue(entries.any { it.event is JobEvent.Pinned })
            val view = JobView(job).extend(entries).getOrThrow()
            assertEquals(entries.size, view.log.size)
            assertEquals("", view.rules)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a check that caught a bug becomes a regression check`() {
        val v = ready.add(built(v0), proof(v0, "c1" to true, "c2" to false))
        assertEquals(listOf("request", "regression"), v.checks.map { it.source })
    }

    private val solo = crew(status("a"))

    @Test fun `the order of a job`() {
        assertEquals(Next.WriteChecks("a"), nextStep(start.add(pinned()), solo))
        assertEquals(Next.Build, nextStep(ready, solo))
        val code = ready.add(built(v0))
        assertEquals(Next.Prove(v0.hash, "a", "a"), nextStep(code, solo))
        val v1 = app("one")
        assertEquals(Next.Prove(v1.hash, "a", null), nextStep(code.add(built(v1)), solo), "one self-repair only")
        assertEquals(Next.Finish(v0.hash), nextStep(code.add(proof(v0, "c1" to true, "c2" to true)), solo))
        val failed = code.add(proof(v0, "c1" to true, "c2" to false))
        val race = assertIs<Next.StartRace>(nextStep(failed, solo))
        assertEquals(listOf(0 to "a", 1 to "a"), race.lanes.map { it.lane to it.node })
        assertEquals(2, race.lanes.distinctBy { it.strategy }.size)
        assertEquals(Next.Nothing, nextStep(failed.add(JobEvent.Stopped("x")), solo))
        assertIs<Next.Prove>(nextStep(failed.add(JobEvent.Disputed("c2", "", "a")), solo), "without the disputed check the old verdict no longer fits")
    }

    private val lanes = listOf(Lane(0, "a", "s"), Lane(1, "b", "t"))
    private val raced = ready.add(built(v0), proof(v0, "c1" to true, "c2" to false), JobEvent.RaceStarted(1, v0.hash, lanes))

    @Test fun `the smaller of two passing fixes is kept`() {
        val big = app("zero\n" + "more\n".repeat(50)); val small = app("zero\nfix")
        val v = raced.add(built(big, 1, 0), built(small, 1, 1), proof(big, "c1" to true, "c2" to true), proof(small, "c1" to true, "c2" to true))
        assertEquals(Next.Keep(JobEvent.FixKept(1, small.hash, 1, "b")), nextStep(v, solo))
    }

    @Test fun `without a winner the race goes on from the best candidate`() {
        val worse = app("worse"); val same = app("same")
        val v = raced.add(built(worse, 1, 0), built(same, 1, 1), proof(worse, "c1" to false, "c2" to false), proof(same, "c1" to false, "c2" to true))
        assertEquals(Next.Keep(JobEvent.FixKept(1, same.hash, 1, "b")), nextStep(v, solo))
        val none = raced.add(built(worse, 1, 0), built(app("bad"), 1, 1), proof(worse, "c1" to false, "c2" to false), proof(app("bad"), "c1" to false, "c2" to false))
        assertEquals(Next.Keep(JobEvent.FixKept(1, v0.hash, -1, "a")), nextStep(none, solo), "both are worse than before")
    }

    @Test fun `three rounds, then it stops, and a retry gets three more`() {
        var v = ready.add(built(v0), proof(v0, "c1" to true, "c2" to false))
        for (round in 1..3) {
            val b = app("try $round")
            val race = assertIs<Next.StartRace>(nextStep(v, solo))
            assertEquals(round, race.round)
            v = v.add(JobEvent.RaceStarted(round, v.current!!, race.lanes.take(1)), built(b, round, 0), proof(b, "c1" to true, "c2" to false))
            v = v.add(assertIs<Next.Keep>(nextStep(v, solo)).kept)
        }
        assertIs<Next.Stop>(nextStep(v, solo))
        v = v.add(JobEvent.Stopped("no"), pinned())
        assertTrue(v.checksReady && v.built)
        assertEquals(1, v.requests.size)
        assertIs<Next.Prove>(nextStep(v, solo))
    }

    @Test fun `two rounds that fail one check the same way stop the job and name it, other failures go on`() {
        fun tested(b: AppBundle, got: String) =
            JobEvent.Proved(Proof(b.hash, "a", "X", listOf(CheckResult("c1", true), CheckResult("c2", false, 0, "“b” is visible", got)), Metrics(1)))
        fun twoRounds(got: (Int) -> String): JobView {
            var v = ready.add(built(v0), tested(v0, got(0)))
            for (round in 1..2) {
                val b = app("try $round")
                val race = assertIs<Next.StartRace>(nextStep(v, solo))
                v = v.add(JobEvent.RaceStarted(round, v.current!!, race.lanes.take(1)), built(b, round, 0), tested(b, got(round)))
                v = v.add(assertIs<Next.Keep>(nextStep(v, solo)).kept)
            }
            return v
        }
        val doubted = twoRounds { "It is hidden" }
        val review = assertIs<Next.Review>(nextStep(doubted, solo), "first the Lead's model judges the check")
        assertEquals(listOf("c2" to "It is hidden"), review.checks.map { (c, r) -> c.id to r.got })
        assertIs<Next.Stop>(nextStep(doubted, solo, Limits(calls = 1)), "out of budget: no review")
        assertIs<Next.Stop>(nextStep(doubted, crew(status("a", brain = null))), "no model: no review")
        val same = doubted.add(JobEvent.CheckReviewed(review.checks[0].first, null, false, "the app is wrong", "a", "m"))
        val stop = assertIs<Next.Stop>(nextStep(same, solo))
        assertTrue("“two”" in stop.why && "Expected: “b” is visible. Measured: It is hidden." in stop.why, stop.why)
        assertIs<Next.StartRace>(nextStep(twoRounds { "It is hidden $it" }, solo), "the measured value changes")
        var idle = ready.add(built(v0), tested(v0, "It is hidden"))
        for (round in 1..2) idle = idle.add(JobEvent.RaceStarted(round, v0.hash, listOf(Lane(0, "a", "s"))), JobEvent.FixKept(round, v0.hash, -1, "a"))
        assertIs<Next.StartRace>(nextStep(idle, solo), "rounds in which no fix was tested say nothing")
        // Each fix also broke c1 the same way and was thrown away: the kept version still passes c1, so only c2 is named.
        var worse = ready.add(built(v0), tested(v0, "It is hidden"))
        for (round in 1..2) {
            val b = app("worse $round")
            val broke = JobEvent.Proved(Proof(b.hash, "a", "X", listOf(CheckResult("c1", false, 0, "“a” is visible", "It is hidden"), CheckResult("c2", false, 0, "“b” is visible", "It is hidden")), Metrics(1)))
            worse = worse.add(JobEvent.RaceStarted(round, v0.hash, listOf(Lane(0, "a", "s"))), built(b, round, 0), broke)
            worse = worse.add(assertIs<Next.Keep>(nextStep(worse, solo)).kept)
        }
        assertEquals(v0.hash, worse.current)
        assertEquals(listOf("c2"), assertIs<Next.Review>(nextStep(worse, solo)).checks.map { it.first.id })
        // The person takes the check out: the rest is tested again, and c1 never failed the same way twice.
        val disputed = same.add(JobEvent.Stopped(stop.why), JobEvent.Disputed("c2", "wrong", "a"))
        val retested = disputed.add(JobEvent.Proved(Proof(disputed.current!!, "a", "X", listOf(CheckResult("c1", false, 0, "“a” is visible", "It is hidden")), Metrics(1))))
        assertIs<Next.StartRace>(nextStep(retested, solo), "a removed check stops nothing")
    }

    @Test fun `budget and missing models`() {
        assertIs<Next.Stop>(nextStep(ready, solo, Limits(calls = 2)))
        assertIs<Next.Stop>(nextStep(ready, solo, Limits(), Spent(1, 200_000)))
        val code = ready.add(built(v0))
        assertIs<Next.Prove>(nextStep(code, solo, Limits(calls = 3)), "testing needs no model")
        val dull = crew(status("a", null), status("b", null))
        assertEquals(Next.Wait(NO_MODEL), nextStep(ready, dull))
        assertIs<Next.Prove>(nextStep(code, dull))
        assertEquals(Next.Wait(NO_MODEL), nextStep(code.add(proof(v0, "c1" to false, "c2" to true)), dull))
    }

    @Test fun `a tired Prover writes the checks only when it would not run its own model on the phone`() {
        val roles = mapOf("a" to listOf(Role.LEAD), "b" to listOf(Role.STAGE, Role.PROVER))
        fun by(lead: NodeStatus, prover: NodeStatus) = assertIs<Next.WriteChecks>(nextStep(start.add(pinned()), Crew("a", roles, mapOf("a" to lead, "b" to prover)))).by
        val cloud = status("a")
        val hot = status("b").copy(brainIsLocal = true, thermal = 3)
        assertEquals("a", by(cloud, hot), "a hot phone does not run its model for a minute or more: the cloud Lead writes them")
        assertEquals("a", by(cloud, hot.copy(thermal = 0, batteryPct = 10)), "nor one low on battery")
        assertEquals("b", by(cloud, hot.copy(thermal = 0)), "a rested one writes them with its own model")
        assertEquals("b", by(cloud, hot.copy(brain = null, brainIsLocal = false)), "without a model it borrows the Lead's, as before")
        assertEquals("b", by(cloud.copy(brainIsLocal = true), hot), "under a Lead with a model on its phone too it borrows the Lead's, as before")
        assertEquals("b", by(cloud, hot.copy(brainIsLocal = false)), "a cloud model does not heat the phone")
        assertEquals("b", by(status("a", null), hot), "a Lead without a model cannot write them")
    }

    @Test fun `lanes go to the phones that can think, three at most`() {
        assertEquals(listOf("a", "b"), lanes(crew(status("a"), status("b", null)), 1).map { it.node }, "b borrows the Lead's model")
        assertEquals(3, lanes(crew(status("a"), status("b"), status("c"), status("d")), 1).size)
        assertEquals(listOf("b", "b"), lanes(crew(status("a").copy(thermal = 3), status("b")), 1).map { it.node }.let { l -> if (l.size == 1) l + l else l }, "a hot phone rests")
    }

    @Test fun `a phone that will soon be hot gets no fix lane, unless every phone will`() {
        assertEquals(listOf("b", "b"), lanes(crew(status("a").copy(headroom = 0.95f), status("b")), 1).map { it.node })
        assertEquals(setOf("a", "b"), lanes(crew(status("a").copy(headroom = 0.95f), status("b").copy(headroom = 0.95f)), 1).map { it.node }.toSet(), "with every phone tired, all of them work")
    }

    /** The real log of the second tuition register (briefs/showcase/tuition2-8f7a18fc.jsonl): round 2 had a fix that broke the app differently, which hid the two wrong checks. */
    private val tuition2 = checkNotNull(javaClass.getResource("/tuition2.jsonl")).readText().lines().filter { it.isNotBlank() }
        .map { dev.toli.core.ToliJson.decodeFromString(LogEntry.serializer(), it) }.also { assertEquals(20, it.size); assertIs<JobEvent.Stopped>(it.last().event) }

    @Test fun `the real tuition log asks for a review of both checks at the point where the crew stopped`() {
        val view = tuition2.dropLast(1).fold(JobView(tuition2[0].job)) { v, e -> v + e }
        assertEquals(3, view.races.size)
        assertTrue(view.races[1].proofs.values.none { p -> p.results.any { it.checkId == "c2" && it.got == "It has no choices" } }, "round 2 holds only a fix that failed differently")
        val review = assertIs<Next.Review>(nextStep(view, solo))
        assertEquals(listOf("c2", "c3"), review.checks.map { it.first.id })
    }

    @Test fun `a check that passed in every proof of a round is not doubtful, also at the last round`() {
        val view = tuition2.dropLast(1).fold(JobView(tuition2[0].job)) { v, e -> v + e }
        val round3 = view.races[2]
        val passing = round3.copy(proofs = round3.proofs.mapValues { (_, p) -> p.copy(results = p.results.map { if (it.checkId == "c2") CheckResult("c2", true) else it }) })
        val v = view.copy(races = view.races.dropLast(1) + passing)
        assertEquals(listOf("c3"), assertIs<Next.Review>(nextStep(v, solo)).checks.map { it.first.id })
    }
}
