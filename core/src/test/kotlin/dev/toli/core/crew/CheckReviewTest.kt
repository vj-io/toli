package dev.toli.core.crew

import dev.toli.core.ToliJson
import dev.toli.core.agent.Prompts
import dev.toli.core.agent.readReview
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobPhase
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import dev.toli.core.sha256
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelRequest
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The tuition register of 19 December (briefs/showcase/tuition-77a43fba.jsonl): the phone's model wrote two checks that use a student
 * they never add. Every fix failed both the same way, and round 2 tested nothing, so the crew stopped after 3 rounds although the app was right.
 */
class CheckReviewTest {
    private val tuition = "A tuition register for my home classes. I add students with their name, class and monthly fee. Each day I mark who came. " +
        "Show each student the attendance this month as a percentage. I mark the fee as paid for a month, and a list shows who has not paid this month " +
        "and the total amount pending. Keep everything saved on the phone."

    /** The checks as the OnePlus's model wrote them; c2 and c3 never add a student. */
    private val checks = """{"ui":[{"id":"student-name","kind":"input","purpose":"student name"},{"id":"student-class","kind":"input","purpose":"class"},{"id":"student-fee","kind":"input","purpose":"monthly fee"},{"id":"add-student","kind":"button","purpose":"adds the student"},{"id":"attendance-date","kind":"input","purpose":"date"},{"id":"attendance-student-select","kind":"select","purpose":"student who came"},{"id":"mark-attendance","kind":"button","purpose":"marks the student present"},{"id":"mark-paid","kind":"button","purpose":"marks the fee paid"},{"id":"student-row","kind":"text","purpose":"one student"},{"id":"attendance-percentage","kind":"text","purpose":"attendance this month in percent"},{"id":"pending-list","kind":"text","purpose":"who has not paid"},{"id":"total-pending","kind":"text","purpose":"total pending"}],
"checks":[{"title":"Add student with name, class and monthly fee","why":"I add students with their name, class and monthly fee","steps":[{"t":"type","target":"student-name","text":"Alice"},{"t":"type","target":"student-class","text":"Math"},{"t":"type","target":"student-fee","text":"1000"},{"t":"tap","target":"add-student"},{"t":"expectText","target":"student-row","contains":"Alice"}]},
{"title":"Mark attendance for a student","why":"Each day I mark who came","steps":[{"t":"type","target":"attendance-date","text":"2026-12-20"},{"t":"select","target":"attendance-student-select","value":"Alice"},{"t":"tap","target":"mark-attendance"},{"t":"expectNumber","target":"attendance-percentage","value":100}]},
{"title":"Mark fee as paid for a month","why":"I mark the fee as paid for a month","steps":[{"t":"tap","target":"mark-paid"},{"t":"expectText","target":"student-row","contains":"paid"}]},
{"title":"List who has not paid this month","why":"a list shows who has not paid this month","steps":[{"t":"type","target":"student-name","text":"Bob"},{"t":"type","target":"student-class","text":"Science"},{"t":"type","target":"student-fee","text":"1500"},{"t":"tap","target":"add-student"},{"t":"expectCount","target":"pending-list","count":1}]},
{"title":"Show total amount pending","why":"and the total amount pending","steps":[{"t":"type","target":"student-name","text":"Charlie"},{"t":"type","target":"student-class","text":"Art"},{"t":"type","target":"student-fee","text":"500"},{"t":"tap","target":"add-student"},{"t":"expectNumber","target":"total-pending","value":500}]},
{"title":"Keep everything saved on the phone","why":"Keep everything saved on the phone","steps":[{"t":"type","target":"student-name","text":"Alice"},{"t":"type","target":"student-class","text":"Math"},{"t":"type","target":"student-fee","text":"1000"},{"t":"tap","target":"add-student"},{"t":"reload"},{"t":"expectText","target":"student-row","contains":"Alice"}]}]}"""

    private val page = "<html><body>" + listOf("student-name", "student-class", "student-fee", "attendance-date").joinToString("") { "<input data-testid=\"$it\">" } +
        "<select data-testid=\"attendance-student-select\"></select>" + listOf("add-student", "mark-attendance", "mark-paid").joinToString("") { "<button data-testid=\"$it\">x</button>" } +
        listOf("student-row", "attendance-percentage", "pending-list", "total-pending").joinToString("") { "<p data-testid=\"$it\"></p>" } + "</body></html>"

    private val addAlice = """{"t":"type","target":"student-name","text":"Alice"},{"t":"type","target":"student-class","text":"Math"},{"t":"type","target":"student-fee","text":"1000"},{"t":"tap","target":"add-student"}"""
    private val repaired = mapOf(
        "Mark attendance" to """{"verdict":"check","reason":"The check chose Alice without adding her first.","check":{"steps":[$addAlice,{"t":"type","target":"attendance-date","text":"2026-12-20"},{"t":"select","target":"attendance-student-select","value":"Alice"},{"t":"tap","target":"mark-attendance"},{"t":"expectNumber","target":"attendance-percentage","value":100}]}}""",
        "Mark fee as paid" to """{"verdict":"check","reason":"The check marked a fee paid with no student.","check":{"steps":[$addAlice,{"t":"tap","target":"mark-paid"},{"t":"expectText","target":"student-row","contains":"paid"}]}}""",
    )

    /** What the real phone measured: a step that needs a student fails, with the words it reported, until a student is added. */
    private fun judge(c: Check): CheckResult? {
        var students = 0
        c.steps.forEachIndexed { i, s ->
            when {
                s is Step.Tap && s.target == "add-student" -> students++
                students > 0 -> {}
                s is Step.Select && s.target == "attendance-student-select" -> return CheckResult(c.id, false, i, "“attendance-student-select” can be set to “Alice”", "It offers only: Add a student first")
                s is Step.ExpectText && s.target == "student-row" -> return CheckResult(c.id, false, i, "“student-row” shows “paid”", "It is not on the page")
            }
        }
        return null
    }

    private class Crew(val rig: Rig, val lead: ScriptModel, val phone: ScriptModel, val job: String) {
        val a get() = rig.phones.getValue("a")
        fun reviews() = (lead.asked + phone.asked).filter { it.kind == Ask.REVIEW }
    }

    /**
     * "a" leads with a cloud model, "b" writes the checks with its own model and tests. Fixes in rounds 1 and 3 are new versions that change nothing
     * the checks see; in round 2 both lanes give back the app unchanged, so that round tests nothing, as on the phones.
     */
    private suspend fun TestScope.tuition(judge: (Check) -> CheckResult? = ::judge, review: (ModelRequest) -> String): Crew {
        var fixes = 0
        val answer: (ModelRequest) -> String = { r ->
            when (r.kind) {
                Ask.CHECKS -> checks
                Ask.RECOMPUTE -> """{"answers":[]}"""
                Ask.BUILD -> app("register()", page)
                Ask.FIX -> {
                    val n = fixes++
                    val now = Regex("=== app.js\\n([\\s\\S]*?)\\n=== ").find(r.messages[0].text)!!.groupValues[1]
                    "NOTE: tried\n=== app.js\n${if (n / 2 == 1) now else "register() // fix $n"}\n=== END"
                }
                Ask.REVIEW -> review(r)
                else -> error("not asked here")
            }
        }
        val lead = ScriptModel("cloud", answer = answer)
        val phone = ScriptModel("gemma on this phone", local = true, answer = answer)
        val rig = Rig(this)
        rig.phone("a", lead, 12_000); rig.phone("b", phone, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        rig.phones.values.forEach { it.driver.judge = judge }
        return Crew(rig, lead, phone, rig.phones.getValue("a").engine.ask(tuition, "en"))
    }

    private suspend fun Crew.ended() = rig.until("job ends") { a.view(job).over }

    @Test fun `the Lead's model repairs the two checks that never add a student, and the same app is proved`() = runTest {
        val crew = tuition { r -> repaired.entries.first { it.key in r.messages[0].text }.value }
        crew.rig.until("done") { crew.a.view(crew.job).phase == JobPhase.DONE }
        val events = crew.a.events(crew.job)
        val reviewed = events.all<JobEvent.CheckReviewed>()
        assertEquals(listOf("c2", "c3"), reviewed.map { it.old.id })
        assertTrue(reviewed.all { it.checkWrong && it.by == "a" && it.model == "cloud" })
        assertEquals(listOf(Step.Select("attendance-student-select", "Alice"), Step.ExpectText("student-row", "paid")), reviewed.map { it.old.steps[1] }, "the old steps are in the log")
        assertTrue(reviewed.all { r -> r.new!!.steps[3] == Step.Tap("add-student") && r.new.id == r.old.id && r.new.title == r.old.title && r.new.why == r.old.why })
        assertEquals("The check chose Alice without adding her first.", reviewed[0].reason)
        assertEquals(listOf(1, 2, 3), events.all<JobEvent.RaceStarted>().map { it.round }, "the review came where the crew used to stop")
        val after = events.drop(events.indexOf(reviewed.last()) + 1)
        assertEquals(listOf("Proved", "Done"), after.names(), "no new build: only the checks changed")
        assertEquals(2, crew.reviews().size)
        assertTrue(crew.phone.asked.none { it.kind == Ask.REVIEW }, "the Lead's own model reviews, not the phone's that wrote the checks")
        assertTrue(crew.reviews().all { "Mark" in it.messages[0].text && "It offers only: Add a student first" in it.messages[0].text || "It is not on the page" in it.messages[0].text })
        assertEquals(listOf(true), crew.a.view(crew.job).proofs.takeLast(1).map { it.pass })
        crew.rig.checkLogs("a", "b")
    }

    @Test fun `when the Lead's model says the app is wrong the crew stops as it did before`() = runTest {
        val crew = tuition { APP_WRONG }
        crew.ended()
        val events = crew.a.events(crew.job)
        assertEquals("3 rounds of fixes did not pass every check.", crew.a.view(crew.job).stopped)
        assertEquals(listOf("c2", "c3"), events.all<JobEvent.CheckReviewed>().map { it.old.id })
        assertTrue(events.all<JobEvent.CheckReviewed>().all { !it.checkWrong && it.new == null })
        assertEquals(listOf("CheckReviewed", "CheckReviewed", "Stopped"), events.takeLast(3).names())
        crew.rig.checkLogs("a", "b")
    }

    @Test fun `a review reply that cannot be used stops the crew as before`() = runTest {
        val crew = tuition { r -> if ("Mark attendance" in r.messages[0].text) "I think the check is fine, maybe." else """{"verdict":"check","reason":"x","check":{"steps":[{"t":"tap","target":"no-such-button"},{"t":"expectVisible","target":"student-row"}]}}""" }
        crew.ended()
        assertEquals("3 rounds of fixes did not pass every check.", crew.a.view(crew.job).stopped)
        val reviewed = crew.a.events(crew.job).all<JobEvent.CheckReviewed>()
        assertEquals(listOf(false, false), reviewed.map { it.checkWrong }, "neither a reply without JSON nor a step on an unknown element changes a check")
        assertEquals(crew.a.view(crew.job).checks.filter { it.id in setOf("c2", "c3") }.map { it.steps }, reviewed.map { it.old.steps })
        crew.rig.checkLogs("a", "b")
    }

    @Test fun `each check is reviewed once per job, also after try again`() = runTest {
        val crew = tuition { APP_WRONG }
        crew.ended()
        assertEquals(2, crew.reviews().size)
        crew.a.engine.retry(crew.job)
        crew.rig.until("stopped again") { crew.a.events(crew.job).count { it is JobEvent.Stopped } == 2 }
        assertEquals(2, crew.reviews().size, "no second review of c2 or c3")
        assertEquals(2, crew.a.events(crew.job).count { it is JobEvent.CheckReviewed })
        assertNull(crew.a.view(crew.job).done)
        crew.rig.checkLogs("a", "b")
    }

    @Test fun `a repaired check that still fails gets two more rounds, is not reviewed again, and stops on the same-way words`() = runTest {
        // The app really never shows the attendance: once the check adds a student, it fails on the percentage, in every version.
        val crew = tuition({ c -> judge(c) ?: c.steps.indexOfFirst { it is Step.ExpectNumber && it.target == "attendance-percentage" }.takeIf { it >= 0 }?.let { CheckResult(c.id, false, it, "100.0", "0") } }) { r ->
            repaired.entries.first { it.key in r.messages[0].text }.value
        }
        crew.ended()
        val events = crew.a.events(crew.job)
        assertEquals(listOf("c2", "c3"), events.all<JobEvent.CheckReviewed>().map { it.old.id }, "each once")
        assertEquals(2, crew.reviews().size)
        assertEquals(listOf(1, 2), events.drop(events.indexOfLast { it is JobEvent.CheckReviewed }).all<JobEvent.RaceStarted>().map { it.round }, "the rounds start again")
        val why = crew.a.view(crew.job).stopped!!
        assertTrue("“Mark attendance for a student” the same way" in why && "Measured: 0." in why && "Checks screen" in why, why)
        crew.rig.checkLogs("a", "b")
    }

    @Test fun `checks the Lead's model takes out leave the rest to prove the app`() = runTest {
        val crew = tuition { """{"verdict":"check","reason":"No test of these words can be written.","drop":true}""" }
        crew.rig.until("done") { crew.a.view(crew.job).phase == JobPhase.DONE }
        val reviewed = crew.a.events(crew.job).all<JobEvent.CheckReviewed>()
        assertTrue(reviewed.all { it.checkWrong && it.new == null })
        assertEquals(listOf("c1", "c4", "c5", "c6"), crew.a.view(crew.job).live.map { it.id })
        crew.rig.checkLogs("a", "b")
    }

    @Test fun `a model error at the review stops as before`() = runTest {
        val crew = tuition { throw ModelError("The spending limit was reached.", retryable = false) }
        crew.ended()
        assertEquals("3 rounds of fixes did not pass every check.", crew.a.view(crew.job).stopped)
        assertEquals(listOf(false, false), crew.a.events(crew.job).all<JobEvent.CheckReviewed>().map { it.checkWrong })
    }

    // ---- The shopping list of 19 December (briefs/showcase/shop-3c84d3eb.jsonl) ----
    // Its checks tick and delete rows they never add, and the element list has no add button although the page shows "Add item".

    private val shopping = "A shopping list for my family. I add items with a quantity, tick them off when bought, and remove them. " +
        "A Share button sends the items not yet bought as a list with one item per line. Keep the list saved on the phone."
    private val shopChecks = """{"ui":[{"id":"item-name","kind":"text","purpose":"name of the shopping item"},{"id":"item-quantity","kind":"number","purpose":"quantity of the shopping item"},{"id":"item-row","kind":"row","purpose":"one shopping list item: its name, quantity, and status"},{"id":"item-tick","kind":"checkbox","purpose":"tick off an item when bought"},{"id":"item-delete","kind":"button","purpose":"remove an item from the list"},{"id":"share-button","kind":"button","purpose":"Share button sends the items not yet bought as a list with one item per line"},{"id":"list-display","kind":"text","purpose":"the list of items not yet bought, one item per line"}],
"checks":[{"title":"Tick them off when bought","why":"tick them off when bought","steps":[{"t":"tap","target":"item-tick#1"},{"t":"expectCount","target":"item-row","count":2}]},{"title":"Remove them","why":"remove them","steps":[{"t":"tap","target":"item-delete#1"},{"t":"expectCount","target":"item-row","count":1}]}]}"""
    private val shopUi = listOf("item-name", "item-quantity", "item-row", "item-tick", "item-delete", "share-button", "list-display").map { UiId(it, "text", "") }
    private val shopPage = """<input data-testid="item-name"><input data-testid="item-quantity"><button id="add-button">Add item</button><ul></ul>""" +
        """<template><li data-testid="item-row"><input type="checkbox" data-testid="item-tick"><button data-testid="item-delete">x</button></li></template>""" +
        """<pre data-testid="list-display"></pre><button data-testid="share-button">Share</button>"""

    /** The reply the cloud model gave to the old prompt (ellipsis left out, reason not in English): "fill", and an add button the list lacks. */
    private val rawReply = """{"verdict":"check","reason":"Bài kiểm tra đánh dấu một mặt hàng chưa được thêm.","check":{"steps":[{"t":"fill","target":"item-name","value":"Milk"},{"t":"fill","target":"item-quantity","value":"1"},{"t":"tap","target":"add-button"},{"t":"tap","target":"item-tick#1"},{"t":"expectCount","target":"item-row","count":2}]}}"""
    private fun add(name: String, n: Int) = """{"t":"type","target":"item-name","text":"$name"},{"t":"type","target":"item-quantity","text":"$n"},{"t":"tap","target":"add-item"}"""
    private val addItem = """"ui":[{"id":"add-item","kind":"button","purpose":"adds the item"}]"""
    private val tickReply = """{"verdict":"check","reason":"The check ticks an item it never added.","check":{"steps":[${add("Milk", 1)},${add("Bread", 2)},{"t":"tap","target":"item-tick#1"},{"t":"expectCount","target":"item-row","count":2}]},$addItem}"""
    /** Reviewed after the tick check, so add-item is listed already. */
    private val removeReply = """{"verdict":"check","reason":"The check removes an item it never added.","check":{"steps":[${add("Milk", 1)},${add("Bread", 2)},{"t":"tap","target":"item-delete#1"},{"t":"expectCount","target":"item-row","count":1}]}}"""

    /** As the phone measured: a row control is not on the page until an item is added, and add-item is not there until the app has it. */
    private fun shopJudge(c: Check, app: String): CheckResult? {
        var added = false
        c.steps.forEachIndexed { i, s ->
            val t = (s as? Step.Tap)?.target ?: return@forEachIndexed
            when {
                t == "add-item" && "data-testid=\"add-item\"" !in app -> return CheckResult(c.id, false, i, "“add-item” can be tapped", "It is not on the page")
                t == "add-item" -> added = true
                !added -> return CheckResult(c.id, false, i, "“$t” can be tapped", "It is not on the page", page = "Family Shopping List Item name Quantity Add item Your list Still to buy Share")
            }
        }
        return null
    }

    @Test fun `a review that adds the missing add button leads to a fix round that builds it, then Done`() = runTest {
        var fixes = 0
        val answer: (ModelRequest) -> String = { r ->
            when (r.kind) {
                Ask.CHECKS -> shopChecks
                Ask.RECOMPUTE -> """{"answers":[]}"""
                Ask.BUILD -> app("shop()", shopPage)
                Ask.FIX -> if ("add-item" in r.messages[0].text) "NOTE: added the button\n=== index.html\n${shopPage.replace("id=\"add-button\"", "data-testid=\"add-item\"")}\n=== END"
                    else "NOTE: tried\n=== app.js\nshop() // fix ${fixes++}\n=== END"
                Ask.REVIEW -> if ("Tick them off" in r.messages[0].text) tickReply else removeReply
                else -> error("not asked here")
            }
        }
        val lead = ScriptModel("cloud", answer = answer)
        val phone = ScriptModel("gemma on this phone", local = true, answer = answer)
        val rig = Rig(this)
        rig.phone("a", lead, 12_000); rig.phone("b", phone, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        rig.phones.values.forEach { p -> p.driver.judge = { c -> shopJudge(c, p.driver.loaded.last().files.values.joinToString("\n")) } }
        val a = rig.phones.getValue("a")
        val job = a.engine.ask(shopping, "en")
        rig.until("done") { a.view(job).phase == JobPhase.DONE }

        val events = a.events(job)
        val reviewed = events.all<JobEvent.CheckReviewed>()
        assertEquals(listOf("c1", "c2"), reviewed.map { it.old.id })
        assertTrue(reviewed.all { it.checkWrong && it.new != null })
        assertEquals(listOf(listOf(UiId("add-item", "button", "adds the item")), emptyList()), reviewed.map { it.ui })
        assertTrue(a.view(job).ui.any { it.id == "add-item" }, "the job's list now has the button")
        val after = events.drop(events.indexOf(reviewed.last()) + 1)
        assertEquals("RaceStarted", after.names().first(), "a fix round first: proving the app again would only show the button is missing")
        assertEquals("Done", after.names().last())
        val asks = (lead.asked + phone.asked).filter { it.kind == Ask.FIX && "add-item" in it.messages[0].text }
        assertTrue(asks.isNotEmpty() && asks.all { "No element carries data-testid=\"add-item\". Give it to the element that is: adds the item." in it.messages[0].text })
        assertTrue(asks.none { "Measured" in it.messages[0].text }, "no results of the old checks beside the new ones")
        assertEquals(listOf(true), a.view(job).proofs.takeLast(1).map { it.pass })
        rig.checkLogs("a", "b")
    }

    @Test fun `the reply to the old prompt is still refused, the same steps with the button they need are taken`() {
        assertNull(readReview(rawReply, shopUi), "add-button is in neither list")
        // "fill" with "value" was always read as typing; only the missing element made the reply unusable.
        val fixed = readReview(rawReply.replace("add-button", "add-item").replace("}]}}", "}]},$addItem}"), shopUi)
        assertNotNull(fixed)
        assertEquals(Step.Type("item-name", "Milk"), fixed.steps!![0])
        assertEquals(listOf("add-item"), fixed.ui.map { it.id })
        assertEquals(listOf("add-item"), readReview(tickReply, shopUi)!!.ui.map { it.id })
        assertNull(readReview(removeReply, shopUi), "add-item must be listed or added")
        assertNotNull(readReview(removeReply, shopUi + UiId("add-item", "button", "adds the item")))
    }

    @Test fun `the reply of the cloud model to the new prompt on the real log is taken`() {
        // Replayed on 19 December: Prompts.REVIEW and Prompts.review(...) for c1 of shop-3c84d3eb.jsonl, sent once to the dev model (codex).
        val live = """{"verdict":"check","reason":"The test tries to tick an item before adding any items to the empty list.","check":{"steps":[{"t":"type","target":"item-name","text":"Milk"},{"t":"type","target":"item-quantity","text":"1"},{"t":"tap","target":"add-item"},{"t":"type","target":"item-name","text":"Bread"},{"t":"type","target":"item-quantity","text":"1"},{"t":"tap","target":"add-item"},{"t":"tap","target":"item-tick#1"},{"t":"expectCount","target":"item-row","count":2}]}, "ui":[{"id":"add-item","kind":"button","purpose":"Add the entered shopping item and quantity to the list."}]}"""
        val read = readReview(live, shopUi)
        assertNotNull(read)
        assertEquals(listOf("add-item"), read.ui.map { it.id })
        assertEquals(listOf(Step.Tap("item-tick#1"), Step.ExpectCount("item-row", 2)), read.steps!!.takeLast(2))
        assertEquals("The test tries to tick an item before adding any items to the empty list.", read.reason)
    }

    @Test fun `added elements are few, new, well formed and used`() {
        fun with(ui: String, reply: String = tickReply) = readReview(reply.replace(addItem, "\"ui\":[$ui]"), shopUi)
        val item = """{"id":"add-item","kind":"button","purpose":"adds the item"}"""
        assertNotNull(with(item))
        assertNull(with("$item,$item"), "each once")
        assertNull(with(item.replace("add-item", "Add Item")), "in the usual form")
        assertNull(with(item.replace("button", "widget")), "a known kind")
        assertNull(with(item.replace("adds the item", "")), "with a purpose")
        assertNull(with("$item,${item.replace("add-item", "clear-all")}"), "one that no step uses")
        assertNull(with((1..5).joinToString(",") { item.replace("add-item", "extra-$it") } + ",$item"), "at most 5")
        assertNull(readReview(tickReply.replace("add-item", "item-name"), shopUi), "a listed id is not new")
        assertNull(with("\"add-item\""), "an object with id, kind and purpose")
    }

    @Test fun `the reason is asked in English, or in Hindi for a Hindi request`() {
        val c = Check("c1", "t", "w", listOf(Step.Tap("item-tick#1"), Step.ExpectCount("item-row", 2)))
        val r = CheckResult("c1", false, 0, "x", "y")
        assertTrue("Write \"reason\" in English." in Prompts.review(listOf(shopping), shopUi, c, r))
        val hindi = Prompts.review(listOf("मेरे परिवार के लिए खरीदारी की सूची।"), shopUi, c, r)
        assertTrue("Write \"reason\" in Hindi." in hindi && "in English." !in hindi)
        assertTrue("Write it in English, or in Hindi when the request is written in Hindi." in Prompts.REVIEW)
        assertTrue("{\"t\":\"expectCount\",\"target\":\"expense-row\",\"count\":2}" in Prompts.REVIEW, "the step forms are listed")
    }

    @Test fun `the checks prompt is byte for byte what the benchmark measured`() {
        // sha256 of Prompts.CHECKS at a72e3f7, worked out with Python from that commit's source.
        assertEquals("d0141208235dec8f1a1ea12a9ec49ff6a359e99ff37763f42f39bb2dde56a6bf", sha256(Prompts.CHECKS))
    }

    @Test fun `reviewed entries written on the phones re-encode byte for byte and keep the chain`() {
        val lines = listOf(
            """{"job":"3c84d3eb-e1c9-409f-a41d-4a81f6438065","seq":17,"term":3,"at":1797663635586,"node":"cb872e2ac5494efb","prev":"307d1f425b0ec89dcf02ace4fb641930c993e8235963adf4e2808fc0548c0159","event":{"t":"reviewed","old":{"id":"c1","title":"Tick them off when bought","why":"tick them off when bought","steps":[{"t":"tap","target":"item-tick#1"},{"t":"expectCount","target":"item-row","count":2}],"source":"regression"},"checkWrong":false,"reason":"The review of the check gave no usable answer.","by":"cb872e2ac5494efb","model":"codex"}}""",
            """{"job":"3c84d3eb-e1c9-409f-a41d-4a81f6438065","seq":18,"term":3,"at":1797663642872,"node":"cb872e2ac5494efb","prev":"05cd6b46507e965b1f53518b115be493108b6e7edf3391e2dde15a79e537785a","event":{"t":"reviewed","old":{"id":"c2","title":"Remove them","why":"remove them","steps":[{"t":"tap","target":"item-delete#1"},{"t":"expectCount","target":"item-row","count":1}],"source":"regression"},"checkWrong":false,"reason":"The review of the check gave no usable answer.","by":"cb872e2ac5494efb","model":"codex"}}""",
        )
        val entries = lines.map { ToliJson.decodeFromString(LogEntry.serializer(), it) }
        assertEquals(lines, entries.map { ToliJson.encodeToString(LogEntry.serializer(), it) })
        assertTrue(entries.all { (it.event as JobEvent.CheckReviewed).ui.isEmpty() })
        // The prev of the next line on the phone, not our own encoder, says what the hash was.
        assertEquals(listOf("05cd6b46507e965b1f53518b115be493108b6e7edf3391e2dde15a79e537785a", "dbfd7db01adc52bafc1e20987fcbbd806f28e450b9d31683bcccd2ae80414a77"), entries.map { it.hash })
    }
}
