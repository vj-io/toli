package dev.toli.crew.ui

import androidx.compose.ui.test.hasText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import dev.toli.crew.actions
import dev.toli.crew.runtime.Sandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a new phone shows on Home before its first job. */
class FirstHourTest : OnScreen() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** With the minimum raised, this phone's own WebView is too old: Home says so with the version found and the minimum, in both languages. */
    @Test fun homeNamesAWebViewThatIsTooOld() {
        val found = WebViewCompat.getCurrentWebViewPackage(context)?.versionName
        val was = Sandbox.minimum
        val why = try { Sandbox.minimum = 10_000; Sandbox.problem(context)!! } finally { Sandbox.minimum = was }
        assertEquals("Android System WebView on this phone is version $found, and Toli needs 10000 or newer. Update it in the Play Store.", why)
        for (lang in listOf("en", "hi")) {
            open("home_new", lang)
            assertEquals("$lang: no line while the WebView is fine", 0, shown(hasText("Android System WebView", substring = true)))
            draw { ToliApp(CrewUiState(webView = why), actions(), stage = {}) }
            var want = ""
            here { want = resources.said(why) }
            assertTrue(want, lang == "en" || want.any { it in 'ऀ'..'ॿ' } && "10000" in want && "$found" in want)
            assertEquals(lang, 1, shown(want))
        }
    }
}
