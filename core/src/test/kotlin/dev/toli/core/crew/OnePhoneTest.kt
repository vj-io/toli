package dev.toli.core.crew

import dev.toli.core.job.JobEvent
import dev.toli.core.job.LAST_CHECK
import dev.toli.core.job.JobPhase
import dev.toli.core.job.Limits
import dev.toli.core.job.LogEntry
import dev.toli.core.job.MAX_CHECKS
import dev.toli.core.job.NO_MODEL
import dev.toli.core.job.NO_SCREEN
import dev.toli.core.job.OUT_OF_BUDGET
import dev.toli.core.job.styled
import dev.toli.core.job.trace
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnePhoneTest {
    private suspend fun Rig.ended(p: Rig.Phone, job: String) = until("job ends") { p.view(job).over }
    private val ModelRequest.all get() = system + messages.joinToString("\n") { it.text }
    private val writesCode = setOf(Ask.BUILD, Ask.CHANGE, Ask.FIX)

    @Test fun `passes the first time`() = runTest {
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script()))
        val job = a.engine.ask(REQUEST, "en-IN")
        rig.ended(a, job)
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "Proved", "Done"), a.events(job).names())
        val view = a.view(job)
        assertEquals(JobPhase.DONE, view.phase)
        assertEquals("Hostel split", view.title)
        assertEquals(listOf("Add expenses", "Split them"), view.plan)
        assertEquals(listOf(true, true, true, true), a.state.checks(job).map { it.result?.pass })
        assertEquals("Phone a (X1)", view.proofs.single().device)
        assertEquals(styled(view.bundle!!, view.theme), a.driver.loaded.last(), "the finished app is on the screen, with the built-in stylesheet")
        assertNotNull(a.engine.blob(view.proofs.single().results[0].shot!!))
        rig.checkLogs("a")
    }

    @Test fun `code and half the app are visible while it is written`() = runTest {
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script("good()\n" + "line()\n".repeat(60))))
        val job = a.engine.ask(REQUEST, "en")
        rig.until("code shows") { a.state.code?.file == "app.js" && "line()" in a.state.code!!.tail }
        assertEquals(Doing.CODE, a.state.phones.single().doing)
        rig.until("half an app shows") { a.state.showing?.partial == true }
        rig.until("checks run") { a.state.checks(job).let { l -> l.count { it.result != null } == 2 && l[2].running } }
        assertEquals(Doing.TEST, a.state.phones.single().doing)
        rig.ended(a, job)
        assertNull(a.state.code)
        assertFalse(a.state.checks(job).any { it.running })
    }

    @Test fun `the code on screen changes at most four times a second`() = runTest {
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", msPerPiece = 10, answer = script("good()\n" + "line()\n".repeat(600))))
        val shown = ArrayList<Long>()
        backgroundScope.launch { a.engine.state.map { it.code }.filterNotNull().distinctUntilChanged().collect { shown += currentTime } }
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        val gaps = shown.zipWithNext { x, y -> y - x }
        assertTrue(shown.size >= 3, "the code showed only ${shown.size} times, so this measures nothing")
        assertTrue(gaps.all { it >= 250 }, "ms between two pieces of code on screen: $gaps")
        val built = a.log(job).first { it.event is JobEvent.Built }.at
        assertTrue(shown.all { it <= built }, "code came back after it was built: $shown, built at $built")
    }

    @Test fun `the newest code shows while the model pauses`() = runTest {
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script()))
        val usual = a.model!!
        a.other = object : ModelClient by usual {
            override fun stream(req: ModelRequest) = if (req.kind != Ask.BUILD) usual.stream(req) else flow {
                emit(ModelDelta.Text(app("good()").substringBefore("=== app.js") + "=== app.js\ngood()\n"))
                delay(10)
                emit(ModelDelta.Text("last()\n"))
                delay(5_000) // the model thinks
                emit(ModelDelta.Text("=== END"))
                emit(ModelDelta.End())
            }
        }
        a.engine.ask(REQUEST, "en")
        rig.until("app.js shows") { a.state.code?.file == "app.js" }
        delay(300)
        assertTrue("last()" in a.state.code!!.tail, "the screen shows: ${a.state.code!!.tail}")
    }

    @Test fun `fails, is fixed, and the check that caught it stays as a regression check`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total"))
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "Proved", "RaceStarted", "Built", "Proved", "FixKept", "Done"), a.events(job).names())
        assertEquals(listOf("request", "regression", "request", "request"), a.view(job).checks.map { it.source })
        val fix = model.asked.single { it.kind == Ask.FIX }.all
        assertTrue("900.0" in fix && "700" in fix, "the fix sees what was expected and measured")
    }

    @Test fun `no model that writes code ever sees a check that did not fail`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total"))
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        a.engine.change(job, "Make it blue")
        rig.until("changed") { a.view(job).requests.size == 2 && a.view(job).over }
        val (code, other) = model.asked.partition { it.kind in writesCode }
        assertEquals(setOf(Ask.BUILD, Ask.FIX, Ask.CHANGE), code.map { it.kind }.toSet())
        assertTrue(a.view(job).checks.any { c -> SECRET in c.toString() }, "the secret is in a check")
        code.forEach { req -> assertFalse(SECRET in req.all || "Splits it" in req.all || "8643" in req.all, "${req.kind} saw a hidden check") }
        assertFalse("900.0" in code.first { it.kind == Ask.BUILD }.all)
        assertTrue(other.isNotEmpty())
    }

    @Test fun `house rules go to every model that writes code and to none that writes checks, cut to 400`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total"))
        val a = rig.phone("a", model)
        val line = "The user's house rules. Follow them unless they break a rule above:"
        val job = a.engine.ask(REQUEST, "en", "H".repeat(300) + "T".repeat(300))
        rig.ended(a, job)
        assertEquals("H".repeat(300) + "T".repeat(100), a.view(job).rules)
        a.engine.change(job, "Make it blue", "Metric units.")
        rig.until("changed") { a.view(job).requests.size == 2 && a.view(job).over }
        assertEquals("Metric units.", a.view(job).rules)
        val (code, other) = model.asked.partition { it.kind in writesCode }
        assertEquals(setOf(Ask.BUILD, Ask.FIX, Ask.CHANGE), code.map { it.kind }.toSet())
        assertContains(code.first { it.kind == Ask.BUILD }.all, line + "\n" + "H".repeat(300) + "T".repeat(100))
        code.forEach { assertContains(it.all, line) }
        assertContains(code.first { it.kind == Ask.CHANGE }.all, "$line\nMetric units.")
        assertTrue(other.isNotEmpty())
        other.forEach { assertFalse("house rules" in it.all, "${it.kind} saw the house rules") }
    }

    @Test fun `never passes, three rounds, then it says so`() = runTest {
        var n = 0 // each fix shows another wrong number, so the rounds go on
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script("broken:total") { "=== app.js\nbroken:total:${n++}\n=== END" }))
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        val events = a.events(job)
        assertEquals(listOf(1, 2, 3), events.all<JobEvent.RaceStarted>().map { it.round })
        assertEquals(6, n, "two lanes in each round")
        assertEquals(6, events.all<JobEvent.Built>().filter { it.round > 0 }.size)
        assertTrue(events.last() is JobEvent.Stopped && events.none { it is JobEvent.Done })
        assertTrue("3 rounds" in a.view(job).stopped!!)
    }

    @Test fun `the same failure in every fix of two rounds stops the job and names the check`() = runTest {
        var n = 0 // every fix is a new version that still shows 700
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script("broken:total") { "=== app.js\nbroken:total ${n++}\n=== END" }))
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        val events = a.events(job)
        assertEquals(listOf(1, 2), events.all<JobEvent.RaceStarted>().map { it.round }, "no third round")
        assertEquals(4, n)
        val why = a.view(job).stopped!!
        assertContains(why, "“Shows the total”")
        assertContains(why, "Expected: 900.0. Measured: 700.")
        assertContains(why, "Checks screen")
        rig.checkLogs("a")
    }

    @Test fun `a job stopped on a check that fails the same way goes on after a retry`() = runTest {
        var n = 0; var fixable = false
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script("broken:total") { if (fixable) "=== app.js\ngood()\n=== END" else "=== app.js\nbroken:total ${n++}\n=== END" }))
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertContains(a.view(job).stopped!!, "“Shows the total”")
        fixable = true
        a.engine.retry(job)
        rig.until("done after the retry") { a.view(job).phase == JobPhase.DONE }
        assertEquals(listOf(1, 2, 1), a.events(job).all<JobEvent.RaceStarted>().map { it.round })
        assertEquals(1, a.events(job).count { it is JobEvent.Stopped })
        rig.checkLogs("a")
    }

    @Test fun `a retry tests the kept version as it is, only code no test has seen gets the ids repair`() = runTest {
        // The repair gave every id but the row's (built from parts in code, say), so the scan calls the row missing every time.
        var n = 0; var fixable = false
        val base = script()
        val model = ScriptModel("m") { r -> when {
            r.kind == Ask.BUILD -> app("broken:total", "<html><body><input id=\"amount\"><button>Add</button><ul></ul><p></p><p></p></body></html>")
            r.kind == Ask.FIX && r.strategy == -1 -> "=== index.html\n${PAGE.replace("<li data-testid=\"row\">", "<li>")}\n=== END"
            r.kind == Ask.FIX -> if (fixable) "=== app.js\ngood()\n=== END" else "=== app.js\nbroken:total ${n++}\n=== END"
            else -> base(r)
        } }
        val repairs = { model.asked.count { it.kind == Ask.FIX && it.strategy == -1 } }
        val rig = Rig(this); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertContains(a.view(job).stopped!!, "“Shows the total”")
        assertEquals(1, repairs(), "a fresh request with missing ids is repaired once")
        val kept = a.view(job).current!!
        fixable = true
        a.engine.retry(job)
        rig.until("done after the retry") { a.view(job).phase == JobPhase.DONE }
        val retried = a.events(job).let { e -> e.drop(e.indexOfLast { it is JobEvent.Pinned } + 1) }
        assertEquals(1, repairs(), "no repair on the retry")
        assertEquals(kept, (retried.first() as JobEvent.Proved).proof.version, "the kept version is tested first, as it is")
        assertTrue(retried.none { it is JobEvent.Built && it.round == 0 })
        a.engine.change(job, "Make it blue")
        rig.until("the follow-up is done") { a.view(job).requests.size == 2 && a.view(job).phase == JobPhase.DONE }
        assertEquals(2, repairs(), "the new code of a follow-up is not tested yet, so it gets its own repair")
        rig.checkLogs("a")
    }

    @Test fun `every missing test id is named in one repair before any check runs`() = runTest {
        // The on-phone model gave no element the ids the checks use; one proof after another failed on them, one id per round.
        // "amount" is there as a plain id, which the Prover accepts. A row needs its test id on each row.
        val bare = app("good()", "<html><body><input id=\"amount\"><button>Add</button><ul id=\"row\"></ul><p class=\"total\"></p><p></p></body></html>")
        val repaired = "NOTE: gave them their ids\n=== index.html\n$PAGE\n=== END"
        val base = script()
        val model = ScriptModel("m") { r -> when { r.kind == Ask.BUILD -> bare; r.kind == Ask.FIX && r.strategy == -1 -> repaired; else -> base(r) } }
        val rig = Rig(this); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "Built", "Proved", "Done"), a.events(job).names())
        val fix = model.asked.single { it.kind == Ask.FIX }.all
        for (id in listOf("add", "total", "each")) assertContains(fix, "No element carries data-testid=\"$id\".")
        assertContains(fix, "Not enough elements carry data-testid=\"row\".")
        assertFalse("data-testid=\"amount\"" in fix, "found by its id")
        assertEquals(4, a.driver.ran, "the checks ran once, on the repaired app")
        assertTrue(a.events(job).all<JobEvent.Built>()[1].note.startsWith("Added the names the checks look for."))
        assertEquals("Repaired the first version", a.view(job).trace().steps[4].what, "no error at the start")
    }

    @Test fun `ids the Prover can find need no repair`() = runTest {
        // Test ids set in code, and plain ids for elements that are not rows, as the Prover finds them.
        val page = "<html><body><input id=\"amount\"><button id='add'>Add</button><ul></ul><p id=total></p><p data-testid=\"each\"></p></body></html>"
        val built = app("li.setAttribute('data-testid', 'row');", page)
        val base = script()
        val model = ScriptModel("m") { r -> if (r.kind == Ask.BUILD) built else base(r) }
        val rig = Rig(this); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "Proved", "Done"), a.events(job).names())
        assertTrue(model.asked.none { it.kind == Ask.FIX })
    }

    @Test fun `a fix round names every missing test id, not only the one a check stopped at`() = runTest {
        val bare = app("broken:total", "<html><body><input><button>Add</button><ul></ul><p></p><p></p></body></html>")
        val base = script()
        val model = ScriptModel("m") { r -> when { r.kind == Ask.BUILD -> bare; r.kind == Ask.FIX && r.strategy == -1 -> "I cannot."; r.kind == Ask.FIX -> "=== app.js\ngood()\n=== END"; else -> base(r) } }
        val rig = Rig(this); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        // Only "Shows the total" failed; the ids of the checks that passed were found.
        val lane = model.asked.first { it.kind == Ask.FIX && it.strategy >= 0 }.all
        for (id in listOf("amount", "add", "total")) assertContains(lane, "No element carries data-testid=\"$id\".")
        assertFalse("data-testid=\"each\"" in lane || "data-testid=\"row\"" in lane)
    }

    @Test fun `Toli in the background is not a broken app, the test waits for the screen`() = runTest {
        // late: the phone still says it is in front, so the driver is the first to notice.
        for (late in listOf(false, true)) {
            val rig = Rig(this); val model = ScriptModel("m", answer = script()); val a = rig.phone("a", model)
            a.driver.away = true
            if (late) a.inFront = { true }
            val job = a.engine.ask(REQUEST, "en")
            rig.until("written") { a.view(job).built }
            delay(10 * 60_000)
            assertEquals(0, model.asked.count { it.kind == Ask.FIX }, "late $late: ${a.events(job).names()}")
            assertTrue(a.view(job).proofs.isEmpty() && !a.view(job).over, "late $late: ${a.events(job).names()}")
            if (!late) assertEquals(NO_SCREEN, a.state.waiting[job])
            a.driver.away = false
            rig.ended(a, job)
            assertEquals(JobPhase.DONE, a.view(job).phase, "late $late: ${a.events(job).names()}")
            assertEquals(1, a.view(job).proofs.size)
        }
    }

    @Test fun `testing a finished app again from the background keeps its proof`() = runTest {
        for (late in listOf(false, true)) {
            val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script()))
            val job = a.engine.ask(REQUEST, "en")
            rig.ended(a, job)
            a.driver.away = true
            if (late) a.inFront = { true }
            a.engine.proveAgain(job)
            delay(60_000)
            assertEquals(JobPhase.DONE, a.view(job).phase, "late $late: ${a.events(job).names()}")
            assertEquals(1, a.view(job).proofs.size)
            if (!late) assertEquals(NO_SCREEN, a.state.waiting[job])
            a.driver.away = false
            rig.until("tested again") { a.view(job).proofs.size == 2 }
            assertEquals(JobPhase.DONE, a.view(job).phase)
        }
    }

    @Test fun `a useless answer costs a turn, not the job`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total") { req -> if (req.strategy == 2) patch("broken:total", "good()") else "I would change the function." })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertEquals(listOf(-1, 1), a.events(job).all<JobEvent.FixKept>().map { it.lane })
        assertEquals(listOf(0, 1, 1, 2), model.asked.filter { it.kind == Ask.FIX }.map { it.strategy })
    }

    @Test fun `an error at the start is repaired once before any check runs`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("crash") { req -> if (req.strategy == -1) patch("crash", "good()") else "" })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "Built", "Proved", "Done"), a.events(job).names())
        assertTrue("TypeError: x is undefined" in model.asked.single { it.kind == Ask.FIX }.all)
        assertEquals(4, a.driver.ran)
        assertEquals("Repaired the first version after a start-up error", a.view(job).trace().steps[4].what)
    }

    @Test fun `the repair of an error at the start carries the house rules`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("crash") { req -> if (req.strategy == -1) patch("crash", "good()") else "" })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en", "Labels in Hindi.")
        rig.ended(a, job)
        assertContains(model.asked.single { it.kind == Ask.FIX }.all, "The user's house rules. Follow them unless they break a rule above:\nLabels in Hindi.")
    }

    @Test fun `a retry keeps the newest house rules, also the second time`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", msPerPiece = 500, answer = script())
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en", "Rules A.")
        for ((n, rules) in listOf("Rules B.", null).withIndex()) {
            rig.until("building") { a.state.code != null }
            a.engine.stop(job)
            rig.until("stopped", 1_000) { a.view(job).phase == JobPhase.STOPPED }
            if (rules == null) a.engine.retry(job) else a.engine.retry(job, rules)
            rig.until("retried") { a.events(job).all<JobEvent.Pinned>().size == n + 2 }
            delay(1_000)
        }
        rig.until("done") { a.view(job).phase == JobPhase.DONE }
        assertEquals(listOf("Rules A.", "Rules B.", "Rules B."), a.events(job).all<JobEvent.Pinned>().map { it.rules })
        assertEquals(1, a.view(job).requests.size)
        val build = model.asked.last { it.kind == Ask.BUILD }.all
        assertContains(build, "Rules B.")
        assertFalse("Rules A." in build)
    }

    @Test fun `a repair that does not help is not tried twice`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("crash") { req -> if (req.strategy == -1) patch("crash", "crash again") else "=== app.js\ngood()\n=== END" })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(1, model.asked.count { it.kind == Ask.FIX && it.strategy == -1 })
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertEquals(1, a.events(job).all<JobEvent.RaceStarted>().size)
    }

    @Test fun `a fix whose block does not match is asked for as a whole file`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total") { req -> if (req.messages.size == 1) patch("not there", "x") else "=== app.js\ngood()\n=== END" })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals("good()\n", a.view(job).bundle!!.files["app.js"])
        assertEquals(listOf(1, 3), model.asked.filter { it.kind == Ask.FIX }.map { it.messages.size })
    }

    @Test fun `unusable checks get one repair round, an output that was cut off is continued`() = runTest {
        val rig = Rig(this)
        val half = app("good()").length / 2
        val model = object : ModelClient {
            override val name = "m"; override val local = true
            val asked = ArrayList<ModelRequest>()
            override fun stream(req: ModelRequest) = kotlinx.coroutines.flow.flow {
                asked += req
                val first = req.messages.size == 1
                val text = when (req.kind) {
                    Ask.CHECKS -> if (first) "I think these are good checks: {\"checks\": oops" else CHECKS
                    Ask.BUILD -> if (first) app("good()").take(half) else app("good()").drop(half)
                    else -> script()(req)
                }
                emit(ModelDelta.Text(text)); emit(ModelDelta.End(cutOff = req.kind == Ask.BUILD && first))
            }
        }
        val a = rig.phone("a", ScriptModel("unused") { "" })
        val store = MemoryStore()
        val engine = CrewEngine("z", FakeLink(rig.net, "z"), store, FakeDriver(), { model }, { NodeStatus("z", "Z", "X", 1, 1, 80, false, 0) }, { rig.now }, backgroundScope, io = kotlin.coroutines.EmptyCoroutineContext)
        engine.start()
        val job = engine.ask(REQUEST, "en")
        rig.until("done") { engine.state.value.jobs[job]?.over == true }
        assertEquals(JobPhase.DONE, engine.state.value.jobs[job]!!.phase)
        assertEquals("good()\n", engine.state.value.jobs[job]!!.bundle!!.files["app.js"])
        assertEquals(2, model.asked.count { it.kind == Ask.CHECKS })
        assertTrue(a.state.jobs.isEmpty())
    }

    @Test fun `a change keeps old checks, drops contradicted ones and patches the app`() = runTest {
        val rig = Rig(this); val base = script("broken:total")
        val model = ScriptModel("m", answer = { req ->
            if (req.kind == Ask.CHECKS && "Make it blue" in req.all) """{"ui":[{"id":"theme","kind":"button","purpose":"blue"}],"drop":["c1"],"checks":[{"title":"Is blue","why":"blue","steps":[{"t":"tap","target":"theme"},{"t":"expectVisible","target":"theme"}]}]}"""
            else base(req)
        })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        a.engine.change(job, "Make it blue")
        rig.until("changed") { a.view(job).requests.size == 2 && a.view(job).over }
        val v = a.view(job)
        assertEquals(JobPhase.DONE, v.phase)
        assertEquals(listOf("c2" to "regression", "c3" to "request", "c4" to "request", "c5" to "request"), v.live.map { it.id to it.source })
        assertEquals(setOf("c1"), v.disputed)
        assertTrue(v.ui.map { it.id }.containsAll(listOf("total", "theme")))
        assertEquals("good()\nblue()\n", v.bundle!!.files["app.js"], "patched, not written again")
        assertEquals(1, model.asked.count { it.kind == Ask.BUILD })
        assertEquals(setOf("c2", "c3", "c4", "c5"), v.proofs.last().results.map { it.checkId }.toSet())
        assertEquals("Hostel split", v.title)
    }

    @Test fun `a change that fails or is stopped keeps the proven app at hand`() = runTest {
        for (stopAtOnce in listOf(false, true)) {
            var n = 0; val ok = script()
            val rig = Rig(this)
            val a = rig.phone("a", ScriptModel("m") { r -> when (r.kind) { Ask.CHANGE -> patch("good()", "broken:total"); Ask.FIX -> "=== app.js\nbroken:total ${++n}\n=== END"; else -> ok(r) } })
            val job = a.engine.ask(REQUEST, "en")
            rig.ended(a, job)
            val proven = a.view(job).done!!
            assertEquals(proven, a.view(job).proven)
            a.engine.change(job, "Make it blue")
            if (stopAtOnce) a.engine.stop(job)
            rig.until("the change ended") { a.view(job).requests.size == 2 && a.view(job).over }
            val v = a.view(job)
            assertEquals(JobPhase.STOPPED, v.phase, "stop $stopAtOnce: ${a.events(job).names()}")
            if (!stopAtOnce) assertTrue(v.current != proven, "control: the failed change is the current version")
            assertEquals(proven, v.proven, "stop $stopAtOnce")
            assertTrue("broken" !in v.versions.getValue(proven).files.getValue("app.js"))
        }
    }

    @Test fun `a change that would pass the limit of checks says so plainly`() = runTest {
        var n = 0; val ok = script()
        val more = """{"ui":[],"drop":[],"checks":[${(1..5).joinToString(",") { """{"title":"New $it","why":"Make it nicer","steps":[{"t":"tap","target":"add"},{"t":"expectVisible","target":"row"}]}""" }}]}"""
        val model = ScriptModel("m") { r -> when (r.kind) { Ask.CHECKS -> if ("asks for a change" in r.messages[0].text) more else ok(r); Ask.CHANGE -> app("good() // ${++n}"); else -> ok(r) } }
        val rig = Rig(this); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        var asked = 0
        for (i in 1..10) {
            val before = a.view(job).live.size
            asked = model.asked.size
            a.engine.change(job, "Make it nicer $i")
            rig.until("change $i ended") { a.view(job).requests.size == i + 1 && a.view(job).over }
            if (before + 5 <= MAX_CHECKS) assertEquals(JobPhase.DONE, a.view(job).phase, "change $i: ${a.view(job).stopped}") else break
        }
        val v = a.view(job)
        assertEquals("This app would have 44 checks, and 40 is the most. Mark some checks as wrong, or start a new app.", v.stopped)
        assertEquals(listOf(Ask.CHECKS), model.asked.drop(asked).map { it.kind }, "asked once, not three times")
        assertTrue(a.events(job).takeLastWhile { it !is JobEvent.Pinned }.none { it is JobEvent.Disputed })
        assertEquals(39, v.live.size)
    }

    @Test fun `stop ends it at once and retry goes on from there`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", msPerPiece = 500, answer = script())
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.until("building") { a.state.code != null }
        a.engine.stop(job)
        rig.until("stopped", 1_000) { a.view(job).phase == JobPhase.STOPPED }
        val calls = model.asked.size
        delay(60_000)
        assertEquals(calls, model.asked.size)
        a.engine.retry(job)
        rig.until("done") { a.view(job).phase == JobPhase.DONE }
        assertEquals(1, a.events(job).all<JobEvent.ChecksReady>().size, "the checks were kept")
    }

    @Test fun `two quick removals of the last two checks of an unproven job leave one check and say why`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total") { "nothing" }); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(null, a.view(job).done, "control: the job is stopped with nothing proven")
        for (c in listOf("c1", "c2")) { a.engine.dispute(job, c, "wrong"); delay(20) }
        rig.until("two left") { a.view(job).live.size == 2 && a.view(job).over }
        a.engine.dispute(job, "c3", "wrong"); a.engine.dispute(job, "c4", "wrong") // no pause between
        var said: String? = null // the screen's line goes away with the next entry of the log
        rig.until("the refusal is shown") { said = a.state.waiting[job]; said != null }
        assertEquals("This could not be saved: $LAST_CHECK", said)
        delay(5_000)
        assertEquals(1, a.view(job).live.size)
        assertEquals(3, a.events(job).count { it is JobEvent.Disputed })
    }

    @Test fun `a request that replaces every old check still disputes each of them`() = runTest {
        val rig = Rig(this); val base = script()
        val replaced = """{"ui":[],"drop":["c1","c2","c3","c4"],"checks":[{"title":"Is blue","why":"blue","steps":[{"t":"tap","target":"add"},{"t":"expectVisible","target":"row"}]}]}"""
        val model = ScriptModel("m", answer = { req -> if (req.kind == Ask.CHECKS && "Replace everything" in req.all) replaced else base(req) })
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        a.engine.change(job, "Replace everything")
        rig.until("changed") { a.view(job).requests.size == 2 && a.view(job).over }
        val disputes = a.events(job).all<JobEvent.Disputed>()
        assertEquals(listOf("c1", "c2", "c3", "c4"), disputes.map { it.checkId })
        assertTrue(disputes.all { it.reason == "The new request replaces it." })
        assertEquals(listOf("Is blue"), a.view(job).live.map { it.title })
    }

    @Test fun `the budget ends a job`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script("broken:total") { "nothing useful" })
        val a = rig.phone("a", model, limits = Limits(calls = 5))
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(OUT_OF_BUDGET, a.view(job).stopped)
        assertTrue(model.asked.size in 5..6, "${model.asked.size} calls")
        val b = rig.phone("b", ScriptModel("m", answer = script()), limits = Limits(outputTokens = 100))
        val other = b.engine.ask(REQUEST, "en")
        rig.ended(b, other)
        assertEquals(OUT_OF_BUDGET, b.view(other).stopped)
    }

    @Test fun `without a model it waits and says why, then goes on`() = runTest {
        val rig = Rig(this); val a = rig.phone("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("waits") { a.state.waiting[job] == NO_MODEL }
        delay(60_000)
        assertEquals(listOf("Pinned"), a.events(job).names())
        a.model = ScriptModel("m", answer = script())
        rig.ended(a, job)
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertTrue(a.state.waiting.isEmpty())
    }

    @Test fun `a refused key stops the job with the model's words, trouble on the way is tried again`() = runTest {
        val rig = Rig(this); var n = 0
        val a = rig.phone("a", ScriptModel("m") { throw ModelError("The key was not accepted.", retryable = false) })
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals("The key was not accepted.", a.view(job).stopped)
        assertEquals(1, a.model!!.asked.size)
        val ok = script()
        val b = rig.phone("b", ScriptModel("m") { if (n++ < 2) throw ModelError("No network.", retryable = true) else ok(it) })
        val other = b.engine.ask(REQUEST, "en")
        rig.ended(b, other)
        assertEquals(JobPhase.DONE, b.view(other).phase)
    }

    @Test fun `a disputed check no longer decides`() = runTest {
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script("broken:total") { "=== app.js\nbroken:total too\n=== END" }))
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        a.engine.dispute(job, "c2", "The total is right")
        rig.until("done") { a.view(job).phase == JobPhase.DONE }
        assertEquals(setOf("c1", "c3", "c4"), a.view(job).proofs.last().results.map { it.checkId }.toSet())
        assertEquals("The total is right", a.events(job).all<JobEvent.Disputed>().single().reason)
    }

    @Test fun `a check dropped on a finished app is dropped, and the app is tested on the rest`() = runTest {
        val rig = Rig(this); val model = ScriptModel("m", answer = script()); val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        val calls = model.asked.size
        a.engine.dispute(job, "c2", "The total is wrong")
        rig.until("tested again") { a.view(job).proofs.size == 2 }
        val v = a.view(job)
        assertEquals(listOf("Disputed", "Proved"), a.events(job).takeLast(2).names())
        assertEquals(JobPhase.DONE, v.phase)
        assertEquals(listOf("c1", "c3", "c4"), v.live.map { it.id })
        assertEquals(v.live.map { it.id }, v.proofs.last().results.map { it.checkId })
        assertTrue(a.state.checks(job).all { it.result?.pass == true }, "every check on the card has its result")
        assertEquals(calls, model.asked.size, "no model is needed")
        for (c in listOf("c1", "c3")) { a.engine.dispute(job, c, "wrong"); rig.until("dropped $c") { a.view(job).live.none { it.id == c } && a.view(job).proofs.last().results.none { it.checkId == c } } }
        val entries = a.log(job).size
        a.engine.dispute(job, "c4", "wrong")
        delay(60_000)
        assertEquals(listOf("c4"), a.view(job).live.map { it.id }, "the last check of a finished app stays")
        assertEquals(entries, a.log(job).size)
        assertEquals("This could not be saved: $LAST_CHECK", a.state.waiting[job], "the person is told why the last check stays")
        a.engine.stop(job)
        delay(60_000)
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertEquals(null, a.state.waiting[job], "a stop that came after the end adds no reason of its own, and as a new wish it clears the old one")
        rig.checkLogs("a")
    }

    @Test fun `a step that cannot be stored is not half there`() = runTest {
        val rig = Rig(this); val store = MemoryStore(); var full = true
        val a = rig.phone("a", ScriptModel("m", answer = script()), store = store)
        store.onAppend = { _, e -> if (e.event is JobEvent.Built && full) { full = false; error("No space left") } }
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertEquals(a.view(job).log, store.read(job))
        rig.checkLogs("a")
    }

    @Test fun `a job that lost its model service keeps its checks for retry`() = runTest {
        val rig = Rig(this); var down = true; val ok = script()
        val model = ScriptModel("m") { if (it.kind == Ask.BUILD && down) throw ModelError("No network.", retryable = true) else ok(it) }
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals("No network.", a.view(job).stopped)
        assertEquals(3, model.asked.count { it.kind == Ask.BUILD })
        val checks = a.view(job).live; val asked = model.asked.count { it.kind == Ask.CHECKS }
        down = false
        a.engine.retry(job)
        rig.until("done") { a.view(job).phase == JobPhase.DONE }
        assertEquals(checks, a.view(job).live)
        assertEquals(asked, model.asked.count { it.kind == Ask.CHECKS })
    }

    @Test fun `full storage halts the job without spending more, and retry goes on`() = runTest {
        val rig = Rig(this); val store = MemoryStore(); var full = true; val model = ScriptModel("m", answer = script())
        val a = rig.phone("a", model, store = store)
        store.onAppend = { _, e -> if (full && (e.event is JobEvent.Built || e.event is JobEvent.Stopped)) error("No space left") }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("told why") { "No space left" in a.state.waiting[job].orEmpty() }
        val calls = model.asked.size
        delay(60_000)
        assertEquals(calls, model.asked.size)
        assertEquals(a.view(job).log, store.read(job))
        full = false
        a.engine.retry(job)
        rig.ended(a, job)
        assertEquals(JobPhase.DONE, a.view(job).phase)
        rig.checkLogs("a")
    }

    @Test fun `a request or change that cannot be stored says so`() = runTest {
        val rig = Rig(this); val store = MemoryStore(); var full = true
        val a = rig.phone("a", ScriptModel("m", answer = script()), store = store)
        store.onAppend = { _, e -> if (full && e.event is JobEvent.Pinned) error("No space left") }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("told why") { "No space left" in a.state.waiting[job].orEmpty() }
        assertTrue(job !in a.state.jobs)
        full = false
        val second = a.engine.ask(REQUEST, "en")
        rig.ended(a, second)
        full = true
        a.engine.change(second, "Make it blue")
        rig.until("told why") { "No space left" in a.state.waiting[second].orEmpty() }
        assertEquals(JobPhase.DONE, a.view(second).phase)
        full = false
        a.engine.change(second, "Make it blue")
        rig.until("changed") { a.view(second).requests.size == 2 && a.view(second).over }
        assertEquals(null, a.state.waiting[second], "the reason goes once the change is stored")
    }

    /** The whole path with a failed proof and a fix, and after how many entries the phone restarts. */
    private suspend fun TestScope.crashAfter(entries: Int): Rig.Phone {
        val rig = Rig(this); val store = MemoryStore()
        val first = rig.phone("a", ScriptModel("m", answer = script("broken:total")), store = store)
        var crash = false
        store.onAppend = { _, e -> if (e.seq == entries - 1) { crash = true; store.dead = true; error("power off") } }
        val job = first.engine.ask(REQUEST, "en")
        rig.until("crash") { crash || first.view(job).over }
        first.kill(true)
        store.onAppend = { _, _ -> }; store.dead = false
        val second = rig.phone("a", ScriptModel("m", answer = script("broken:total")), store = store)
        rig.until("finished after a restart at $entries") { second.state.jobs[job]?.over == true }
        rig.checkLogs("a")
        return second
    }

    @Test fun `a crash after any step loses nothing`() = runTest {
        val whole = crashAfter(1_000).let { it.events(it.store.jobs().single()) }
        assertEquals(10, whole.size)
        for (n in 1..whole.size) {
            val a = crashAfter(n)
            val events = a.events(a.store.jobs().single())
            assertEquals(1, events.count { it is JobEvent.Done }, "crash after $n")
            assertEquals(whole.names(), events.names(), "crash after $n")
            if (n < whole.size) assertTrue(a.model!!.asked.isNotEmpty() || n > 6, "crash after $n: the second run did the rest")
        }
    }

    // ---- Finished jobs that came with the app ----

    private suspend fun TestScope.foreignJob(js: String): Pair<String, List<LogEntry>> {
        val rig = Rig(this)
        val x = rig.phone("x9", ScriptModel("cloud", answer = script("broken:total") { patch("broken:total", js) }), 12_000); rig.phone("y9")
        rig.connectAll(); rig.settled("x9", "y9")
        val job = x.engine.ask(REQUEST, "en")
        rig.until("done") { x.view(job).over }
        assertEquals(JobPhase.DONE, x.view(job).phase)
        rig.phones.values.toList().forEach { it.kill(true) }
        return job to x.log(job)
    }

    @Test fun `a finished job from unknown phones loads, shows and proves again without a model`() = runTest {
        val (job, log) = foreignJob("good()")
        assertTrue(log.map { it.node }.toSet() == setOf("x9") && log.any { (it.event as? JobEvent.Proved)?.proof?.by == "y9" })
        val store = MemoryStore().apply { append(job, log) }
        val rig = Rig(this); val a = rig.phone("a", store = store)
        rig.until("loads") { a.view(job).phase == JobPhase.DONE }
        delay(30_000)
        assertEquals(log, a.log(job), "nothing happens by itself")
        assertEquals("a", a.state.lead)
        assertEquals(0, a.driver.ran)

        a.engine.proveAgain(job)
        rig.until("live results show") { a.state.checks(job).let { l -> l[0].result != null && l[0].by == "a" && l[1].running } }
        assertEquals(Doing.TEST, a.state.phones.single().doing)
        rig.until("new proof") { a.log(job).size > log.size }
        delay(30_000)
        assertEquals(listOf("Proved"), a.events(job).drop(log.size).names())
        val v = a.view(job)
        assertEquals("a" to true, v.proofs.last().let { it.by to it.pass })
        assertEquals(JobPhase.DONE, v.phase)
        assertEquals(4, a.driver.ran)
        assertEquals(listOf("a", "a", "a", "a"), a.state.checks(job).map { it.by })
        rig.checkLogs("a")
    }

    @Test fun `a new test run that fails is shown and starts no fixes`() = runTest {
        val (job, log) = foreignJob("good()")
        val store = MemoryStore().apply { append(job, log) }
        val model = ScriptModel("m", answer = script())
        val rig = Rig(this); val a = rig.phone("a", model, store = store)
        rig.until("loads") { a.view(job).over }
        val honest = a.driver
        honest.lie = "each"
        a.engine.proveAgain(job)
        rig.until("fails") { a.view(job).phase == JobPhase.STOPPED }
        delay(60_000)
        assertEquals(listOf("Proved"), a.events(job).drop(log.size).names())
        assertEquals(0, model.asked.size)
        assertEquals(1, a.state.checks(job).count { it.result?.pass == false })
        assertNotNull(a.view(job).stopped)

        honest.lie = null
        a.engine.proveAgain(job)
        rig.until("passes again") { a.view(job).phase == JobPhase.DONE }
        assertEquals(listOf("Proved", "Proved", "Done"), a.events(job).drop(log.size).names())
        assertEquals(0, model.asked.size)
        rig.checkLogs("a")
    }

    @Test fun `a job can be seen as it was after any step`() = runTest {
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("m", answer = script("broken:total")))
        val job = a.engine.ask(REQUEST, "en")
        rig.ended(a, job)
        assertEquals(
            listOf(JobPhase.CHECKS, JobPhase.CHECKS, JobPhase.PLAN, JobPhase.BUILD, JobPhase.PROVE, JobPhase.FIX, JobPhase.FIX, JobPhase.FIX, JobPhase.FIX, JobPhase.FIX, JobPhase.DONE),
            (0..10).map { a.engine.viewAt(job, it)!!.phase },
        )
        assertEquals(a.view(job), a.engine.viewAt(job, 99))
        assertNull(a.engine.viewAt("nothing", 1))
    }
}
