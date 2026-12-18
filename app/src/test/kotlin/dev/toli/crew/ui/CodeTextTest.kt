package dev.toli.crew.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun words(file: String, text: String) = highlight(file, text).map { it.tok to text.substring(it.start, it.end) }

class CodeTextTest {
    @Test fun htmlTagsAttributesStringsAndComments() {
        val html = """<!-- hi --><div class="a b" id='x'>text "plain"</div>"""
        val got = words("index.html", html)
        assertEquals(Tok.COMMENT to "<!-- hi -->", got[0])
        assertTrue(Tok.TAG to "<div" in got)
        assertTrue(Tok.ATTR to "class" in got)
        assertTrue(Tok.STRING to "\"a b\"" in got)
        assertTrue(Tok.STRING to "'x'" in got)
        assertTrue(Tok.TAG to "</div" in got)
        assertTrue("text in the page is not a string", got.none { it.second.contains("plain") })
    }

    @Test fun jsKeywordsStringsAndComments() {
        val js = "const a = 'let';\n// return me\nif (a) { return \"x\"; } /* new */"
        val got = words("app.js", js)
        assertTrue(Tok.KEYWORD to "const" in got)
        assertTrue(Tok.STRING to "'let'" in got)
        assertTrue(Tok.COMMENT to "// return me" in got)
        assertTrue(Tok.KEYWORD to "if" in got)
        assertTrue(Tok.KEYWORD to "return" in got)
        assertTrue(Tok.COMMENT to "/* new */" in got)
        assertEquals("a word inside a string or comment is not a keyword", 3, got.count { it.first == Tok.KEYWORD })
    }

    @Test fun cssCommentsStringsAndAtRules() {
        val css = "/* c */ @media (x) { a::after { content: \"y\"; } }"
        val got = words("style.css", css)
        assertEquals(listOf(Tok.COMMENT to "/* c */", Tok.KEYWORD to "@media", Tok.STRING to "\"y\""), got)
    }

    @Test fun otherFilesAndSortedSpans() {
        assertEquals(emptyList<Span>(), highlight("notes.txt", "const x"))
        for ((file, text) in listOf("app.js" to "let a = \"b\"; // c\nvar d", "index.html" to "<!-- c --><a href=\"x\" id='y'>t</a><p class=z>")) {
            val spans = highlight(file, text)
            assertTrue("$file has spans", spans.size > 2)
            assertTrue("$file spans are in order and apart", spans.zipWithNext().all { (x, y) -> x.end <= y.start })
        }
    }

    @Test fun versionDiffCountsPerFile() {
        val old = mapOf("index.html" to "a\nb\nc", "app.js" to "same", "gone.css" to "x\ny")
        val new = mapOf("index.html" to "a\nB\nc", "app.js" to "same", "new.js" to "1\n2\n3")
        val d = versionDiff(old, new).associateBy { it.name }
        assertEquals(setOf("index.html", "gone.css", "new.js"), d.keys)
        assertEquals(1 to 1, d.getValue("index.html").let { it.added to it.removed })
        assertEquals(0 to 2, d.getValue("gone.css").let { it.added to it.removed })
        assertEquals(3 to 0, d.getValue("new.js").let { it.added to it.removed })
        assertTrue(d.getValue("new.js").lines.all { it.kind == '+' })
    }

    @Test fun versionDiffOfEqualBundlesIsEmpty() = assertEquals(emptyList<FileDiff>(), versionDiff(mapOf("index.html" to "a"), mapOf("index.html" to "a")))

    @Test fun symbolGoesAtTheCursorAndReplacesTheSelection() {
        assertEquals("ab{cd" to 3, insertAt("abcd", 2, 2, "{"))
        assertEquals("a(d" to 2, insertAt("abcd", 1, 3, "("))
        assertEquals("a(d" to 2, insertAt("abcd", 3, 1, "("))
        assertEquals("  x" to 2, insertAt("x", 0, 0, "  "))
    }
}
