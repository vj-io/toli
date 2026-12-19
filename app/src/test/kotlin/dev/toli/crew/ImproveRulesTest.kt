package dev.toli.crew

import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.ImproveQueue
import dev.toli.core.job.ImproveRun
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Metrics
import dev.toli.core.job.Mistake
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.job.genesis
import dev.toli.core.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImproveRulesTest {
    private val app = AppBundle(mapOf("index.html" to "<p>hi</p>"))
    private fun JobView.add(vararg events: JobEvent) = events.fold(this) { v, ev -> v + LogEntry(id, v.log.size, 0, 5, "a", v.log.lastOrNull()?.hash ?: genesis(id), ev) }
    private val running = JobView("j").add(
        JobEvent.Pinned("a list", sha256("a list")),
        JobEvent.ChecksReady("a", emptyList(), listOf(Check("c1", "one", steps = listOf(Step.ExpectVisible("a")))), "m", 1),
        JobEvent.Built(app.hash, app, "a", "", "m", 1),
    )
    private val done = running.add(JobEvent.Proved(Proof(app.hash, "a", "X", listOf(CheckResult("c1", true)), Metrics(1))), JobEvent.Done(app.hash))
    private val queue = ImproveQueue(listOf(Mistake(Mistake.Kind.REPORT, "add a search box")))
    private fun why(view: JobView? = done, q: ImproveQueue = queue, now: Long = 1_000_000, busy: Boolean = false, model: Boolean = true) = improveRefusal(view, q, now, busy, model)

    @Test fun `a finished, proved app with items, a free crew and a model is improved`() = assertNull(why())
    @Test fun `nothing queued`() = assertEquals(R.string.improve_nothing, why(q = ImproveQueue()))
    @Test fun `a job that still runs is not changed`() = assertEquals(R.string.improve_not_ready, why(view = running))
    @Test fun `a job never proved is not changed, so a failed night always has a proved version to fall back on`() =
        assertEquals(R.string.improve_not_ready, why(view = running.add(JobEvent.Stopped("No model."))))
    @Test fun `an unknown job`() = assertEquals(R.string.improve_not_ready, why(view = null))
    @Test fun `a busy crew`() = assertEquals(R.string.improve_busy, why(busy = true))
    @Test fun `no model`() = assertEquals(R.string.improve_no_model, why(model = false))

    @Test fun `a run in progress blocks a second tap, until it is stale`() {
        val q = queue.copy(run = ImproveRun(0, "h", queue.items, at = 1_000_000))
        assertEquals(R.string.improve_running, why(q = q, now = 1_000_000 + 1_000))
        assertNull(why(q = q, now = 1_000_000 + IMPROVE_STALE_MS))
    }

    @Test fun `the nightly job takes a queue with items and no run, or a lost one`() {
        assertEquals(true, queue.ready(0))
        assertEquals(false, ImproveQueue().ready(0))
        val q = queue.copy(run = ImproveRun(0, "h", queue.items, at = 1_000))
        assertEquals(false, q.ready(1_000 + 1))
        assertEquals(true, q.ready(1_000 + IMPROVE_STALE_MS))
    }

    @Test fun `a page error loses the app's private address and says where`() {
        val url = "https://0123456789abcdef.toli.invalid/"
        assertEquals("Uncaught TypeError: x is undefined (app.js:12)", pageError("Uncaught TypeError: x is undefined", "${url}app.js?v=1", 12, url))
        assertEquals("Error at  (index.html:3)", pageError("Error at $url", "", 3, url))
        assertEquals("Script error.", pageError("Script error.", null, 0, url))
    }

    @Test fun `sensors the owner did not allow are not the app's mistake`() =
        assertNull(pageError("Permissions policy violation: accelerometer is not allowed", null, 0, "https://a.toli.invalid/"))
}
