package dev.toli.crew

import dev.toli.core.agent.Prompts
import dev.toli.core.crew.EngineState
import dev.toli.core.job.Arm
import dev.toli.core.job.Best
import dev.toli.core.job.Learned
import dev.toli.core.job.Tally
import dev.toli.crew.ui.BrainUi
import dev.toli.crew.ui.VoiceUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The crew screen's line about what Toli learned: the merged counts of every phone, and the words for it in both languages. */
class LearnedLineTest {
    private fun ui(e: EngineState) = crewUi(e, Local(), BrainUi.None, VoiceUi()) { "" }
    private val s = Prompts.STRATEGIES

    @Test fun theLineSumsEveryPhonesCounts() {
        val learned = Learned(mapOf("a" to Tally(2, mapOf(s[1] to Arm(1, 1))), "b" to Tally(1, mapOf(s[1] to Arm(1, 0), s[0] to Arm(0, 1)))))
        assertEquals(Best(3, s[1], 2, 3), ui(EngineState("a", "a", learned = learned)).learned)
        assertNull(ui(EngineState("a", "a", learned = Learned())).learned)
        assertNull(ui(EngineState("a", "a")).learned)
    }

    @Test fun theLineHasHindiWithTheSameArguments() {
        fun line(dir: String) = Regex("<plurals name=\"learned_line\">(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL).find(File("src/main/res/$dir/strings.xml").readText())!!.groupValues[1]
        val en = line("values"); val hi = line("values-hi")
        for (arg in listOf("%1\$d", "%2\$s", "%3\$d", "%4\$d")) { assertTrue(arg in en); assertTrue(arg in hi) }
        assertTrue(hi.any { it in 'ऀ'..'ॿ' })
    }
}
