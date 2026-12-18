package dev.toli.core.job

import dev.toli.core.sha256
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real logs of the scored run of 18 December 2026 (see the README beside them). The numbers in the tests were taken from the files with a separate script, not from the code. */
class TraceTest {
    private val run = File("../bench/results/2026-12-18-codex-oneplus-40b651b")
    private fun lines(name: String) = File(run, "$name.jsonl").readLines().filter { it.isNotEmpty() }

    @Test fun `an example job reads as its six steps with the chain intact`() {
        for ((name, total, model, test) in listOf(Four("fees-02", 106_522, 106_830, 3_683), Four("attend-05", 87_803, 98_651, 1_954), Four("doodh-12", 97_739, 99_385, 2_935))) {
            val t = traceOf(lines(name))
            assertNull(t.brokenAt, name)
            assertEquals(
                listOf("Request received", "Wrote 4 checks", "Planned the app", "Built the first version", "Tested the app: 4 of 4 checks passed", "Finished with every check passed"),
                t.steps.map { it.what }, name,
            )
            assertEquals(listOf(TraceRole.PERSON, TraceRole.LEAD, TraceRole.LEAD, TraceRole.LEAD, TraceRole.PROVER, TraceRole.LEAD), t.steps.map { it.role }, name)
            assertEquals(t.steps.map { it.atMs }.sorted(), t.steps.map { it.atMs }, name)
            assertEquals(0, t.steps.first().atMs)
            assertEquals(total, t.steps.last().atMs)
            assertEquals(listOf(total, model, test), listOf(t.totalMs, t.modelMs, t.testMs), name)
            assertEquals(listOf(0, 1, 4, 4), listOf(t.fixRounds, t.versions, t.proved, t.of), name)
            assertEquals("codex", t.steps[3].model)
            assertEquals(1, t.steps[3].n)
            assertEquals(t.steps[3].version, t.steps[5].version)
        }
    }
    private data class Four(val name: String, val total: Long, val model: Long, val test: Long)

    @Test fun `the Hindi request stays as written`() = assertTrue(traceOf(lines("doodh-12")).steps[0].detail.any { it in 'ऀ'..'ॿ' })

    @Test fun `a fix race shows its start, its candidate, its proofs and the one that was kept`() {
        val t = traceOf(lines("meds-18"))
        assertEquals(
            listOf(
                "Request received", "Wrote 5 checks", "Planned the app", "Built the first version", "Tested the app: 4 of 5 checks passed",
                "Fix race 1 started, number of lanes: 2", "Wrote a fix in lane 0 of round 1", "Tested the app: 5 of 5 checks passed", "Fix race 1 was won by lane 0", "Finished with every check passed",
            ),
            t.steps.map { it.what },
        )
        assertEquals(listOf(1, 2), listOf(t.fixRounds, t.versions))
        assertEquals(listOf(88_570L, 8_447L), listOf(t.totalMs, t.testMs))
        assertEquals(5 to 5, t.proved to t.of)
        assertEquals(TraceRole.LANE, t.steps[6].role)
        assertEquals(2, t.steps[6].n)
        assertEquals(t.steps[6].version, t.steps[8].version)
        assertTrue(t.steps[6].detail.isNotBlank() && t.steps[6].ms > 0)
        assertEquals(t.steps[3].version, t.steps[5].version)
    }

    @Test fun `a stopped job with three races lists every race and its reason`() {
        val t = traceOf(lines("water-03"))
        assertEquals(24, t.steps.size)
        assertEquals(3, t.fixRounds)
        assertEquals(listOf(5, 11, 17), t.steps.indices.filter { t.steps[it].what.startsWith("Fix race") && " started," in t.steps[it].what })
        assertEquals("Stopped", t.steps.last().what)
        assertTrue(t.steps.last().detail.contains("3 rounds"))
        assertEquals(2 to 4, t.proved to t.of)
        assertEquals(50_131L, t.testMs)
        assertNull(t.brokenAt)
    }

    @Test fun `a changed line breaks the chain at the line after it`() {
        val l = lines("fees-02").toMutableList()
        l[2] = l[2].replace("Tuition Fee Tracker", "Tuition Fee Tracker!")
        assertEquals(4, traceOf(l).brokenAt)
        l.removeAt(1)
        assertEquals(2, traceOf(l).brokenAt)
    }

    @Test fun `an event type this version does not know is listed by name and the chain holds across it`() {
        val l = lines("fees-02").toMutableList()
        fun add(event: String) {
            val last = l.last()
            l += """{"job":"9745e2be-a8bf-4fbc-8ead-f199da60fc39","seq":${l.size},"term":1,"at":1797556150000,"node":"a3890c5df802c1c4","prev":"${sha256(last)}","event":$event}"""
        }
        add("""{"t":"newkind","x":1}""")
        add("""{"t":"styled","theme":{},"by":"a3890c5df802c1c4"}""")
        val t = traceOf(l)
        assertNull(t.brokenAt)
        assertEquals(8, t.steps.size)
        assertEquals("Event of an unknown type: newkind", t.steps[6].what)
        assertEquals("The look of the app was changed", t.steps[7].what)
    }

    @Test fun `an edit that brings back an earlier version reads as a restore, a new edit as a hand change`() {
        fun app(t: String) = AppBundle(mapOf("index.html" to t))
        val v0 = app("zero"); val v1 = app("one")
        val events = listOf(
            JobEvent.Pinned("make it", sha256("make it")),
            JobEvent.Built(v0.hash, v0, "a", "first", "m", 1),
            JobEvent.Edited(v1.hash, v1, "a", "by hand"),
            JobEvent.Edited(v0.hash, v0, "a", "Restored version 1"),
        )
        var prev = genesis("j1")
        val l = events.mapIndexed { i, ev -> LogEntry("j1", i, 0, 100L + i, "a", prev, ev).also { prev = it.hash }.let { dev.toli.core.ToliJson.encodeToString(LogEntry.serializer(), it) } }
        val t = traceOf(l)
        assertNull(t.brokenAt)
        assertEquals(listOf("The code was changed by hand", "Restored version 1"), t.steps.drop(2).map { it.what })
        assertEquals(listOf(2, 1), t.steps.drop(2).map { it.n })
    }
}
