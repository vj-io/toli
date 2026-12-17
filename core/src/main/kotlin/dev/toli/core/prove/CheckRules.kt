package dev.toli.core.prove

import dev.toli.core.job.Check
import dev.toli.core.job.Step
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

/** What a set of checks still lacks, in words for the model. Empty means good enough to use as it is. */
fun shortcomings(request: String, checks: List<Check>, atLeast: Int): List<String> = buildList {
    if (checks.size < atLeast) add("Only ${checks.size} usable checks. Write at least $atLeast.")
    checks.filterNot { quotes(it.why, request) }.forEach { add("\"${it.title}\": \"why\" must copy words from the request exactly.") }
    if (needsSum(request) && checks.none { it.isComputed() }) add("The app calculates something. Add a check with expectNumber on a calculated result.")
    if (needsSaving(request) && checks.none { it.reloads() }) add("The app has to keep data. Add a check that enters data, reloads and looks again.")
}

/** At most [most] checks, keeping the kinds that are easiest to lose. A quote that is not one is blanked, or its check goes when enough others are left. */
fun choose(request: String, checks: List<Check>, atLeast: Int, most: Int): List<Check> {
    val quoted = checks.filter { quotes(it.why, request) }
    val usable = if (quoted.size >= atLeast) quoted else checks.map { if (quotes(it.why, request)) it else it.copy(why = "") }
    val kept = usable.withIndex().sortedBy { (_, c) -> if (c.isComputed() || c.reloads()) 0 else 1 }.take(most).map { it.index }.toSet()
    return usable.filterIndexed { i, _ -> i in kept }
}
