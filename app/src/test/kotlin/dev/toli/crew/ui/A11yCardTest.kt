package dev.toli.crew.ui

import dev.toli.core.job.CheckResult
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import dev.toli.core.prove.A11y
import dev.toli.core.prove.A11yProblem
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A11yCardTest {
    private val bad = A11y(1, listOf(A11yProblem("save-btn", "size", 24.0, 44.0)))
    private val clean = A11y(2)
    private fun proof(version: String, by: String, a11y: A11y?) = Proof(version, by, "X", listOf(CheckResult("c1", true)), Metrics(1), emptyList(), a11y = a11y)
    private fun job(vararg p: Proof) = JobUi("j", "r", "h", "t", Phase.DONE, proofs = p.toList(), version = "v2")

    @Test fun `the card shows the newest measurement of the version on it`() {
        assertEquals(bad, a11yOf(job(proof("v2", "a", bad))))
        assertEquals("a newer test run measured it again", clean, a11yOf(job(proof("v2", "a", bad), proof("v2", "a", clean))))
        assertEquals("a phone that did not measure does not hide the one that did", bad, a11yOf(job(proof("v2", "a", bad), proof("v2", "b", null))))
        assertNull("an older version's measurement is not this app's", a11yOf(job(proof("v1", "a", bad), proof("v2", "a", null))))
        assertNull(a11yOf(job()))
    }

    private fun strings(dir: String) = File("src/main/res/$dir/strings.xml").readText().let { x ->
        Regex("<(?:string|plurals) name=\"(a11y_[a-z_]+)\">(.*?)</(?:string|plurals)>", RegexOption.DOT_MATCHES_ALL).findAll(x).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun `every accessibility line has Hindi under the same key`() {
        val en = strings("values"); val hi = strings("values-hi")
        assertTrue(en.keys.toString(), en.size >= 8)
        assertEquals(en.keys, hi.keys)
        for ((k, v) in hi) assertTrue("$k has no Devanagari", v.any { it in 'ऀ'..'ॿ' })
    }
}
