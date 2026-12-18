package dev.toli.crew.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [gpuWins] decides the self-test's timing. Figures are typical-call estimates measured on the phones (docs/bench/model.md 8.2). */
class GpuMarginTest {
    @Test fun aSmallLeadKeepsTheCpu() {
        assertFalse("Galaxy A17: GPU 0.6 percent ahead in one run, half the CPU's speed on real prompts", gpuWins(cpuSeconds = 281.3, gpuSeconds = 279.5))
        assertFalse(gpuWins(cpuSeconds = 100.0, gpuSeconds = 81.0))
    }

    @Test fun aClearLeadPicksTheGpu() {
        assertTrue("OnePlus 10T", gpuWins(cpuSeconds = 158.8, gpuSeconds = 83.2))
        assertTrue("OnePlus 10T", gpuWins(cpuSeconds = 153.5, gpuSeconds = 86.2))
        assertTrue(gpuWins(cpuSeconds = 100.0, gpuSeconds = 79.0))
    }

    @Test fun aSlowerGpuNeverWins() {
        assertFalse(gpuWins(cpuSeconds = 259.3, gpuSeconds = 281.5))
    }
}
