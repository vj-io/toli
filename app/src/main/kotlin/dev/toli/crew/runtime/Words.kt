package dev.toli.crew.runtime

import java.math.BigDecimal
import java.math.MathContext

private const val MONEY = """(?:\p{Sc}|(?i:rs\.?|inr))"""
private val number = Regex(
    """(^\s*[-−]\s*(?=$MONEY|\d)|(?<![\p{L}\d])[-−](?=$MONEY|\d))?(?:$MONEY\s*([-−])?)?(\d{1,3}(?:,\d{2,3})*,\d{3}(?!\d)|\d+)(\.\d+)?|(?<![\p{L}\d.])\.\d+"""
)

/**
 * The first number a person would read in [text]. Ignores currency signs and spaces, accepts Indian (1,25,000) and western (125,000)
 * grouping and digits of any script. Null when there is none.
 */
internal fun firstNumber(text: String): Double? {
    val plain = buildString { text.forEach { append(if (it.isDigit()) Character.digit(it, 10).digitToChar() else if (it in "   ") ' ' else it) } }
    val m = number.find(plain) ?: return null
    val (minus, minus2, whole, part) = m.destructured
    if (whole.isEmpty()) return m.value.toDouble()
    val v = (whole.replace(",", "") + part).toDouble()
    return if (minus.isNotEmpty() || minus2.isNotEmpty()) -v else v
}

internal fun Double.plain(): String =
    if (isNaN() || isInfinite()) toString() else BigDecimal.valueOf(this).round(MathContext(12)).stripTrailingZeros().toPlainString() // 100 * 1.15 shows as 115

internal fun String.quoted() = "“" + (if (length > 80) take(79) + "…" else this) + "”"

/**
 * Whether [page] shows [wanted] as a person would read it. Letter case, spaces, the script of digits and grouping commas do not matter,
 * because apps differ in them. The match must not begin or end inside a word or a number: "Paid" is not in "Unpaid", "500" not in "₹1,500".
 */
internal fun shows(page: String, wanted: String): Boolean {
    val (p, gap) = plain(page)
    val w = plain(wanted).first
    if (w.isEmpty()) return true
    var at = p.indexOf(w)
    while (at >= 0) {
        if (edge(p, gap, at, w.first(), before = true) && edge(p, gap, at + w.length, w.last(), before = false)) return true
        at = p.indexOf(w, at + 1)
    }
    return false
}

private fun Char.inWord() = isLetterOrDigit() || Character.getType(this).toByte().let { it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK || it == Character.ENCLOSING_MARK }
private fun Char.space() = isWhitespace() || this == ' ' || this == ' '

/** [text] without spaces, in lower case, with ASCII digits and without the commas that group digits. gap[i] says that a space stood before the i-th character. */
private fun plain(text: String): Pair<String, BooleanArray> {
    val out = StringBuilder()
    val gap = BooleanArray(text.length + 1)
    var spaced = false
    text.forEachIndexed { i, c ->
        when {
            c.space() -> spaced = true
            c == ',' && i > 0 && text[i - 1].isDigit() && text.getOrNull(i + 1)?.isDigit() == true -> {}
            else -> { gap[out.length] = spaced; spaced = false; out.append(if (c.isDigit()) Character.digit(c, 10).digitToChar() else c.lowercaseChar()) }
        }
    }
    gap[out.length] = true
    return out.toString() to gap
}

/** Whether the place [i] in [p] is the edge of a word or number, seen from the [wanted] character next to it. "500" ends 500.00 but not 500.50. */
private fun edge(p: String, gap: BooleanArray, i: Int, wanted: Char, before: Boolean): Boolean {
    if (!wanted.inWord() || i == 0 || i == p.length || gap[i]) return true
    val next = if (before) p[i - 1] else p[i]
    if (next.inWord()) return next.isDigit() != wanted.isDigit() // "Asha" is in "Asha300": a name and its amount in two spans with no space
    if (!wanted.isDigit() || next != '.' && next != ',') return true
    if (before) return !(i >= 2 && !gap[i - 1] && p[i - 2].isDigit())
    if (gap[i + 1]) return true
    val rest = p.drop(i + 1).takeWhile { it.isDigit() }
    return rest.all { it == '0' }
}

private val MONTHS = listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december")
private val numericDate = Regex("""(\d{1,2})[/.-](\d{1,2})[/.-](\d{4})""")
private val dayFirst = Regex("""(\d{1,2})(?:st|nd|rd|th)?\s+(\p{L}{3,9})\.?,?\s+(\d{4})""", RegexOption.IGNORE_CASE)
private val monthFirst = Regex("""(\p{L}{3,9})\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})""", RegexOption.IGNORE_CASE)
private val clock = Regex("""(\d{1,2})(?::(\d{2}))?\s*(?:([ap])\.?\s*m\.?)?""", RegexOption.IGNORE_CASE)

/** 1 to 12 for a month's English name or its first three letters (and "sept"). */
private fun month(name: String): Int? = name.lowercase().let { n -> MONTHS.indexOfFirst { n.length >= 3 && it.startsWith(n) || n == "sept" && it == "september" } }.takeIf { it >= 0 }?.plus(1)

/**
 * Date and time fields take only ISO text (2026-12-20, 19:30), so the forms people write are turned into it:
 * 20/12/2026, 20-12-2026, 20 Dec 2026, Dec 20, 2026, 7:30 PM, 7 pm. Anything else is returned as it is, and the field then refuses it.
 */
internal fun iso(type: String?, text: String): String {
    val t = text.trim()
    fun date(s: String): String? {
        val (d, m, y) = numericDate.matchEntire(s)?.destructured?.let { (a, b, y) ->
            // Day first, as in India, unless only the other order is a date.
            if (b.toInt() > 12 && a.toInt() <= 12) Triple(b.toInt(), a.toInt(), y.toInt()) else Triple(a.toInt(), b.toInt(), y.toInt())
        } ?: dayFirst.matchEntire(s)?.destructured?.let { (d, mon, y) -> Triple(d.toInt(), month(mon) ?: return null, y.toInt()) }
            ?: monthFirst.matchEntire(s)?.destructured?.let { (mon, d, y) -> Triple(d.toInt(), month(mon) ?: return null, y.toInt()) }
            ?: return null
        return runCatching { java.time.LocalDate.of(y, m, d).toString() }.getOrNull()
    }
    fun time(s: String): String? {
        val (h, m, half) = clock.matchEntire(s)?.destructured ?: return null
        if (half.isEmpty() && m.isEmpty()) return null
        var hour = h.toInt()
        if (half.isNotEmpty()) { if (hour !in 1..12) return null; hour = hour % 12 + if (half.lowercase() == "p") 12 else 0 }
        val minute = m.ifEmpty { "0" }.toInt()
        return if (hour in 0..23 && minute in 0..59) "%02d:%02d".format(java.util.Locale.ROOT, hour, minute) else null
    }
    return when (type) {
        "date" -> date(t)
        "time" -> time(t)
        "datetime-local" -> t.indices.filter { t[it] == ' ' || t[it] == ',' || t[it] == 'T' }.firstNotNullOfOrNull { i ->
            date(t.take(i).trim().trimEnd(','))?.let { d -> time(t.drop(i + 1).trim())?.let { "${d}T$it" } }
        }
        else -> null
    } ?: text
}
