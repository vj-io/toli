package dev.toli.crew

import dev.toli.core.crew.EngineState
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.EDIT_WHILE_RUNNING
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.job.genesis
import dev.toli.core.sha256
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.CHECKS_FINISH_FIRST
import dev.toli.crew.ui.EDIT_FINISH_FIRST
import dev.toli.crew.ui.JobUi
import dev.toli.crew.ui.VoiceUi
import dev.toli.crew.ui.handEditRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card of a job knows whether a hand edit can be saved, so the Code, Checks and Versions screens never lose one. */
class ChangeableTest {
    private val app = AppBundle(mapOf("index.html" to "<p>tip</p>"))
    private fun pinned(text: String) = JobEvent.Pinned(text, sha256(text))
    private fun log(vararg events: JobEvent) = events.fold(JobView("j1")) { v, ev ->
        v + LogEntry("j1", v.log.size, 0, 100L + v.log.size, "a", v.log.lastOrNull()?.hash ?: genesis("j1"), ev)
    }
    private fun ui(view: JobView): JobUi = crewUi(EngineState("a", "a", jobs = mapOf(view.id to view)), Local(open = view.id), BrainUi.None, VoiceUi()) { "" }.job!!

    private val finished = arrayOf(
        pinned("a tip calculator"),
        JobEvent.ChecksReady("a", emptyList(), listOf(Check("c1", "Total", steps = listOf(Step.ExpectVisible("total")))), "m", 1),
        JobEvent.Planned("Tip", listOf("one page"), "m", 1),
        JobEvent.Built(app.hash, app, "a", "first", "m", 1),
        JobEvent.Proved(Proof(app.hash, "a", "X", listOf(CheckResult("c1", true)), Metrics(1))),
        JobEvent.Done(app.hash),
    )

    @Test fun `a finished app may be changed by hand`() {
        val job = ui(log(*finished))
        assertTrue(job.changeable)
        assertTrue(job.checksChangeable)
        assertNull(job.handEditRefusal())
        assertNull(job.handEditRefusal(checks = true))
    }

    @Test fun `a job stopped before its last request was built says to tap Try again first`() {
        val job = ui(log(*finished, pinned("make the button blue"), JobEvent.Stopped("You stopped it.")))
        assertNotNull("the card still shows Code, Versions and Checks", job.version)
        assertFalse(job.changeable)
        assertFalse(job.checksChangeable)
        assertEquals(EDIT_FINISH_FIRST, job.handEditRefusal())
        assertEquals(CHECKS_FINISH_FIRST, job.handEditRefusal(checks = true))
    }

    @Test fun `while the crew works the old reason stays`() {
        val job = ui(log(*finished, pinned("make the button blue")))
        assertFalse(job.changeable)
        assertEquals(EDIT_WHILE_RUNNING, job.handEditRefusal())
    }
}
