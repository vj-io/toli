package dev.toli.crew.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which engines get speculative decoding: [useSpec] gates every engine and conversation config in [LocalModel]. */
class SpecDecisionTest {
    @Test fun theGpuNumericsCheckRunsWithTheModeOffOnBothBackends() {
        for (gpu in listOf(false, true)) for (onGpuToo in listOf(false, true))
            assertFalse("gpu=$gpu onGpuToo=$onGpuToo", useSpec(gpu, onGpuToo, numerics = true))
    }

    @Test fun theGpuGetsTheModeOnlyWhenTheDecisionSaysSo() {
        assertFalse(useSpec(gpu = true, onGpuToo = false))
        assertTrue(useSpec(gpu = true, onGpuToo = true))
    }

    @Test fun theCpuAlwaysGetsTheMode() {
        assertTrue(useSpec(gpu = false, onGpuToo = false))
        assertTrue(useSpec(gpu = false, onGpuToo = true))
    }
}
