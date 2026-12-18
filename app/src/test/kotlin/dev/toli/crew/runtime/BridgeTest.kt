package dev.toli.crew.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BridgeTest {
    private val day = 24 * 3600 * 1000L
    private var clock = 1_000_000L
    private var grant = Grant()
    private val done = mutableListOf<Ask>()
    private val questions = mutableListOf<(Boolean?) -> Unit>()
    private val bridge = Bridge({ grant }, { grant = it }, { questions += it }, { done += it }) { clock }

    private fun call(ask: Ask?): Boolean? { var got: Boolean? = null; bridge.call(ask) { got = it }; return got }
    private fun remind(id: String, at: Long) = Ask.Remind(id, at, "Fee due", "Pay the tutor")

    @Test fun readsTheThreeCallsAndCutsTheirText() {
        assertEquals("7" to Ask.Remind("fee", 5_000, "t".repeat(60), "x".repeat(200)), Bridge.read("""{"n":"7","op":"remind","args":["fee",5000.6,"${"t".repeat(99)}","${"x".repeat(999)}"]}"""))
        assertEquals("4" to Ask.Remind("fee", 5_000, "", ""), Bridge.read("""{"n":"4","op":"remind","args":["fee",5000]}"""))
        assertEquals("1" to Ask.Vibrate(500), Bridge.read("""{"n":"1","op":"vibrate","args":[9000]}"""))
        assertEquals("2" to Ask.Vibrate(120), Bridge.read("""{"n":"2","op":"vibrate","args":[120]}"""))
        assertEquals("3" to Ask.Cancel("fee"), Bridge.read("""{"n":"3","op":"cancel","args":["fee"]}"""))
    }

    /** What assets/toli/bridge.js posted, run under node, for remind('fee', new Date(5000), 'Fee due'), vibrate('200'), cancelReminder(7) and vibrate(NaN). */
    @Test fun readsWhatThePageScriptSends() {
        assertEquals("1" to Ask.Remind("fee", 5000, "Fee due", ""), Bridge.read("""{"n":"1","op":"remind","args":["fee",5000,"Fee due",""]}"""))
        assertEquals("2" to Ask.Vibrate(200), Bridge.read("""{"n":"2","op":"vibrate","args":[200]}"""))
        assertEquals("3" to Ask.Cancel("7"), Bridge.read("""{"n":"3","op":"cancel","args":["7"]}"""))
        assertEquals("4" to null, Bridge.read("""{"n":"4","op":"vibrate","args":[null]}"""))
    }

    @Test fun refusesWhatIsNotACallItKnows() {
        for (args in listOf("[0]", "[-5]", "[null]", """["200"]""", "[]")) assertEquals(args, "1" to null, Bridge.read("""{"n":"1","op":"vibrate","args":$args}"""))
        for (args in listOf("""["",5000]""", """["${"i".repeat(65)}",5000]""", "[3,5000]", """["fee","soon"]""", """["fee"]""")) assertEquals(args, "1" to null, Bridge.read("""{"n":"1","op":"remind","args":$args}"""))
        assertEquals("1" to null, Bridge.read("""{"n":"1","op":"cancel","args":[""]}"""))
        assertEquals("1" to null, Bridge.read("""{"n":"1","op":"sms","args":["someone","hi"]}"""))
        for (bad in listOf(null, "", "not json", "[1]", """{"op":"vibrate","args":[100]}""", """{"n":"${"9".repeat(13)}","op":"vibrate","args":[100]}""")) assertNull(bad, Bridge.read(bad))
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

    @Test fun remindsOnlyWithinTheNextYear() {
        grant = Grant(allowed = true)
        assertEquals(false, call(remind("past", clock)))
        assertEquals(false, call(remind("late", clock + 365 * day + 1)))
        assertEquals(true, call(remind("soon", clock + 1)))
        assertEquals(true, call(remind("last", clock + 365 * day)))
        assertEquals(mapOf("soon" to clock + 1, "last" to clock + 365 * day), grant.reminders)
        assertEquals(2, done.size)
    }

    @Test fun keepsAtMostTwentyPendingReminders() {
        grant = Grant(allowed = true)
        repeat(20) { assertEquals(true, call(remind("r$it", clock + day))) }
        assertEquals(false, call(remind("r20", clock + day)))
        assertEquals("the same id moves its time", true, call(remind("r3", clock + 2 * day)))
        assertEquals(true, call(Ask.Cancel("r0")))
        assertEquals(true, call(remind("r20", clock + day)))
        clock += day // all but r3 are due now, so they no longer count
        assertEquals(true, call(remind("next", clock + day)))
        assertEquals(setOf("r3", "next"), grant.reminders.keys)
        assertEquals(24, done.size)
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
        assertEquals(emptyMap<String, Long>(), grant.reminders)
    }

    @Test fun aQuestionLeftWithoutAnAnswerIsAskedAgain() {
        var got: Boolean? = null
        bridge.call(Ask.Vibrate(100)) { got = it }
        questions.single()(null)
        assertEquals(false, got)
        assertNull(grant.allowed)
        bridge.call(Ask.Vibrate(100)) {}
        assertEquals(2, questions.size)
        assertEquals(emptyList<Ask>(), done)
    }

    @Test fun aCallItCannotReadIsRefusedWithoutAQuestion() {
        assertEquals(false, call(null))
        assertEquals(0, questions.size)
    }

    @Test fun whatThePhoneRefusesIsFalseAndNotKept() {
        var kept = Grant(allowed = true)
        var got: Boolean? = null
        Bridge({ kept }, { kept = it }, {}, { throw SecurityException("too many alarms") }) { clock }.call(remind("fee", clock + day)) { got = it }
        assertEquals(false, got)
        assertEquals(emptyMap<String, Long>(), kept.reminders)
    }
}
