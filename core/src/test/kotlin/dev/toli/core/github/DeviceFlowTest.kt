package dev.toli.core.github

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.test.runTest

class DeviceFlowTest {
    private val code = DeviceCode("dc", "WDJB-MJHT", "https://github.com/login/device", interval = 5, expiresIn = 900)

    /** Answers in order, then Pending for ever; remembers every wait in milliseconds. */
    private class Script(vararg answers: Poll) {
        private val left = answers.toMutableList()
        val waits = mutableListOf<Long>()
        var polls = 0
        suspend fun poll(): Poll { polls++; return left.removeFirstOrNull() ?: Poll.Pending }
        suspend fun delay(ms: Long) { waits += ms }
    }

    @Test fun `it waits the interval before each question and stops on the token`() = runTest {
        val s = Script(Poll.Pending, Poll.Pending, Poll.Token("t0k"))
        assertEquals(Poll.Token("t0k"), awaitToken(code, s::poll, s::delay))
        assertEquals(listOf(5_000L, 5_000L, 5_000L), s.waits)
        assertEquals(3, s.polls)
    }

    @Test fun `slow down adds five seconds and keeps them`() = runTest {
        val s = Script(Poll.SlowDown, Poll.Pending, Poll.SlowDown, Poll.Token("x"))
        awaitToken(code, s::poll, s::delay)
        assertEquals(listOf(5_000L, 10_000L, 10_000L, 15_000L), s.waits)
    }

    @Test fun `it stops on expired`() = runTest {
        val s = Script(Poll.Pending, Poll.Expired, Poll.Token("never"))
        assertEquals(Poll.Expired, awaitToken(code, s::poll, s::delay))
        assertEquals(2, s.polls)
    }

    @Test fun `it stops on denied`() = runTest {
        val s = Script(Poll.Denied, Poll.Token("never"))
        assertEquals(Poll.Denied, awaitToken(code, s::poll, s::delay))
        assertEquals(1, s.polls)
    }

    @Test fun `it gives up when the code runs out, without asking after the end`() = runTest {
        val s = Script() // Pending for ever
        assertEquals(Poll.Expired, awaitToken(code.copy(interval = 5, expiresIn = 22), s::poll, s::delay))
        assertEquals(listOf(5_000L, 5_000L, 5_000L, 5_000L), s.waits)
        assertEquals(4, s.polls)
    }

    @Test fun `slow down also counts against the time that is left`() = runTest {
        val s = Script(Poll.SlowDown) // waits 5, then 10, 10 ... of 27 s: 5 + 10 + 10 = 25, a fourth wait of 10 would end at 35
        assertEquals(Poll.Expired, awaitToken(code.copy(interval = 5, expiresIn = 27), s::poll, s::delay))
        assertEquals(listOf(5_000L, 10_000L, 10_000L), s.waits)
    }

    @Test fun `an interval of zero or less is five seconds`() = runTest {
        for (bad in listOf(0, -3)) {
            val s = Script(Poll.Token("x"))
            awaitToken(code.copy(interval = bad), s::poll, s::delay)
            assertEquals(listOf(5_000L), s.waits)
        }
    }

    @Test fun `the device code never shows in toString`() {
        assertFalse("dc-SECRET" in code.copy(deviceCode = "dc-SECRET").toString())
    }

    @Test fun `a token never shows in toString`() {
        val shown = Poll.Token("ghp_SECRET123").toString() + listOf(Poll.Token("ghp_SECRET123")) + mapOf(1 to Poll.Token("ghp_SECRET123"))
        assertFalse("SECRET" in shown, shown)
    }
}
