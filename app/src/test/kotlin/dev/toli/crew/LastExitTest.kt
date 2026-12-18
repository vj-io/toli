package dev.toli.crew

import android.app.ApplicationExitInfo.REASON_CRASH
import android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
import android.app.ApplicationExitInfo.REASON_LOW_MEMORY
import android.app.ApplicationExitInfo.REASON_OTHER
import android.app.ApplicationExitInfo.REASON_USER_REQUESTED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When Android ended Toli during a job, the next start says why, once. */
class LastExitTest {
    private val main = "dev.toli.crew"
    private fun words(reason: Int, description: String? = null, working: Boolean = true, seen: Long = 0) =
        exitWords(listOf(Exit(main, 100, reason, description)), main, seen, working)

    @Test fun anEndDuringAJobIsToldWithItsCause() {
        assertEquals(R.string.exit_memory, words(REASON_LOW_MEMORY))
        assertEquals(R.string.exit_limit, words(REASON_OTHER, "MemoryLimiter:AnonSwap"))
        assertEquals(R.string.exit_crash, words(REASON_CRASH, "java.lang.IllegalStateException"))
        assertEquals(R.string.exit_crash, words(REASON_CRASH_NATIVE))
        assertNull("swiped away", words(REASON_USER_REQUESTED))
        assertNull(words(REASON_OTHER, "kill background"))
    }

    @Test fun nothingIsToldForAnIdleAppOrTwice() {
        assertNull("Android ends idle apps in the background all the time", words(REASON_LOW_MEMORY, working = false))
        assertNull(words(REASON_CRASH, working = false))
        assertNull("this end was told at an earlier start", words(REASON_LOW_MEMORY, seen = 100))
        assertEquals(R.string.exit_memory, words(REASON_LOW_MEMORY, seen = 99))
    }

    @Test fun onlyTheAppItselfCounts() {
        // The speed test runs in its own process because a crash there is expected; the app's own last end is what is told.
        val exits = listOf(Exit("$main:speedtest", 300, REASON_CRASH_NATIVE, null), Exit(main, 200, REASON_LOW_MEMORY, null), Exit(main, 100, REASON_CRASH, null))
        assertEquals(R.string.exit_memory, exitWords(exits, main, 0, true))
        assertNull(exitWords(listOf(Exit("$main:speedtest", 300, REASON_CRASH_NATIVE, null)), main, 0, true))
    }
}
