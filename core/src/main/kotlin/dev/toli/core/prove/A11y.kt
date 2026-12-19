package dev.toli.core.prove

import dev.toli.core.ToliJson
import kotlinx.serialization.Serializable
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Four rules, measured on the app's first screen: a control is big enough to tap, its text is big enough to read,
 * it has a name a screen reader can say, and its text stands out from what is behind it. Advisory: the proof passes or fails on its checks alone.
 * The page reads raw numbers (assets/toli/a11y.js); every threshold and all the arithmetic are here.
 */

const val A11Y_TAP_DP = 44.0
const val A11Y_TEXT_DP = 14.0
const val A11Y_CONTRAST = 4.5
const val A11Y_LARGE_CONTRAST = 3.0
private const val MAX_PROBLEMS = 40
private const val MAX_TARGET = 40 // the page names its elements, and the name travels in the log to every phone

/**
 * One control as the page reported it. Sizes are CSS pixels. Colours are r, g, b from 0 to 255 and alpha from 0 to 1.
 * [bg] lists the background colours from the control outwards until one is solid; null when an image or gradient lies behind, or a colour could not be read.
 * [text] is false for a control that shows no text, like a checkbox.
 */
@Serializable
data class Seen(
    val id: String, val w: Double, val h: Double, val font: Double = 0.0, val bold: Boolean = false, val text: Boolean = true,
    val name: String = "", val fg: List<Double>? = null, val bg: List<List<Double>>? = null,
)

/** [rule] is "size", "text", "name" or "contrast". [got] and [need] are dp for size and text, a ratio to 1 for contrast; for name they say nothing. */
@Serializable
data class A11yProblem(val target: String, val rule: String, val got: Double, val need: Double)

/** [checked] controls were measured; the colours of [unmeasured] of them could not be read, so their contrast is not judged. */
@Serializable
data class A11y(val checked: Int, val problems: List<A11yProblem> = emptyList(), val unmeasured: Int = 0)

@Serializable
private class Answer(val dpr: Double, val els: List<Seen>)

/** The probe's JSON answer, judged for a screen of [density] (Android's px per dp). Null when the page gave no usable answer. */
fun readA11y(answer: String, density: Float): A11y? {
    val a = runCatching { ToliJson.decodeFromString(Answer.serializer(), answer) }.getOrNull() ?: return null
    return judge(a.els, if (density > 0 && a.dpr > 0) a.dpr / density else 1.0)
}

/** [scale] turns CSS pixels into dp: the page's devicePixelRatio over the screen's density. */
fun judge(seen: List<Seen>, scale: Double): A11y {
    var unmeasured = 0
    val problems = seen.flatMap { s ->
        val side = min(s.w, s.h) * scale
        val font = s.font * scale
        buildList {
            // Judge the value as it is shown: layout snaps to 1/64 px, so 43.98 is drawn as 44 and must never be reported as "got 44.0 need 44.0".
            if (round1(side) < A11Y_TAP_DP) add(A11yProblem(s.id, "size", round1(side), A11Y_TAP_DP))
            if (s.text && s.font > 0 && round1(font) < A11Y_TEXT_DP) add(A11yProblem(s.id, "text", round1(font), A11Y_TEXT_DP))
            if (s.name.isBlank()) add(A11yProblem(s.id, "name", 0.0, 1.0))
            if (s.text) {
                val ratio = contrast(s.fg, s.bg)
                // WCAG's large text: 24 css px, or 18.66 bold.
                val need = if (font >= 24 || s.bold && font >= 18.66) A11Y_LARGE_CONTRAST else A11Y_CONTRAST
                when {
                    ratio == null -> unmeasured++
                    ratio < need -> add(A11yProblem(s.id, "contrast", (ratio * 100).roundToInt() / 100.0, need))
                }
            }
        }
    }
    return A11y(seen.size, problems.take(MAX_PROBLEMS).map { it.copy(target = it.target.take(MAX_TARGET)) }, unmeasured)
}

/** The change request the card's Fix button sends. Plain fixed text, so the benchmarked prompts stay as they are. */
fun fixRequest(problems: List<A11yProblem>): String? {
    if (problems.isEmpty()) return null
    val asks = problems.map { p ->
        when (p.rule) {
            "size" -> "make ${p.target} at least ${num(p.need)} px tall and wide"
            "text" -> "make the text of ${p.target} at least ${num(p.need)} px"
            "contrast" -> "give the text of ${p.target} a colour that stands out from its background, contrast at least ${num(p.need)} to 1"
            else -> "give ${p.target} a label or an aria-label"
        }
    }
    return "Make the app easier to use and change nothing else: " + asks.joinToString("; ") + "."
}

/** Contrast of text [fg] over the layers [bg], laid from the outside in over a white page. Null when a colour is missing. */
private fun contrast(fg: List<Double>?, bg: List<List<Double>>?): Double? {
    if (fg == null || bg == null || fg.size < 4 || bg.any { it.size < 4 }) return null
    var under = listOf(255.0, 255.0, 255.0)
    for (layer in bg.asReversed()) under = over(layer, under)
    val a = luminance(over(fg, under)); val b = luminance(under)
    return (maxOf(a, b) + 0.05) / (min(a, b) + 0.05)
}

private fun over(top: List<Double>, under: List<Double>) = List(3) { top[it] * top[3] + under[it] * (1 - top[3]) }

private fun luminance(rgb: List<Double>): Double {
    val c = rgb.map { v -> (v / 255).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) } }
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
}

private fun round1(v: Double) = (v * 10).roundToInt() / 10.0
private fun num(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()
