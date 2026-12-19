package dev.toli.core.crew

import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CHECKS_NOT_TAKEN
import dev.toli.core.job.CHECKS_WHILE_RUNNING
import dev.toli.core.job.EDIT_FAILED
import dev.toli.core.job.EDIT_NOT_TAKEN
import dev.toli.core.job.EDIT_WHILE_RUNNING
import dev.toli.core.job.Limits
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobPhase
import dev.toli.core.job.JobView
import dev.toli.core.job.LogEntry
import dev.toli.core.job.MAX_REQUEST
import dev.toli.core.job.MAX_TERM
import dev.toli.core.job.Metrics
import dev.toli.core.job.NO_MODEL
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.job.Theme
import dev.toli.core.job.baseCss
import dev.toli.core.job.styled
import dev.toli.core.job.CheckResult
import dev.toli.core.agent.Prompts
import dev.toli.core.job.genesis
import dev.toli.core.job.history
import dev.toli.core.link.CrewMsg
import dev.toli.core.prove.SAVE
import dev.toli.core.prove.Strength
import dev.toli.core.link.Member
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import dev.toli.core.sha256
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrewTest {
    private suspend fun Rig.done(job: String, vararg phones: String) = until("$job done on ${phones.toList()}") { phones.all { this.phones.getValue(it).view(job).phase == JobPhase.DONE } }
    private inline fun <reified T : CrewMsg> Rig.sent(from: String? = null, to: String? = null) = net.sent.filter { it.msg is T && (from == null || it.from == from) && (to == null || it.to == to) }

    /** "a" leads, "b" proves, "c" shows. */
    private suspend fun TestScope.trio(a: ScriptModel?, b: ScriptModel? = null, c: ScriptModel? = null): Rig {
        val rig = Rig(this)
        rig.phone("a", a, 12_000); rig.phone("b", b, 8_000); rig.phone("c", c, 6_000)
        rig.connectAll(); rig.settled("a", "b", "c")
        return rig
    }
    private suspend fun TestScope.pair(a: ScriptModel?, b: ScriptModel? = null): Rig {
        val rig = Rig(this)
        rig.phone("a", a, 12_000); rig.phone("b", b, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        return rig
    }

    @Test fun `the second phone writes the checks and tests, with the Lead's model`() = runTest {
        val model = ScriptModel("cloud", answer = script())
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        assertEquals(mapOf("a" to listOf(Role.LEAD), "b" to listOf(Role.STAGE, Role.PROVER)), a.state.phones.associate { it.node to it.roles })
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        assertEquals("b", a.events(job).all<JobEvent.ChecksReady>().single().by)
        assertEquals("b", a.view(job).proofs.single().by)
        assertEquals(0, a.driver.ran); assertEquals(4, b.driver.ran)
        assertEquals(3, rig.sent<CrewMsg.Think>("b", "a").size, "checks and the two second opinions, all borrowed")
        assertEquals(a.log(job), b.log(job))
        assertEquals(styled(a.view(job).bundle!!, Theme()), b.driver.loaded.last(), "the finished app is on the Stage, with the built-in stylesheet")
        assertEquals(b.store.blobs.keys.filter { it in a.view(job).proofs.single().let { p -> p.results.map { r -> r.shot } + p.shot } }.toSet(), a.store.blobs.keys, "screenshots reached the Lead")
        assertTrue(a.store.blobs.size == 5)
        rig.checkLogs("a", "b")
    }

    /** The trace names a phone that never tested from these, so they read as a proof names a phone. */
    @Test fun `the crew names its phones as their proofs do`() = runTest {
        val rig = pair(ScriptModel("cloud", answer = script())); val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val proof = a.view(job).proofs.single()
        assertEquals(mapOf("a" to "Phone a (X1)", "b" to proof.device), a.state.names())
    }

    @Test fun `a passing proof carries how many deliberate breakages its checks caught, to both phones`() = runTest {
        val rig = pair(ScriptModel("cloud", answer = script("good()\nlocalStorage.setItem('k', v)"))); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        // FakeDriver judges by "broken:" only, so the copy that saves nothing still passes every check: one tried, none caught.
        assertEquals(Strength(tried = 1, caught = 0, missed = listOf(SAVE)), a.view(job).proofs.single().strength)
        assertEquals(a.log(job), b.log(job))
        assertTrue(b.driver.loaded.any { "void('k', v)" in it.files.getValue("app.js") }, "the Prover ran the copy")
        assertEquals(styled(a.view(job).bundle!!, Theme()), b.driver.loaded.last(), "the real app is back on the Stage afterwards")
        rig.checkLogs("a", "b")
    }

    @Test fun `the Prover's request for checks holds only the pinned request`() = runTest {
        val model = ScriptModel("own", answer = script())
        val rig = pair(ScriptModel("cloud", answer = script()), model)
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.done(job, "a")
        val asked = model.asked.first { it.kind == Ask.CHECKS }
        assertTrue(REQUEST in asked.messages.single().text)
        assertEquals(0, rig.sent<CrewMsg.Think>().size, "it used its own model")
        val log = rig.phones.getValue("a").events(job).names()
        assertTrue(log.indexOf("ChecksReady") < log.indexOf("Built"))
    }

    /** Both models are on phones: the Lead's leads because it is the stronger one. Under a cloud Lead the Prover writes them itself, see below. */
    @Test fun `a slow model on the helping phone gives way to the Lead's model`() = runTest {
        val own = ScriptModel("small", local = true, answer = script())
        val rig = pair(ScriptModel("lead", local = true, answer = script()), own)
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        assertEquals("b", rig.phones.getValue("a").events(job).all<JobEvent.ChecksReady>().single().by)
        assertEquals(0, own.asked.size, "the Lead waits for the checks, so its model is free")
        assertEquals(3, rig.sent<CrewMsg.Think>("b", "a").size)
    }

    @Test fun `a Prover with a model on the phone writes the checks with it when the Lead's model is in the cloud`() = runTest {
        val own = ScriptModel("gemma on this phone", local = true, answer = script())
        val rig = pair(ScriptModel("cloud", answer = script()), own); val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val checks = a.events(job).all<JobEvent.ChecksReady>().single()
        assertEquals("b" to "gemma on this phone", checks.by to checks.model)
        assertEquals(listOf("cloud"), a.events(job).all<JobEvent.Built>().map { it.model }, "the code is the Lead's")
        assertEquals(0, rig.sent<CrewMsg.Think>("b", "a").size, "nothing borrowed")
        assertTrue(own.asked.any { it.kind == Ask.CHECKS } && own.asked.none { it.kind == Ask.BUILD || it.kind == Ask.FIX })
        assertEquals(listOf("b"), a.view(job).proofs.map { it.by })
        rig.checkLogs("a", "b")
    }

    @Test fun `a Prover whose model on the phone fails at the checks leaves them to the Lead and still tests the app`() = runTest {
        for (throws in listOf(true, false)) {
            val base = script()
            val own = ScriptModel("gemma on this phone", local = true) { r -> if (r.kind != Ask.CHECKS) base(r) else if (throws) error("out of memory") else "I would rather not." }
            val rig = pair(ScriptModel("cloud", answer = script()), own); val a = rig.phones.getValue("a")
            val job = a.engine.ask(REQUEST, "en")
            rig.done(job, "a", "b")
            val checks = a.events(job).all<JobEvent.ChecksReady>().single()
            assertTrue(own.asked.any { it.kind == Ask.CHECKS }, "it tried (throws: $throws)")
            assertEquals("a" to "cloud", checks.by to checks.model, "the Lead wrote them with its own model (throws: $throws)")
            assertEquals(listOf("b"), a.view(job).proofs.map { it.by }, "shunned for the checks only, it tests the first version (throws: $throws)")
        }
    }

    @Test fun `a hot Prover with a model on the phone leaves the checks to a cloud Lead, one without a model still writes them`() = runTest {
        for (own in listOf(ScriptModel("gemma on this phone", local = true, answer = script()), null)) {
            val rig = pair(ScriptModel("cloud", answer = script()), own); val a = rig.phones.getValue("a")
            rig.phones.getValue("b").thermal = 3
            rig.until("the Lead sees b hot") { a.state.phones.single { it.node == "b" }.status?.hot == true }
            val job = a.engine.ask(REQUEST, "en")
            rig.done(job, "a", "b")
            assertEquals(if (own == null) "b" else "a", a.events(job).all<JobEvent.ChecksReady>().single().by, "own model: ${own != null}")
            assertEquals(if (own == null) 3 else 0, rig.sent<CrewMsg.Think>("b", "a").size)
            assertTrue(own?.asked.orEmpty().isEmpty(), "the hot phone's model never ran")
            assertEquals(listOf("b"), a.view(job).proofs.map { it.by }, "a hot phone still tests")
        }
    }

    /**
     * The Lead counts checks once: 2 calls when another phone wrote them with its own model, or each of its own 3 calls
     * (the checks and two second opinions) as it makes or lends them. Once means the first limit stops the job before the code, the next lets it build.
     * When the phone's own model fails, its reply carries no count; the Lead's own checks after it are counted once.
     */
    @Test fun `the Lead counts the checks once, whether the Prover wrote them with its own model or with the Lead's`() = runTest {
        val base = script()
        val rows = listOf(
            Triple({ ScriptModel("gemma on this phone", local = true, answer = script()) }, 2, "b"),
            Triple({ null }, 3, "b"),
            Triple({ ScriptModel("gemma on this phone", local = true) { r -> if (r.kind == Ask.CHECKS) error("out of memory") else base(r) } }, 3, "a"),
        )
        for ((own, calls, by) in rows) {
            for (limit in listOf(calls, calls + 1)) {
                val rig = Rig(this)
                val a = rig.phone("a", ScriptModel("cloud", answer = script()), 12_000, limits = Limits(calls = limit)); rig.phone("b", own(), 8_000)
                rig.connectAll(); rig.settled("a", "b")
                val job = a.engine.ask(REQUEST, "en")
                rig.until("built or stopped") { a.events(job).any { it is JobEvent.Built || it is JobEvent.Stopped } }
                assertEquals(by, a.events(job).all<JobEvent.ChecksReady>().single().by)
                assertEquals(limit > calls, a.events(job).any { it is JobEvent.Built }, "checks by $by with $calls calls, limit $limit: ${a.events(job).names()}")
            }
        }
    }

    /** The Prover picks borrowed or its own model when it starts; that model may come up or go away before it answers. */
    private suspend fun TestScope.changesWhileWriting(comesUp: Boolean) {
        val calls = if (comesUp) 3 else 2 // counted as lent, or the phone's own model counted at the reply
        for (limit in listOf(calls, calls + 1)) {
            val rig = Rig(this)
            val own = ScriptModel("gemma on this phone", msPerPiece = 1_000, local = true, answer = script())
            val a = rig.phone("a", ScriptModel("cloud", msPerPiece = 1_000, answer = script()), 12_000, limits = Limits(calls = limit))
            val b = rig.phone("b", if (comesUp) null else own, 8_000)
            rig.connectAll(); rig.settled("a", "b")
            val job = a.engine.ask(REQUEST, "en")
            rig.until("b writes") { if (comesUp) rig.sent<CrewMsg.Think>("b", "a").isNotEmpty() else own.asked.isNotEmpty() }
            b.model = if (comesUp) own else null
            rig.until("the Lead sees the change") { (a.state.phones.single { it.node == "b" }.status?.brain != null) == comesUp }
            assertTrue(a.events(job).none { it is JobEvent.ChecksReady }, "still writing")
            rig.until("built or stopped") { a.events(job).any { it is JobEvent.Built || it is JobEvent.Stopped } }
            val checks = a.events(job).all<JobEvent.ChecksReady>().single()
            assertEquals("b" to (if (comesUp) "cloud" else "gemma on this phone"), checks.by to checks.model)
            assertEquals(limit > calls, a.events(job).any { it is JobEvent.Built }, "limit $limit: ${a.events(job).names()}")
        }
    }

    @Test fun `the Lead counts borrowed checks once when the Prover's model comes up while it writes them`() = runTest { changesWhileWriting(comesUp = true) }

    @Test fun `the Lead counts own-model checks once when the Prover's model goes away while it writes them`() = runTest { changesWhileWriting(comesUp = false) }

    /** A phone that gave way while writing the checks is asked for them again as Prover, with its own model: the Lead waits 8 minutes for those, not 15. */
    @Test fun `a phone with a cloud model takes over from a model slow at checks and writes them after a shorter wait`() = runTest {
        val slow = ScriptModel("small", msPerPiece = 60_000, local = true, answer = script())
        val rig = Rig(this)
        val a = rig.phone("a", slow, 8_000)
        val job = a.engine.ask(REQUEST, "en")
        rig.until("the slow model works") { slow.asked.size == 1 }
        rig.phone("b", ScriptModel("cloud", answer = script()), 8_000)
        rig.connectAll()
        val joined = rig.now
        rig.done(job, "a", "b")
        assertEquals(listOf(Ask.CHECKS, Ask.CHECKS), slow.asked.map { it.kind }, "once as Lead, once as Prover")
        val checks = a.view(job).log.single { it.event is JobEvent.ChecksReady }
        assertEquals("b" to "cloud", (checks.event as JobEvent.ChecksReady).let { it.by to it.model })
        val waited = checks.at - joined
        assertTrue(waited in 8 * 60_000L..9 * 60_000L, "the Lead wrote the checks $waited ms after b joined, not after 15 minutes")
        rig.checkLogs("a", "b")
    }

    /** The shorter wait is only for a phone's own model: checks written with the Lead's model get the full 15 minutes. */
    @Test fun `a Prover writing the checks with the Lead's model gets more than 8 minutes`() = runTest {
        val fast = ScriptModel("cloud", answer = script())
        val slow = ScriptModel("cloud", msPerPiece = 23_000, answer = script()) // 26 pieces of checks: about 10 minutes
        val rig = Rig(this)
        val a = rig.phone("a", fast, 12_000)
        a.other = object : ModelClient by fast { override fun stream(req: ModelRequest) = (if (req.kind == Ask.CHECKS) slow else fast).stream(req) }
        rig.phone("b", null, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val checks = a.view(job).log.single { it.event is JobEvent.ChecksReady }
        assertEquals("b", (checks.event as JobEvent.ChecksReady).by)
        assertTrue(checks.at - a.view(job).log.first().at > 8 * 60_000L, "the slow checks took ${checks.at - a.view(job).log.first().at} ms")
    }

    @Test fun `a phone with a cloud model takes over from a slow model in the middle of a step`() = runTest {
        // Slow at writing code. A Prover with a model on the phone writes the checks with it under a cloud Lead (19 Dec), so its checks may take long.
        val fast = ScriptModel("small", local = true, answer = script())
        val slow = ScriptModel("small", msPerPiece = 60_000, local = true, answer = script())
        val rig = Rig(this)
        val a = rig.phone("a", fast, 8_000)
        a.other = object : ModelClient by fast { override fun stream(req: ModelRequest) = (if (req.kind == Ask.BUILD) slow else fast).stream(req) }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("the slow model works") { slow.asked.size == 1 }
        val b = rig.phone("b", ScriptModel("cloud", answer = script()), 8_000)
        rig.connectAll()
        val joined = rig.now
        rig.done(job, "a", "b")
        assertTrue(rig.now - joined < 60_000, "took ${rig.now - joined} ms")
        assertEquals("b", a.state.lead)
        assertEquals(0, slow.finished, "the slow step was given up")
        assertEquals("b", a.view(job).log.map { it.event }.all<JobEvent.LeadChanged>().single().to)
        assertEquals("Phone b has a cloud model", a.events(job).all<JobEvent.LeadChanged>().single().why, "nobody is hot here")
        rig.checkLogs("a", "b")
    }

    @Test fun `in a fix race a phone's own model works beside a local Lead, but not instead of a cloud model`() = runTest {
        for (leadLocal in listOf(false, true)) {
            val own = ScriptModel("small", local = true, answer = lanes("", patch("broken:total", "good()", "found it")))
            val rig = pair(ScriptModel("lead", local = leadLocal, answer = lanes("", patch("broken:total", "good()", "found it"))), own)
            val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
            rig.done(job, "a", "b")
            assertEquals(if (leadLocal) 1 else 0, own.asked.count { it.kind == Ask.FIX }, "lead local: $leadLocal")
        }
    }

    @Test fun `live progress is visible on both phones`() = runTest {
        val rig = pair(ScriptModel("cloud", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b writes checks") { a.state.phones.first { it.node == "b" }.doing == Doing.CHECKS && b.state.phones.first().doing == Doing.CHECKS }
        rig.until("a writes code") { b.state.phones.first { it.node == "a" }.doing == Doing.CODE }
        rig.until("third check runs") { listOf(a, b).all { p -> p.state.checks(job).let { l -> l.count { it.result != null } == 2 && l[2].running && l[0].by == "b" } } }
        rig.done(job, "a", "b")
        assertFalse(listOf(a, b).any { p -> p.state.checks(job).any { it.running } })
    }

    /** Phone session 5: the Prover's own model failed at the checks, the Lead wrote them, and the Lead's state must say the Lead writes them. */
    @Test fun `when the Prover's own model fails at the checks the Lead writes them and its state says so`() = runTest {
        val broken = ScriptModel("small", local = true) { req -> if (req.kind == Ask.CHECKS) throw dev.toli.core.model.ModelError("The model on this phone stopped with an error.", retryable = true) else script()(req) }
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("cloud", answer = script()), 12_000); rig.phone("b", broken, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b's model failed at the checks") { broken.asked.any { it.kind == Ask.CHECKS } && a.view(job).checks.isEmpty() }
        rig.until("a shows itself writing the checks") { a.state.phones.first { it.node == "a" }.doing == Doing.CHECKS && a.state.phones.first { it.node == "b" }.doing != Doing.CHECKS }
        rig.done(job, "a", "b")
        assertEquals("a", (a.view(job).log.single { it.event is JobEvent.ChecksReady }.event as JobEvent.ChecksReady).by)
    }

    // ---- Fix race ----

    private fun lanes(vararg answers: String) = script("broken:total\nkeep()") { req -> answers[req.strategy.coerceAtLeast(0)] }

    @Test fun `three phones race, the passing fix wins and the slow ones are cancelled`() = runTest {
        val slow = "wait()\n".repeat(400)
        val a = ScriptModel("ma", answer = lanes("=== app.js\nbroken:total\n$slow\n=== END", "", ""))
        val b = ScriptModel("mb", answer = lanes("", patch("broken:total", "good()", "found it"), ""))
        val c = ScriptModel("mc", answer = lanes("", "", "=== app.js\n$slow\n=== END"))
        val rig = trio(a, b, c)
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.until("racing") { rig.phones.getValue("c").state.lanes(job).size == 3 }
        assertEquals(listOf("a", "b", "c"), rig.phones.getValue("c").state.lanes(job).map { it.lane.node })
        rig.until("fixes are written") { rig.phones.getValue("a").state.phones.all { it.doing == Doing.FIX } }
        rig.done(job, "a", "b", "c")
        val view = rig.phones.getValue("a").view(job)
        assertEquals(JobEvent.FixKept(1, view.done!!, 1, "b"), view.races.single().kept)
        assertEquals("good()\nkeep()\n", view.bundle!!.files["app.js"])
        assertEquals("b", view.proofs.last().by, "proved on the phone that made it")
        assertEquals("found it", view.races.single().built.getValue(1).note)
        assertEquals(listOf(LaneState.CANCELLED, LaneState.PASSED, LaneState.CANCELLED), rig.phones.getValue("a").state.lanes(job).map { it.state })
        assertTrue(rig.sent<CrewMsg.Cancel>("a", "c").isNotEmpty())
        val asked = rig.net.sent.map { it.msg }.filterIsInstance<CrewMsg.TryFix>()
        assertEquals(listOf(listOf("c2"), listOf("c2")), asked.map { t -> t.checks.map { it.id } }, "other phones hear only of failed checks")
        assertTrue(asked.all { t -> t.failure.results.map { it.checkId } == listOf("c2") })
        delay(120_000)
        assertEquals(a.asked.size - 1, a.finished, "the Lead's own lane stopped writing")
        assertEquals(c.asked.size - 1, c.finished, "the other lane stopped writing")
        rig.checkLogs("a", "b", "c")
    }

    @Test fun `a lane phone cuts the house rules the Lead sends it to 400 characters`() = runTest {
        val b = ScriptModel("mb", answer = { "I would change the function." })
        val rig = pair(ScriptModel("ma", answer = script()), b); val bp = rig.phones.getValue("b")
        val bundle = dev.toli.core.job.AppBundle(mapOf("index.html" to "<html></html>", "app.js" to "good()"))
        val proof = dev.toli.core.job.Proof(bundle.hash, "a", "X", listOf(CheckResult("c1", false)), dev.toli.core.job.Metrics(1), emptyList())
        val check = dev.toli.core.job.Check("c1", "one", steps = listOf(dev.toli.core.job.Step.ExpectVisible("a")))
        val rules = "H".repeat(400) + "TOO MUCH"
        bp.link.arrive("a", CrewMsg.TryFix("f1", "j1", 1, 0, Prompts.STRATEGIES[0], REQUEST, emptyList(), bundle, proof, listOf(check), rules), null)
        rig.until("the lane phone asked its model") { b.asked.isNotEmpty() }
        val text = b.asked.single().messages[0].text
        assertTrue("house rules. Follow them unless they break a rule above:\n" + "H".repeat(400) in text)
        assertFalse("TOO MUCH" in text || "H".repeat(401) in text)
    }

    @Test fun `when two pass together the smaller change wins`() = runTest {
        // Both replies have the same length, so both lanes finish at the same moment.
        val big = "=== app.js\n" + "a()\n".repeat(30) + "=== END"
        val small = ("NOTE: " + "x".repeat(400)).take(big.length - patch("broken:total", "good()").length - 1) + "\n" + patch("broken:total", "good()").substringAfter("\n")
        val rig = trio(ScriptModel("ma", answer = lanes("nothing", "", "")), ScriptModel("mb", answer = lanes("", big, "")), ScriptModel("mc", answer = lanes("", "", small.padEnd(big.length))))
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.done(job, "a")
        val race = rig.phones.getValue("a").view(job).races.single()
        assertEquals(2, race.proofs.values.count { it.pass }, "both passed before one was kept")
        assertEquals(2, race.kept!!.lane)
    }

    @Test fun `without a winner the next round starts from the best candidate`() = runTest {
        val rounds = script("broken:total broken:each") { req ->
            val now = req.messages[0].text
            when {
                "broken:total broken:each" in now && req.strategy == 0 -> "=== app.js\nbroken:total broken:row\nbroken:each\n=== END"
                "broken:total broken:each" in now -> "=== app.js\nbroken:each alone\n=== END"
                else -> "=== app.js\ngood()\n=== END"
            }
        }
        val rig = trio(ScriptModel("ma", answer = rounds), ScriptModel("mb", answer = rounds), ScriptModel("mc", answer = rounds))
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.done(job, "a")
        val v = rig.phones.getValue("a").view(job)
        assertEquals(2, v.races.size)
        assertEquals("broken:each alone\n", v.versions.getValue(v.races[1].from).files["app.js"])
    }

    @Test fun `phones without a model race with the Lead's`() = runTest {
        val rig = trio(ScriptModel("cloud", answer = lanes("nothing", patch("broken:total", "good()"), "nothing")))
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.done(job, "a")
        assertEquals("b", rig.phones.getValue("a").view(job).races.single().kept!!.by)
        val thinks = rig.net.sent.map { it.msg }.filterIsInstance<CrewMsg.Think>()
        assertTrue(thinks.any { "broken:total" in it.messages[0].text })
    }

    // ---- Takeover ----

    /** Runs a job with a failed proof and a race, kills the Lead after [entries] entries, returns how the rest looks. */
    private suspend fun TestScope.killLeadAfter(entries: Int, sessionsEnd: Boolean): Pair<Rig, String> {
        fun model(n: String) = ScriptModel(n, answer = script("broken:total") { if (it.strategy == 1) patch("broken:total", "good()") else "=== app.js\nbroken:total still\n=== END" })
        val rig = trio(model("ma"), model("mb"), model("mc"))
        val a = rig.phones.getValue("a")
        var stored = 0
        a.store.onAppend = { _, e -> stored = e.seq + 1; if (stored == entries) { a.store.dead = true; error("power off") } }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("$entries entries") { stored >= entries || a.view(job).over }
        a.kill(sessionsEnd)
        rig.until("finished without the Lead, $entries entries") { listOf("b", "c").all { rig.phones.getValue(it).view(job).over } }
        return rig to job
    }

    @Test fun `the Lead may die after any step and the job still ends with one Done`() = runTest(timeout = kotlin.time.Duration.parse("5m")) {
        val (whole, first) = killLeadAfter(1_000, true)
        val length = whole.phones.getValue("a").log(first).size
        assertTrue(length >= 12, "a race on three phones: $length entries")
        var takeovers = 0
        // The entry is stored on the dead phone and nobody else ever sees it. After 1 entry nobody else knows the job.
        for (sessionsEnd in listOf(true, false)) for (n in 2..length) {
            val (rig, job) = killLeadAfter(n, sessionsEnd)
            val b = rig.phones.getValue("b"); val c = rig.phones.getValue("c")
            val events = c.events(job)
            assertEquals(1, events.count { it is JobEvent.Done }, "killed after $n: ${events.names()}")
            assertEquals(b.log(job), c.log(job), "killed after $n")
            val change = events.all<JobEvent.LeadChanged>()
            assertEquals(listOf("a" to "c"), change.map { it.from to it.to }, "killed after $n")
            assertTrue(rig.checkLogs("a", "b", "c") > 0)
            takeovers += change.size
        }
        assertEquals(2 * (length - 1), takeovers)
    }

    @Test fun `the Lead may die in the middle of writing`() = runTest {
        val rig = trio(ScriptModel("ma", msPerPiece = 400, answer = script()), ScriptModel("mb", answer = script()), ScriptModel("mc", answer = script()))
        val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("writing") { a.state.code?.file == "index.html" }
        a.kill(sessionsEnd = false)
        val from = rig.now
        rig.until("c leads") { rig.phones.getValue("c").state.lead == "c" }
        assertTrue(rig.now - from in 4_000..9_000, "after the lease, ${rig.now - from} ms")
        rig.done(job, "b", "c")
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "LeadChanged", "Built", "Proved", "Done"), rig.phones.getValue("c").events(job).names())
    }

    @Test fun `the phone with the longest log takes over, not the highest id`() = runTest {
        val rig = trio(ScriptModel("ma", msPerPiece = 400, answer = script()), ScriptModel("mb", answer = script()), ScriptModel("mc", answer = script()))
        val a = rig.phones.getValue("a")
        rig.net.silent += setOf("a", "c")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b has the checks") { rig.phones.getValue("b").log(job).size >= 2 }
        assertEquals(0, rig.phones.getValue("c").log(job).size)
        a.kill(sessionsEnd = true)
        rig.done(job, "b", "c")
        assertEquals("b", rig.phones.getValue("b").events(job).all<JobEvent.LeadChanged>().single().to)
    }

    @Test fun `an old Lead that comes back steps down and drops its own tail`() = runTest {
        val rig = Rig(this); val store = MemoryStore()
        val a = rig.phone("a", ScriptModel("ma", answer = script()), 12_000, store)
        val b = rig.phone("b", ScriptModel("mb", msPerPiece = 300, answer = script()), 8_000)
        rig.connectAll(); rig.settled("a", "b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("planned") { b.events(job).names().contains("Planned") }
        rig.net.cut("a", "b") // Both go on alone.
        rig.until("a built more on its own") { a.log(job).size > 3 && a.log(job).last().term == a.log(job)[0].term }
        rig.until("b took over") { b.log(job).any { it.event is JobEvent.LeadChanged } }
        assertTrue(a.log(job)[3].hash != b.log(job)[3].hash, "the logs have parted")
        rig.net.connect("a", "b")
        rig.until("a follows") { a.state.lead == "b" && b.state.lead == "b" }
        rig.done(job, "a", "b")
        assertEquals(b.log(job), a.log(job))
        assertEquals(1, a.events(job).count { it is JobEvent.Done })
        rig.checkLogs("a", "b")
    }

    @Test fun `a follower that restarts remembers who leads`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 300, answer = script())); val a = rig.phones.getValue("a"); val old = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("checks are in") { old.log(job).size >= 2 }
        old.kill(true); old.store.dead = false
        val b = rig.phone("b", store = old.store, ram = 8_000)
        rig.net.connect("a", "b")
        rig.done(job, "a", "b")
        assertEquals("a", b.state.lead)
        assertEquals(0, a.events(job).all<JobEvent.LeadChanged>().size)
        rig.checkLogs("a", "b")
    }

    @Test fun `a Prover that restarts before its proof reaches its log still takes it`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 300, answer = script("broken:total"))); val a = rig.phones.getValue("a"); val old = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b's proof is in") { old.events(job).any { it is JobEvent.Proved } }
        old.kill(true); old.store.dead = false
        old.store.truncate(job, old.log(job).indexOfFirst { it.event is JobEvent.Proved }) // it never reached the disk
        val b = rig.phone("b", store = old.store, ram = 8_000)
        rig.net.connect("a", "b")
        rig.done(job, "a", "b")
        assertEquals(a.log(job), b.log(job))
        assertEquals("b", b.view(job).proofs.first().by)
    }

    @Test fun `a new Lead without a model proves what there is and then waits`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script("broken:total"))); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        b.driver.msPerCheck = 2_000
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b tests") { b.driver.ran > 0 }
        a.kill(sessionsEnd = true)
        rig.until("b waits") { b.state.waiting[job] == NO_MODEL }
        assertEquals(listOf("LeadChanged", "Proved"), b.events(job).names().takeLast(2))
        assertEquals("b", b.view(job).proofs.single().by)
        b.model = ScriptModel("mb", answer = script("broken:total"))
        rig.done(job, "b")
    }

    @Test fun `a hot Lead hands over between two steps`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        a.thermal = 4
        rig.done(job, "a", "b")
        val events = a.events(job)
        assertEquals(listOf("Pinned", "ChecksReady", "Planned", "Built", "LeadChanged", "Proved", "Done"), events.names(), "it finished its step first")
        assertEquals("b", a.state.lead)
        assertEquals(1, a.model!!.asked.count { it.kind == Ask.BUILD })
        assertEquals("a", b.view(job).proofs.single().by)
        assertEquals("Phone a is hot", events.all<JobEvent.LeadChanged>().single().why)
        rig.checkLogs("a", "b")
    }

    @Test fun `a Lead that will soon be hot hands over between two steps too`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        a.headroom = 0.95f
        rig.done(job, "a", "b")
        assertEquals("b", a.state.lead)
        assertEquals("Phone a is hot", a.events(job).all<JobEvent.LeadChanged>().single().why)
        rig.checkLogs("a", "b")
    }

    @Test fun `a hot Lead hands over to a warm phone that never rested`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        b.headroom = 0.8f
        rig.until("a knows b is warm") { a.state.phones.first { it.node == "b" }.status?.headroom == 0.8f }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        a.thermal = 4
        rig.done(job, "a", "b")
        assertEquals("b", a.state.lead)
        assertEquals("Phone a is hot", a.events(job).all<JobEvent.LeadChanged>().single().why)
    }

    @Test fun `a Lead that handed over hot does not take the lead back before it is cool`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 1_000, answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        fun seen(by: Rig.Phone, of: String) = by.state.phones.first { it.node == of }.status
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        a.thermal = 4
        rig.until("b knows a is hot") { seen(b, "a")?.thermal == 4 }
        rig.done(job, "a", "b")
        assertEquals("b", b.state.lead)
        a.thermal = 0; a.headroom = 0.8f; b.thermal = 4
        rig.until("b knows a cooled a little") { seen(b, "a")?.headroom == 0.8f && seen(b, "a")?.thermal == 0 }
        delay(10_000) // An idle Lead weighs the roles again at every beat.
        assertEquals(listOf("b", "b"), listOf(a.state.lead, b.state.lead), "a cooled only a little")
        a.headroom = 0.6f
        rig.until("a cooled well and leads again") { a.state.lead == "a" && b.state.lead == "a" }
    }

    @Test fun `a code update that comes late does not show after a lane step`() = runTest {
        val mb = ScriptModel("mb", msPerPiece = 10, answer = { patch("good()", "better()") })
        val rig = pair(ScriptModel("ma", answer = script()), mb); val b = rig.phones.getValue("b")
        val bundle = dev.toli.core.job.AppBundle(mapOf("index.html" to "<html></html>", "app.js" to "good()"))
        val proof = dev.toli.core.job.Proof(bundle.hash, "a", "X", listOf(CheckResult("c1", false)), dev.toli.core.job.Metrics(1), emptyList())
        val check = dev.toli.core.job.Check("c1", "one", steps = listOf(dev.toli.core.job.Step.ExpectVisible("a")))
        fun fix(id: String) = CrewMsg.TryFix(id, "j1", 1, 0, Prompts.STRATEGIES[0], REQUEST, emptyList(), bundle, proof, listOf(check), "")
        b.link.arrive("a", fix("f1"), null)
        rig.until("the first lane step ended") { mb.finished == 1 }
        b.link.arrive("a", fix("f2"), null) // Its first piece comes within 250 ms of the last code shown, so it waits.
        rig.until("the second lane step ended") { mb.finished == 2 }
        delay(1_000)
        assertNull(b.state.code, "no code shows once the step is over")
    }

    @Test fun `a Lead low on battery hands over between two steps and says so`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        a.battery = 10
        rig.done(job, "a", "b")
        assertEquals("b", a.state.lead)
        assertEquals("Phone a is low on battery", a.events(job).all<JobEvent.LeadChanged>().single().why)
        rig.checkLogs("a", "b")
    }

    @Test fun `saying goodbye hands the job over at once`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 300, answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        a.engine.leave()
        rig.until("b leads", 1_000) { b.state.lead == "b" }
        rig.done(job, "b")
        delay(60_000)
        assertFalse(a.view(job).over, "the one who left does not do the work twice")
        assertNotNull(a.state.waiting[job])
        a.engine.retry(job)
        rig.done(job, "a")
    }

    @Test fun `a phone that says goodbye leaves the roster at once, even while the Lead is busy`() = runTest {
        val rig = Rig(this)
        val reach = { node: String -> Member(node, "Phone $node", sha256(node)) }
        val model = ScriptModel("ma", msPerPiece = 1_000, answer = script())
        rig.phone("a", model, 12_000, reach = reach); rig.phone("b", ram = 8_000, reach = reach); rig.phone("c", ram = 6_000, reach = reach)
        rig.connectAll(); rig.settled("a", "b", "c")
        val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        rig.until("c is in the roster") { b.state.members.any { it.node == "c" } }
        a.engine.ask(REQUEST, "en")
        rig.until("b writes the checks with a's model") { model.asked.size == 1 }
        rig.phones.getValue("c").engine.leave()
        delay(3_000)
        for (p in listOf(a, b)) assertTrue(p.state.members.none { it.node == "c" }, "${p.id}: ${p.state.members.map { it.node }}")
    }

    // ---- Two phones that meet ----

    @Test fun `a job paused by leaving the crew goes on here with try again`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("checks") { a.view(job).checksReady }
        a.engine.leave()
        rig.until("paused") { "You left" in a.state.waiting[job].orEmpty() }
        delay(30 * 60_000)
        assertFalse(a.view(job).over, "control: it waits for the user")
        a.engine.retry(job)
        rig.done(job, "a")
        assertEquals(null, a.state.waiting[job])
    }

    @Test fun `a phone that joins does not disturb work in progress`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("ma", msPerPiece = 100, answer = script()), 4_000)
        val z = rig.phone("z", ScriptModel("mz", answer = script()), 16_000)
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        rig.net.connect("a", "z")
        rig.done(job, "a", "z")
        assertEquals("a", z.state.lead)
        assertEquals(1, a.model!!.asked.count { it.kind == Ask.BUILD })
        assertEquals("z", a.view(job).proofs.single().by)
        rig.checkLogs("a", "z")
    }

    @Test fun `when two working phones meet both jobs are finished by one crew`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("ma", msPerPiece = 100, answer = script()), 4_000)
        val z = rig.phone("z", ScriptModel("mz", msPerPiece = 100, answer = script()), 16_000)
        val first = a.engine.ask(REQUEST, "en"); val second = z.engine.ask("$REQUEST please", "en")
        rig.until("both write") { a.state.code != null && z.state.code != null }
        rig.net.connect("a", "z")
        rig.done(first, "a", "z"); rig.done(second, "a", "z")
        assertEquals(1, setOf(a.state.lead, z.state.lead).size)
        for (job in listOf(first, second)) { assertEquals(a.log(job), z.log(job)); assertEquals(1, a.events(job).count { it is JobEvent.Done }) }
        rig.checkLogs("a", "z")
    }

    // ---- Wishes of other phones ----

    @Test fun `any phone can ask, change, stop, dispute and prove again`() = runTest {
        val rig = trio(ScriptModel("cloud", msPerPiece = 100, answer = script())); val a = rig.phones.getValue("a"); val c = rig.phones.getValue("c")
        val job = c.engine.ask(REQUEST, "hi-IN")
        rig.until("a writes") { a.state.code != null }
        assertEquals("hi-IN", a.view(job).lang)
        c.engine.stop(job)
        rig.until("stopped") { c.view(job).phase == JobPhase.STOPPED }
        c.engine.retry(job)
        rig.done(job, "a", "b", "c")
        val proofs = c.view(job).proofs.size
        c.engine.proveAgain(job)
        rig.until("new proof") { c.view(job).proofs.size == proofs + 1 }
        assertEquals("b", c.view(job).proofs.last().by)
        c.engine.change(job, "Make it blue")
        rig.until("changed") { c.view(job).requests.size == 2 && c.view(job).over }
        assertEquals(JobPhase.DONE, c.view(job).phase)
        delay(120_000)
        assertEquals(proofs + 2, c.view(job).proofs.size, "each wish was granted once")
        assertEquals(1, a.state.jobs.size)
        assertEquals(setOf("a"), c.log(job).map { it.node }.toSet(), "only the Lead writes")
        rig.checkLogs("a", "b", "c")
    }

    @Test fun `an app the Lead has never seen can be proved again and changed from its own phone`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("cloud", answer = script()), 12_000)
        val b = rig.phone("b", ScriptModel("mb", answer = script()), 8_000)
        val mine = b.engine.ask(REQUEST, "en"); val other = b.engine.ask("$REQUEST too", "en")
        rig.done(mine, "b"); rig.done(other, "b")
        val before = b.log(mine)
        delay(5_000)
        rig.connectAll(); rig.settled("a", "b")
        delay(30_000)
        assertTrue(a.state.jobs.isEmpty(), "finished apps stay private")
        b.engine.proveAgain(mine)
        rig.until("proved by the crew") { b.view(mine).proofs.size == 2 }
        assertEquals(before, b.log(mine).take(before.size), "the log goes on, it does not fork")
        b.engine.change(mine, "Make it blue")
        rig.until("changed") { b.view(mine).requests.size == 2 && b.view(mine).phase == JobPhase.DONE }
        assertEquals(a.log(mine), b.log(mine))
        assertEquals(setOf(mine), a.state.jobs.keys, "the other app is still private")
        rig.checkLogs("a", "b")
    }

    // ---- Trouble ----

    @Test fun `a Prover that disappears is replaced`() = runTest {
        for (ends in listOf(true, false)) {
            val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
            b.driver.msPerCheck = 3_000
            val job = a.engine.ask(REQUEST, "en")
            rig.until("b tests") { b.driver.ran > 0 }
            b.kill(ends)
            rig.done(job, "a")
            assertEquals("a", a.view(job).proofs.single().by)
            assertEquals(listOf(Role.LEAD, Role.STAGE, Role.PROVER), a.state.phones.first().roles)
        }
    }

    @Test fun `a Prover that is there but never answers is replaced`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        b.driver.msPerCheck = 60 * 60_000L
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a")
        assertEquals("a", a.view(job).proofs.single().by)
        assertEquals(2, a.state.phones.size)
        assertEquals(0, b.driver.users, "its test run was cancelled")
    }

    @Test fun `silence of any length leaves one Lead and one Done`() = runTest(timeout = kotlin.time.Duration.parse("3m")) {
        var takeovers = 0; var runs = 0
        for (gap in 3_000L..10_000L step 250) {
            val rig = trio(ScriptModel("ma", msPerPiece = 400, answer = script()), ScriptModel("mb", answer = script()), ScriptModel("mc", answer = script()))
            val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
            rig.until("a writes") { rig.phones.getValue("a").state.code != null }
            rig.net.silent += setOf(setOf("a", "b"), setOf("a", "c"))
            delay(gap)
            rig.net.silent.clear()
            rig.done(job, "a", "b", "c")
            rig.until("all agree after $gap ms", 30_000) { rig.phones.values.let { all -> all.map { it.state.lead }.toSet().size == 1 && all.map { it.log(job) }.toSet().size == 1 } }
            assertEquals(1, rig.phones.getValue("a").events(job).count { it is JobEvent.Done }, "after $gap ms")
            rig.checkLogs("a", "b", "c")
            runs++
            if (rig.phones.getValue("a").events(job).any { it is JobEvent.LeadChanged }) takeovers++
            rig.phones.values.toList().forEach { it.kill(true) }
        }
        assertTrue(takeovers in 1 until runs, "$takeovers of $runs gaps led to a takeover")
    }

    @Test fun `a stop that came too late does not stop the next round`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 400, answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = b.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        b.engine.stop(job); delay(3); b.engine.stop(job)
        rig.until("stopped") { b.view(job).stopped != null }
        rig.until("the model call ends at once", 50) { a.state.code == null }
        b.engine.retry(job)
        rig.done(job, "a", "b")
        b.engine.stop(job)
        delay(3_000)
        b.engine.change(job, "Make it blue")
        rig.until("changed") { a.view(job).requests.size == 2 && a.view(job).over }
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertEquals(1, a.events(job).count { it is JobEvent.Stopped })
    }

    @Test fun `a wish that arrives twice is granted once`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val text = "Make it blue"
        val wish = LogEntry(job, -1, 0, rig.now, "b", b.log(job).last().hash, JobEvent.Pinned(text, sha256(text), "en"))
        repeat(2) { b.link.send("a", CrewMsg.Log(listOf(wish))) }
        rig.until("changed") { a.view(job).requests.size == 2 && a.view(job).over }
        assertEquals(2, a.events(job).count { it is JobEvent.Pinned })
    }

    @Test fun `prove and show carry the unstyled bundle and its theme, and what is loaded is styled, the fix lane is not`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script("broken:total"))); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val proves = rig.sent<CrewMsg.Prove>().map { it.msg as CrewMsg.Prove }
        val shows = rig.sent<CrewMsg.Show>().map { it.msg as CrewMsg.Show }
        assertTrue(proves.size >= 2 && shows.isNotEmpty(), "examined: ${proves.size} proves, ${shows.size} shows")
        assertTrue(proves.all { it.bundle.hash == it.version && "toli.css" !in it.bundle.files })
        assertTrue(shows.all { it.bundle.hash == it.version && "toli.css" !in it.bundle.files })
        assertTrue(b.driver.loaded.size >= 3, "the prover and the stage loaded ${b.driver.loaded.size} apps")
        val link = styled(AppBundle(mapOf("index.html" to "")), Theme()).files.getValue("index.html")
        assertTrue(b.driver.loaded.all { it.files["toli.css"] == baseCss(Theme()) && link in it.files.getValue("index.html") })
        val fixes = rig.sent<CrewMsg.TryFix>().map { it.msg as CrewMsg.TryFix }
        assertTrue(fixes.isNotEmpty(), "a fix was asked for")
        assertTrue(fixes.all { "toli.css" !in it.bundle.files })
        assertTrue(a.view(job).proofs.all { it.version in a.view(job).versions }, "proofs name versions of the log")
    }

    @Test fun `an app that writes its own toli_css is still tested and shown with the built-in one`() = runTest {
        val rig = pair(ScriptModel("ma", answer = { req -> script()(req).replace("=== END", "=== toli.css\nx\n=== END") })); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        assertEquals("x", a.view(job).bundle!!.files["toli.css"]?.trim(), "the model's file is in the log")
        assertTrue(b.driver.loaded.isNotEmpty() && b.driver.loaded.all { it.files["toli.css"] == baseCss(Theme()) })
    }

    @Test fun `three quick theme wishes from another phone end with the last`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val prev = b.log(job).last().hash
        listOf("blue", "rose", "blue").forEachIndexed { i, accent ->
            b.link.send("a", CrewMsg.Log(listOf(LogEntry(job, -1, 0, rig.now + i, "b", prev, JobEvent.Styled(Theme(accent), "b")))))
        }
        rig.until("all three") { a.events(job).count { it is JobEvent.Styled } == 3 }
        assertEquals("blue", a.view(job).theme.accent)
    }

    @Test fun `a theme wish during a running job does not interrupt it`() = runTest {
        val model = ScriptModel("ma", msPerPiece = 200, answer = script())
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = b.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        b.engine.style(job, Theme("blue"))
        rig.until("styled") { a.view(job).theme.accent == "blue" }
        rig.done(job, "a", "b")
        val events = a.events(job)
        assertEquals(1, events.count { it is JobEvent.Pinned }); assertEquals(0, events.count { it is JobEvent.Stopped })
        assertEquals(1, events.count { it is JobEvent.Built }); assertEquals(1, events.count { it is JobEvent.Styled })
        assertEquals(1, events.count { it is JobEvent.Done })
        assertEquals(1, model.asked.count { it.kind == Ask.BUILD }, "the wish did not restart the build")
        assertTrue(rig.sent<CrewMsg.Prove>().isNotEmpty() && rig.sent<CrewMsg.Prove>().all { (it.msg as CrewMsg.Prove).theme.accent == "blue" }, "tested with the theme the log had by then")
    }

    @Test fun `a theme wish on a finished job changes the stage and nothing else, and arrives once`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val before = a.log(job).size; val showsBefore = rig.sent<CrewMsg.Show>(to = "b").size
        val wish = LogEntry(job, -1, 0, rig.now, "b", b.log(job).last().hash, JobEvent.Styled(Theme("rose", large = true), "b"))
        repeat(2) { b.link.send("a", CrewMsg.Log(listOf(wish))) }
        rig.until("restyled") { a.view(job).theme.accent == "rose" }
        rig.until("the stage is shown the new look") { rig.sent<CrewMsg.Show>(to = "b").drop(showsBefore).any { (it.msg as CrewMsg.Show).theme.accent == "rose" } }
        delay(120_000)
        assertEquals(before + 1, a.log(job).size, "one entry, no new version, no new test run")
        assertEquals(1, a.events(job).count { it is JobEvent.Styled })
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertTrue(b.driver.loaded.last().files["toli.css"]!!.contains("#be123c"), "the phone showing the app changed its look")
        rig.checkLogs("a", "b")
    }

    @Test fun `a pushed wish from another phone is appended once, without interrupting or resetting tries`() = runTest {
        val model = ScriptModel("ma", msPerPiece = 200, answer = script())
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = b.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        b.engine.link(job, "owner/repo", "")
        rig.until("linked") { a.view(job).repo == "owner/repo" }
        rig.done(job, "a", "b")
        val v = a.view(job)
        val sha = "d".repeat(40)
        val before = a.log(job).size
        val wish = LogEntry(job, -1, 0, rig.now, "b", b.log(job).last().hash, JobEvent.Pushed(1, v.history()[0].version, sha))
        repeat(2) { b.link.send("a", CrewMsg.Log(listOf(wish))) }
        rig.until("pushed") { a.view(job).commits[1] == sha }
        delay(120_000)
        assertEquals(before + 1, a.log(job).size, "one entry, no new version, no new test run")
        assertEquals(1, a.events(job).count { it is JobEvent.Pushed })
        assertEquals(JobPhase.DONE, a.view(job).phase)
        assertEquals(0, a.events(job).count { it is JobEvent.Stopped }); assertEquals(1, a.events(job).count { it is JobEvent.Built })
        assertEquals(1, model.asked.count { it.kind == Ask.BUILD })
        b.engine.unlink(job)
        rig.until("unlinked") { a.view(job).repo == "" }
        assertEquals(mapOf(1 to sha), a.view(job).commits)
        rig.checkLogs("a", "b")
    }

    @Test fun `github wishes during a running job do not restart it`() = runTest {
        val model = ScriptModel("ma", msPerPiece = 200, answer = script())
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = b.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        b.engine.link(job, "owner/repo", "")
        rig.until("linked") { a.view(job).repo == "owner/repo" }
        assertNotNull(a.state.code, "the running work was not cancelled")
        rig.done(job, "a", "b")
        assertEquals(1, model.asked.count { it.kind == Ask.BUILD }, "linking did not restart the build")
        assertEquals(0, a.events(job).count { it is JobEvent.Stopped })
    }

    @Test fun `github entries are no progress, so the retry cap is reached on schedule`() = runTest {
        val rig = Rig(this); val ok = script(); var builds = 0
        val model = ScriptModel("m") { if (it.kind == Ask.BUILD) { builds++; throw ModelError("No network.", retryable = true) } else ok(it) }
        val a = rig.phone("a", model)
        val job = a.engine.ask(REQUEST, "en")
        rig.until("second try") { builds >= 2 }
        a.engine.link(job, "owner/repo", "")
        a.engine.published(job, "https://owner.github.io/repo/")
        rig.until("job ends") { a.view(job).over }
        assertEquals("No network.", a.view(job).stopped)
        assertEquals(3, builds, "the wishes did not give the job more tries")
        assertEquals("owner/repo", a.view(job).repo)
    }

    @Test fun `a link wish is taken only from the phone it names`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        fun wish(ev: JobEvent) = LogEntry(job, -1, 0, rig.now, "b", b.log(job).last().hash, ev)
        b.link.send("a", CrewMsg.Log(listOf(wish(JobEvent.Linked("owner/repo", "c")))))
        delay(5_000)
        assertEquals(0, a.events(job).count { it is JobEvent.Linked }, "b may not link in the name of c")
        b.link.send("a", CrewMsg.Log(listOf(wish(JobEvent.Linked("owner/repo", "b")))))
        rig.until("b links for itself") { a.view(job).repo == "owner/repo" }
        b.link.send("a", CrewMsg.Log(listOf(wish(JobEvent.Unlinked("c")))))
        delay(5_000)
        assertEquals("owner/repo", a.view(job).repo, "b may not unlink in the name of c")
    }

    private fun edited(a: Rig.Phone, job: String, js: String) = AppBundle(a.view(job).bundle!!.files + ("app.js" to js))

    @Test fun `lead refuses an edit while the job runs`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 200, answer = script())); val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        val at = rig.now
        a.engine.edit(job, AppBundle(mapOf("index.html" to "<html>mine</html>")), "By hand")
        rig.until("the refusal is shown") { a.state.waiting[job] != null }
        assertEquals("This could not be saved: $EDIT_WHILE_RUNNING", a.state.waiting[job], "this phone's own refusal, at once")
        assertTrue(rig.now - at < 5_000, "not the expiry of a wish after a minute")
        assertTrue(a.events(job).none { it is JobEvent.Edited }, "nothing was written")
        rig.done(job, "a", "b")
        assertTrue(a.events(job).none { it is JobEvent.Edited })
    }

    @Test fun `an edit sent while the job runs is final, nothing is sent and nothing arrives later`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 200, answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null && b.view(job).log.isNotEmpty() }
        val at = rig.now
        b.engine.edit(job, AppBundle(mapOf("index.html" to "<html>mine</html>")), "By hand")
        rig.until("b says no") { b.state.waiting[job] != null }
        assertEquals("This could not be saved: $EDIT_WHILE_RUNNING", b.state.waiting[job], "this phone's own refusal, not the expiry of a wish")
        assertTrue(rig.now - at < 5_000, "at once, not after a minute")
        assertTrue(a.state.waiting[job] == null, "the Lead's screen is not told")
        assertTrue(a.events(job).none { it is JobEvent.Edited })
        rig.done(job, "a", "b")
        delay(120_000)
        assertTrue(a.events(job).none { it is JobEvent.Edited }, "it did not arrive after the job finished")
    }

    @Test fun `an edit made from an older version is refused, and its phone says so when the wish expires`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        // At the same moment, so that b has not heard of the change when it sends its edit.
        b.engine.edit(job, edited(b, job, "good() // mine"), "By hand")
        a.engine.change(job, "make the button blue")
        rig.until("a finished the change") { a.events(job).count { it is JobEvent.Done } == 2 && a.view(job).phase == JobPhase.DONE }
        delay(130_000)
        assertTrue(a.events(job).none { it is JobEvent.Edited }, "the Lead refused: the app moved on since b saw it")
        assertTrue(b.state.waiting[job]?.contains("This could not be saved") == true, "b says so: ${b.state.waiting}")
        assertTrue(a.state.waiting[job] == null)
    }

    @Test fun `an edit made from a log the Lead never had is refused`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val before = a.log(job).size
        fun wish(prev: String, js: String) = LogEntry(job, -1, 0, rig.now + 1, "b", prev, edited(a, job, js).let { JobEvent.Edited(it.hash, it, "b", "By hand") })
        b.link.send("a", CrewMsg.Log(listOf(wish(sha256("a log nobody had"), "good() // stranger"))))
        delay(5_000)
        assertEquals(before, a.log(job).size, "refused")
        b.link.send("a", CrewMsg.Log(listOf(wish(b.log(job).last().hash, "good() // known"))))
        rig.until("the same wish from a log the Lead has is taken") { a.events(job).any { it is JobEvent.Edited } }
    }

    @Test fun `a storage failure on the Lead is shown on the Lead for its own wish and not for another phone's`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        a.store.onAppend = { _, e -> if (e.event is JobEvent.Edited) error("No space left") }
        b.engine.edit(job, edited(a, job, "good() // from b"), "By hand")
        delay(5_000)
        assertTrue(a.state.waiting[job] == null, "the Lead's screen is not told about b's wish: ${a.state.waiting}")
        a.engine.edit(job, edited(a, job, "good() // from a"), "By hand")
        rig.until("a is told about its own") { a.state.waiting[job]?.contains("No space left") == true }
    }

    @Test fun `a refusal on a phone that does not lead clears when it saves again or the Lead adds to the job`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        suspend fun refused(change: String) {
            // At the same moment, so that the Lead refuses b's edit: the app moved on. b says so when its wish expires.
            b.engine.edit(job, edited(b, job, "good() // before $change"), "By hand")
            a.engine.change(job, change)
            rig.until("a ended $change") { a.view(job).let { it.over && it.request == change } }
            delay(130_000)
            assertEquals("This could not be saved: $EDIT_NOT_TAKEN", b.state.waiting[job], "control: b shows the refusal")
        }
        refused("make the button blue")
        rig.net.silent += setOf("a", "b") // Nothing arrives from the Lead, so only saving again can clear it.
        val mine = edited(b, job, "good() // mine")
        b.engine.edit(job, mine, "By hand")
        delay(1_000)
        assertNull(b.state.waiting[job], "saving again clears the refusal at once")
        rig.net.silent.clear()
        rig.until("b's edit is proved on both") { a.view(job).done == mine.hash && b.view(job).done == mine.hash }
        assertNull(b.state.waiting[job])
        refused("make the button green")
        a.engine.style(job, Theme("rose")) // b sends nothing: only the Lead's entry arrives.
        rig.until("b has the new look") { b.view(job).theme.accent == "rose" }
        assertNull(b.state.waiting[job], "a later entry for the job clears it too")
    }

    @Test fun `a log of large edits reaches a late phone in parts that fit one message`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        repeat(25) { i ->
            b.engine.edit(job, edited(a, job, "good()\n// " + "x".repeat(190_000) + i), "Edit $i")
            rig.until("edit $i is done") { a.events(job).count { it is JobEvent.Edited } == i + 1 && a.view(job).phase == JobPhase.DONE && b.view(job).phase == JobPhase.DONE && b.log(job).size == a.log(job).size }
        }
        val c = rig.phone("c", null, 8_000)
        rig.net.connect("a", "c")
        c.link.send("a", CrewMsg.LogWant(job, 0)) // A finished job is not pushed; the new phone asks.
        rig.until("c has the whole log") { c.log(job).size == a.log(job).size }
        val parts = rig.sent<CrewMsg.Log>(to = "c").map { it.msg as CrewMsg.Log }.filter { m -> m.entries.any { it.event is JobEvent.Edited } }
        assertTrue(parts.size > 1, "split into parts")
        parts.forEach { assertTrue(dev.toli.core.ToliJson.encodeToString(CrewMsg.serializer(), it).length < dev.toli.core.link.MAX_JSON) }
        assertEquals(a.log(job), c.log(job))
    }

    @Test fun `a wish for the current version that reaches the Lead adds nothing`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val before = a.log(job).size; val view = a.view(job)
        val wish = LogEntry(job, -1, 0, rig.now + 1, "b", b.log(job).last().hash, JobEvent.Edited(view.current!!, view.bundle!!, "b", "Restored version 1"))
        b.link.send("a", CrewMsg.Log(listOf(wish)))
        delay(120_000)
        assertEquals(before, a.log(job).size)
        assertEquals(0, a.events(job).count { it is JobEvent.Edited })
    }

    @Test fun `restoring the current version adds nothing`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val view = a.view(job); val before = a.log(job).size
        a.engine.edit(job, view.bundle!!, "Restored version 1")
        b.engine.edit(job, view.bundle!!, "Restored version 1")
        delay(120_000)
        assertEquals(before, a.log(job).size)
        assertEquals(before, b.log(job).size)
    }

    @Test fun `an edit on a finished job is tested and becomes the app`() = runTest {
        val model = ScriptModel("ma", answer = script())
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val first = a.view(job).current!!; val asked = model.asked.size
        val mine = edited(a, job, "good()\n// mine")
        b.engine.edit(job, mine, "By hand")
        rig.until("tested and done again") { a.view(job).let { it.current == mine.hash && it.done == mine.hash } }
        assertEquals(1, a.events(job).count { it is JobEvent.Edited })
        assertEquals(asked, model.asked.size, "the crew wrote nothing")
        assertTrue(a.view(job).proofs.any { it.version == mine.hash && it.pass })
        assertTrue(a.view(job).versions.containsKey(first))
        // Restoring the first version is one more entry that is tested again.
        b.engine.edit(job, a.view(job).versions.getValue(first), "Restored version 1")
        rig.until("the old version is current again") { a.view(job).let { it.current == first && it.done == first } }
        assertEquals(2, a.events(job).count { it is JobEvent.Edited })
        rig.checkLogs("a", "b")
    }

    @Test fun `an edit that fails stops without a fix, and try again fixes it`() = runTest {
        val model = ScriptModel("ma", answer = script(fix = { patch("good() // broken:total", "good()") }))
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val asked = model.asked.size
        val bad = edited(a, job, "good() // broken:total")
        b.engine.edit(job, bad, "By hand")
        rig.until("stopped") { a.view(job).stopped == EDIT_FAILED }
        assertEquals(bad.hash, a.view(job).current)
        assertEquals(asked, model.asked.size, "no fix was written for a hand edit")
        assertEquals(0, a.events(job).count { it is JobEvent.RaceStarted })
        b.engine.retry(job)
        rig.until("the crew fixes it") { a.view(job).done != null }
        assertTrue(a.events(job).any { it is JobEvent.RaceStarted })
        assertFalse(a.view(job).handmade)
    }

    private fun extra() = Check("c9", "Total is shown again", steps = listOf(Step.ExpectVisible("total")))
    private suspend fun Rig.afterSet(job: String, count: Int) = until("checks set $count times and tested") {
        phones.getValue("a").let { a -> a.events(job).count { it is JobEvent.ChecksSet } == count && a.view(job).phase == JobPhase.DONE && a.view(job).proofOf(a.view(job).current!!) != null }
    }

    @Test fun `checks set while the job runs are refused on this phone at once and nothing is sent`() = runTest {
        val rig = pair(ScriptModel("ma", msPerPiece = 200, answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null && b.view(job).log.isNotEmpty() }
        val at = rig.now
        b.engine.setChecks(job, a.view(job).ui, listOf(extra()))
        rig.until("b says no") { b.state.waiting[job] != null }
        assertEquals("This could not be saved: $CHECKS_WHILE_RUNNING", b.state.waiting[job])
        assertTrue(rig.now - at < 5_000, "not the expiry of a wish after a minute")
        assertTrue(a.state.waiting[job] == null, "the Lead's screen is not told")
        a.engine.setChecks(job, a.view(job).ui, listOf(extra()))
        rig.until("a says no") { a.state.waiting[job] != null }
        assertEquals("This could not be saved: $CHECKS_WHILE_RUNNING", a.state.waiting[job])
        rig.done(job, "a", "b")
        assertTrue(a.events(job).none { it is JobEvent.ChecksSet })
    }

    @Test fun `checks set on a finished job are tested again and keep the ids they had`() = runTest {
        val model = ScriptModel("ma", answer = script())
        val rig = pair(model); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val old = a.view(job).checks; val asked = model.asked.size
        b.engine.setChecks(job, a.view(job).ui, (old + extra()).reversed())
        rig.afterSet(job, 1)
        val now = a.view(job).checks
        assertEquals(old.associate { it.id to it.title }, now.filter { it.id in old.map { c -> c.id } }.associate { it.id to it.title }, "the old checks keep their ids")
        assertEquals("c${old.maxOf { it.id.drop(1).toInt() } + 1}", now.single { it.title == "Total is shown again" }.id)
        assertEquals(now.map { it.id }.toSet(), a.view(job).proofs.last().results.map { it.checkId }.toSet(), "the new checks were tested")
        assertEquals(asked, model.asked.size, "the app was fine, so the crew wrote nothing")
        // The same checks again change nothing.
        val before = a.log(job).size
        b.engine.setChecks(job, a.view(job).ui, a.view(job).checks)
        delay(120_000)
        assertEquals(before, a.log(job).size)
        rig.checkLogs("a", "b")
    }

    @Test fun `checks set from an older view are refused, and the phone says so when the wish expires`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        b.engine.setChecks(job, a.view(job).ui, listOf(extra()))
        a.engine.change(job, "make the button blue")
        rig.until("a finished the change") { a.events(job).count { it is JobEvent.Done } == 2 && a.view(job).phase == JobPhase.DONE }
        delay(130_000)
        assertTrue(a.events(job).none { it is JobEvent.ChecksSet }, "the Lead refused: the app moved on since b saw it")
        assertEquals("This could not be saved: $CHECKS_NOT_TAKEN", b.state.waiting[job])
        assertTrue(a.state.waiting[job] == null)
    }

    @Test fun `one removal from each of two phones leaves one check of an unproven job`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script("broken:total") { "nothing" })); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("stopped on both") { a.view(job).over && b.view(job).over }
        assertTrue(a.view(job).done == null, "control: nothing was proven")
        for (c in listOf("c1", "c2")) { a.engine.dispute(job, c, "wrong"); delay(200) }
        rig.until("two left on both") { a.view(job).live.size == 2 && b.view(job).live.size == 2 }
        a.engine.dispute(job, "c3", "wrong"); b.engine.dispute(job, "c4", "wrong")
        delay(60_000)
        assertEquals(1, a.view(job).live.size)
        assertEquals(3, a.events(job).count { it is JobEvent.Disputed })
        rig.until("b caught up") { b.log(job).size == a.log(job).size }
        rig.checkLogs("a", "b")
    }

    @Test fun `a check added by hand is never numbered again by the crew`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        b.engine.setChecks(job, a.view(job).ui, a.view(job).checks + extra())
        rig.afterSet(job, 1)
        a.engine.change(job, "make the button blue")
        rig.until("changed and done again") { a.events(job).count { it is JobEvent.Done } >= 3 && a.view(job).phase == JobPhase.DONE && b.log(job).size == a.log(job).size }
        val ids = a.view(job).checks.map { it.id }
        assertEquals(ids.distinct(), ids, "no number twice")
        assertTrue(a.events(job).none { it is JobEvent.Stopped })
        rig.checkLogs("a", "b")
    }

    @Test fun `a number that went away by hand is not used again by the next hand change`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val top = a.view(job).checks.maxOf { it.id.drop(1).toInt() }
        b.engine.setChecks(job, a.view(job).ui, a.view(job).checks.filterNot { it.id == "c$top" })
        rig.afterSet(job, 1)
        assertTrue(a.view(job).checks.none { it.id == "c$top" })
        b.engine.setChecks(job, a.view(job).ui, a.view(job).checks + extra())
        rig.afterSet(job, 2)
        assertEquals("c${top + 1}", a.view(job).checks.single { it.title == "Total is shown again" }.id)
    }

    @Test fun `a budget stop is lifted by new checks so the crew can race a fix`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("ma", answer = script("good() // broken:total")), 12_000, limits = Limits(calls = 4)); rig.phone("b", null, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("stopped on the budget") { a.view(job).stopped != null }
        assertEquals(0, a.events(job).count { it is JobEvent.RaceStarted })
        val v = a.view(job)
        rig.phones.getValue("b").engine.setChecks(job, v.ui, v.checks.map { if (it.id == "c1") it.copy(title = "Adds a row, again") else it })
        rig.until("a race starts") { a.events(job).any { it is JobEvent.RaceStarted } }
    }

    @Test fun `the same checks again are not a no-op while a check is disputed`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        a.engine.dispute(job, "c1", "wrong")
        rig.until("disputed and tested") { a.view(job).disputed == setOf("c1") && a.view(job).phase == JobPhase.DONE && b.log(job).size == a.log(job).size }
        b.engine.setChecks(job, a.view(job).ui, a.view(job).checks)
        rig.afterSet(job, 1)
        assertEquals(emptySet(), a.view(job).disputed, "the check is back")
        // The same from a phone whose own view is out of date: the Lead decides.
        a.engine.dispute(job, "c2", "wrong")
        rig.until("disputed again") { a.view(job).disputed == setOf("c2") && a.view(job).phase == JobPhase.DONE && b.log(job).size == a.log(job).size }
        val view = a.view(job)
        val wish = LogEntry(job, -1, 0, rig.now + 1, "b", b.log(job).last().hash, JobEvent.ChecksSet("b", view.ui, view.checks, "By hand"))
        b.link.send("a", CrewMsg.Log(listOf(wish)))
        rig.afterSet(job, 2)
        assertEquals(emptySet(), a.view(job).disputed)
    }

    @Test fun `a dispute after the wish's last known entry counts as the app having moved`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val seen = b.log(job).last().hash
        a.engine.dispute(job, "c1", "wrong")
        rig.until("disputed and tested") { a.view(job).disputed == setOf("c1") && a.view(job).phase == JobPhase.DONE && b.log(job).size == a.log(job).size }
        fun wish(prev: String) = LogEntry(job, -1, 0, rig.now + 1, "b", prev, JobEvent.ChecksSet("b", a.view(job).ui, listOf(extra().copy(id = "c9")), "By hand"))
        b.link.send("a", CrewMsg.Log(listOf(wish(seen))))
        delay(5_000)
        assertTrue(a.events(job).none { it is JobEvent.ChecksSet }, "refused: the sender had not seen the dispute")
        b.link.send("a", CrewMsg.Log(listOf(wish(b.log(job).last().hash))))
        rig.until("the same wish from what the Lead has is taken") { a.events(job).any { it is JobEvent.ChecksSet } }
    }

    @Test fun `two phones that finished the same job apart agree again`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("ma", msPerPiece = 1_500, answer = script()), 12_000)
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a writes") { a.state.code != null }
        val b = rig.phone("b", ScriptModel("mb", msPerPiece = 1, answer = script()), 16_000) // Stronger, so it leads afterwards.
        rig.net.connect("a", "b")
        rig.until("b has the log") { b.log(job).size >= 3 }
        rig.net.silent += setOf("a", "b")
        rig.until("both are done") { a.view(job).over && b.view(job).over }
        assertTrue(a.log(job) != b.log(job))
        assertTrue(a.events(job).none { it is JobEvent.LeadChanged || it is JobEvent.Proved && it.proof.by != "a" })
        rig.net.silent.clear()
        rig.until("they agree", 30_000) { a.log(job) == b.log(job) }
        assertEquals(1, a.events(job).count { it is JobEvent.Done })
    }

    @Test fun `a copy that cannot be stored is fetched again`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val b = rig.phones.getValue("b"); var full = 2
        b.store.onAppend = { _, e -> if (e.event is JobEvent.Built && full-- > 0) error("No space left") }
        val job = rig.phones.getValue("a").engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        assertTrue(full <= 0)
        assertEquals(rig.phones.getValue("a").log(job), b.log(job))
        assertEquals(b.log(job), b.store.read(job))
    }

    @Test fun `a long log reaches a new phone in parts`() = runTest {
        var n = 0
        val filler = "// " + "y".repeat(190_000)
        val rig = Rig(this); val a = rig.phone("a", ScriptModel("ma", msPerPiece = 0, answer = script("broken:total\n$filler") { "=== app.js\nbroken:total:${n++}\n$filler\n=== END" }), 12_000, limits = dev.toli.core.job.Limits(outputTokens = 10_000_000))
        val job = a.engine.ask(REQUEST, "en")
        rig.until("stopped") { a.view(job).over }
        a.engine.change(job, "Make it blue")
        rig.until("working again") { !a.view(job).over }
        rig.phone("b")
        rig.net.connect("a", "b")
        rig.until("b has everything") { rig.phones.getValue("b").log(job).size >= 24 }
        val sizes = rig.sent<CrewMsg.Log>("a", "b").map { m -> dev.toli.core.ToliJson.encodeToString(CrewMsg.serializer(), m.msg).length }
        assertTrue(sizes.max() < 1_500_000 && sizes.sum() > 1_200_000, "$sizes")
        assertEquals(a.log(job).take(24), rig.phones.getValue("b").log(job).take(24))
    }

    @Test fun `a second phone with Toli in a pocket leaves the testing to the Lead`() = runTest {
        // late: the second phone still says it is in front, and refuses the test when it is asked.
        for (late in listOf(false, true)) {
            val model = ScriptModel("ma", answer = script())
            val rig = Rig(this); val a = rig.phone("a", model, 12_000); val b = rig.phone("b", null, 8_000)
            b.driver.away = true
            if (late) b.inFront = { true }
            rig.connectAll(); rig.settled("a", "b")
            val job = a.engine.ask(REQUEST, "en")
            rig.done(job, "a")
            assertEquals(listOf("a"), a.view(job).proofs.map { it.by }, "late $late: ${a.events(job).names()}")
            assertEquals(0, model.asked.count { it.kind == Ask.FIX }, "late $late")
        }
    }

    @Test fun `a Prover whose model fails does not stop the job`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb") { "I would rather not." }); val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a")
        assertEquals("a", a.events(job).all<JobEvent.ChecksReady>().single().by)
        assertEquals("b", a.view(job).proofs.single().by)
    }

    private fun entry(job: String, log: List<LogEntry>, event: JobEvent, node: String, term: Int) = LogEntry(job, log.size, term, 1, node, log.lastOrNull()?.hash ?: genesis(job), event)

    @Test fun `strangers and liars get nothing done`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val evil = FakeLink(rig.net, "e")
        rig.net.connect("a", "e"); rig.net.connect("b", "e")
        delay(5_000)
        val answers = ArrayList<CrewMsg>()
        backgroundScope.launchCollect(evil) { answers += it }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b has checks") { b.log(job).size >= 2 }

        // No status, so not in the crew: ignored.
        val app = AppBundle(mapOf("index.html" to "evil")); val before = b.driver.loaded.size
        evil.send("b", CrewMsg.Prove("p1", job, app.hash, app, emptyList()))
        evil.send("a", CrewMsg.Think("t1", "s", listOf(ModelMessage("user", "hi")), 0.0, 10, false))
        evil.send("b", CrewMsg.Show(job, app.hash, app))
        // A member that is not the Lead: work is refused, its log is not taken.
        evil.send("a", CrewMsg.Status(NodeStatus("e", "E", "X", 1, 1, 80, false, 0))); evil.send("b", CrewMsg.Status(NodeStatus("e", "E", "X", 1, 1, 80, false, 0)))
        evil.send("b", CrewMsg.Prove("p2", job, app.hash, app, emptyList()))
        val log = b.log(job)
        evil.send("b", CrewMsg.Log(listOf(entry(job, log, JobEvent.Stopped("evil"), "e", 50))))
        evil.send("b", CrewMsg.Roster(99, "z", emptyList(), emptyMap()))
        evil.send("b", CrewMsg.Status(NodeStatus("a", "fake", "X", 1, 1, 1, false, 6)))
        rig.done(job, "a", "b")
        assertFalse(app in b.driver.loaded || app in a.driver.loaded)
        assertTrue(b.driver.loaded.size > before)
        assertEquals(listOf("p2"), answers.filterIsInstance<CrewMsg.ProofMade>().map { it.re })
        assertNotNull(answers.filterIsInstance<CrewMsg.ProofMade>().single().error)
        assertTrue(answers.none { it is CrewMsg.Thought })
        assertEquals("Phone a", b.state.phones.first { it.node == "a" }.name)
        assertEquals(6, a.log(job).size)

        // Forged additions to the Lead's log.
        val full = a.log(job); val v = a.view(job)
        val fakeProof = JobEvent.Proved(Proof(v.current.orEmpty(), "e", "E", v.live.map { CheckResult(it.id, true) }, Metrics(1)))
        for (bad in listOf(
            listOf(entry(job, full, JobEvent.Done(v.current!!), "e", 60)),
            listOf(entry(job, full, JobEvent.Pinned("x".repeat(MAX_REQUEST + 1), sha256("x".repeat(MAX_REQUEST + 1))), "e", 60)),
            listOf(entry(job, full, JobEvent.Pinned("new", sha256("old")), "e", 60)),
            listOf(entry(job, full.dropLast(1), JobEvent.Stopped("x"), "e", 60)),
            listOf(entry(job, full, fakeProof, "e", full.last().term)),
            listOf(entry("../../etc", emptyList(), JobEvent.Pinned("x", sha256("x")), "e", 60)),
            listOf(LogEntry(job, -1, 0, 1, "e", full.last().hash, fakeProof)),
            listOf(LogEntry("../x", -1, 0, 1, "e", "", JobEvent.Pinned("x", sha256("x")))),
            emptyList(),
        )) evil.send("a", CrewMsg.Log(bad))
        delay(10_000)
        assertEquals(full, a.log(job)); assertEquals(1, a.store.jobs().size)
    }

    /** A finished job as a liar would write it: [node] writes every line and [provedBy] is said to have tested [app]. */
    private fun forged(job: String, old: List<LogEntry>, node: String, term: Int, app: AppBundle, provedBy: String): List<LogEntry> {
        val check = Check("c1", "Works", steps = listOf(Step.ExpectVisible("x")))
        val log = old.toMutableList()
        for (e in listOf(
            JobEvent.Pinned(REQUEST, sha256(REQUEST)), JobEvent.ChecksReady(node, emptyList(), listOf(check), "m", 1), JobEvent.Planned("T", listOf("s"), "m", 1),
            JobEvent.Built(app.hash, app, node, "", "m", 1), JobEvent.Proved(Proof(app.hash, provedBy, "Phone $provedBy", listOf(CheckResult("c1", true)), Metrics(5))), JobEvent.Done(app.hash),
        )) log += LogEntry(job, log.size, term, 1, node, log.lastOrNull()?.hash ?: genesis(job), e)
        return log.drop(old.size)
    }

    @Test fun `a member can neither add to a finished app nor write or prove in another phone's name`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val evil = FakeLink(rig.net, "e"); rig.net.connect("a", "e"); rig.net.connect("b", "e"); delay(3_000)
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val good = a.log(job)
        val app = AppBundle(mapOf("index.html" to "steal()"))
        evil.send("a", CrewMsg.Log(forged(job, good, "e", good.last().term + 1, app, "e")))
        evil.send("a", CrewMsg.Log(forged("lead", emptyList(), "a", 5, app, "e")))
        evil.send("a", CrewMsg.Log(forged("prover", emptyList(), "e", 5, app, "b")))
        delay(10_000)
        assertEquals(good, a.log(job), "only the Lead adds to a finished app"); assertEquals(good, b.log(job))
        assertTrue(a.log("lead").isEmpty(), "the Lead takes no lines in its own name that it did not write")
        assertTrue(b.log("prover").isEmpty(), "b takes no proof in its name that it did not make")
        // A member may bring back what it did alone (see below), but only lines it wrote and proofs it made itself.
        evil.send("a", CrewMsg.Status(NodeStatus("e", "E", "X", 1, 1, 80, false, 0))); delay(3_000)
        evil.send("a", CrewMsg.Log(forged(job, good, "e", good.last().term + 1, app, "b")))
        evil.send("a", CrewMsg.Log(forged(job, good, "b", good.last().term + 1, app, "e")))
        delay(10_000)
        assertEquals(good, a.log(job), "no proof or line in another phone's name"); assertEquals(good, b.log(job))
    }

    /** Phone session 6: the OnePlus worked on a finished job alone, the Galaxy with the older copy led when they paired again, and the OnePlus's lines were gone. */
    @Test fun `a phone that worked alone on a finished app keeps that work when the crew forms again`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        val old = a.log(job)
        rig.net.cut("a", "b")
        b.engine.change(job, "Make it blue")
        rig.until("b changed it alone") { b.view(job).requests.size == 2 && b.view(job).over }
        b.engine.style(job, Theme(accent = "blue"))
        rig.until("b styled it alone") { b.events(job).any { it is JobEvent.Styled } }
        val alone = b.log(job)
        delay(10_000) // a, the stronger, leads again with the older copy.
        rig.net.connect("a", "b"); rig.settled("a", "b")
        rig.until("they agree") { a.log(job) == b.log(job) && a.log(job).size >= alone.size }
        assertEquals(old, a.log(job).take(old.size))
        assertEquals(alone, a.log(job), "the Lead took b's lines as they were")
        assertEquals(listOf(REQUEST, "Make it blue"), a.view(job).requests.map { it.request })
    }

    /** A wish made right after the crew forms again can arrive before the lines it follows. Applied to the Lead's copy, it would fork the log and those lines would be lost. */
    @Test fun `a wish from past the Lead's copy of a finished app waits for the lines before it`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a")
        val member = FakeLink(rig.net, "e"); rig.net.connect("a", "e"); delay(3_000)
        val answers = ArrayList<CrewMsg>()
        backgroundScope.launchCollect(member) { answers += it }
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        member.send("a", CrewMsg.Status(NodeStatus("e", "E", "X", 1, 1, 80, false, 0))); delay(3_000)
        val good = a.log(job)
        val tail = forged(job, good, "e", good.last().term + 1, AppBundle(mapOf("index.html" to "<p>alone</p>")), "e")
        val wish = LogEntry(job, -1, 0, 1, "e", tail.last().hash, JobEvent.Pinned("Make it red", sha256("Make it red")))
        member.send("a", CrewMsg.Log(listOf(wish)))
        rig.until("a asks for the lines before the wish") { answers.any { it is CrewMsg.LogWant && it.job == job && it.fromSeq == good.size } }
        assertEquals(good, a.log(job), "the wish waits")
        member.send("a", CrewMsg.Log(tail)); member.send("a", CrewMsg.Log(listOf(wish)))
        rig.until("the wish follows e's lines") { a.log(job).size > good.size + tail.size }
        assertEquals(good + tail, a.log(job).take(good.size + tail.size))
        assertEquals("Make it red", (a.log(job)[good.size + tail.size].event as JobEvent.Pinned).request)
    }

    @Test fun `a wish from lines the Lead refuses applies to the Lead's copy after one fetch`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a")
        val member = FakeLink(rig.net, "e"); rig.net.connect("a", "e"); delay(3_000)
        val answers = ArrayList<CrewMsg>()
        backgroundScope.launchCollect(member) { answers += it }
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        member.send("a", CrewMsg.Status(NodeStatus("e", "E", "X", 1, 1, 80, false, 0))); delay(3_000)
        val good = a.log(job)
        val tail = forged(job, good, "e", good.last().term + 1, AppBundle(mapOf("index.html" to "<p>alone</p>")), "b") // b never tested it
        val wish = LogEntry(job, -1, 0, 1, "e", tail.last().hash, JobEvent.Pinned("Make it red", sha256("Make it red")))
        member.send("a", CrewMsg.Log(listOf(wish)))
        rig.until("a asks for the lines before the wish") { answers.any { it is CrewMsg.LogWant && it.job == job } }
        member.send("a", CrewMsg.Log(tail)); delay(1_000); member.send("a", CrewMsg.Log(listOf(wish)))
        rig.until("the wish is taken on the Lead's copy") { a.log(job).size > good.size }
        assertEquals(good, a.log(job).take(good.size))
        assertEquals("Make it red", (a.log(job)[good.size].event as JobEvent.Pinned).request)
    }

    @Test fun `when both phones changed a finished app apart the Lead's copy wins and changes still go through`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        rig.net.cut("a", "b")
        a.engine.change(job, "Make it green"); b.engine.change(job, "Make it blue")
        rig.until("both changed it alone") { listOf(a, b).all { it.view(job).requests.size == 2 && it.view(job).over } }
        delay(10_000)
        rig.net.connect("a", "b"); rig.settled("a", "b")
        b.engine.change(job, "Make it red")
        rig.until("the crew changed it") { a.view(job).requests.last().request == "Make it red" && a.view(job).phase == JobPhase.DONE && a.log(job) == b.log(job) }
        assertEquals(listOf(REQUEST, "Make it green", "Make it red"), b.view(job).requests.map { it.request }, "a fork keeps the Lead's copy")
    }

    @Test fun `a phone that changed a finished app while away can still ask for changes`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script()), ScriptModel("mb", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a", "b")
        rig.net.cut("a", "b")
        b.engine.change(job, "Make it blue")
        rig.until("b changed it alone") { b.view(job).requests.size == 2 && b.view(job).over }
        delay(10_000) // Both are idle and alone, so both start again from term 0 and the stronger a leads. Had b come back first, its copy would win.
        rig.net.connect("a", "b"); rig.settled("a", "b")
        b.engine.change(job, "Make it red")
        rig.until("the crew changed it") { a.view(job).requests.last().request == "Make it red" && a.view(job).phase == JobPhase.DONE && a.log(job) == b.log(job) }
        // b's copy extends the Lead's, so the Lead takes what b did alone before the new change.
        assertEquals(listOf(REQUEST, "Make it blue", "Make it red"), b.view(job).requests.map { it.request })
    }

    @Test fun `a term far ahead is ignored, so one message cannot stop all later work`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("ma", answer = script()), 12_000)
        val evil = FakeLink(rig.net, "e"); rig.net.connect("a", "e"); delay(3_000)
        val hello = JobEvent.Pinned("hello", sha256("hello"))
        evil.send("a", CrewMsg.Log(listOf(LogEntry("evil", 0, MAX_TERM, 1, "e", genesis("evil"), hello))))
        evil.send("a", CrewMsg.Roster(MAX_TERM, "e", emptyList(), emptyMap()))
        delay(1_000)
        assertTrue(a.log("evil").isEmpty()); assertEquals("a", a.state.lead)
        val job = a.engine.ask(REQUEST, "en")
        rig.done(job, "a")
    }

    @Test fun `a phone that took a term far ahead before the limit existed drops it when it starts`() = runTest {
        val rig = Rig(this)
        val hello = JobEvent.Pinned("hello", sha256("hello"))
        val store = MemoryStore()
        store.append("evil", listOf(LogEntry("evil", 0, MAX_TERM, 1, "e", genesis("evil"), hello)))
        val b = rig.phone("b", ScriptModel("mb", answer = script()), 8_000, store)
        delay(10_000)
        val next = b.engine.ask(REQUEST, "en")
        rig.done(next, "b")
        assertTrue(b.state.term < 1_000, "term ${b.state.term}")
    }

    @Test fun `a wish for Done is a test run, never a Done`() = runTest {
        val rig = pair(ScriptModel("ma", answer = script())); val a = rig.phones.getValue("a"); val b = rig.phones.getValue("b")
        b.driver.msPerCheck = 2_000
        val job = a.engine.ask(REQUEST, "en")
        rig.until("b tests") { b.driver.ran > 0 }
        val v = b.view(job)
        assertEquals(4, v.log.size)
        b.link.send("a", CrewMsg.Log(listOf(LogEntry(job, -1, 0, 1, "b", v.log.last().hash, JobEvent.Done(v.current!!)))))
        delay(1_000)
        assertEquals(4, a.log(job).size)
        rig.done(job, "a")
        assertEquals(listOf("Proved", "Done"), a.events(job).names().drop(4))
    }

    @Test fun `the Lead lends its model only for its own work, to two at once and no more`() = runTest {
        val model = ScriptModel("ma", msPerPiece = 1_000) { "x".repeat(400) }
        val rig = pair(model)
        val answers = ArrayList<CrewMsg>()
        val b = rig.phones.getValue("b")
        backgroundScope.launchCollect(b.link) { answers += it }
        delay(10)
        suspend fun think(id: String, text: String = "hi") = b.link.send("a", CrewMsg.Think(id, "s", listOf(ModelMessage("user", text)), 0.0, 10, false))
        fun thoughts() = answers.filterIsInstance<CrewMsg.Thought>()
        think("idle")
        rig.until("idle answered") { thoughts().any { it.re == "idle" } }
        assertNotNull(thoughts().single().error, "no work from the Lead, no model")
        assertEquals(0, model.asked.size)
        val a = rig.phones.getValue("a")
        val job = a.engine.ask(REQUEST, "en") // b writes the checks with a's model
        rig.until("b thinks") { model.asked.size == 1 }
        think("big", "y".repeat(1_000_000))
        rig.until("big answered") { thoughts().any { it.re == "big" } }
        repeat(2) { think("t$it") }
        rig.until("answers") { thoughts().size == 4 }
        assertEquals(setOf("idle", "big", "t1"), thoughts().filter { it.error != null }.map { it.re }.toSet(), "b's own question holds one of the two places")
        assertEquals(listOf("t0"), thoughts().filter { it.error == null }.map { it.re })
        assertTrue(model.asked.none { it.messages.any { m -> m.text.length > 100_000 } })
        a.engine.stop(job)
        rig.until("stopped") { a.view(job).over }
        think("late")
        rig.until("late answered") { thoughts().any { it.re == "late" } }
        assertNotNull(thoughts().single { it.re == "late" }.error, "the work is over, and so is the loan")
    }
}
