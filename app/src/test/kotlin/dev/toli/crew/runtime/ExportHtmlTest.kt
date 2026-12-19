package dev.toli.crew.runtime

import dev.toli.core.job.AppBundle
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportHtmlTest {
    /** Outside Toli there is no bridge. An exported app that calls it without the guard still runs, and hears false. */
    @Test fun anAppThatForgotTheGuardStillRunsOutsideToli() {
        val html = exportHtml(AppBundle(mapOf("index.html" to "<!DOCTYPE html><html><head><script src=\"app.js\"></script></head><body></body></html>", "app.js" to "toli.vibrate(100)")))
        val stub = html.indexOf("if (!window.toli) window.toli = ")
        assertTrue(html, stub >= 0)
        assertTrue("before the app's own scripts", stub < html.indexOf("<script src="))
        for (call in listOf("vibrate", "remind", "cancelReminder", "share")) assertTrue(call, "$call: () => Promise.resolve(false)" in html)
    }
}
