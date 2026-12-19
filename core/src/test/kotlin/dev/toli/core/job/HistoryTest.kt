package dev.toli.core.job

import dev.toli.core.agent.readChecks
import dev.toli.core.sha256
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryTest {
    private fun app(text: String) = AppBundle(mapOf("index.html" to text))
    private fun built(b: AppBundle, note: String, round: Int = 0, lane: Int = 0, by: String = "a") = JobEvent.Built(b.hash, b, by, note, "m1", 1, round, lane)
    private fun proof(b: AppBundle, vararg ok: Boolean) =
        JobEvent.Proved(Proof(b.hash, "a", "X", ok.mapIndexed { i, p -> CheckResult("c$i", p) }, Metrics(1)))

    private fun log(vararg events: JobEvent) = events.withIndex().fold(JobView("j1")) { v, (i, ev) ->
        v + LogEntry("j1", i, 0, 100L + i, "a", v.log.lastOrNull()?.hash ?: genesis("j1"), ev)
    }

    @Test fun `history lists main versions in order and never a lost candidate`() {
        val v0 = app("zero"); val kept = app("kept"); val lost = app("lost"); val edit = app("edit")
        val view = log(
            JobEvent.Pinned("make it", sha256("make it")),
            built(v0, "first build"),
            proof(v0, true, false),
            JobEvent.RaceStarted(1, v0.hash, listOf(Lane(0, "a", "s"), Lane(1, "b", "t"))),
            built(lost, "lost fix", round = 1, lane = 0),
            built(kept, "kept fix", round = 1, lane = 1, by = "b"),
            proof(kept, true, true),
            JobEvent.FixKept(1, kept.hash, 1, "b"),
            JobEvent.Edited(edit.hash, edit, "a", "by hand"),
        )
        val rows = view.history()
        assertEquals(listOf("first build", "kept fix", "by hand"), rows.map { it.note })
        assertEquals(listOf(1, 2, 3), rows.map { it.n })
        assertEquals(listOf(v0.hash, kept.hash, edit.hash), rows.map { it.version })
        assertTrue(lost.hash !in rows.map { it.version })
        assertEquals(listOf(1 to 2, 2 to 2, null), rows.map { r -> r.passed?.let { it to r.of!! } })
        assertEquals("b", rows[1].by)
        assertEquals("m1", rows[1].model)
        assertEquals("", rows[2].model)
    }

    @Test fun `a restore is its own row and a self-repair is a version`() {
        val v0 = app("zero"); val fixed = app("repaired")
        val rows = log(JobEvent.Built(v0.hash, v0, "a", "first", "m", 1), built(fixed, "repair"), JobEvent.Edited(v0.hash, v0, "a", "restored v1")).history()
        assertEquals(listOf("first", "repair", "restored v1"), rows.map { it.note })
        assertEquals(v0.hash, rows[2].version)
    }

    @Test fun `an edit that came from GitHub carries its commit into the row`() {
        val v0 = app("zero"); val e1 = app("pulled"); val e2 = app("typed")
        val sha = "c".repeat(40)
        val rows = log(
            JobEvent.Built(v0.hash, v0, "a", "first", "m", 1),
            JobEvent.Edited(e1.hash, e1, "a", "From GitHub", sha),
            JobEvent.Edited(e2.hash, e2, "a", "by hand"),
        ).history()
        assertEquals(listOf("", sha, ""), rows.map { it.from })
    }

    @Test fun `diff keeps context and marks changes`() {
        assertEquals(
            listOf(DiffLine(' ', "a"), DiffLine('-', "b"), DiffLine('+', "x"), DiffLine(' ', "c")),
            lineDiff("a\nb\nc", "a\nx\nc"),
        )
        assertEquals(listOf(DiffLine(' ', "a")), lineDiff("a", "a"))
        assertEquals(listOf(DiffLine('+', "a")), lineDiff("", "a").filter { it.text.isNotEmpty() })
    }

    @Test fun `diff with matches in the middle follows the longest common run`() {
        assertEquals(
            listOf(DiffLine('-', "a"), DiffLine(' ', "b"), DiffLine('-', "c"), DiffLine('+', "x"), DiffLine(' ', "d"), DiffLine('+', "y")),
            lineDiff("a\nb\nc\nd", "b\nx\nd\ny"),
        )
    }

    @Test fun `diff with two equally long common runs removes before it adds`() {
        assertEquals(listOf(DiffLine('-', "a"), DiffLine(' ', "b"), DiffLine('+', "a")), lineDiff("a\nb", "b\na"))
    }

    @Test fun `history reports the newest proof of a version`() {
        val v0 = app("zero")
        fun rows(vararg proofs: JobEvent) = log(JobEvent.Pinned("r", sha256("r")), built(v0, "first"), *proofs).history()
        assertEquals(2 to 2, rows(proof(v0, true, false), proof(v0, true, true)).single().let { it.passed to it.of })
        assertEquals(1 to 2, rows(proof(v0, true, true), proof(v0, true, false)).single().let { it.passed to it.of })
    }

    @Test fun `diff of two big texts with one changed middle line is small and quick`() {
        val old = (0 until 6_000).map { "line $it" }
        val new = old.toMutableList().also { it[3_000] = "changed" }
        var d = emptyList<DiffLine>()
        val ms = measureTimeMillis { d = lineDiff(old.joinToString("\n"), new.joinToString("\n")) }
        assertEquals(1, d.count { it.kind == '-' })
        assertEquals(1, d.count { it.kind == '+' })
        assertEquals(DiffLine('-', "line 3000"), d.first { it.kind == '-' })
        assertEquals(6_001, d.size)
        assertTrue(ms < 3_000, "took $ms ms")
    }

    @Test fun `diff past the cell cap falls back to all removed then all added`() {
        val old = (0 until 3_000).joinToString("\n") { "old $it" }
        val new = (0 until 3_000).joinToString("\n") { "new $it" }
        val d = lineDiff(old, new)
        assertEquals(6_000, d.size)
        assertTrue(d.take(3_000).all { it.kind == '-' } && d.drop(3_000).all { it.kind == '+' })
        // a small cap too: context kept at both ends (these inputs share no middle line, so they alone cannot tell the paths apart; see the next test)
        val small = lineDiff("s\na\nb\ne", "s\nx\ny\ne", maxCells = 3)
        assertEquals(listOf(' ', '-', '-', '+', '+', ' '), small.map { it.kind })
        assertEquals(listOf(' ', '-', '+', ' '), lineDiff("s\na\ne", "s\nx\ne", maxCells = 0).map { it.kind })
    }

    @Test fun `fallback keeps a common middle line as removed and added`() {
        val d = lineDiff("s\na\nm\nb\ne", "s\nc\nm\nd\ne", maxCells = 0)
        assertEquals(
            listOf(' ' to "s", '-' to "a", '-' to "m", '-' to "b", '+' to "c", '+' to "m", '+' to "d", ' ' to "e"),
            d.map { it.kind to it.text },
        )
    }

    @Test fun `checks json is read back by readChecks`() {
        val ui = listOf(UiId("add", "button", "adds a row"), UiId("amount", "input", "the amount"), UiId("total", "text", "the sum"), UiId("item", "text", "a row"))
        val steps = listOf(
            Step.Type("amount", "10"), Step.Tap("add"), Step.Wait(200), Step.Reload,
            Step.ExpectText("total", "10 \"quoted\"\nline"), Step.ExpectNumber("total", 1530.5, 0.5),
            Step.ExpectNumber("total", 12_000_000.0), Step.ExpectVisible("item#1"), Step.ExpectHidden("total"), Step.ExpectCount("item", 2),
            Step.Select("amount", "b"),
        )
        val checks = listOf(Check("c1", "adds", "the user said add", steps), Check("c2", "two", "", listOf(Step.Tap("add"), Step.ExpectCount("item", 1))))
        val text = checksJson(ui, checks)
        assertTrue(text.contains("\n"), "pretty")
        val read = readChecks(text)
        assertEquals(emptyList(), read.dropped)
        assertEquals(checks.map { it.steps }, read.checks.map { it.steps })
        assertEquals(checks.map { it.title to it.why }, read.checks.map { it.title to it.why })
        assertEquals(ui.map { it.id }, read.ui.map { it.id })
    }
}
