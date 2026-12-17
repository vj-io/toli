package dev.toli.crew.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.toli.core.crew.Role
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.crew.A
import dev.toli.crew.O
import dev.toli.crew.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules in Derive.kt. They run on the phone because the samples belong to the debug app. */
class DeriveTest {
    private fun state(name: String) = Samples.all.getValue(name).state
    private fun job(name: String) = state(name).job!!

    @Test fun onlyThePhoneThatTestsShowsTheAppMeanwhile() {
        val again = job("card_again") // run by "Galaxy A17", which is this phone
        val phones = state("job_lane_testing").phones.map { it.copy(name = "Galaxy A17") }
        assertEquals(listOf(true, false, false), listOf("Testing the app", "Ready", "Showing the app").map { does -> testsHere(again, phones.map { it.copy(doing = if (it.isSelf) does else "Testing the app") }) })
        assertTrue("by name when the engine says nothing", testsHere(again, phones.map { it.copy(doing = "") }))
        assertTrue(!testsHere(job("card_again_other"), phones.map { it.copy(doing = "") }))
    }

    @Test fun timeCountsFromTheNewestRequest() {
        fun at(min: Long, e: JobEvent) = LogEntry("j", 0, 1, min * 60_000, "a", "", e)
        val pin = JobEvent.Pinned("Split the bill", "h")
        val done = JobEvent.Done("v")
        val example = listOf(at(0, pin), at(3, done))
        assertEquals(0L, lastRequestAt(example))
        assertEquals(3 * 60_000L, firstEndAfter(example, 0))
        val day = 24 * 60L
        val changed = example + listOf(at(2 * day, pin), at(2 * day + 4, done), at(3 * day, done))
        assertEquals("a change starts the count again", 2 * day * 60_000, lastRequestAt(changed))
        assertEquals("a later test does not make it longer", (2 * day + 4) * 60_000, firstEndAfter(changed, lastRequestAt(changed)))
        assertEquals("still running", null, firstEndAfter(changed.dropLast(2), lastRequestAt(changed)))
    }

    @Test fun aPhoneIsCalledByItsName() {
        assertEquals("OnePlus 10T 5G", phoneName("OnePlus 10T 5G (OnePlus CPH2413)"))
        assertEquals("only the last part is the model", "Redmi (work)", phoneName("Redmi (work) (Xiaomi 23124)"))
        assertEquals("Galaxy A17", phoneName("Galaxy A17"))
        assertEquals("nothing but a model is better than nothing", " (Xiaomi)", phoneName(" (Xiaomi)"))
    }

    @Test fun eachPhoneShowsWhatItsRoleNeeds() {
        mapOf(
            "home" to Screen.HOME, "job_checks" to Screen.BOARD, "job_solo" to Screen.BOARD, "job_proving" to Screen.BOARD, "job_fixing" to Screen.BOARD, "job_follow" to Screen.BOARD,
            "prover_solo" to Screen.PROVER, "prover_paused" to Screen.PROVER, "job_paused" to Screen.BOARD, "prover_running" to Screen.PROVER, "stage_live" to Screen.STAGE, "stage_empty" to Screen.STAGE, "stage_proven" to Screen.STAGE,
            "card_proven" to Screen.FINISHED, "card_stopped" to Screen.FINISHED, "card_replay" to Screen.FINISHED,
        ).forEach { (name, screen) -> assertEquals(name, screen, screenFor(state(name))) }
        assertEquals("a phone that shows and tests shows the app between tests", Screen.STAGE, screenFor(state("prover_running").run { copy(job = job!!.copy(phase = Phase.FIX)) }))
    }

    @Test fun whoWorks() {
        assertEquals("the prover writes the checks", listOf(O), workers(state("job_checks")))
        assertEquals("the lead writes the code", listOf(A), workers(state("job_writing")))
        assertEquals("only lanes without a score still work", listOf(A), workers(state("job_fixing")))
        assertEquals("nobody works after the end", emptyList<String>(), workers(state("card_proven")))
        assertEquals("one phone does everything", listOf(A), workers(state("prover_solo")))
        assertEquals("nobody writes without a model", emptyList<String>(), workers(state("job_no_model")))
        assertEquals("a phone that cannot be reached does not work", emptyList<String>(), workers(state("phones_away")))
        assertEquals("what the engine tells comes first", listOf(A, O), workers(state("job_lane_testing")))
        assertEquals("showing and waiting are not work", emptyList<String>(), workers(state("job_waiting")))
        assertEquals("a phone alone is the tester while it tests", Role.PROVER, roleNow(listOf(Role.LEAD, Role.STAGE, Role.PROVER), Phase.PROVE))
    }

    @Test fun whenAMessagePassed() {
        assertEquals("from lead to prover", listOf("L" to "P"), moves(listOf("L"), listOf("P"), "L"))
        assertEquals("a fix race starts at the prover and fans out", listOf("P" to "L", "P" to "H"), moves(listOf("P"), listOf("L", "H"), "L"))
        assertEquals("the last result goes back to the lead", listOf("P" to "L"), moves(listOf("P"), emptyList(), "L"))
        assertEquals("nothing changed", emptyList<Any>(), moves(listOf("L"), listOf("L"), "L"))
        assertEquals("one phone", emptyList<Any>(), moves(listOf("L"), emptyList(), "L"))
    }

    @Test fun whatCountsAsProved() {
        assertEquals("a bug counts only when the final version passes that check", listOf("Each person owes an equal share"), bugsFixed(job("card_two")).map { it.title })
        bugsFixed(job("card_two")).single().let { assertTrue("its two pictures differ", it.before != null && it.after != null && it.before != it.after) }
        assertEquals("a failed job fixed nothing", 0, bugsFixed(job("card_stopped")).size)
        assertEquals("only proofs of the final version count", listOf(O, A), finalProofs(job("card_two")).map { it.by })
        assertTrue(isProved(job("card_proven")))
        assertTrue("done without a proof", !isProved(job("card_proven").copy(proofs = emptyList())))
        assertTrue("a later test of the same version that failed", !isProved(job("card_again_failed")))
        val two = job("card_two")
        assertTrue("both phones passed it", isProved(two))
        assertTrue("one of two phones failed it", !isProved(two.copy(proofs = two.proofs.dropLast(1) + two.proofs.last().let { p -> p.copy(results = p.results.mapIndexed { i, r -> if (i == 0) r.copy(pass = false) else r }) })))
        assertTrue("a proof of another version", !isProved(job("card_proven").copy(version = "another")))
        val (byO, byA) = finalProofs(two)
        val failedOnce = byO.copy(results = byO.results.map { it.copy(pass = false) })
        assertTrue("a phone failed it, then a later test run passed it", isProved(two.copy(proofs = two.proofs + failedOnce + byA)))
        assertEquals("the failure it passed again is not on the card", listOf(A), finalProofs(two.copy(proofs = two.proofs + failedOnce + byA)).map { it.by })
        assertTrue("the newest test run failed", !isProved(two.copy(proofs = two.proofs + byA + failedOnce)))
    }

    @Test fun aBrokenLogIsFound() {
        assertEquals(null, brokenAt(job("log").log))
        assertEquals("a missing line", 4, brokenAt(job("log_broken").log))
        assertEquals("a changed line", 4, brokenAt(job("log").log.toMutableList().also { it[3] = it[3].copy(at = 1) }))
    }

    @Test fun tilesCloseUpAroundAWideOne() {
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4)), pack(List(5) { false }))
        assertEquals("the hole before a wide tile is filled by the next narrow one", listOf(listOf(0, 2), listOf(1), listOf(3)), pack(listOf(false, true, false, false)))
        assertEquals(listOf(listOf(0), listOf(1)), pack(listOf(true, true)))
        assertEquals(emptyList<Any>(), pack(emptyList()))
    }

    @Test fun onlyStepsThatRanAreTicked() {
        val row = job("job_fixing").checks[2]
        fun faces(result: CheckResult?, running: Boolean = false, step: Int? = null) = stepFaces(row.copy(result = result, running = running), step)
        assertEquals(listOf(Face.WAIT, Face.WAIT, Face.WAIT, Face.WAIT), faces(null))
        assertEquals("running, step not reported", listOf(Face.WAIT, Face.WAIT, Face.WAIT, Face.WAIT), faces(null, true))
        assertEquals(listOf(Face.DONE, Face.WORK, Face.WAIT, Face.WAIT), faces(null, true, 1))
        assertEquals(listOf(Face.DONE, Face.DONE, Face.PROBLEM, Face.WAIT), faces(CheckResult("c3", false, 2)))
        assertEquals("failed, step unknown", listOf(Face.WAIT, Face.WAIT, Face.WAIT, Face.WAIT), faces(CheckResult("c3", false)))
        assertEquals(listOf(Face.DONE, Face.DONE, Face.DONE, Face.DONE), faces(CheckResult("c3", true)))
    }

    @Test fun theEndOfTheSliderIsNow() {
        assertEquals(11, replayStep(11, 12)); assertEquals(null, replayStep(12, 12))
        assertEquals(94, replayStep(94, 100)); assertEquals(null, replayStep(96, 100))
    }

    @Test fun words() {
        assertEquals("numbers lose empty decimals", listOf("750", "0.5", "1500", "0"), listOf(750.0, 0.5, 1500.0, 0.0).map(::number))
        assertEquals("owes 2", plainId("owes#2"))
        assertEquals("c\nd", lastLines("a\nb\nc\nd", 2)); assertEquals("a\nb", lastLines("a\nb", 12)); assertEquals("", lastLines("", 12))
        assertEquals("only short Latin words become capitals", listOf("PROBLEM", "TESTING 2/4", "Opened in the cloud", "साबित"), listOf("Problem", "Testing 2/4", "Opened in the cloud", "साबित").map(::caps))
    }

    @Test fun everyTextColourCanBeReadOnEveryGround() {
        fun ratio(a: Color, b: Color): Float { val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending(); return (hi + 0.05f) / (lo + 0.05f) }
        val styles = with(Type) { listOf(hero, title, number, button, body, strong, small, label, code.copy(color = Ink.ink), label.copy(color = Ink.ink), body.copy(color = Ink.muted)) }
        val grounds = Face.entries.map { it.ground to it.fill } + (Ground.LIGHT to Ink.paper)
        var seen = 0
        for ((ground, fill) in grounds) for (st in styles) { seen++; ratio(st.on(ground), fill).let { assertTrue("$ground ${st.color} $it", it >= 4.5f) } }
        assertTrue("code on ink", ratio(Type.code.color, Ink.ink) >= 4.5f)
        assertEquals(66, seen)
    }
}
