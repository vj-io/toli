package dev.toli.core.agent

import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import dev.toli.core.job.checksJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CheckEditTest {
    private val ui = listOf(UiId("miles", "input", "distance"), UiId("km", "text", "result"))
    private val good = Check("c1", "Converts miles", "one mile", listOf(Step.Type("miles", "10"), Step.ExpectNumber("km", 16.09, 0.01)))
    private fun refused(text: String) = assertIs<CheckEdit.Refused>(readCheckEdit(text)).reasons

    @Test fun `text that is not JSON is refused with the parser's words`() {
        val reasons = refused("these are my checks")
        assertEquals(1, reasons.size)
        assertTrue(reasons.single().startsWith("This is not JSON: "), reasons.toString())
        assertTrue(reasons.single().length > "This is not JSON: ".length)
    }

    @Test fun `a check with a broken step is refused with the reasons the reader gives`() {
        val text = """{"ui":[{"id":"miles","kind":"input","purpose":""},{"id":"km","kind":"text","purpose":""}],
            "checks":[{"title":"T","steps":[{"t":"fly","target":"miles"},{"t":"expectVisible","target":"km"}]}]}"""
        val dropped = readChecks(text).dropped
        assertTrue(dropped.isNotEmpty())
        assertEquals(dropped, refused(text))
    }

    @Test fun `a step target that is not in ui is refused with the check title and the step number`() {
        val text = """{"ui":[{"id":"miles","kind":"input","purpose":""},{"id":"km","kind":"text","purpose":""}],
            "checks":[{"title":"Converts miles","steps":[{"t":"type","target":"miles","text":"1"},{"t":"expectVisible","target":"feet"},{"t":"expectVisible","target":"km"}]}]}"""
        assertEquals(listOf("Check 'Converts miles': step 2 uses 'feet', which is not in ui"), refused(text))
    }

    @Test fun `an empty list is refused`() {
        assertEquals(listOf("There are no checks."), refused("""{"ui":[],"checks":[]}"""))
        assertEquals(listOf("There are no checks."), refused("[]"))
    }

    @Test fun `what checksJson writes is accepted as it was`() {
        val two = good.copy(id = "c2", title = "Zero", steps = listOf(Step.Tap("miles"), Step.ExpectVisible("km")))
        val ok = assertIs<CheckEdit.Ok>(readCheckEdit(checksJson(ui, listOf(good, two))))
        assertEquals(ui, ok.ui)
        assertEquals(listOf(good, two.copy(id = "c2")), ok.checks)
    }

    private val head = """"ui":[{"id":"miles","kind":"input","purpose":""},{"id":"km","kind":"text","purpose":""}]"""
    private fun oneCheck(title: String, steps: Int = 1) = """{"title":"$title","steps":[${List(steps) { """{"t":"expectVisible","target":"km"}""" }.joinToString(",")}]}"""

    private fun jobChecks(n: Int) = List(n) { Check("c${it + 1}", "Check number ${it + 1}", "w", listOf(Step.ExpectVisible("km"))) }

    @Test fun `what checksJson wrote from a job of 21 to 40 checks comes back whole`() {
        for (n in listOf(21, 25, 40)) {
            val ok = assertIs<CheckEdit.Ok>(readCheckEdit(checksJson(ui, jobChecks(n))), "$n checks")
            assertEquals(jobChecks(n), ok.checks, "$n checks with their ids")
        }
        assertEquals(listOf("Check 'Check number 41' is number 41, and 40 checks are the most."), refused(checksJson(ui, jobChecks(41))))
    }

    @Test fun `a ui list of 61 to 100 ids comes back whole and 101 is refused`() {
        fun uis(n: Int) = List(n) { UiId("e$it", "text", "p") } + ui
        for (n in listOf(61, 98)) assertEquals(uis(n), assertIs<CheckEdit.Ok>(readCheckEdit(checksJson(uis(n), listOf(good)))).ui, "$n ids")
        assertEquals(listOf("There are 101 ui ids, and 100 are the most."), refused(checksJson(uis(99), listOf(good))))
    }

    @Test fun `a model reply is still cut to 20 checks and 60 ui ids`() {
        val reply = checksJson(ui + List(80) { UiId("e$it", "text", "") }, jobChecks(25))
        assertEquals(20, readChecks(reply).checks.size)
        assertEquals(60, readChecks(reply).ui.size)
        // Positive control: the same reply is read whole when the limits are given.
        assertEquals(25, readChecks(reply, maxChecks = 40, maxUi = 100).checks.size)
        assertEquals(82, readChecks(reply, maxChecks = 40, maxUi = 100).ui.size)
    }

    @Test fun `more than 40 steps are refused, never cut`() {
        assertEquals(listOf("Check 'Long one' has 41 steps, and 40 steps are the most."), refused("""{$head,"checks":[${oneCheck("Long one", 41)}]}"""))
        assertIs<CheckEdit.Ok>(readCheckEdit("""{$head,"checks":[${oneCheck("Long one", 40)}]}"""))
    }

    @Test fun `text that is only nearly JSON is refused and nothing is cut off silently`() {
        val full = checksJson(ui, listOf(good, good.copy(id = "c2", title = "Second")))
        assertIs<CheckEdit.Ok>(readCheckEdit(full))
        assertTrue(refused("```json\n$full\n```").single().startsWith("This is not JSON: "), "a fence")
        assertTrue(refused("Here: $full").single().startsWith("This is not JSON: "), "words around it")
        val cut = full.substring(0, full.indexOf("Second") + 3)
        assertTrue(refused(cut).single().startsWith("This is not JSON: "), "a cut-off tail would drop the last check")
        assertTrue(refused("""{$head,"checks":[${oneCheck("A")},]}""").single().startsWith("This is not JSON: "), "a trailing comma")
    }

    @Test fun `ids start after a floor when the log used higher ones`() {
        assertEquals(listOf("c1", "c8"), keepIds(listOf(c("c1", "a")), listOf(c("c1", "a"), c("c2", "n")), floor = 7).map { it.id })
        assertEquals(listOf("c4"), keepIds(emptyList(), listOf(c("c2", "n")), floor = 3).map { it.id })
    }

    private fun c(id: String, title: String, source: String = "request") = Check(id, title, "w", listOf(Step.ExpectVisible("km")), source)

    @Test fun `an unchanged list keeps ids and sources`() {
        val old = listOf(c("c1", "a"), c("c2", "b", "regression"))
        assertEquals(old, keepIds(old, listOf(c("c1", "a", "request"), c("c2", "b", "request"))))
    }

    @Test fun `a reordered list keeps each check's id`() {
        val old = listOf(c("c1", "a"), c("c2", "b", "regression"), c("c3", "c"))
        val re = keepIds(old, listOf(c("c1", "c"), c("c2", "a"), c("c3", "b")))
        assertEquals(listOf("c3" to "c", "c1" to "a", "c2" to "b"), re.map { it.id to it.title })
        assertEquals("regression", re.last().source)
    }

    @Test fun `an added check gets the next number after the highest`() {
        val old = listOf(c("c1", "a"), c("c4", "b"))
        val got = keepIds(old, listOf(c("c1", "a"), c("c2", "new"), c("c3", "newer"), c("c4", "b")))
        assertEquals(listOf("c1", "c5", "c6", "c4"), got.map { it.id })
    }

    @Test fun `an id that was dropped is never used again`() {
        val old = listOf(c("c1", "a"), c("c2", "b"), c("c3", "c"))
        val got = keepIds(old, listOf(c("c1", "a"), c("c3", "c"), c("c9", "new")))
        assertEquals(listOf("c1", "c3", "c4"), got.map { it.id })
        assertTrue("c2" !in got.map { it.id })
    }

    @Test fun `two equal new checks do not both take one old id`() {
        val got = keepIds(listOf(c("c1", "a")), listOf(c("c1", "a"), c("c2", "a")))
        assertEquals(listOf("c1", "c2"), got.map { it.id })
    }
}
