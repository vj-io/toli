package dev.toli.crew.ui

import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.core.model.USD_TO_INR
import dev.toli.crew.R
import dev.toli.crew.model.BrainStore
import dev.toli.crew.model.spendFile
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the cloud cost, on the card of a finished app and in the model sheet. */
class CostShownTest : OnScreen() {
    @Test fun aFinishedAppSaysWhatItCostOnThisPhone() {
        open("card_cost")
        assertEquals("0.05 dollars", 1, shown(s(R.string.app_cost, "4.61")))
        open("card_tokens")
        assertEquals("a call had no cost: tokens, not rupees", 1, shown(s(R.string.app_tokens, "47000")))
        assertEquals(0, shown(s(R.string.app_cost, "0")))
    }

    @Test fun theModelSheetSaysWhatWasSpentOfTheLimit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = spendFile(context)
        val was = file.takeIf { it.exists() }?.readText()
        val cap = BrainStore(context).spendCapUsd
        try {
            file.writeText("""{"usd":1.25,"unknownTokens":0}""")
            open("model_ready")
            assertEquals(1, shown(s(R.string.spent_so_far, "1.25", number(cap), rupees(1.25 * USD_TO_INR))))
            assertEquals(0, shown(s(R.string.spent_guessed)))
            file.writeText("""{"usd":2.0,"unknownTokens":5000}""")
            open("model_ready")
            assertEquals(1, shown(s(R.string.spent_so_far, "2", number(cap), rupees(2.0 * USD_TO_INR))))
            assertEquals(1, shown(s(R.string.spent_guessed)))
            file.writeText("""{"usd":0.5,"unknownTokens":0,"listed":true}""") // priced from the service's list, not reported
            open("model_ready")
            assertEquals(1, shown(s(R.string.spent_guessed)))
        } finally {
            if (was == null) file.delete() else file.writeText(was)
        }
    }
}
