package dev.toli.crew.ui

import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.crew.A
import dev.toli.crew.O
import dev.toli.crew.R
import dev.toli.crew.Samples
import dev.toli.crew.actions
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** What a judge sees on the board during a job: the phone meter, and why the Lead role moved. */
@RunWith(Parameterized::class)
class MeterScreenTest(private val lang: String) : OnScreen() {
    private val writing = Samples.all.getValue("job_writing").state

    @Test fun theBoardShowsTheMeterAndALongPressReachesTheDebugSwitch() {
        open("list", lang)
        var pressed = 0
        draw { ToliApp(writing, actions(), {}, meter = { PhoneMeter(MeterUi(81, true, 2, 34.5f, 412, Runs.GPU, 12.34), it) { pressed++ } }) }
        val line = listOf(s(R.string.battery_charging, 81), s(R.string.heat_with_temp, s(R.string.heat_warm), 34), s(R.string.meter_memory, 412L), s(R.string.meter_gpu), s(R.string.meter_speed, "12.3")).joinToString(" · ")
        assertEquals(1, shown(line))
        find(named(line)).performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals(1, pressed)
    }

    @Test fun nothingMeasuredLeavesNoMeter() {
        open("list", lang)
        draw { ToliApp(writing, actions(), {}, meter = { PhoneMeter(MeterUi(), it) }) }
        assertEquals(0, shown(s(R.string.meter_gpu)))
    }

    @Test fun theBoardSaysWhyTheLeadMoved() {
        open("list", lang)
        val moved = LogEntry("j1", 99, 2, 1L, O, "", JobEvent.LeadChanged(O, A, "OnePlus 10T is hot"))
        draw { ToliApp(writing.copy(job = writing.job!!.copy(log = writing.job!!.log + moved)), actions(), {}) }
        assertEquals(1, shown(s(R.string.lead_hot, "OnePlus 10T", "Galaxy A17")))
    }

    companion object { @JvmStatic @Parameterized.Parameters(name = "{0}") fun all() = listOf("en", "hi") }
}
