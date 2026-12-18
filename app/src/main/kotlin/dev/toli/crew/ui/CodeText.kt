package dev.toli.crew.ui

import dev.toli.core.job.DiffLine
import dev.toli.core.job.lineDiff

// What the code screen and the version comparison need, without any drawing: tested on the JVM.

enum class Tok { TAG, ATTR, STRING, COMMENT, KEYWORD }

/** [start] until [end] of the text is a [tok]. [highlight] returns them in order and never overlapping. */
class Span(val start: Int, val end: Int, val tok: Tok)

private val dot = RegexOption.DOT_MATCHES_ALL
private val htmlOuter = Regex("""(<!--.*?-->)|(</?[A-Za-z][^>]*>)""", dot)
private val htmlInner = Regex("""^</?[A-Za-z][\w:-]*|("[^"]*"|'[^']*')|([A-Za-z_:@][\w:.-]*)(?=\s*=)""")
private const val STR = """"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'"""
private val js = Regex("""(//[^\n]*|/\*.*?\*/)|($STR|`(?:\\.|[^`\\])*`)|\b(const|let|var|function|return|if|else|for|while|do|new|class|extends|import|export|from|async|await|true|false|null|undefined|this|switch|case|break|continue|try|catch|finally|throw|typeof|of|in|default)\b""", dot)
private val css = Regex("""(/\*.*?\*/)|($STR)|(@[\w-]+)""", dot)

/**
 * The words of [text] worth a colour, by the type of [file]. Unknown types have none.
 * ponytail: regex colouring, not a parser. Code inside <script> and <style> of index.html and regex literals in JS stay plain; a real tokenizer if that ever matters.
 */
fun highlight(file: String, text: String): List<Span> = when (file.substringAfterLast('.').lowercase()) {
    "html", "htm" -> buildList {
        for (m in htmlOuter.findAll(text)) {
            if (m.groups[1] != null) { add(Span(m.range.first, m.range.last + 1, Tok.COMMENT)); continue }
            val base = m.range.first
            for (t in htmlInner.findAll(m.value)) add(Span(base + t.range.first, base + t.range.last + 1, if (t.groups[1] != null) Tok.STRING else if (t.groups[2] != null) Tok.ATTR else Tok.TAG))
        }
    }
    "js", "mjs" -> js.findAll(text).map { Span(it.range.first, it.range.last + 1, if (it.groups[1] != null) Tok.COMMENT else if (it.groups[2] != null) Tok.STRING else Tok.KEYWORD) }.toList()
    "css" -> css.findAll(text).map { Span(it.range.first, it.range.last + 1, if (it.groups[1] != null) Tok.COMMENT else if (it.groups[2] != null) Tok.STRING else Tok.KEYWORD) }.toList()
    else -> emptyList()
}

/** The lines of one file that changed between two versions. */
class FileDiff(val name: String, val lines: List<DiffLine>) {
    val added = lines.count { it.kind == '+' }
    val removed = lines.count { it.kind == '-' }
}

/** Each file that differs between [old] and [new]. A file on one side only is all added or all removed. Files that are the same are left out. */
fun versionDiff(old: Map<String, String>, new: Map<String, String>): List<FileDiff> =
    (new.keys + old.keys).mapNotNull { name ->
        val before = old[name]
        val after = new[name]
        when {
            before == after -> null
            before == null -> FileDiff(name, after!!.split('\n').map { DiffLine('+', it) })
            after == null -> FileDiff(name, before.split('\n').map { DiffLine('-', it) })
            else -> FileDiff(name, lineDiff(before, after))
        }
    }

/** [text] with [insert] put where the selection from [a] to [b] was (either order). Returns the new text and where the cursor goes: after the inserted text. */
fun insertAt(text: String, a: Int, b: Int, insert: String): Pair<String, Int> {
    val from = minOf(a, b).coerceIn(0, text.length)
    val to = maxOf(a, b).coerceIn(from, text.length)
    return text.replaceRange(from, to, insert) to from + insert.length
}
