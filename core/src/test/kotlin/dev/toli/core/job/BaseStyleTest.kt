package dev.toli.core.job

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BaseStyleTest {
    private val link = """<link rel="stylesheet" href="toli.css">"""
    private fun app(html: String, vararg more: Pair<String, String>) = AppBundle(mapOf("index.html" to html) + more)

    @Test fun `link goes first in head, once`() {
        val once = styled(app("<html><head><title>a</title></head><body></body></html>"), Theme())
        assertTrue(once.files.getValue("index.html").contains("<head>$link<title>"))
        val twice = styled(once, Theme())
        assertEquals(1, Regex(Regex.escape(link)).findAll(twice.files.getValue("index.html")).count())
    }

    @Test fun `no head`() {
        assertEquals("$link<body>x</body>", styled(app("<body>x</body>"), Theme()).files.getValue("index.html"))
    }

    @Test fun `replaces a model toli css`() {
        assertTrue(styled(app("<body></body>", "toli.css" to "x"), Theme()).files.getValue(BASE_CSS_NAME).contains("--accent"))
    }

    @Test fun `theme sets variables`() {
        val css = styled(app("<body></body>"), Theme(accent = "rose", mode = "dark", large = true, square = true)).files.getValue(BASE_CSS_NAME)
        assertTrue(css.contains("#be123c"))
        assertTrue(css.contains("--bg: #0f172a"))
        assertTrue(css.contains("--scale: 1.15"))
        assertTrue(css.contains("--radius: 0"))
    }

    @Test fun `unknown theme values fall back`() {
        assertEquals(Theme(), Theme("pink", "night").safe())
    }

    @Test fun `version hash unchanged`() {
        val b = app("<html><head></head></html>")
        val before = b.hash
        styled(b, Theme())
        assertEquals(before, b.hash)
        assertEquals(1, b.files.size)
    }

    @Test fun `no head keeps the doctype first`() {
        assertEquals("<!doctype html>$link<body>x</body>", styled(app("<!doctype html><body>x</body>"), Theme()).files.getValue("index.html"))
        assertEquals("""<!DOCTYPE html><html lang="hi">$link<body>x</body></html>""", styled(app("""<!DOCTYPE html><html lang="hi"><body>x</body></html>"""), Theme()).files.getValue("index.html"))
        assertEquals("<html>$link<body>x</body></html>", styled(app("<html><body>x</body></html>"), Theme()).files.getValue("index.html"))
    }

    @Test fun `header is not a head`() {
        assertEquals("$link<body><header>x</header></body>", styled(app("<body><header>x</header></body>"), Theme()).files.getValue("index.html"))
    }

    @Test fun `head with attributes in capitals`() {
        assertEquals("""<HEAD lang="hi">$link</HEAD>""", styled(app("""<HEAD lang="hi"></HEAD>"""), Theme()).files.getValue("index.html"))
    }

    @Test fun `dark theme defines error inside its dark block`() {
        val css = styled(app("<body></body>"), Theme(mode = "dark")).files.getValue(BASE_CSS_NAME)
        assertTrue(css.contains(Regex(""":root \{[^}]*--bg: #0f172a[^}]*--error: #fca5a5""")))
        assertTrue(css.contains("--on-accent"))
    }

    @Test fun `checkboxes radios and ranges keep their own width`() {
        val css = styled(app("<body></body>"), Theme()).files.getValue(BASE_CSS_NAME)
        assertTrue(css.contains("input:not([type=checkbox]):not([type=radio]):not([type=range])"))
        assertTrue(css.contains("width: 24px"))
    }
}
