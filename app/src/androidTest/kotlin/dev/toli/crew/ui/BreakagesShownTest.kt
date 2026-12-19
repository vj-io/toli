package dev.toli.crew.ui

import dev.toli.crew.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** The card says how many deliberate breakages the checks caught, names each one they missed, and says what was not tried. */
class BreakagesShownTest : OnScreen() {
    private val kinds = listOf(R.string.strength_save, R.string.strength_filter, R.string.strength_math, R.string.strength_compare, R.string.strength_number, R.string.strength_click)

    @Test fun everyMissedKindIsNamedInPlainWords() {
        for (lang in listOf("en", "hi")) {
            open("card_breakages", lang)
            assertEquals(lang, 1, shown(count(R.plurals.strength_caught, 6, 0, 6)))
            assertEquals(lang, 1, shown(s(R.string.strength_about)))
            kinds.forEach { assertEquals("$lang $it", 1, shown(s(R.string.strength_missed, s(it)))) }
        }
    }

    @Test fun whatWasNotTriedIsSaid() {
        open("card_breakages_skipped")
        assertEquals(1, shown(count(R.plurals.strength_caught, 1, 1, 1)))
        assertEquals(1, shown(count(R.plurals.strength_skipped, 5, 5)))
        open("card_proven")
        assertEquals("no strength on the proof: no tile", 0, shown(s(R.string.strength_about)))
    }
}
