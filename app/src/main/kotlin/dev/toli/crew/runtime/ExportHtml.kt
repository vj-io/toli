package dev.toli.crew.runtime

import dev.toli.core.job.AppBundle
import java.util.Base64

private val ref = Regex("""(<(?:script|link|img|source|audio|video|image|use|input)\b[^>]*?\s(?:src|href|poster)\s*=\s*)(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
private val cssUrl = Regex("""url\(\s*["']?([^"')]+)["']?\s*\)""", RegexOption.IGNORE_CASE)
private val import = Regex("""(\bfrom\s*|\bimport\s*\(?\s*)(["'])(\.{0,2}/[^"']+)\2""")
private val inlineModule = Regex("""(<script\b[^>]*\btype\s*=\s*["']module["'][^>]*>)(.*?)(</script>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val inlineStyle = Regex("""(<style\b[^>]*>)(.*?)(</style>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

/**
 * The whole app as one HTML file that opens in any browser.
 * Its page policy keeps ordinary requests in, but it is only a meta tag: it stops neither peer connections nor the app sending the browser
 * to another address. Outside Toli the file is as free to use the network as any other web page.
 * Scripts, styles and pictures of the bundle move into data addresses, which keeps the order in which the browser runs them.
 * Links between pages of one bundle and files the code fetches by name do not work in the exported file.
 * Outside Toli there is no bridge to the phone: an app that calls window.toli without checking for it hears false instead of stopping.
 */
fun exportHtml(bundle: AppBundle): String {
    val files = bundle.files
    fun local(ref: String, from: String = ""): String? = runCatching { java.net.URI("/$from").resolve(ref.trim()).path }.getOrNull()?.trimStart('/')?.takeIf { it in files && ref.isNotBlank() }
    // A module in a data address cannot find its neighbours by path, so each gets a plain name in an import map.
    fun names(code: String, from: String) = import.replace(code) { m -> local(m.groupValues[3], from)?.let { m.groupValues[1] + m.groupValues[2] + "toli/" + it + m.groupValues[2] } ?: m.value }
    fun data(name: String): String {
        val text = files.getValue(name)
        val body = when (name.substringAfterLast('.').lowercase()) {
            "js", "mjs" -> names(text, name)
            "css" -> cssUrl.replace(text) { m -> local(m.groupValues[1], name)?.takeIf { it != name && !it.endsWith(".css") }?.let { "url(" + data(it) + ")" } ?: m.value }
            else -> text
        }
        return "data:${Sandbox.type(name)};charset=utf-8;base64," + Base64.getEncoder().encodeToString(body.encodeToByteArray())
    }

    var html = files.getValue("index.html")
    html = ref.replace(html) { m -> local(m.groupValues[2] + m.groupValues[3])?.let { m.groupValues[1] + '"' + data(it) + '"' } ?: m.value }
    html = inlineModule.replace(html) { m -> m.groupValues[1] + names(m.groupValues[2], "index.html") + m.groupValues[3] }
    html = inlineStyle.replace(html) { m -> m.groupValues[1] + cssUrl.replace(m.groupValues[2]) { u -> local(u.groupValues[1])?.let { "url(" + data(it) + ")" } ?: u.value } + m.groupValues[3] }

    val scripts = files.keys.filter { it.endsWith(".js") || it.endsWith(".mjs") }
    val map = if (scripts.any { import.containsMatchIn(files.getValue(it)) } || import.containsMatchIn(files.getValue("index.html")))
        """<script type="importmap">{"imports":{${scripts.joinToString(",") { "\"toli/$it\":\"${data(it)}\"" }}}}</script>""" else ""
    val head = """<meta charset="utf-8">""" +
        (if (Regex("""name\s*=\s*["']?viewport""", RegexOption.IGNORE_CASE).containsMatchIn(html)) "" else """<meta name="viewport" content="width=device-width, initial-scale=1">""") +
        """<meta http-equiv="Content-Security-Policy" content="${Sandbox.INLINE_CSP}">""" + map +
        """<script>if (!window.toli) window.toli = { vibrate: () => Promise.resolve(false), remind: () => Promise.resolve(false), cancelReminder: () => Promise.resolve(false), share: () => Promise.resolve(false) };</script>"""
    val at = listOf("<head[^>]*>", "<html[^>]*>", "<!doctype[^>]*>").firstNotNullOfOrNull { Regex(it, RegexOption.IGNORE_CASE).find(html)?.range?.last?.plus(1) } ?: 0
    return html.substring(0, at) + head + html.substring(at)
}
