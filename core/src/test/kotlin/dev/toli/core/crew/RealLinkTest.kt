package dev.toli.core.crew

import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobPhase
import dev.toli.core.job.JobView
import dev.toli.core.job.refuses
import dev.toli.core.link.befriend
import dev.toli.core.link.Phone
import dev.toli.core.store.FileLogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** The crew engine over the real link (TLS on loopback) and the real log store, in real time. */
class RealLinkTest {
    private class Node(val name: String, val ram: Int, pieces: Long) {
        val link = Phone(name, collect = false)
        val dir = Files.createTempDirectory("crew").toFile()
        val store = FileLogStore(dir)
        val driver = FakeDriver(30)
        val big = "var filler = 1 // " + "x".repeat(40_000)
        val model = ScriptModel("m$name", pieces, answer = script("broken:total\n$big") { r ->
            if (r.strategy == 1) "NOTE: ok\n=== app.js\ngood()\n$big\n=== END" else "=== app.js\nbroken:total still ${r.strategy}\n$big\n=== END" })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = CrewEngine(link.node, link.engine, store, driver, { model }, { NodeStatus(link.node, name, "JVM", ram, ram, 90, true, 0) }, System::currentTimeMillis, scope)
        fun view(job: String) = engine.state.value.jobs[job] ?: JobView(job)
        fun off() { scope.cancel(); link.close() }
        fun clean() { off(); dir.deleteRecursively() }
    }
    private suspend fun until(what: String, ms: Long = 60_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { if (System.currentTimeMillis() > end) fail("never: $what"); delay(10) } }
    private fun sound(n: Node, job: String): List<JobEvent> { var v = JobView(job); for (e in FileLogStore(n.dir).read(job)) { assertEquals(null, v.refuses(e)); v += e }; return v.log.map { it.event } }

    private fun trio(pieces: Long = 0, test: suspend (Node, Node, Node) -> Unit) = runBlocking {
        val all = listOf(Node("A", 12_000, pieces), Node("B", 8_000, pieces), Node("C", 6_000, pieces))
        try {
            for (i in 0..2) for (j in i + 1..2) befriend(all[i].link, all[j].link)
            all.forEach { it.engine.start() }
            for (i in 0..2) for (j in i + 1..2) all[i].link.dial(all[j].link)
            until("A leads") { all.all { it.engine.state.value.lead == all[0].link.node && it.engine.state.value.phones.all { p -> p.status != null } && it.engine.state.value.phones.size == 3 } }
            test(all[0], all[1], all[2])
        } finally { all.forEach { runCatching { it.clean() } } }
    }

    @Test fun `a race over real sockets`() = trio { a, b, c ->
        val job = c.engine.ask(REQUEST, "en")
        until("done") { listOf(a, b, c).all { it.view(job).phase == JobPhase.DONE } }
        assertEquals(a.view(job).log, b.view(job).log); assertEquals(a.view(job).log, c.view(job).log)
        assertTrue(sound(b, job).any { it is JobEvent.FixKept })
        val shot = a.view(job).proofs.first().results[0].shot!!
        assertTrue(c.engine.blob(shot) != null)
        b.engine.proveAgain(job)
        val n = a.view(job).proofs.size
        until("again") { c.view(job).proofs.size == n + 1 }
        assertEquals(JobPhase.DONE, c.view(job).phase)
    }

    @Test fun `the Lead is switched off while it writes`() = trio(5) { a, b, c ->
        val job = b.engine.ask(REQUEST, "en")
        until("writing") { a.engine.state.value.code?.file == "app.js" }
        a.off()
        until("new Lead") { b.engine.state.value.lead == c.engine.state.value.lead && b.engine.state.value.lead != a.link.node }
        until("done") { listOf(b, c).all { it.view(job).phase == JobPhase.DONE } }
        assertEquals(b.view(job).log, c.view(job).log)
        assertEquals(1, sound(b, job).count { it is JobEvent.Done }); assertEquals(1, sound(b, job).count { it is JobEvent.LeadChanged })
    }

    @Test fun `the link moves to a new path in the middle of a job`() = trio(1) { a, b, c ->
        val job = a.engine.ask(REQUEST, "en")
        until("writing") { a.engine.state.value.code != null }
        repeat(3) {
            a.link.engine.dropPath(b.link.node, dev.toli.core.link.PathKind.LOOPBACK); delay(200)
            a.link.dial(b.link); delay(300)
        }
        until("done") { listOf(a, b, c).all { it.view(job).phase == JobPhase.DONE } }
        assertEquals(0, sound(a, job).count { it is JobEvent.LeadChanged })
        assertEquals(a.view(job).log, b.view(job).log)
    }
}
