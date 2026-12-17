package dev.toli.crew.runtime

import java.math.BigDecimal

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
    if (isNaN() || isInfinite()) toString() else BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()

internal fun String.quoted() = "“" + (if (length > 80) take(79) + "…" else this) + "”"

/** Spaces and letter case do not matter to a person who compares two texts, and apps differ in both. */
internal fun String.loose() = filterNot { it.isWhitespace() || it == ' ' || it == ' ' }.lowercase()
