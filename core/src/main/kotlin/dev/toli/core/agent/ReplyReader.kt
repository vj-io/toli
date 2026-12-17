package dev.toli.core.agent

import dev.toli.core.job.AppBundle

/**
 * Reads a model's reply while it streams: title, plan or note first, then files.
 * A file starts at `=== name`. Markdown headings and code fences, which models fall back to, are understood as well.
 */
class ReplyReader {
    var title = ""; private set
    var note = ""; private set
    val plan = mutableListOf<String>()
    /** Finished parts: whole files or lists of FIND/REPLACE blocks. */
    val files = LinkedHashMap<String, String>()
    /** The file being written now. */
    var file: String? = null; private set
    var ended = false; private set

    private enum class Style { MARKED, LOOSE, FENCED }
    private var style = Style.MARKED
    private val lines = ArrayList<String>()
    private val rest = StringBuilder()
    private var inPlan = false

    fun feed(text: String) {
        rest.append(text)
        var from = 0
        while (true) {
            val end = rest.indexOf("\n", from)
            if (end < 0) break
            line(rest.substring(from, end).trimEnd('\r'))
            from = end + 1
        }
        rest.delete(0, from)
    }

    fun finish(): ReplyReader {
        if (rest.isNotEmpty()) line(rest.toString())
        rest.clear()
        close()
        return this
    }

    /** The last lines of the file being written, for the screen. */
    fun tail(count: Int = 14): String = if (file == null) "" else (lines.takeLast(count) + rest.toString()).joinToString("\n").takeLast(1_200)

    private fun line(l: String) {
        if (END.matches(l)) { close(); ended = true; return }
        MARKED.matchEntire(l)?.let { return open(it.groupValues[1], Style.MARKED) }
        if (file != null) {
            if (style == Style.LOOSE) LOOSE.matchEntire(l)?.let { return open(it.groupValues[1], Style.LOOSE) }
            val fence = FENCE.matchEntire(l)
            when {
                fence != null && lines.all { it.isBlank() } -> style = if (style == Style.MARKED) Style.MARKED else Style.FENCED
                fence != null && style == Style.FENCED -> close()
                else -> lines += l
            }
            return
        }
        val fence = FENCE.matchEntire(l)
        when {
            fence != null -> nameFor(fence.groupValues[1])?.let { open(it, Style.FENCED) }
            LOOSE.matches(l) -> open(LOOSE.matchEntire(l)!!.groupValues[1], Style.LOOSE)
            l.trimStart().startsWith("<!doctype html", ignoreCase = true) || l.trimStart().startsWith("<html", ignoreCase = true) -> { open("index.html", Style.LOOSE); lines += l }
            else -> header(l)
        }
    }

    private fun header(l: String) {
        val text = l.trim().trim('*', '#').trim()
        val value = text.substringAfter(':', "").trim().trim('*').trim()
        when {
            text.startsWith("TITLE", true) && ':' in text -> { title = value.take(60); inPlan = false }
            text.startsWith("NOTE", true) && ':' in text -> { note = value.take(300); inPlan = false }
            text.startsWith("PLAN", true) -> inPlan = true
            inPlan && text.isNotEmpty() && plan.size < 8 -> plan += text.replace(BULLET, "").take(160)
        }
    }

    private fun open(name: String, style: Style) {
        close()
        file = name.substringAfterLast('/').lowercase()
        this.style = style
    }

    private fun close() {
        val name = file ?: return
        val body = lines.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() || FENCE.matches(it) }.joinToString("\n")
        val before = files[name]
        when {
            body.isEmpty() -> {}
            before != null && isPatch(before) && isPatch(body) -> files[name] = before + "\n" + body
            else -> files[name] = body + "\n"
        }
        lines.clear()
        file = null
    }

    private fun nameFor(info: String): String? = NAME.find(info)?.value ?: when (info.trim().lowercase()) {
        "html" -> "index.html"
        "css" -> "style.css"
        "js", "javascript" -> "app.js"
        else -> null
    }

    private companion object {
        val NAME = Regex("""[\w./-]+\.(?:html|css|js|json|svg)""", RegexOption.IGNORE_CASE)
        val MARKED = Regex("""\s*={3,}\s*(?:file:?\s*)?[`"*]*(${NAME.pattern})[`"*]*\s*=*\s*""", RegexOption.IGNORE_CASE)
        val LOOSE = Regex("""\s*(?:#{1,6}|\*\*|-{3,}|//|<!--|\d+[.)])?\s*(?:file(?:name)?:?\s*)?[`"*]*(${NAME.pattern})[`"*]*\s*:?\s*(?:\*\*|-{3,}|-->)?\s*:?\s*""", RegexOption.IGNORE_CASE)
        val END = Regex("""\s*={3,}\s*END\s*=*\s*""")
        val FENCE = Regex("""\s*(?:```|~~~)\s*(.*)""")
        val BULLET = Regex("""^(?:[-*•]|\d+[.)])\s*""")
    }
}

private val FIND = Regex("""\s*<{5,}.*""")
private val MIDDLE = Regex("""\s*={5,}\s*""")
private val REPLACE = Regex("""\s*>{5,}.*""")
/** A comment such as "... rest of the code stays the same": the model left something out. */
private val LEFT_OUT = Regex("""(?://|/\*|<!--)\s*(?:\.\.\.|…).*|(?://|/\*|<!--).*(?:rest of|remains? (?:the same|unchanged)).*(?:code|file|same|unchanged).*""", RegexOption.IGNORE_CASE)

private fun isPatch(text: String) = text.lineSequence().any { FIND.matches(it) }

/** [unmatched] names the files whose blocks did not fit; the caller asks for those files whole. */
class Patched(val bundle: AppBundle, val unmatched: List<String>)

/** Applies a reply to [base]. A file with one block that does not fit stays as it was. */
fun applyReply(base: AppBundle?, parts: Map<String, String>): Patched {
    val files = base?.files.orEmpty().toMutableMap()
    val unmatched = ArrayList<String>()
    for ((name, text) in parts) {
        val next = if (isPatch(text)) files[name]?.let { patch(it, text) } else text.takeUnless { base != null && it.lines().any(LEFT_OUT::matches) }
        if (next == null) unmatched += name else files[name] = next
    }
    return Patched(AppBundle(linkUp(files)), unmatched)
}

private fun patch(original: String, blocks: String): String? {
    var text = original
    var find: MutableList<String>? = null
    var replace: MutableList<String>? = null
    for (l in blocks.lines()) {
        when {
            FIND.matches(l) -> { if (find != null) return null; find = ArrayList() }
            find != null && replace == null && MIDDLE.matches(l) -> replace = ArrayList()
            find != null && replace != null && REPLACE.matches(l) -> {
                text = replaceOnce(text, find, replace) ?: return null
                find = null; replace = null
            }
            replace != null -> replace += l
            find != null -> find += l
        }
    }
    return text.takeIf { find == null }
}

/** Finds whole lines, first exactly, then ignoring indentation. Null unless there is exactly one match. */
private fun replaceOnce(text: String, find: List<String>, replace: List<String>): String? {
    val lines = text.lines()
    val wanted = find.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    if (wanted.isEmpty()) return null
    fun hits(same: (String, String) -> Boolean) =
        (0..lines.size - wanted.size).filter { at -> wanted.indices.all { same(lines[at + it], wanted[it]) } }
    val at = hits { a, b -> a.trimEnd() == b.trimEnd() }.ifEmpty { hits { a, b -> a.trim() == b.trim() } }.singleOrNull() ?: return null
    return (lines.take(at) + replace + lines.drop(at + wanted.size)).joinToString("\n")
}

/** Small models write style.css and app.js and forget to load them. */
private fun linkUp(files: Map<String, String>): Map<String, String> {
    var html = files["index.html"] ?: return files
    fun insert(tag: String, before: String, atEnd: Boolean) {
        val at = html.indexOf(before, ignoreCase = true)
        html = if (at >= 0) html.substring(0, at) + tag + "\n" + html.substring(at) else if (atEnd) "$html$tag\n" else "$tag\n$html"
    }
    if ("style.css" in files && "style.css" !in html) insert("<link rel=\"stylesheet\" href=\"style.css\">", "</head>", atEnd = false)
    if ("app.js" in files && "app.js" !in html) insert("<script src=\"app.js\"></script>", "</body>", atEnd = true)
    return files + ("index.html" to html)
}
