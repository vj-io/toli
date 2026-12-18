package dev.toli.core.prove

import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import kotlin.math.abs

private val word = Regex("""[\p{L}\p{M}\p{N}]+""")
private fun words(text: String) = word.findAll(text.lowercase()).map { it.value }.toList()

/** Word beginnings that mean the app must calculate: English, Hindi, and Hindi in Latin letters. */
private val sums = listOf(
    "split", "total", "sum", "add up", "calculat", "average", "percent", "interest", "tip", "bmi", "balance", "owe", "share", "cost", "price", "budget", "expense",
    "fee", "bill", "score", "convert", "profit", "discount", "emi", "count", "how many", "how much",
    "कुल", "जोड़", "हिसाब", "बाँट", "बांट", "प्रतिशत", "औसत", "खर्च", "फीस", "फ़ीस", "बिल", "ब्याज", "कितन", "बजट", "गिन",
    "kul", "jod", "hisab", "hisaab", "baant", "bant", "kharch", "kitn", "byaj",
)
private val saves = listOf(
    "save", "remember", "keep", "track", "history", "record", "log", "diary", "journal", "every day", "daily", "list of", "note", "store", "later",
    "याद", "सेव", "रिकॉर्ड", "रोज", "रोज़", "लिस्ट", "सूची", "डायरी", "ट्रैक", "नोट",
    "yaad", "roz", "likh", "suchi",
)

private fun mentions(request: String, stems: List<String>): Boolean {
    val text = " " + words(request).joinToString(" ")
    return stems.any { " " + words(it).joinToString(" ") in text }
}

fun needsSum(request: String) = mentions(request, sums)
fun needsSaving(request: String) = mentions(request, saves)

/** True when [why] is taken word for word from the request. Parts may be joined with "...". */
fun quotes(why: String, request: String): Boolean {
    val text = " " + words(request).joinToString(" ") + " "
    val parts = why.split("...", "…").map { words(it).joinToString(" ") }.filter { it.isNotEmpty() }
    return parts.isNotEmpty() && parts.all { " $it " in text }
}

/** Expects a number that the app has to work out, not one that was typed in the same check. */
fun Check.isComputed(): Boolean {
    val typed = steps.filterIsInstance<Step.Type>().mapNotNull { it.text.replace(",", "").trim().toDoubleOrNull() }
    return steps.any { e -> e is Step.ExpectNumber && typed.none { abs(it - e.value) < 1e-9 } }
}

fun Check.reloads(): Boolean = steps.dropWhile { it != Step.Reload }.drop(1).any { it !is Step.Reload && it !is Step.Wait }

/** A text this check looks for although nobody told the builder: not typed, not chosen, not in the request, not in the purpose of the element. */
fun Check.guess(request: String, ui: List<UiId>): String? {
    val entered = steps.mapNotNull { (it as? Step.Type)?.text ?: (it as? Step.Select)?.value }
    return steps.filterIsInstance<Step.ExpectText>().firstOrNull { e ->
        val known = words((entered + request + ui.filter { it.id == e.target.substringBefore('#') }.map { it.purpose }).joinToString(" "))
        words(e.contains).any { w -> w.none { it.isDigit() } && known.none { it.startsWith(w) || w.length >= 4 && it.length >= 4 && w.startsWith(it) } }
    }?.contains
}

/** What a set of checks still lacks, in words for the model. Empty means good enough to use as it is. [told] is everything the builder was asked, for a change all requests. */
fun shortcomings(request: String, checks: List<Check>, atLeast: Int, ui: List<UiId> = emptyList(), told: String = request): List<String> = buildList {
    if (checks.size < atLeast) add("Only ${checks.size} usable checks. Write at least $atLeast.")
    checks.filterNot { quotes(it.why, request) }.forEach { add("\"${it.title}\": \"why\" must copy words from the request exactly.") }
    checks.forEach { c -> c.guess(told, ui)?.let { add("\"${c.title}\": nobody told the builder to write \"$it\". Look for a word that was typed, chosen or asked for, or check a number or a count of rows.") } }
    // Codex tapped the whole task row once to tick and once to delete; the app was then fixed so that a tap deletes, and ticking was lost.
    val rows = ui.filter { it.kind == "row" }.map { it.id }.toSet()
    checks.filter { c -> c.steps.any { it is Step.Tap && it.target.substringBefore('#') in rows } }
        .forEach { add("\"${it.title}\": it taps a whole row. Give each control in a row its own id, like \"task-delete\", and tap \"task-delete#1\".") }
    if (needsSum(request) && checks.none { it.isComputed() }) add("The app calculates something. Add a check with expectNumber on a calculated result.")
    if (needsSaving(request) && checks.none { it.reloads() }) add("The app has to keep data. Add a check that enters data, reloads and looks again.")
}

/** At most [most] checks, keeping the kinds that are easiest to lose. A check that looks for a guessed text goes, unless it would be the only one. A quote that is not one is blanked, or its check goes when enough others are left. */
fun choose(request: String, all: List<Check>, atLeast: Int, most: Int, ui: List<UiId> = emptyList(), told: String = request): List<Check> {
    val checks = all.filter { it.guess(told, ui) == null }.ifEmpty { all }
    val quoted = checks.filter { quotes(it.why, request) }
    val usable = if (quoted.size >= atLeast) quoted else checks.map { if (quotes(it.why, request)) it else it.copy(why = "") }
    val kept = usable.withIndex().sortedBy { (_, c) -> if (c.isComputed() || c.reloads()) 0 else 1 }.take(most).map { it.index }.toSet()
    return usable.filterIndexed { i, _ -> i in kept }
}
