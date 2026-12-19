package dev.toli.crew.ui

import dev.toli.crew.R
import dev.toli.core.ToliJson
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone-load summary shows what was sampled and hides every line that was not. */
class LoadTest {
    private val cool = Reading(thermal = 0, tempC = 31.5f, pct = 80)
    private val warm = Reading(thermal = 2, tempC = 38f, pct = 77)
    private fun labels(l: List<LoadLine>) = l.map { it.label }

    @Test fun aFullRunOnTheGpuShowsEveryLine() {
        val t = LoadTrack().sample(cool, 400 * 1024, Runs.GPU, null).sample(warm, 512 * 1024, Runs.GPU, 11.5)
        val lines = loadLines(t, 90_000, emptyList())
        assertEquals(listOf(R.string.load_model, R.string.load_time, R.string.load_heat_start, R.string.load_heat_end, R.string.load_battery, R.string.load_memory, R.string.load_speed), labels(lines))
        assertEquals(listOf<Val>(Val.Say(R.string.load_on_gpu)), lines[0].values)
        assertEquals(Val.Say(R.string.load_battery_used, listOf(3)), lines[4].values[0])
        assertEquals(Val.Say(R.string.in_mb, listOf("512")), lines[5].values[0])
        assertEquals(Val.Say(R.string.load_tps, listOf("11.5")), lines[6].values[0])
    }

    @Test fun heatWordsAreThoseOfTheMeter() {
        val line = loadLines(LoadTrack().sample(warm, null, null, null), null, emptyList()).single()
        val v = line.values.single() as Val.Say
        assertEquals(R.string.heat_with_temp, v.res)
        assertEquals(heatWord(2), (v.args[0] as Word).res)
        assertEquals(38, v.args[1])
    }

    @Test fun chargingSaysChargingAndNoPercent() {
        val t = LoadTrack().sample(cool.copy(charging = true), null, null, null).sample(warm, null, null, null)
        assertEquals(listOf(Val.Say(R.string.load_charging)), loadLines(t, null, emptyList()).first { it.label == R.string.load_battery }.values)
    }

    @Test fun oneSampleHasNoEndHeatNorBatteryUse() {
        assertEquals(listOf(R.string.load_heat_start), labels(loadLines(LoadTrack().sample(cool, null, null, null), null, emptyList())))
    }

    @Test fun aRisingBatteryAndMissingValuesHideTheirLines() {
        val t = LoadTrack().sample(Reading(pct = 50), null, null, null).sample(Reading(pct = 52), 0, null, null)
        assertEquals(emptyList<LoadLine>(), loadLines(t, null, emptyList()))
        assertEquals(emptyList<LoadLine>(), loadLines(null, null, emptyList()))
        assertEquals(emptyList<LoadLine>(), loadLines(null, 0, emptyList()))
    }

    @Test fun anotherCrewPhoneIsNamedOnlyWhenThisPhonesModelDidNotRun() {
        assertEquals(listOf<Val>(Val.Say(R.string.load_on_crew, listOf("Redmi"))), loadLines(null, null, listOf("Redmi")).single().values)
        val t = LoadTrack().sample(cool, null, Runs.CLOUD, null)
        assertEquals(listOf<Val>(Val.Say(R.string.load_on_cloud)), loadLines(t, null, listOf("Redmi")).first().values)
    }

    @Test fun twoPlacesAreBothListed() {
        val t = LoadTrack().sample(cool, null, Runs.CPU, null).sample(cool, null, Runs.CLOUD, null)
        assertEquals(listOf<Val>(Val.Say(R.string.load_on_cpu), Val.Say(R.string.load_on_cloud)), loadLines(t, null, emptyList()).first().values)
    }

    @Test fun theKeptTrackReadsBackAndEveryLoadStringHasHindi() {
        val t = LoadTrack().sample(cool, 1024, Runs.CPU, 3.0)
        assertEquals(t, ToliJson.decodeFromString(LoadTrack.serializer(), ToliJson.encodeToString(LoadTrack.serializer(), t)))
        fun names(dir: String) = Regex("<string name=\"(load_[a-z_]+)\">").findAll(File("src/main/res/$dir/strings.xml").readText()).map { it.groupValues[1] }.toList().sorted()
        assertTrue(names("values").size >= 15)
        assertEquals(names("values"), names("values-hi"))
    }
}
