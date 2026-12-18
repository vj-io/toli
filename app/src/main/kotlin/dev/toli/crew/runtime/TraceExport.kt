package dev.toli.crew.runtime

import dev.toli.core.job.Trace
import dev.toli.core.job.TraceRole
import dev.toli.core.job.TraceStep

/** The words of one export, in the language of the phone. [said] turns a sentence of Toli into that language; [time] writes a length of time. */
class TraceWords(
    val lang: String, val title: String, val intact: String, val broken: (Int) -> String,
    val totalTime: String, val modelTime: String, val testTime: String, val fixRounds: String, val versions: String, val provedLabel: String, val provedOf: (Int, Int) -> String,
    val role: (TraceRole, Int) -> String, val version: (String, Int?) -> String,
    val said: (String) -> String, val time: (Long) -> String, val phone: (String) -> String,
)

private fun Trace.facts(w: TraceWords) = listOfNotNull(
    w.totalTime to w.time(totalMs), w.modelTime to w.time(modelMs), w.testTime to w.time(testMs), w.fixRounds to "$fixRounds", w.versions to "$versions",
    if (proved != null && of != null) w.provedLabel to w.provedOf(proved!!, of!!) else null,
)

private fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
private fun TraceStep.who(w: TraceWords) = "${w.role(role, lane)} (${w.phone(phone)})"
private fun TraceStep.meta(w: TraceWords) = listOfNotNull(model.ifEmpty { null }, w.time(ms).takeIf { ms > 0 }, version?.let { w.version(it.take(7), n) }).joinToString(" · ")
private fun Trace.chain(w: TraceWords) = brokenAt?.let(w.broken) ?: w.intact

/** The trace as plain text: the chain line, the totals, then one block per step. */
fun traceText(t: Trace, w: TraceWords): String = buildString {
    appendLine(w.title); appendLine(t.chain(w)); appendLine()
    t.facts(w).forEach { (k, v) -> appendLine("$k: $v") }
    for (s in t.steps) {
        appendLine()
        appendLine("${clock(s.atMs)}  ${s.who(w)}  ${w.said(s.what)}")
        s.meta(w).takeIf { it.isNotEmpty() }?.let { appendLine("    $it") }
        if (s.detail.isNotEmpty()) appendLine("    ${w.said(s.detail)}")
    }
}

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** The trace as one HTML file: no script, no outside file, and a page policy that allows neither. */
fun traceHtml(t: Trace, w: TraceWords): String = buildString {
    append("""<!doctype html><html lang="${esc(w.lang)}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">""")
    append("""<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'"><title>${esc(w.title)}</title>""")
    append("<style>body{font:16px/1.45 sans-serif;margin:1em;max-width:42em}li{margin:0 0 1em;list-style:none;border-left:3px solid #888;padding-left:.7em}")
    append(".t{font-weight:bold}.m{color:#555;font-size:.9em}.d{white-space:pre-wrap;word-break:break-word}.bad{color:#b00020;font-weight:bold}ol{padding:0}</style></head><body>")
    append("<h1>${esc(w.title)}</h1><p class=\"${if (t.brokenAt == null) "ok" else "bad"}\">${esc(t.chain(w))}</p><dl>")
    t.facts(w).forEach { (k, v) -> append("<dt>${esc(k)}</dt><dd>${esc(v)}</dd>") }
    append("</dl><ol>")
    for (s in t.steps) {
        append("<li><div><span class=\"t\">${clock(s.atMs)}</span> ${esc(s.who(w))}</div><div>${esc(w.said(s.what))}</div>")
        s.meta(w).takeIf { it.isNotEmpty() }?.let { append("<div class=\"m\">${esc(it)}</div>") }
        if (s.detail.isNotEmpty()) append("<div class=\"d\">${esc(w.said(s.detail))}</div>")
        append("</li>")
    }
    append("</ol></body></html>")
}
