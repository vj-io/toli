package dev.toli.crew.ui

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.toli.crew.Samples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Every screen of the gallery in both languages, with normal and large text, upright, narrow and lying. */
@RunWith(Parameterized::class)
class StatesTest(private val lang: String, private val font: Float, private val form: String) : OnScreen() {
    @Test fun everyScreenCanBeReadAndTouched() {
        open("list", lang, font, width = if (form == "normal") 0 else 360, land = form == "lying")
        if (form == "lying") turn(true)
        var clickable = 0
        val bad = Samples.all.keys.flatMap { name ->
            here { screen = name }
            rule.waitForIdle()
            val (n, faults) = faults()
            clickable += n
            assertTrue("$name has nothing to touch", n > 0)
            faults.distinct().map { "$name: $it" }
        }
        Log.i("ToliTest", "$lang $font $form: ${Samples.all.size} screens, $clickable clickable parts, ${bad.size} faults")
        bad.forEach { Log.w("ToliTest", "$lang $font $form $it") }
        assertEquals(emptyList<String>(), bad)
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} {1} {2}")
        fun all() = listOf("en", "hi").flatMap { l -> listOf(1f, 1.5f).flatMap { f -> listOf("normal", "360", "lying").map { arrayOf<Any>(l, f, it) } } }
    }
}

class FaultsTest : OnScreen() {
    @Test fun aSmallButtonWithoutANameIsFound() {
        open("list")
        draw { Box(Modifier.size(40.dp).clickable {}) }
        val (n, faults) = faults()
        assertEquals(1, n)
        assertEquals(listOf("no name", "too small"), faults.map { it.substringBefore(":") })
    }

    @Test fun onlyTextThatIsCutIsFound() {
        open("list")
        draw { Column { Box(Modifier.size(120.dp, 24.dp)) { Text("These words need more than one line here") }; Box(Modifier.width(300.dp)) { Text("These fit") } } }
        val n = rule.onAllNodes(hasText("These words", substring = true)).onFirst().fetchSemanticsNode()
        val r = mutableListOf<TextLayoutResult>().also { n.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.first()
        assertEquals("${n.size} ${r.size} lines ${r.lineCount} height ${r.multiParagraph.height} overflow ${r.hasVisualOverflow}", listOf("cut text: These words need more than one line here"), faults().second)
    }
}
