package dev.toli.crew.runtime

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.crew.ServiceRule
import dev.toli.crew.Toli
import dev.toli.crew.link.LinkService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A job on a phone without a crew keeps Toli in the foreground through LinkService, and gives it up when it ends. */
@RunWith(AndroidJUnit4::class)
class AloneServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Suppress("DEPRECATION") // still returns the caller's own services
    private fun foreground(): Boolean? = context.getSystemService(ActivityManager::class.java).getRunningServices(50)
        .firstOrNull { it.service.className == LinkService::class.java.name }?.foreground

    private fun until(what: String, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000
        while (!ok()) { assertTrue("Timed out: $what", SystemClock.elapsedRealtime() < end); SystemClock.sleep(50) }
    }

    /** The controller ends a job alone with show("", false). A crash for a start that never reached the foreground comes within the pause. */
    @Test fun aJobAloneHoldsTheServiceUntilItEnds(): Unit = launchRun("alone", "Alone", page("<p>x</p>")).use {
        LinkService.show(context, "", true)
        until("in the foreground") { foreground() == true }
        LinkService.show(context, "", false)
        until("gone") { foreground() == null }
        repeat(5) { LinkService.show(context, "", true); LinkService.show(context, "", false) } // a job that ends at once
        SystemClock.sleep(3_000)
        until("gone after the quick ones") { foreground() == null }
    }

    @Test fun leavingRightAfterACrewFormedIsNoCrash(): Unit = launchRun("leave", "Leave", page("<p>x</p>")).use {
        val controller = (context.applicationContext as Toli).controller
        repeat(3) { LinkService.show(context, "Phone B", false); controller.leaveCrew() }
        SystemClock.sleep(3_000)
        until("gone") { foreground() == null }
    }

    /** The notification ends when the others leave and no job runs, but the first empty value leaves alone a service that Android restarted for a crew. */
    @Test fun theNoticeEndsOnlyAfterItWasShown() {
        val rule = ServiceRule()
        val steps = listOf("" to false, "Phone B" to false, "" to false, "" to false, "" to true, "" to false, "Phone B" to true, "" to true, "" to false)
        assertEquals(listOf(null, true, false, null, true, false, true, true, false), steps.map { (names, working) -> rule.next(names, working) })
    }
}
