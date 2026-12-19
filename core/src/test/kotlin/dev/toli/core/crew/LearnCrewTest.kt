package dev.toli.core.crew

import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobPhase
import dev.toli.core.agent.Prompts
import dev.toli.core.job.Arm
import dev.toli.core.job.LearnMemory
import dev.toli.core.job.Learned
import dev.toli.core.job.Tally
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bandit inside the engine: counting races from the log, keeping the counts, and sharing them with the crew. */
class LearnCrewTest {
    /** The first two fixes stay broken, every later one works: round 1 loses both lanes, round 2 has a winner. */
    private fun model(name: String): ScriptModel {
        var fixes = 0
        return ScriptModel(name, answer = script("broken:total") { if (fixes++ < 2) "=== app.js\nbroken:total still\n=== END" else "=== app.js\ngood()\n=== END" })
    }
    private fun Learned.wins() = prior().values.sumOf { it.wins }
    private fun Learned.losses() = prior().values.sumOf { it.losses }

    private suspend fun TestScope.solo(): Triple<Rig, Rig.Phone, String> {
        val rig = Rig(this); val a = rig.phone("a", model("m"), learn = MemoryLearnStore())
        val job = a.engine.ask(REQUEST, "en")
        rig.until("job ends") { a.view(job).over }
        assertEquals(JobPhase.DONE, a.view(job).phase, "${a.view(job).stopped} ${a.events(job).names()}")
        assertEquals(2, a.events(job).count { it is JobEvent.FixKept })
        return Triple(rig, a, job)
    }

    @Test fun `a phone counts each race it closes, and keeps the counts`() = runTest {
        val (_, a, _) = solo()
        val learned = assertNotNull(a.learn!!.memory).learned
        assertEquals(setOf("a"), learned.by.keys)
        assertEquals(2, learned.races)
        assertEquals(1, learned.wins(), "the passing fix of round 2")
        assertTrue(learned.losses() in 2..3, "both fixes of round 1, and round 2's other lane if it was tested: ${learned.losses()}")
        assertEquals(learned, a.state.learned, "the screens see it")
        assertEquals(learned, a.engine.state.value.phones.first { it.node == "a" }.status?.learned, "and the status the crew hears carries it")
    }

    @Test fun `a restart replays the log without counting a race twice`() = runTest {
        val (rig, a, _) = solo()
        val before = a.learn!!.memory
        a.kill(sessionsEnd = true); a.store.dead = false
        val again = rig.phone("a", model("m"), store = a.store, learn = MemoryLearnStore(before))
        rig.until("loaded") { again.state.jobs.isNotEmpty() && again.state.learned != null }
        delay(5_000)
        assertEquals(before, again.learn!!.memory)
        assertEquals(0, again.learn.saves, "nothing new to write")
        assertEquals(before!!.learned, again.state.learned)
    }

    @Test fun `a phone that missed the save counts the race from the log on restart`() = runTest {
        val (rig, a, _) = solo()
        val before = a.learn!!.memory!!
        a.kill(sessionsEnd = true); a.store.dead = false
        val again = rig.phone("a", model("m"), store = a.store, learn = MemoryLearnStore())
        rig.until("counted") { again.learn!!.memory != null }
        assertEquals(before, again.learn!!.memory)
    }

    @Test fun `phones share counts by origin and never add them up twice`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", model("ma"), 12_000, learn = MemoryLearnStore())
        val b = rig.phone("b", null, 8_000, learn = MemoryLearnStore())
        rig.connectAll(); rig.settled("a", "b")
        val job = a.engine.ask(REQUEST, "en")
        rig.until("job ends") { a.view(job).over && b.view(job).over }
        assertEquals(a.log(job), b.log(job), "both hold the same log")
        rig.until("b heard a's counts") { b.state.learned?.by?.get("a") == a.state.learned?.by?.get("a") }
        delay(30_000) // twenty beats of exchange in both directions
        val onA = a.state.learned!!; val onB = b.state.learned!!
        assertEquals(onA, onB)
        assertEquals(setOf("a"), onB.by.keys, "b closed no race, so it has no row of its own: the shared log is counted once, by a")
        assertEquals(2, onB.races)
        assertEquals(onA, b.learn!!.memory!!.learned, "b keeps what it heard")
        assertNull(b.learn.memory!!.seen.firstOrNull(), "b counted no race itself")
        b.kill(sessionsEnd = true); b.store.dead = false
        val b2 = rig.phone("b", null, 8_000, store = b.store, learn = MemoryLearnStore(b.learn.memory))
        rig.until("b loaded") { b2.state.jobs.isNotEmpty() && b2.state.learned != null }
        assertEquals(setOf("a"), b2.state.learned!!.by.keys, "after a restart b still counts none of a's races as its own")
        assertEquals(onA, b2.state.learned)
    }

    @Test fun `counts heard from a peer change the lanes the Lead draws`() = runTest {
        val rig = Rig(this)
        val strong = Learned(mapOf("z" to Tally(1, mapOf(Prompts.STRATEGIES[3] to Arm(100_000, 0)))))
        val a = rig.phone("a", model("ma"), 12_000, learn = MemoryLearnStore())
        val b = rig.phone("b", null, 8_000, learn = MemoryLearnStore(LearnMemory(learned = strong)))
        rig.connectAll(); rig.settled("a", "b")
        rig.until("a heard b's table") { a.state.learned?.by?.containsKey("z") == true }
        val job = a.engine.ask(REQUEST, "en")
        rig.until("a race starts") { a.events(job).any { it is JobEvent.RaceStarted } }
        assertEquals(Prompts.STRATEGIES[3], a.events(job).filterIsInstance<JobEvent.RaceStarted>().first().lanes[0].strategy)
    }
}
