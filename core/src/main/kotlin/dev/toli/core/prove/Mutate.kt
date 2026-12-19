package dev.toli.core.prove

import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

/** The kinds of deliberate breakage, in the order they are tried. They are written to the log, so never rename one. */
const val SAVE = "save"       // every localStorage.setItem call stores nothing
const val FILTER = "filter"   // every .filter( keeps every item
const val MATH = "math"       // the first + or - (also += and -=) turns around
const val COMPARE = "compare" // the first === or !== turns around
const val NUMBER = "number"   // the first number goes up by one
const val CLICK = "click"     // the first click listener never hears a tap

/** One deliberately broken copy of an app. */
data class Mutant(val kind: String, val bundle: AppBundle)

/**
 * How many deliberately broken copies of a proved app its checks caught. [missed] names the kinds that still passed every check;
 * such a change may be harmless, so it is "not caught", not "wrong". [skipped] were made but not tried, to finish in time.
 * Copies that did not even open cleanly are counted nowhere: no check had to catch them.
 */
@Serializable
data class Strength(val tried: Int, val caught: Int, val missed: List<String> = emptyList(), val skipped: Int = 0)

/**
 * At most one copy of [bundle] per kind, each differing in its .js files only. Strings, template literals, comments and regular
 * expressions are left alone, so every change is in code that runs. Inline scripts in HTML are not changed.
 */
fun mutants(bundle: AppBundle): List<Mutant> = listOf(SAVE, FILTER, MATH, COMPARE, NUMBER, CLICK).mapNotNull { kind ->
    val files = bundle.files.mapValues { (name, text) -> if (name.endsWith(".js")) mutate(kind, text) else text }
    Mutant(kind, AppBundle(files)).takeIf { files != bundle.files }
}

private val SAVES = Regex("""(?:window\.)?localStorage\s*\.\s*setItem\s*\(""")
private val FILTERS = Regex("""\.\s*filter\s*\(""")
private val SUMS = Regex("""(?<=\s)[+-]=?(?=\s)""")
private val COMPARES = Regex("""[=!]==""")
private val NUMBERS = Regex("""(?<![\w.$\\])\d+(?:\.\d+)?(?![\w.])""")
private val LISTENS = Regex("""addEventListener\s*\(\s*""")
private val CLICK_WORD = Regex("""^(['"`])click\1""")

/** [text] with one kind of change, or [text] itself when the kind has nowhere to go. Patterns run on [code], which hides strings and comments. */
internal fun mutate(kind: String, text: String): String {
    val code = code(text)
    fun first(r: Regex, to: (String) -> String) = r.find(code)?.let { text.replaceRange(it.range, to(text.substring(it.range))) } ?: text
    fun every(r: Regex, to: String) = r.findAll(code).toList().asReversed().fold(text) { t, m -> t.replaceRange(m.range, to) }
    return when (kind) {
        // "void(" keeps the arguments as one expression; a bare "(" could join the line before it into a call.
        SAVE -> every(SAVES, "void(")
        // filter's second argument is unused, so the old callback can stay where it was.
        FILTER -> FILTERS.findAll(code).toList().asReversed().fold(text) { t, m -> t.replaceRange(m.range.last + 1, m.range.last + 1, "() => true, ") }
        MATH -> first(SUMS) { if (it[0] == '+') "-" + it.drop(1) else "+" + it.drop(1) }
        COMPARE -> first(COMPARES) { if (it[0] == '=') "!==" else "===" }
        NUMBER -> first(NUMBERS) { BigDecimal(it).add(BigDecimal.ONE).toPlainString() }
        CLICK -> LISTENS.findAll(code).firstNotNullOfOrNull { m -> CLICK_WORD.find(text.substring(m.range.last + 1))?.let { m.range.last + 2 } }
            ?.let { at -> text.replaceRange(at, at + "click".length, "toli-never") } ?: text
        else -> text
    }
}

/** [text] with the inside of every string, template literal, comment and regular expression replaced by NUL, same length. The code inside a template's ${ } stays. */
internal fun code(text: String): String {
    val out = StringBuilder(text)
    var i = 0
    var last = '(' // the last code character that is not a space: decides whether a "/" starts a regular expression
    var depth = 0 // open { in code
    val holes = ArrayList<Int>() // the depth at each open ${ of a template
    fun hide(from: Int, to: Int) { for (k in from until minOf(to, text.length)) out[k] = '\u0000' }
    /** Hides template text from [from] up to its closing backtick or its next ${, and returns where code goes on. */
    fun template(from: Int): Int {
        var j = from
        while (j < text.length) {
            when {
                text[j] == '\\' -> j += 2
                text[j] == '`' -> { hide(from, j); last = 'x'; return j + 1 }
                text[j] == '$' && text.getOrNull(j + 1) == '{' -> { hide(from, j); holes += depth; last = '('; return j + 2 }
                else -> j++
            }
        }
        hide(from, text.length); return text.length
    }
    while (i < text.length) {
        val c = text[i]
        when {
            c == '/' && text.getOrNull(i + 1) == '/' -> { val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }; hide(i, end); i = end }
            c == '/' && text.getOrNull(i + 1) == '*' -> { val end = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }; hide(i, end); i = end }
            c == '`' -> i = template(i + 1)
            c == '}' && holes.lastOrNull() == depth -> { holes.removeAt(holes.lastIndex); i = template(i + 1) }
            c == '\'' || c == '"' || (c == '/' && last in "(,=:[!&|?{};+-*%<>~^") -> {
                var j = i + 1; var inClass = false
                while (j < text.length) {
                    val d = text[j]
                    if (d == '\\') { j += 2; continue }
                    if (c == '/' && d == '[') inClass = true
                    if (c == '/' && d == ']') inClass = false
                    if (d == c && !inClass) break
                    if (d == '\n') break
                    j++
                }
                hide(i + 1, j); i = j + 1; last = 'x'
            }
            else -> {
                if (c == '{') depth++ else if (c == '}') depth--
                if (!c.isWhitespace()) last = c
                i++
            }
        }
    }
    return out.toString()
}

/**
 * Loads each mutant of [bundle] and runs [checks] on it until one fails. Called only after [bundle] passed them all, and loads
 * [bundle] again at the end, so the screen shows the real app. A mutant starts only when one more run of the app ([oneRun], the
 * time the real one took) still ends within [LIMIT] of [started]; whatever is still running at [LIMIT] is cut off and counted as skipped.
 */
internal suspend fun AppDriver.strength(bundle: AppBundle, checks: List<Check>, started: TimeMark, oneRun: Duration): Strength {
    val all = mutants(bundle)
    var tried = 0; var discarded = 0
    val missed = ArrayList<String>()
    try {
        withTimeoutOrNull(LIMIT - started.elapsedNow()) {
            for (m in all) {
                if (started.elapsedNow() + oneRun > LIMIT) break
                val load = appTry { load(m.bundle) }
                if (load == null || load.consoleErrors.isNotEmpty()) { discarded++; continue }
                val caught = checks.any { check -> appTry { run(check) }?.let { !it.result.pass || it.consoleErrors.isNotEmpty() } ?: true }
                tried++
                if (!caught) missed += m.kind
            }
        }
    } catch (_: NoScreen) { // Toli left the screen: keep what was found
    } finally {
        withContext(NonCancellable) { runCatching { load(bundle) } }
    }
    return Strength(tried, tried - missed.size, missed, all.size - tried - discarded)
}

/** Null when the app threw. A missing screen and our own cancellation go on; a driver's own time limit is the app's failure. */
private suspend inline fun <T> appTry(block: () -> T): T? = try { block() } catch (e: NoScreen) { throw e } catch (e: CancellationException) {
    if (!currentCoroutineContext().isActive) throw e
    null
} catch (_: Exception) { null }

/** The time a Prove call may take on the Lead is three minutes; mutants stop well before, so the proof always arrives. */
val LIMIT: Duration = 150.seconds
