package dev.toli.crew.ui

import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.core.job.genesis
import dev.toli.crew.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The board says why the Lead role moved when a phone was tired, in the words of strings.xml, and says nothing for any other move. */
class LeadMoveTest {
    private fun log(vararg events: JobEvent) = events.mapIndexed { i, e -> LogEntry("j1", i, 0, 100L + i, "a", genesis("j1"), e) }
    private val pinned = JobEvent.Pinned("a tip calculator", "h")

    @Test fun aHotPhoneAndALowPhoneEachHaveTheirLine() {
        val hot = JobEvent.LeadChanged("a", "b", "OnePlus 10T is hot")
        assertEquals(hot to R.string.lead_hot, tiredMove(log(pinned, hot), "b"))
        val low = JobEvent.LeadChanged("a", "b", "OnePlus 10T is low on battery")
        assertEquals(low to R.string.lead_low, tiredMove(log(pinned, low), "b"))
    }

    @Test fun onlyTheNewestMoveCounts() {
        val hot = JobEvent.LeadChanged("a", "b", "Phone a is hot")
        assertNull(tiredMove(log(pinned, hot, JobEvent.LeadChanged("b", "a", "Phone b left")), "a"))
        assertEquals(hot to R.string.lead_hot, tiredMove(log(pinned, JobEvent.LeadChanged("b", "a", "Phone b left"), hot), "b"))
    }

    @Test fun aMoveToAPhoneThatNoLongerLeadsSaysNothing() {
        assertNull(tiredMove(log(pinned, JobEvent.LeadChanged("a", "b", "Phone a is hot")), "a"))
        assertNull(tiredMove(log(pinned, JobEvent.LeadChanged("a", "b", "Phone a is hot")), null))
    }

    @Test fun otherMovesAndOldLogsSayNothing() {
        for (why in listOf("Phone b has a model", "Phone b has a cloud model", "Phone a stopped answering", "Phone a is hot or low on battery", "battery low"))
            assertNull(why, tiredMove(log(pinned, JobEvent.LeadChanged("a", "b", why)), "b"))
        assertNull(tiredMove(log(pinned), "a"))
    }
}
