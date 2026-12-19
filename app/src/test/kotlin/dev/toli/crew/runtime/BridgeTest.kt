package dev.toli.crew.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeTest {
    private val day = 24 * 3600 * 1000L
    private var clock = 1_000_000L
    private var grant = Grant()
    private val done = mutableListOf<Ask>()
    private val questions = mutableListOf<(Boolean?) -> Unit>()
    private val bridge = Bridge({ grant }, { grant = it }, { questions += it; true }, { done += it; true }) { clock }

    private fun call(ask: Ask?, on: Bridge = bridge): Boolean? { var got: Boolean? = null; on.call(ask) { got = it }; return got }
    private fun remind(id: String, at: Long) = Ask.Remind(id, at, "Fee due", "Pay the tutor")
    private fun times() = grant.reminders.mapValues { it.value.at }

    @Test fun readsTheThreeCallsAndCutsTheirText() {
        assertEquals("7" to Ask.Remind("fee", 5_000, "t".repeat(60), "x".repeat(200)), Bridge.read("""{"n":"7","op":"remind","args":["fee",5000.6,"${"t".repeat(99)}","${"x".repeat(999)}"]}"""))
        assertEquals("4" to Ask.Remind("fee", 5_000, "", ""), Bridge.read("""{"n":"4","op":"remind","args":["fee",5000]}"""))
        assertEquals("1" to Ask.Vibrate(500), Bridge.read("""{"n":"1","op":"vibrate","args":[9000]}"""))
        assertEquals("2" to Ask.Vibrate(120), Bridge.read("""{"n":"2","op":"vibrate","args":[120]}"""))
        assertEquals("3" to Ask.Cancel("fee"), Bridge.read("""{"n":"3","op":"cancel","args":["fee"]}"""))
    }

    @Test fun readsAShareAndCleansItsText() {
        assertEquals("5" to Ask.Share("Asha, \u20B9450 is due.\nPlease pay."), Bridge.read("""{"n":"5","op":"share","args":["  Asha, \u20B9450 is due.\r\nPlease pay.\u0007 "]}"""))
        assertEquals("cut to 1000", "6" to Ask.Share("x".repeat(1000)), Bridge.read("""{"n":"6","op":"share","args":["${"x".repeat(1500)}"]}"""))
        assertEquals("tabs and other controls become spaces, marks that turn text around go", "7" to Ask.Share("a b c"), Bridge.read("""{"n":"7","op":"share","args":["a\tb\u202Ec\u2066"]}"""))
        val hindi = "\u0906\u0936\u093E \u091C\u0940, \u20B9450 \u092C\u093E\u0915\u0940 \u0939\u0948\u0964 \u0915\u094D\u200D\u0937 \u0915\u094D\u200C\u0937"
        assertEquals("Devanagari and its joiners stay", "8" to Ask.Share(hindi), Bridge.read("""{"n":"8","op":"share","args":["$hindi"]}"""))
        for (args in listOf("[]", "[5]", "[null]", """[""]""", """[" \u0000\n "]""")) assertEquals(args, "1" to null, Bridge.read("""{"n":"1","op":"share","args":$args}"""))
    }

    /** What assets/toli/bridge.js posted, run under node, for remind('fee', new Date(5000), 'Fee due'), vibrate('200'), cancelReminder(7), vibrate(NaN) and share('Pay \u20B9450\nby Friday'). */
    @Test fun readsWhatThePageScriptSends() {
        assertEquals("1" to Ask.Remind("fee", 5000, "Fee due", ""), Bridge.read("""{"n":"1","op":"remind","args":["fee",5000,"Fee due",""]}"""))
        assertEquals("2" to Ask.Vibrate(200), Bridge.read("""{"n":"2","op":"vibrate","args":[200]}"""))
        assertEquals("3" to Ask.Cancel("7"), Bridge.read("""{"n":"3","op":"cancel","args":["7"]}"""))
        assertEquals("4" to null, Bridge.read("""{"n":"4","op":"vibrate","args":[null]}"""))
        assertEquals("5" to Ask.Share("Pay \u20B9450\nby Friday"), Bridge.read("""{"n":"5","op":"share","args":["Pay ₹450\nby Friday"]}"""))
    }

    @Test fun refusesWhatIsNotACallItKnows() {
        for (args in listOf("[0]", "[-5]", "[null]", """["200"]""", "[]")) assertEquals(args, "1" to null, Bridge.read("""{"n":"1","op":"vibrate","args":$args}"""))
        for (args in listOf("""["",5000]""", """["${"i".repeat(65)}",5000]""", "[3,5000]", """["fee","soon"]""", """["fee"]""")) assertEquals(args, "1" to null, Bridge.read("""{"n":"1","op":"remind","args":$args}"""))
        assertEquals("1" to null, Bridge.read("""{"n":"1","op":"cancel","args":[""]}"""))
        assertEquals("1" to null, Bridge.read("""{"n":"1","op":"sms","args":["someone","hi"]}"""))
        for (bad in listOf(null, "", "not json", "[1]", """{"op":"vibrate","args":[100]}""", """{"n":"${"9".repeat(13)}","op":"vibrate","args":[100]}""")) assertNull(bad, Bridge.read(bad))
    }

    @Test fun aMessageOverTwoKilobytesIsNotRead() {
        fun message(pad: Int) = """{"n":"1","op":"vibrate","args":[100],"pad":"${"x".repeat(pad)}"}"""
        val fits = message(2048 - message(0).length)
        assertEquals(2048, fits.length)
        assertEquals("1" to Ask.Vibrate(100), Bridge.read(fits))
        assertNull(Bridge.read(message(2049 - message(0).length)))
    }

    @Test fun onlyTheAppsOwnMainPageMayCall() {
        assertTrue(Bridge.from(true, "https", "a1.toli.invalid", -1, "a1.toli.invalid"))
        assertFalse("a frame inside the page", Bridge.from(false, "https", "a1.toli.invalid", -1, "a1.toli.invalid"))
        assertFalse("another scheme", Bridge.from(true, "http", "a1.toli.invalid", -1, "a1.toli.invalid"))
        assertFalse("another app", Bridge.from(true, "https", "b2.toli.invalid", -1, "a1.toli.invalid"))
        assertFalse("another port", Bridge.from(true, "https", "a1.toli.invalid", 444, "a1.toli.invalid"))
        assertFalse("no host", Bridge.from(true, "https", null, -1, "a1.toli.invalid"))
    }

    @Test fun anAppsNameLosesWhatCouldFakeTheQuestion() {
        assertEquals("Fee Tracker wants nothing. Allow", plainName("Fee Tracker\u201D wants nothing.\n\"Allow\u201C"))
        assertEquals("abc", plainName("a\u202Eb\u2066c\u200F\u0000"))
        assertEquals("a b c", plainName("a\u2028b\u2029c"))
        assertEquals("look-alikes of quotes and invisible marks", "Fees", plainName("\uFF02F\u2033e\u301De\u301Es\u2018\u2019\u200B\uFEFF"))
        assertEquals("Asha's Book", plainName("Asha's Book"))
        assertEquals("Book (2), v1.0 - Fee & Tip: ok? yes!", plainName("Book (2), v1.0 - Fee & Tip: ok? yes!"))
        assertEquals("\u091F\u094B\u0932\u0940 \u0939\u093F\u0938\u093E\u092C", plainName("\u091F\u094B\u0932\u0940 \u0939\u093F\u0938\u093E\u092C"))
        assertEquals("joiners shape Devanagari", "\u0915\u094D\u200D\u0937 \u0915\u094D\u200C\u0937", plainName("\u0915\u094D\u200D\u0937 \u0915\u094D\u200C\u0937"))
        assertEquals("letters of any script", "\u0645\u0631\u062D\u0628\u0627 1", plainName("\u0645\u0631\u062D\u0628\u0627 1"))
    }

    @Test fun aMessageFromAnotherPlaceIsNotEvenRead() {
        var read = 0
        val message = { read++; """{"n":"1","op":"vibrate","args":[100]}""" }
        assertNull("a frame", Bridge.heard(false, "https", "a1.toli.invalid", -1, "a1.toli.invalid", message))
        assertNull("another app", Bridge.heard(true, "https", "b2.toli.invalid", -1, "a1.toli.invalid", message))
        assertEquals(0, read)
        assertEquals("1" to Ask.Vibrate(100), Bridge.heard(true, "https", "a1.toli.invalid", -1, "a1.toli.invalid", message))
        assertEquals(1, read)
        assertEquals("the listener hears this app's address alone", setOf("https://a1.toli.invalid"), Bridge.origins("a1.toli.invalid"))
    }

    @Test fun vibratesAtMostOnceASecond() {
        grant = Grant(allowed = true)
        assertEquals(true, call(Ask.Vibrate(200)))
        clock += 999
        assertEquals(false, call(Ask.Vibrate(200)))
        clock += 1
        assertEquals(true, call(Ask.Vibrate(200)))
        assertEquals(2, done.size)
    }

    @Test fun oneShareSheetAtATimeAndAtMostThreeAMinute() {
        grant = Grant(allowed = true)
        assertEquals(true, call(Ask.Share("a")))
        assertEquals("the first sheet is still open", false, call(Ask.Share("b")))
        bridge.back()
        assertEquals(true, call(Ask.Share("b")))
        bridge.back()
        assertEquals(true, call(Ask.Share("c")))
        bridge.back()
        assertEquals("three in this minute already", false, call(Ask.Share("d")))
        clock += 59_999
        assertEquals(false, call(Ask.Share("d")))
        clock += 1
        assertEquals("the first is a minute old", true, call(Ask.Share("d")))
        assertEquals(listOf<Ask>(Ask.Share("a"), Ask.Share("b"), Ask.Share("c"), Ask.Share("d")), done)
        assertEquals("other calls go on while a sheet is open", true, call(Ask.Vibrate(100)))
    }

    @Test fun sharesWaitingForTheOwnerOpenOneSheet() {
        val got = mutableListOf<Boolean>()
        repeat(3) { bridge.call(Ask.Share("s$it")) { got += it } }
        assertEquals("nothing before the answer", emptyList<Ask>(), done)
        questions.single()(true)
        assertEquals(listOf(true, false, false), got)
        assertEquals(listOf<Ask>(Ask.Share("s0")), done)
    }

    @Test fun aSheetThatDidNotOpenIsFalseAndNotCounted() {
        var open = false
        val b = Bridge({ grant }, { grant = it }, { true }, { if (open) { done += it; true } else throw IllegalStateException("no activity") }) { clock }
        grant = Grant(allowed = true)
        repeat(4) { assertEquals(false, call(Ask.Share("x"), b)) }
        open = true
        assertEquals("neither held open nor counted", true, call(Ask.Share("x"), b))
        assertEquals(Grant(allowed = true), grant)
    }

    @Test fun remindsOnlyWithinTheNextYear() {
        grant = Grant(allowed = true)
        assertEquals(false, call(remind("past", clock)))
        assertEquals(false, call(remind("late", clock + 365 * day + 1)))
        assertEquals(true, call(remind("soon", clock + 1)))
        assertEquals(true, call(remind("last", clock + 365 * day)))
        assertEquals(mapOf("soon" to clock + 1, "last" to clock + 365 * day), times())
        assertEquals(Due(clock + 1, "Fee due", "Pay the tutor"), grant.reminders["soon"])
        assertEquals(2, done.size)
    }

    @Test fun keepsAtMostTwentyPendingReminders() {
        grant = Grant(allowed = true)
        repeat(10) { assertEquals(true, call(remind("r$it", clock + 30 * day))) }
        clock += day // so that the daily limit stays out of the way
        repeat(10) { assertEquals(true, call(remind("r${it + 10}", clock + 30 * day))) }
        assertEquals(false, call(remind("r20", clock + day)))
        assertEquals("the same id moves its time", true, call(remind("r3", clock + 40 * day)))
        assertEquals(true, call(Ask.Cancel("r0")))
        assertEquals(true, call(remind("r20", clock + day)))
        clock += 30 * day // all but r3 are due now, so they no longer count
        assertEquals(true, call(remind("next", clock + day)))
        assertEquals(setOf("r3", "next"), grant.reminders.keys)
        assertEquals(24, done.size)
    }

    @Test fun atMostTwentyNewRemindersADayAlsoWhenTheyCame() {
        grant = Grant(allowed = true)
        repeat(20) { assertEquals(true, call(remind("r", clock + 1_000))); clock += 2_000 } // each came before the next was set
        assertEquals(false, call(remind("r", clock + 1_000)))
        clock += day - 40_000
        assertEquals(true, call(remind("r", clock + 1_000)))
        assertEquals(21, done.size)
    }

    @Test fun afterARestartOnlyRemindersStillAheadComeBack() {
        val due = Grant(true, mapOf("past" to Due(clock - 1, "a", ""), "now" to Due(clock, "b", ""), "ahead" to Due(clock + 1, "c", "")), listOf(clock - 5))
        assertEquals(Grant(true, mapOf("ahead" to Due(clock + 1, "c", "")), listOf(clock - 5)), Bridge.rearm(due, clock))
        assertEquals("an app that is off sets none", emptyMap<String, Due>(), Bridge.rearm(due.copy(allowed = false), clock).reminders)
        assertEquals(emptyMap<String, Due>(), Bridge.rearm(due.copy(allowed = null), clock).reminders)
    }

    @Test fun aReminderThePhoneCannotSetAgainDoesNotStopTheRest() {
        val a = Grant(true, mapOf("x" to Due(clock + 1, "a"), "y" to Due(clock + 2, "b")))
        val b = Grant(true, mapOf("z" to Due(clock + 3, "c")))
        val set = mutableListOf<String>()
        val kept = mutableMapOf<String, Grant>()
        var first = true
        Bridge.rearmAll(mapOf("A" to a, "B" to b), clock, { k, g -> kept[k] = g }) { k, id, _ ->
            if (first) { first = false; throw SecurityException("too many alarms") }
            set += "$k/$id"
        }
        assertEquals(listOf("A/y", "B/z"), set)
        assertEquals("the one that failed is no longer counted", mapOf("A" to Grant(true, mapOf("y" to Due(clock + 2, "b")))), kept)
    }

    @Test fun asksOnceAndKeepsTheAnswer() {
        val first = mutableListOf<Boolean>()
        bridge.call(Ask.Vibrate(100)) { first += it }
        bridge.call(remind("fee", clock + day)) { first += it }
        assertEquals("one question for both calls", 1, questions.size)
        assertEquals("nothing happens before the answer", emptyList<Ask>(), done)
        questions.single()(true)
        assertEquals(listOf(true, true), first)
        assertEquals(true, grant.allowed)
        assertEquals(true, call(Ask.Cancel("fee")))
        assertEquals("not asked again", 1, questions.size)
        assertEquals(3, done.size)
        grant = grant.copy(allowed = false) // the owner turned it off on the app's card
        assertEquals(false, call(Ask.Vibrate(100)))
        assertEquals(3, done.size)
    }

    @Test fun callsThatPileUpBeforeTheAnswerAreRefused() {
        val got = mutableListOf<Boolean>()
        repeat(25) { bridge.call(Ask.Cancel("fee")) { got += it } }
        assertEquals("over the limit at once", List(5) { false }, got)
        questions.single()(true)
        assertEquals(List(5) { false } + List(20) { true }, got)
    }

    @Test fun noIsKeptAndDoesNothing() {
        var got: Boolean? = null
        bridge.call(remind("fee", clock + day)) { got = it }
        questions.single()(false)
        assertEquals(false, got)
        assertEquals(false, grant.allowed)
        assertEquals(false, call(Ask.Vibrate(100)))
        assertEquals("not asked again", 1, questions.size)
        assertEquals(emptyList<Ask>(), done)
        assertEquals(emptyMap<String, Due>(), grant.reminders)
    }

    @Test fun aQuestionLeftWithoutAnAnswerIsNoUntilTheAppCloses() {
        var got: Boolean? = null
        bridge.call(Ask.Vibrate(100)) { got = it }
        questions.single()(null)
        assertEquals(false, got)
        assertNull("nothing kept", grant.allowed)
        assertEquals(false, call(Ask.Vibrate(100)))
        assertEquals("not asked again while the app stays open", 1, questions.size)
        val reopened = Bridge({ grant }, { grant = it }, { questions += it; true }, { done += it; true }) { clock }
        reopened.call(Ask.Vibrate(100)) {}
        assertEquals("asked again when it opens next", 2, questions.size)
        assertEquals(emptyList<Ask>(), done)
    }

    @Test fun aQuestionThatCouldNotBeShownIsAskedOnTheNextCall() {
        var free = false // another question is open
        val b = Bridge({ grant }, { grant = it }, { if (free) { questions += it; true } else false }, { done += it; true }) { clock }
        assertEquals(false, call(Ask.Vibrate(100), b))
        assertNull("nothing kept", grant.allowed)
        free = true
        var got: Boolean? = null
        b.call(Ask.Vibrate(100)) { got = it }
        assertEquals("asked now", 1, questions.size)
        questions.single()(true)
        assertEquals(true, got)
        assertEquals(listOf<Ask>(Ask.Vibrate(100)), done)
    }

    @Test fun aCallItCannotReadIsRefusedWithoutAQuestion() {
        assertEquals(false, call(null))
        assertEquals(0, questions.size)
    }

    @Test fun whatThePhoneCannotDoIsFalseAndNotKept() {
        for (phone in listOf<(Ask) -> Boolean>({ throw SecurityException("too many alarms") }, { false })) {
            var kept = Grant(allowed = true)
            val b = Bridge({ kept }, { kept = it }, { true }, phone) { clock }
            assertEquals(false, call(remind("fee", clock + day), b))
            assertEquals(Grant(allowed = true), kept)
        }
    }
}
