package dev.toli.crew.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The functions [LocalModel]'s engine and conversation configs call for speculative decoding (see [SpecChoice]). */
class SpecChoiceTest {
    private fun choice(onGpu: Boolean) = SpecChoice().apply { this.onGpu = onGpu }

    @Test fun theShippedDecisionKeepsTheModeOffOnTheGpu() {
        assertFalse("docs/bench/model.md 8.4", SPEC_ON_GPU)
        assertFalse(SpecChoice().onGpu)
        assertFalse(SpecChoice().forAnswers(gpu = true))
    }

    /** The self-test times the GPU with [SPEC_ON_GPU], so a stored verdict is only valid for the value it was timed with. */
    @Test fun flippingTheDecisionNeedsANewSelfTestVersion() {
        assertEquals("SPEC_ON_GPU changed: raise SELFTEST_VERSION so stored verdicts are tested again, then record the new pair here",
            false to 2, SPEC_ON_GPU to SELFTEST_VERSION)
    }

    @Test fun theCopyCheckNeverGetsTheMode() {
        for (onGpu in listOf(false, true)) for (gpu in listOf(false, true))
            assertFalse("onGpu=$onGpu gpu=$gpu", choice(onGpu).forCopyCheck(gpu))
    }

    /** readImage loads an engine with the vision part on the CPU for one answer: no drafter on either backend. */
    @Test fun aPhotoIsReadWithoutTheMode() {
        for (onGpu in listOf(false, true)) for (gpu in listOf(false, true))
            assertFalse("onGpu=$onGpu gpu=$gpu", choice(onGpu).forVision(gpu))
    }

    @Test fun answersGetTheModeOnTheCpuAndOnTheGpuOnlyWhenChosen() {
        assertTrue(choice(onGpu = false).forAnswers(gpu = false))
        assertFalse(choice(onGpu = false).forAnswers(gpu = true))
        assertTrue(choice(onGpu = true).forAnswers(gpu = true))
        assertTrue(choice(onGpu = true).forAnswers(gpu = false))
    }
}
