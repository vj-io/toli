package dev.toli.core.job

const val BASE_CSS_NAME = "toli.css"

internal val ACCENTS = mapOf(
    "teal" to "#0f766e", "blue" to "#1d4ed8", "violet" to "#6d28d9",
    "rose" to "#be123c", "orange" to "#c2410c", "green" to "#15803d",
)
internal val MODES = setOf("auto", "light", "dark")

private const val LIGHT = "--bg: #f8fafc; --surface: #ffffff; --ink: #0f172a; --muted: #475569; --line: #cbd5e1; --error: #b91c1c; --on-accent: #ffffff;"
private const val DARK = "--bg: #0f172a; --surface: #1e293b; --ink: #f1f5f9; --muted: #94a3b8; --line: #334155; --error: #fca5a5; --on-accent: #ffffff;"

private val RULES = """
* { box-sizing: border-box; }
body { margin: 0 auto; padding: 16px; max-width: 640px; background: var(--bg); color: var(--ink); font-family: system-ui, sans-serif; font-size: calc(16px * var(--scale)); line-height: 1.45; overflow-wrap: anywhere; }
h1, h2, h3 { margin: 0 0 12px; line-height: 1.2; }
h1 { font-size: calc(24px * var(--scale)); }
h2 { font-size: calc(20px * var(--scale)); }
h3 { font-size: calc(17px * var(--scale)); }
label { display: block; margin: 12px 0 4px; color: var(--muted); font-size: calc(14px * var(--scale)); }
input:not([type=checkbox]):not([type=radio]):not([type=range]), select, textarea { display: block; width: 100%; min-height: 44px; padding: 10px 12px; font: inherit; font-size: calc(16px * var(--scale)); color: var(--ink); background: var(--surface); border: 1px solid var(--line); border-radius: var(--radius); }
input[type=checkbox], input[type=radio] { width: 24px; height: 24px; min-height: 24px; accent-color: var(--accent); }
textarea { min-height: 88px; }
input:focus, select:focus, textarea:focus, button:focus-visible { outline: 2px solid var(--accent); outline-offset: 1px; }
button { min-height: 44px; padding: 10px 16px; font: inherit; font-size: calc(16px * var(--scale)); font-weight: 600; color: var(--on-accent); background: var(--accent); border: 0; border-radius: var(--radius); }
button:active { opacity: .85; }
ul, ol { margin: 0; padding-left: 24px; }
li { margin: 6px 0; }
.card { margin: 12px 0; padding: 14px; background: var(--surface); border: 1px solid var(--line); border-radius: var(--radius); }
.row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.muted { color: var(--muted); }
.error { color: var(--error); font-weight: 600; }
.result { margin: 12px 0; padding: 14px; font-size: calc(22px * var(--scale)); font-weight: 700; color: var(--ink); background: var(--surface); border: 2px solid var(--accent); border-radius: var(--radius); }
""".trim()

/** The stylesheet Toli adds to every shown app. The model cannot change it; it only picks class names. */
fun baseCss(theme: Theme): String {
    val t = theme.safe()
    val vars = "--accent: ${ACCENTS.getValue(t.accent)}; --scale: ${if (t.large) "1.15" else "1"}; --radius: ${if (t.square) "0" else "10px"};"
    val colours = when (t.mode) {
        "dark" -> ":root { $vars $DARK }"
        "light" -> ":root { $vars $LIGHT }"
        else -> ":root { $vars $LIGHT }\n@media (prefers-color-scheme: dark) { :root { $DARK } }"
    }
    return "$colours\n$RULES\n"
}

/** A copy of [bundle] with the built-in stylesheet and a link to it first in the head. The input is not changed, so its hash stays. */
fun styled(bundle: AppBundle, theme: Theme): AppBundle {
    val link = """<link rel="stylesheet" href="$BASE_CSS_NAME">"""
    val html = bundle.files["index.html"] ?: return bundle
    // Without a head, after <html> or the doctype: before the doctype the page would be drawn in quirks mode.
    val after = listOf("<head(\\s[^>]*)?>", "<html(\\s[^>]*)?>", "<!doctype[^>]*>").firstNotNullOfOrNull { Regex(it, RegexOption.IGNORE_CASE).find(html) }
    val withLink = when {
        html.contains(link) -> html
        after != null -> html.replaceRange(after.range.last + 1, after.range.last + 1, link)
        else -> link + html
    }
    return AppBundle(bundle.files + ("index.html" to withLink) + (BASE_CSS_NAME to baseCss(theme)))
}
