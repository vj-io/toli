package dev.toli.crew.runtime

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.crew.link.LinkService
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

    @Test fun aJobAloneHoldsTheServiceUntilItEnds(): Unit = launchRun("alone", "Alone", page("<p>x</p>")).use {
        LinkService.show(context, "", true)
        until("in the foreground") { foreground() == true }
        LinkService.stop(context)
        until("gone") { foreground() == null }
        // A job that ends at once: the service is stopped right after it was asked to start.
        repeat(5) { LinkService.show(context, "", true); LinkService.stop(context) }
        SystemClock.sleep(3_000) // a crash for a service that never reached the foreground comes within this time
        until("gone after the quick ones") { foreground() == null }
    }
}
