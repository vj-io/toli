package dev.toli.crew

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @Test fun statusMatchesWhatTheKernelReports() {
        val s = Device(InstrumentationRegistry.getInstrumentation().targetContext).status("n", null, false, true)
        Log.i("ToliTest", s.toString())
        val totalMb = File("/proc/meminfo").readLines().first { it.startsWith("MemTotal") }.filter(Char::isDigit).toInt() / 1024
        assertEquals(totalMb, s.ramMb)
        assertTrue("free ${s.freeMb}", s.freeMb in 1 until s.ramMb)
        assertTrue("battery ${s.batteryPct}", s.batteryPct in 1..100)
        assertTrue("thermal ${s.thermal}", s.thermal in 0..6)
        assertTrue(s.name.isNotBlank() && s.heightPx > s.widthPx)
    }
}
