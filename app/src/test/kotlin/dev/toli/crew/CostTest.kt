package dev.toli.crew

import dev.toli.core.crew.EngineState
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.LogEntry
import dev.toli.core.job.genesis
import dev.toli.core.model.AppCost
import dev.toli.core.sha256
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.VoiceUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which app a cloud call is counted for, and the count on the open job. */
class CostTest {
    private fun job(id: String, at: Long, vararg events: JobEvent) = (listOf<JobEvent>(JobEvent.Pinned(id, sha256(id))) + events).fold(JobView(id)) { v, ev ->
        v + LogEntry(id, v.log.size, 0, at + v.log.size, "a", v.log.lastOrNull()?.hash ?: genesis(id), ev)
    }
    private fun state(vararg jobs: JobView, waiting: Map<String, String> = emptyMap()) = EngineState("a", "a", jobs = jobs.associateBy { it.id }, waiting = waiting)

    @Test fun theCallCountsForTheJobTheLeadTakesFirst() {
        val older = job("older", 100)
        val newer = job("newer", 200)
        val done = job("done", 50, JobEvent.Stopped("You stopped it."))
        assertEquals("older", state(newer, older, done).working())
        assertEquals("a job that waits for its person uses no model", "newer", state(newer, older, done, waiting = mapOf("older" to "Waiting for a model")).working())
        assertNull(state(done).working())
    }

    @Test fun theOpenJobShowsWhatItCostOnThisPhone() {
        val j = job("j1", 100)
        val cost = AppCost(1_000, 200, 0.01, 0)
        val ui = crewUi(state(j), Local(open = "j1"), BrainUi.None, VoiceUi(), mapOf("j1" to cost, "other" to AppCost(1, 1))) { "" }
        assertEquals(cost, ui.job!!.cost)
        assertNull(crewUi(state(j), Local(open = "j1"), BrainUi.None, VoiceUi(), mapOf("other" to cost)) { "" }.job!!.cost)
    }
}
