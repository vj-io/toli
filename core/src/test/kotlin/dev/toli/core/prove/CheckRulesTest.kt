package dev.toli.core.prove

import dev.toli.core.agent.Agent
import dev.toli.core.agent.readChecks
import dev.toli.core.crew.CHECKS
import dev.toli.core.crew.ScriptModel
import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CheckRulesTest {
    private fun check(id: String, why: String, vararg steps: Step) = Check(id, id, why, steps.toList())
    private val request = "Split expenses for my hostel, and remember the list"

    @Test fun `what a request implies`() {
        assertTrue(needsSum("Split a bill between friends")); assertTrue(needsSum("हॉस्टल का खर्च बाँटने वाला ऐप")); assertTrue(needsSum("hostel ka kharcha baantne wala app"))
        assertTrue(needsSaving("Track my water every day")); assertTrue(needsSaving("रोज़ का पानी याद रखो")); assertTrue(needsSaving("roz ka paani"))
        assertFalse(needsSum("A coin flip app")); assertFalse(needsSaving("A coin flip app"))
    }

    @Test fun `a quote is word for word`() {
        assertTrue(quotes("remember the list", request)); assertTrue(quotes("\"Split expenses\" ... the list.", request))
        assertTrue(quotes("खर्च बाँटने", "हॉस्टल का खर्च बाँटने वाला ऐप"))
        assertFalse(quotes("shows an error for negative amounts", request)); assertFalse(quotes("", request)); assertFalse(quotes("expense", request))
    }

    @Test fun `a computed value is not one that was typed`() {
        val type = Step.Type("amount", "1,200")
        assertFalse(check("a", "", type, Step.ExpectNumber("total", 1200.0)).isComputed())
        assertTrue(check("a", "", type, Step.ExpectNumber("each", 400.0)).isComputed())
        assertFalse(check("a", "", type, Step.Reload).reloads())
        assertTrue(check("a", "", type, Step.Reload, Step.ExpectVisible("total")).reloads())
    }

    @Test fun `missing kinds are named and good sets pass`() {
        val visible = Step.ExpectVisible("x")
        val plain = (1..4).map { check("c$it", "hostel", visible) }
        assertEquals(2, shortcomings(request, plain, 4).size)
        val good = plain + check("c5", "Split expenses", Step.Type("a", "9"), Step.ExpectNumber("t", 3.0)) + check("c6", "remember the list", Step.Reload, visible)
        assertEquals(emptyList(), shortcomings(request, good, 4))
        assertEquals(2, shortcomings(request, good.take(1) + check("z", "made up", Step.ExpectNumber("t", 3.0), Step.Reload, visible), 4).size)
    }

    @Test fun `a tap on a whole row is sent back`() {
        val ui = listOf(UiId("task-row", "row", "one task"), UiId("task-delete", "button", "deletes its task"))
        val good = (1..4).map { check("c$it", "remember the list", Step.Tap("task-delete#1"), Step.Reload, Step.ExpectCount("task-row", 0)) } +
            check("c5", "Split expenses", Step.Type("a", "9"), Step.ExpectNumber("t", 3.0))
        assertEquals(emptyList(), shortcomings(request, good, 4, ui))
        val row = good + check("c6", "remember the list", Step.Tap("task-row#1"), Step.Reload, Step.ExpectCount("task-row", 0))
        assertEquals(listOf("\"c6\": it taps a whole row. Give each control in a row its own id, like \"task-delete\", and tap \"task-delete#1\"."), shortcomings(request, row, 4, ui))
    }

    @Test fun `too many checks are cut without losing the sum and the reload`() {
        val many = (1..10).map { check("c$it", "hostel", Step.ExpectVisible("x")) } + check("sum", "Split", Step.ExpectNumber("t", 3.0)) + check("again", "remember", Step.Reload, Step.ExpectVisible("x"))
        val kept = choose(request, many, 4, 8)
        assertEquals(listOf("c1", "c2", "c3", "c4", "c5", "c6", "sum", "again"), kept.map { it.id })
        assertEquals(listOf("hostel", ""), choose(request, listOf(many[0], many[1].copy(why = "made up")), 4, 8).map { it.why }, "few checks: keep it without a false quote")
        assertEquals(4, choose(request, many.take(4) + check("bad", "made up", Step.ExpectVisible("x")), 4, 8).size)
    }

    @Test fun `in a change, a word from an earlier request is not a guess`() = runTest {
        val old = readChecks(CHECKS).let { it.ui to it.checks }
        val requests = listOf("Udhaar book for my shop. Each customer is marked Paid or Pending", "Let me add a phone number for each customer")
        val reply = """{"ui":[{"id":"phone","kind":"input","purpose":"phone number"},{"id":"mark","kind":"button","purpose":"marks the customer"}],"drop":[],"checks":[{"title":"Phone stays after marking","why":"add a phone number for each customer","steps":[
            {"t":"type","target":"phone","text":"98100"},{"t":"tap","target":"add"},{"t":"tap","target":"mark"},{"t":"expectText","target":"row","contains":"98100"},{"t":"expectText","target":"row","contains":"Paid"}]}]}"""
        val model = ScriptModel("m") { reply }
        val draft = Agent(model, EmptyCoroutineContext) { _, _ -> }.writeChecks(requests, old.first, old.second)
        assertEquals(1, model.asked.size, "no repair round: ${model.asked.last().messages.last().text}")
        assertEquals(listOf("Phone stays after marking"), draft.checks.map { it.title })
    }

    @Test fun `a text that nobody told the builder is a guess`() {
        val ask = "I type names and who paid how much, and it tells me who owes whom."
        val typed = arrayOf(Step.Type("name", "Asha"), Step.Select("payer", "Ravi"))
        fun look(text: String, ui: List<UiId> = emptyList()) = check("a", "who owes whom", *typed, Step.ExpectText("debt-row", text)).guess(ask, ui)
        assertEquals(null, look("Ravi owes Asha 300")); assertEquals(null, look("₹1,200")); assertEquals(null, look("Ash"))
        assertEquals("No one owes anyone", look("No one owes anyone"))
        assertEquals(null, look("No one owes anyone", listOf(UiId("debt-row", "row", "who owes whom, or the words No one owes anyone"))))
        val good = check("b", "who paid how much", Step.ExpectVisible("x")); val bad = check("a", "who owes whom", Step.ExpectText("debt-row", "All settled"))
        assertTrue("All settled" in shortcomings(ask, listOf(good, bad), 2).first())
        assertEquals(listOf(good), choose(ask, listOf(good, bad), 2, 8)); assertEquals(listOf(bad), choose(ask, listOf(bad), 2, 8), "better one guess than no check")
    }
}
