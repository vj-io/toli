package dev.toli.crew.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which backend a request gets: jobs follow [JOBS_ON_GPU], reading photos follows the self-test verdict, a forced backend wins. */
class GpuForTest {
    @Test fun theShippedDefaultKeepsJobsOffTheGpu() = assertFalse("docs/bench/model.md 8 and 9", JOBS_ON_GPU)

    @Test fun verdictGpuNoForce_jobsOnCpu_readingOnGpu() {
        assertFalse(gpuFor(null, true, forJobs = true))
        assertTrue(gpuFor(null, true, forJobs = false))
    }

    @Test fun forceGpuWinsForJobs() = assertTrue(gpuFor(true, true, forJobs = true) && gpuFor(true, false, forJobs = true))

    @Test fun forceCpuWinsEvenWithVerdictGpu() {
        assertFalse(gpuFor(false, true, forJobs = true))
        assertFalse(gpuFor(false, true, forJobs = false))
        assertFalse(gpuFor(false, true, forJobs = true, jobsOnGpu = true))
    }

    @Test fun jobsFollowTheVerdictOnlyWhenTheConstantIsFlipped() {
        assertTrue(gpuFor(null, true, forJobs = true, jobsOnGpu = true))
        assertFalse(gpuFor(null, false, forJobs = true, jobsOnGpu = true))
        assertFalse(gpuFor(null, null, forJobs = true, jobsOnGpu = true))
        assertEquals(false, gpuFor(null, null, forJobs = false))
    }

    /** Text pin, like SpecWiringTest: LiteRT classes cannot load in a JVM test, so swapping the two call sites is only seen in the source. */
    @Test fun answersCallGpuForWithForJobsAndReadingWithout() {
        val lines = java.io.File("src/main/kotlin/dev/toli/crew/model/LocalModel.kt").readLines().map { it.trim() }
            .filterNot { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }.filter { "gpuFor(" in it && "fun gpuFor" !in it }
        assertEquals(listOf(
            "val eng = load(useGpu = gpuFor(forceGpu, gpuVerdict, forJobs = true))",
            "val gpu = gpuFor(forceGpu, gpuVerdict, forJobs = false)",
        ), lines)
    }
}
