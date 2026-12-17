package dev.toli.crew.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.toli.crew.GalleryActivity
import org.junit.After
import org.junit.Rule

/** Opens the gallery on one screen and works it the way a person does: by the words on it. */
abstract class OnScreen {
    @get:Rule val rule = createEmptyComposeRule()
    private lateinit var scenario: ActivityScenario<GalleryActivity>
    private lateinit var res: Resources
    val calls: List<String> get() = GalleryActivity.calls.toList()

    fun open(screen: String, lang: String = "en", font: Float = 1f, width: Int = 0, land: Boolean = false, still: Boolean = true) {
        GalleryActivity.calls.clear()
        scenario = ActivityScenario.launch(
            Intent(ApplicationProvider.getApplicationContext(), GalleryActivity::class.java).putExtra("screen", screen).putExtra("lang", lang).putExtra("font", font).putExtra("width", width).putExtra("land", land).putExtra("still", still),
        )
        rule.waitForIdle()
        here { res = resources }
    }

    @After fun close() = scenario.close()

    fun here(block: GalleryActivity.() -> Unit) { scenario.onActivity { it.block() } }
    fun draw(content: @Composable () -> Unit) { here { setContent(content = content) }; rule.waitForIdle() }
    fun back() { here { onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    fun recreate() { scenario.recreate(); rule.waitForIdle() }

    fun turn(land: Boolean) {
        here { requestedOrientation = if (land) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        val want = if (land) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        rule.waitUntil(8_000) { var now = 0; here { now = resources.configuration.orientation }; now == want }
        rule.waitForIdle()
    }

    /** [what] is there once, at the latest five seconds after the phone was turned. If not, the failure shows the whole screen. */
    fun remains(after: String, what: SemanticsMatcher) = try { rule.waitUntil(5_000) { shown(what) == 1 } } catch (e: ComposeTimeoutException) {
        throw AssertionError("$after, ${what.description} is there ${shown(what)} times on\n${tree()}", e)
    }

    fun s(id: Int, vararg args: Any): String = res.getString(id, *args)
    fun count(id: Int, n: Int, vararg args: Any): String = res.getQuantityString(id, n, *args)

    fun named(words: String) = hasText(words) or hasContentDescription(words)
    fun find(what: SemanticsMatcher): SemanticsNodeInteraction = rule.onAllNodes(what).onFirst().also { n -> runCatching { n.performScrollTo() } }
    fun shown(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().size
    fun shown(words: String) = shown(named(words))
    fun type(words: String, field: String? = null) = find(hasSetTextAction() and (field?.let(::hasContentDescription) ?: hasSetTextAction())).performTextReplacement(words)

    /** After typing, the keyboard comes up and moves everything. A finger waits for that, and scrolls to the button again if it has to. */
    private fun untilStill(what: SemanticsMatcher) {
        var place = Rect.Zero; var since = 0L
        rule.waitUntil(8_000) {
            val now = find(what).fetchSemanticsNode().boundsInRoot
            if (now != place) { place = now; since = SystemClock.uptimeMillis() }
            SystemClock.uptimeMillis() - since > 700
        }
    }

    /** [twice] is a nervous double tap: two taps 80 ms apart. */
    fun press(words: String, twice: Boolean = false) {
        val what = named(words) and hasClickAction()
        if (shown(isFocused() and hasSetTextAction()) > 0) untilStill(what)
        find(what).performTouchInput { click(); if (twice) { advanceEventTime(80); click() } }
        rule.waitForIdle()
    }

    fun expect(vararg want: String) { if (calls != want.toList()) throw AssertionError("wanted ${want.toList()}, the screen asked for $calls. It shows\n${tree()}") }
    private fun tree() = rule.onAllNodes(isRoot()).printToString(30)

    /** Everything on the screen that a finger cannot hit, a screen reader cannot name, or an edge cuts off. Also returns how many clickable parts were looked at. */
    var texts = 0 // measured by the last look for faults
    fun faults(): Pair<Int, List<String>> {
        val out = mutableListOf<String>()
        var clickable = 0
        texts = 0
        rule.onAllNodes(isRoot()).fetchSemanticsNodes().forEach { root ->
            val px = root.layoutInfo.density.density
            fun walk(n: SemanticsNode, sideways: Boolean, down: Boolean) {
                val words = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ") + n.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
                val what = words.ifBlank { "unnamed at ${n.positionInRoot}" }.take(50)
                if (n.config.getOrNull(SemanticsActions.OnClick) != null) {
                    clickable++
                    if (words.isBlank()) out += "no name: $what ${n.size}"
                    if (n.size.width / px < 47.5f || n.size.height / px < 47.5f) out += "too small: $what ${(n.size.width / px).toInt()}x${(n.size.height / px).toInt()} dp"
                }
                if (words.isNotBlank() && n.size.width > 0) {
                    val at = n.positionInRoot
                    if (!sideways && (at.x < -1 || at.x + n.size.width > root.size.width + 1)) out += "over the side: $what"
                    if (!down && (at.y < -1 || at.y + n.size.height > root.size.height + 1)) out += "over the end: $what"
                }
                val side = sideways || n.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
                val long = down || n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
                n.children.forEach { walk(it, side, long) }
            }
            walk(root, false, false)
        }
        // Text is looked at piece by piece: a tile that is read out as one thing would only give its first text.
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and SemanticsMatcher.keyNotDefined(SemanticsProperties.EditableText), useUnmergedTree = true).fetchSemanticsNodes().forEach { n -> // a field scrolls what does not fit
            val r = mutableListOf<TextLayoutResult>()
            if (n.config[SemanticsActions.GetTextLayoutResult].action?.invoke(r) != true) return@forEach
            // The result itself does not say what is on the screen: it is laid out anew. So the text is measured here in the width it was given.
            val t = r.first().layoutInput
            val full = TextMeasurer(t.fontFamilyResolver, n.layoutInfo.density, t.layoutDirection).measure(t.text, t.style, softWrap = t.softWrap, constraints = Constraints(maxWidth = n.size.width))
            texts++
            if (t.maxLines == Int.MAX_VALUE && full.size.height > n.size.height + 1) out += "cut text: ${t.text.text.take(50)}"
        }
        return clickable to out
    }
}
