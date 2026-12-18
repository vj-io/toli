package dev.toli.crew.ui

import dev.toli.core.agent.CheckEdit
import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import dev.toli.core.job.checksJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecksEditTest {
    private val ui = listOf(UiId("add", "button", "adds"), UiId("total", "text", "the sum"))
    private val checks = listOf(Check("c1", "Adds up", "totals matter", listOf(Step.Tap("add"), Step.ExpectText("total", "1"))))

    @Test fun savingWhatTheScreenOfferedGivesTheSameChecks() {
        val got = editChecks(checksJson(ui, checks)) as CheckEdit.Ok
        assertEquals(ui, got.ui)
        assertEquals(listOf("Adds up"), got.checks.map { it.title })
        assertEquals(checks.single().steps, got.checks.single().steps)
    }

    @Test fun aTextOverTheCapIsRefusedWithAReasonBeforeAnyReading() {
        val big = checksJson(ui, checks) + " ".repeat(MAX_CHECKS_TEXT)
        val got = editChecks(big) as CheckEdit.Refused
        assertEquals(1, got.reasons.size)
        assertTrue(got.reasons.single(), got.reasons.single().contains("128,000"))
    }

    @Test fun aTextAtTheCapIsStillRead() {
        val ok = checksJson(ui, checks)
        assertTrue(editChecks(ok + " ".repeat(MAX_CHECKS_TEXT - ok.length)) is CheckEdit.Ok)
    }

    @Test fun everyReasonOfARefusalIsKept() {
        val got = editChecks("""{"ui":[{"id":"add","kind":"button","purpose":""}],"checks":[{"title":"A","steps":[{"t":"tap","target":"gone"}]},{"title":"B","steps":[{"t":"tap","target":"nope"}]}]}""") as CheckEdit.Refused
        assertTrue(got.reasons.toString(), got.reasons.any { "gone" in it } && got.reasons.any { "nope" in it })
    }

    @Test fun textThatIsNotJsonIsRefused() {
        assertTrue(editChecks("not json") is CheckEdit.Refused)
    }

    @Test fun addingACheckAsksInPlainWords() {
        assertEquals("Check that the total shows two decimals", addCheckRequest("  the total shows two decimals \n"))
        assertNull(addCheckRequest("   \n"))
    }

    @Test fun rulesAreTrimmedAndCutTo400() {
        assertEquals("All labels in Hindi", cleanRules("  All labels in Hindi\n"))
        assertEquals(400, cleanRules("x".repeat(500)).length)
        assertEquals("a".repeat(400), cleanRules("   " + "a".repeat(450))) // the spaces do not use up the room
        assertEquals("", cleanRules("  \n "))
    }
}
