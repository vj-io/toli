package dev.toli.crew

import dev.toli.core.crew.EngineState
import dev.toli.core.crew.Factor
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.PhoneState
import dev.toli.core.crew.Doing
import dev.toli.core.crew.Role
import dev.toli.core.crew.assignRoles
import dev.toli.core.crew.shadowRoles
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.VoiceUi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The crew sheet's one-line reasons and the shadow log line. */
class RoleWhyTest {
    private fun names(dir: String) = Regex("<string name=\"([a-z_]+)\">([^<]*)</string>").findAll(File("src/main/res/$dir/strings.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
    private val words = File("src/main/kotlin/dev/toli/crew/ui/Words.kt").readText()

    @Test fun everyFactorHasWordsInEnglishAndHindi() {
        val en = names("values"); val hi = names("values-hi")
        for (f in Factor.entries) {
            val key = "fit_" + f.name.lowercase()
            assertTrue("$key in English", en[key].orEmpty().isNotBlank())
            assertTrue("$key in Hindi, in Devanagari or naming the AI", hi[key].orEmpty().let { it.isNotBlank() && it != en[key] })
            assertTrue("Words.kt maps $f", words.contains("Factor.$f -> R.string.$key"))
        }
        for (key in listOf("role_why", "shadow_would")) assertTrue(key, en.containsKey(key) && hi.containsKey(key))
    }

    /** a has more memory, so today's rule makes it the Lead. */
    private fun phone(id: String, headroom: Float) = NodeStatus(id, "Phone $id", "X", if (id == "a") 12_000 else 8_000, 3_000, 80, false, 0, headroom, "codex")

    private fun state(a: Float, b: Float): EngineState {
        val statuses = listOf(phone("a", a), phone("b", b))
        val roles = assignRoles(statuses)
        val shadow = shadowRoles(statuses, roles)
        return EngineState(
            "a", "a", phones = statuses.map { PhoneState(it.node, it.name, roles.getValue(it.node), it, null, Doing.READY) },
            shadow = shadow, shadowDiffers = if (shadow.differs(roles)) 1 else 0,
        )
    }

    @Test fun eachHeldRoleNamesItsTopFactorAndAgreementShowsNothingMore() {
        val ui = crewUi(state(0.2f, 0.2f), Local(), BrainUi.None, VoiceUi()) { "" }
        val a = ui.phones.first { it.node == "a" }; val b = ui.phones.first { it.node == "b" }
        assertEquals(mapOf(Role.LEAD to Factor.SPEED), a.why)
        assertEquals(setOf(Role.STAGE, Role.PROVER), b.why.keys)
        assertNull(a.wouldBe); assertNull(b.wouldBe)
        assertTrue(shadowLine(state(0.2f, 0.2f))!!.endsWith("| differs no, 0 so far"))
    }

    @Test fun aDisagreementShowsWhatTheScoreWouldGive() {
        // a holds the lead (today's rule, by memory) while warm; b is cool: the score would hand the lead over.
        val e = state(0.85f, 0f)
        val ui = crewUi(e, Local(), BrainUi.None, VoiceUi()) { "" }
        assertEquals(listOf(Role.LEAD), ui.phones.first { it.node == "b" }.wouldBe)
        val line = shadowLine(e)!!
        assertTrue(line, line.startsWith("real LEAD=Phone a, STAGE,PROVER=Phone b | score "))
        assertTrue(line, line.contains("LEAD=Phone b 0.") && line.endsWith("| differs yes, 1 so far"))
    }

    @Test fun noScoreNoLine() = assertNull(shadowLine(EngineState("a", "a")))

    @Test fun theShadowLogsOneLineWhenRolesOrPicksChangeAndNoneWhenOnlyScoresMove() = runBlocking {
        // Same roles and picks, scores moving (0.2 -> 0.3 -> 0.4 headroom): one line. Then a changed pick: a second line.
        val lines = flowOf(state(0.2f, 0.2f), state(0.3f, 0.3f), state(0.4f, 0.4f), state(0.4f, 0.4f), state(0.85f, 0f), state(0.86f, 0f)).shadowLines().toList()
        assertEquals(lines.toString(), 2, lines.size)
        assertTrue(lines[0], lines[0].endsWith("| differs no, 0 so far"))
        assertTrue(lines[1], lines[1].endsWith("| differs yes, 1 so far"))
        assertEquals(emptyList<String>(), flowOf(EngineState("a", "a")).shadowLines().toList())
    }
}
