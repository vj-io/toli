package dev.toli.crew.ui

import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Step
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinalProofsTest {
    private fun proof(by: String, pass: Boolean = true) = Proof("v1", by, "X", listOf(CheckResult("c1", pass)), Metrics(1), emptyList())
    private fun job(proofs: List<Proof>, freshFrom: Int = 0) = JobUi("j", "r", "h", "t", Phase.DONE, proofs = proofs, version = "v1", freshFrom = freshFrom)

    @Test fun `a proof from before the checks changed does not count`() {
        val old = proof("a"); val now = proof("b")
        assertEquals("no change of checks: both count", listOf("a", "b"), finalProofs(job(listOf(old, now))).map { it.by })
        assertEquals(listOf("b"), finalProofs(job(listOf(old, now), freshFrom = 1)).map { it.by })
        assertTrue(finalProofs(job(listOf(old), freshFrom = 1)).isEmpty())
        assertFalse("the card is not proved by tests of the old checks", isProved(job(listOf(old), freshFrom = 1)))
    }

    @Test fun `a check the Lead's model put right is no bug fixed`() {
        val before = Proof("v0", "a", "X", listOf(CheckResult("c1", false, 0, "100", "0"), CheckResult("c2", false, 0, "5", "7")), Metrics(1), emptyList())
        val after = Proof("v1", "a", "X", listOf(CheckResult("c1", true), CheckResult("c2", true)), Metrics(1), emptyList())
        val c1 = Check("c1", "one", steps = listOf(Step.ExpectVisible("a")))
        val reviewed = LogEntry("j", 0, 0, 0, "a", "", JobEvent.CheckReviewed(c1, c1.copy(steps = listOf(Step.Tap("b"), Step.ExpectVisible("a"))), true, "it never tapped b", "a", "m"))
        val job = JobUi("j", "r", "h", "t", Phase.DONE, proofs = listOf(before, after), version = "v1", log = listOf(reviewed))
        assertEquals(listOf("c2"), bugsFixed(job).map { it.check })
        assertEquals(listOf("c1"), checksRepaired(job).map { it.old.id })
        assertEquals(listOf("c1", "c2"), bugsFixed(job.copy(log = emptyList())).map { it.check })
    }
}
