package dev.toli.core.agent

import dev.toli.core.job.AppBundle
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReplyReaderTest {
    private fun read(reply: String) = ReplyReader().apply { feed(reply); finish() }
    private val html = "<!doctype html>\n<title>x</title>"
    private val want = mapOf("index.html" to "$html\n", "app.js" to "let a = 1\n")

    private val forms = mapOf(
        "as asked" to "TITLE: Split\nPLAN:\n- one\n- two\n=== index.html\n$html\n=== app.js\nlet a = 1\n=== END",
        "no end line" to "=== index.html\n$html\n=== app.js\nlet a = 1",
        "closed markers" to "=== index.html ===\n$html\n\n=== app.js ===\nlet a = 1\n=== END ===",
        "file word and path" to "=== FILE: src/Index.html\n$html\n=== file: ./app.js\nlet a = 1\n",
        "fences inside markers" to "=== index.html\n```html\n$html\n```\n=== app.js\n```js\nlet a = 1\n```\n=== END",
        "markdown headings" to "Here you go.\n### index.html\n```html\n$html\n```\nAnd the script:\n### `app.js`\n```javascript\nlet a = 1\n```\nEnjoy!",
        "bold names" to "**index.html**\n```\n$html\n```\n**app.js:**\n```\nlet a = 1\n```",
        "fences only" to "```html\n$html\n```\n```js\nlet a = 1\n```",
        "name in the fence" to "```html index.html\n$html\n```\n```js:app.js\nlet a = 1\n```",
        "windows line ends" to "=== index.html\n$html\n=== app.js\nlet a = 1\n".replace("\n", "\r\n"),
        "starts with the page itself" to "$html\n=== app.js\nlet a = 1",
        "headings without fences" to "## index.html\n$html\n## app.js\nlet a = 1",
    )

    @Test fun `every form gives the same files`() = forms.forEach { (name, reply) -> assertEquals(want, read(reply).files.toMap(), name) }

    @Test fun `pieces of any size give the same result`() {
        val random = Random(7)
        for ((name, reply) in forms) repeat(20) {
            val reader = ReplyReader()
            var at = 0
            while (at < reply.length) { val n = random.nextInt(1, 9).coerceAtMost(reply.length - at); reader.feed(reply.substring(at, at + n)); at += n }
            assertEquals(want, reader.finish().files.toMap(), name)
        }
    }

    @Test fun `title, plan and the file being written are visible while it streams`() {
        val reader = ReplyReader()
        reader.feed("**TITLE:** Hostel split\nPLAN:\n- Add people\n2) Split costs\n\n=== index.html\n<p>\n=== app.js\nlet a = 1\nlet b")
        assertEquals("Hostel split", reader.title)
        assertEquals(listOf("Add people", "Split costs"), reader.plan)
        assertEquals("app.js", reader.file)
        assertEquals("let a = 1\nlet b", reader.tail())
        assertEquals(setOf("index.html"), reader.files.keys)
    }

    private val base = AppBundle(mapOf("index.html" to "<body>\n<script src=\"app.js\"></script>\n</body>\n", "app.js" to "function f() {\n    return 1\n}\nf()\n"))
    private fun block(find: String, replace: String) = "<<<<<<< FIND\n$find\n=======\n$replace\n>>>>>>> REPLACE\n"
    private fun patched(js: String) = applyReply(base, read("NOTE: n\n=== app.js\n$js=== END").files)

    @Test fun `a block replaces its lines`() = assertEquals("function f() {\n    return 2\n}\nf()\n", patched(block("    return 1", "    return 2")).bundle.files["app.js"])

    @Test fun `indentation does not matter and several blocks apply in order`() =
        assertEquals("function f() {\nreturn 2\n}\ng()\n", patched(block("return 1", "return 2") + block("f()", "g()")).bundle.files["app.js"])

    @Test fun `talk between two blocks is left out`() = // a real answer of the model on the phone: first a block that changes nothing, then the cause, then the fix
        assertEquals("function f() {\n    return 2\n}\nf()\n", patched(block("f()", "f()") + "The issue was that `f` gave the wrong number. I changed it.\n\n=== app.js\n" + block("    return 1", "    return 2")).bundle.files["app.js"])

    @Test fun `an empty replacement deletes lines`() = assertEquals("function f() {\n}\nf()\n", patched("<<<<<<< SEARCH\nreturn 1\n=======\n>>>>>>> REPLACE\n").bundle.files["app.js"])

    @Test fun `blocks that do not fit leave the file alone and name it`() {
        val twice = AppBundle(base.files + ("app.js" to "f()\nf()\n"))
        assertEquals(listOf("app.js"), applyReply(twice, read("=== app.js\n" + block("f()", "g()")).files).unmatched, "two matches")
        for (bad in listOf(block("return 9", "x"), block("", "x"), "<<<<<<< FIND\nreturn 1\n=======\nreturn 2\n", block("return 1", "return 2") + block("nope", "x"), "// ... rest of the code stays the same\nf()\n")) {
            val result = patched(bad)
            assertEquals(listOf("app.js"), result.unmatched, bad)
            assertEquals(base.files["app.js"], result.bundle.files["app.js"], bad)
        }
    }

    @Test fun `a whole file replaces the old one`() = assertEquals("g()\n", patched("g()\n").bundle.files["app.js"])

    @Test fun `forgotten links are added once`() {
        val app = applyReply(null, mapOf("index.html" to "<head></head><body><p></p></body>", "style.css" to "p{}", "app.js" to "1")).bundle
        val html = app.files.getValue("index.html")
        assertTrue(html.indexOf("style.css") in 0..html.indexOf("</head>"), html)
        assertTrue(html.indexOf("app.js") in html.indexOf("<p>")..html.indexOf("</body>"), html)
        assertEquals(app, applyReply(null, app.files).bundle)
    }
}
