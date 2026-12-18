package dev.toli.crew.ui

import dev.toli.core.crew.NodeStatus
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelRequest
import dev.toli.crew.model.LocalStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Test

/** The meter shows what was measured and nothing it would have to guess. */
class MeterTest {
    private fun model(local: Boolean) = object : ModelClient {
        override val name = "m"
        override val local = local
        override fun stream(req: ModelRequest): Flow<ModelDelta> = emptyFlow()
    }
    private val status = NodeStatus("a", "Phone a", "X", 8_000, 4_000, 81, true, 2, 0.5f)

    @Test fun aModelOnThePhoneShowsWhereItRunsAndHowFast() {
        val m = meterOf(status, 34.5f, 412 * 1024L, model(local = true), LocalStats(loaded = true, backend = "gpu", decodeTps = 12.34))
        assertEquals(MeterUi(81, true, 2, 34.5f, 412, Runs.GPU, 12.34), m)
    }

    @Test fun aCloudModelHasNoSpeedOnThePhone() {
        assertEquals(MeterUi(81, true, 2, null, 412, Runs.CLOUD, null), meterOf(status, null, 412 * 1024L, model(local = false), null))
    }

    @Test fun aModelThatIsNotLoadedSaysNothingAboutCpuOrGpu() {
        // LocalStats says "cpu" before anything was loaded: that is a default, not a measurement.
        val m = meterOf(status, null, null, model(local = true), LocalStats(loaded = false, decodeTps = 9.0))
        assertEquals(MeterUi(81, true, 2), m)
    }

    @Test fun noBatteryReadingShowsNoBattery() {
        assertEquals(MeterUi(null, false, 2, null, 412, Runs.CLOUD, null), meterOf(status.copy(batteryPct = -1, charging = false), null, 412 * 1024L, model(local = false), null))
    }

    @Test fun nothingMeasuredShowsNothing() {
        assertEquals(MeterUi(), meterOf(null, null, 0, null, null))
    }
}
