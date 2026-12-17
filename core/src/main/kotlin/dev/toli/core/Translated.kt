package dev.toli.core

private val HOLE = Regex("%(\\d)\\\$s")

/**
 * [text] in another language. [lines] holds what Toli says in English, each line followed by the same line in that language.
 * %1$s and %2$s stand for what changes, in this order in the English line; what stands there may be a sentence of Toli too.
 * A text that is not in [lines] stays as it is, because reasons also come from other phones, from models and from Android.
 */
fun translated(text: String, lines: List<String>): String {
    if (text.length > 600) return text // No sentence of Toli is that long, and the text may come from another phone.
    for ((english, here) in lines.chunked(2)) {
        if (english == text) return here
        if ('%' !in english) continue
        val found = Regex(english.split(HOLE).joinToString("(.+?)", transform = Regex::escape), RegexOption.DOT_MATCHES_ALL).matchEntire(text) ?: continue
        return HOLE.replace(here) { translated(found.groupValues[it.groupValues[1].toInt()], lines) }
    }
    return if (". " in text) text.split(". ").joinToString(". ") { translated(it, lines) } else text // several reasons in a row
}
