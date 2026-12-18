package dev.toli.crew.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A verdict from an older self-test is not read, so the app tests once more and then keeps the new verdict. */
class VerdictVersionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aVerdictTheOldSelfTestWroteIsIgnored() {
        val dir = tmp.newFolder("speed")
        java.io.File(dir, "gemma-4-E2B-2").writeText("gpu") // the name v0.2.0 wrote, timed with the old rule
        assertNull("old verdict must not count: null makes Brains run the self-test", readVerdict(dir, "gemma-4-E2B", 2))
    }

    @Test fun theNewVerdictIsReadBackSoTheTestRunsOnlyOnce() {
        val dir = tmp.newFolder("speed")
        java.io.File(dir, verdictName("gemma-4-E2B", 2)).writeText("cpu")
        assertEquals(false, readVerdict(dir, "gemma-4-E2B", 2))
        assertEquals(false, readVerdict(dir, "gemma-4-E2B", 2))
    }

    @Test fun aNewAppVersionStillTestsAgain() {
        val dir = tmp.newFolder("speed")
        java.io.File(dir, verdictName("gemma-4-E2B", 2)).writeText("gpu")
        assertNull(readVerdict(dir, "gemma-4-E2B", 3))
    }
}
