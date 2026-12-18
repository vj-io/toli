package dev.toli.crew.ui

import dev.toli.core.job.CheckResult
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
}
