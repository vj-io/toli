package dev.toli.crew.ui

import androidx.compose.ui.test.hasText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import dev.toli.crew.R
import dev.toli.crew.actions
import dev.toli.crew.link.Hint
import dev.toli.crew.link.oemHints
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

    /** On a vivo or iQOO phone Home names the battery switches to turn on, and every hint opens a page that this phone has. */
    @Test fun homeOffersTheBatterySwitchesOfTheMaker() {
        context.getSharedPreferences("toli_brain", 0).edit().remove("hints_done").commit() // rows tapped on this phone before
        val vivo = oemHints(context, "vivo")
        assertTrue(vivo.map { it.key }.toString(), "hint_vivo" in vivo.map { it.key })
        assertTrue(vivo.all { it.intent.resolveActivity(context.packageManager) != null })
        assertTrue("no maker, no maker's page", oemHints(context, null).none { it.key in setOf("hint_vivo", "hint_start", "hint_sleep") })
        for (lang in listOf("en", "hi")) {
            open("home_new", lang)
            assertEquals("$lang: no hints unless given", 0, shown(s(R.string.hints_title)))
            var hints = emptyList<Hint>()
            here { hints = oemHints(this, "vivo") }
            draw { ToliApp(CrewUiState(), actions(), stage = {}, hints = hints) }
            assertEquals(lang, 1, shown(s(R.string.hints_title)))
            assertEquals(lang, 1, shown(s(R.string.hint_vivo)))
        }
    }
}
