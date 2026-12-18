package dev.toli.crew.runtime

import dev.toli.core.job.TraceRole
import dev.toli.core.job.traceOf
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceExportTest {
    private val run = File("../bench/results/2026-12-18-codex-oneplus-40b651b")
    private fun lines(name: String) = File(run, "$name.jsonl").readLines().filter { it.isNotEmpty() }
    private val words = TraceWords(
        "en", "Agent steps", "intact", { "broken at $it" }, "Total", "Model", "Test", "Rounds", "Versions", "Proved", { a, b -> "$a of $b" },
        { r, lane -> if (r == TraceRole.LANE) "Lane $lane" else r.name }, { h, n -> "v $h $n" }, { it }, { "${it / 1000} s" }, { it },
    )

    @Test fun theTextHasTheChainLineThenTheTotalsThenEveryStepInOrder() {
        val t = traceOf(lines("meds-18"))
        val out = traceText(t, words).lines()
        assertEquals(listOf("Agent steps", "intact"), out.take(2))
        assertEquals(listOf("Total: 88 s", "Model: 79 s", "Test: 8 s", "Rounds: 1", "Versions: 2", "Proved: 5 of 5"), out.drop(3).take(6))
        val heads = out.filter { Regex("""^\d+:\d\d  """).containsMatchIn(it) }
        assertEquals(t.steps.size, heads.size)
        assertTrue(heads[6], heads[6].startsWith("1:25  Lane 0 (OnePlus 10T 5G (OnePlus CPH2413))  Wrote a fix in lane 0 of round 1"))
        assertTrue(out.any { it.trim() == "codex · 5 s · v 25cba3f 2" })
    }

    @Test fun theHtmlIsOneFileWithNoScriptAndNoOutsideAddress() {
        val html = traceHtml(traceOf(lines("fees-02")), words)
        assertTrue(html.startsWith("<!doctype html>"))
        assertTrue(html.contains("default-src 'none'"))
        assertFalse(Regex("<script|<link|<img|src=|href=|https?:", RegexOption.IGNORE_CASE).containsMatchIn(html))
        assertEquals(6, Regex("<li>").findAll(html).count())
        assertTrue(html.contains("Tested the app: 4 of 4 checks passed"))
    }

    @Test fun textFromTheLogIsEscaped() {
        val l = lines("fees-02").toMutableList()
        l[0] = l[0].replace("A fee tracker", "<script>alert(1)</script> & \\\"x\\\"")
        val html = traceHtml(traceOf(l), words)
        assertFalse(html.contains("<script>"))
        assertTrue(html, html.contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; &quot;x&quot;"))
        assertTrue(html.contains("broken at 2")) // the edit also broke the chain, and the page says so
        assertTrue(traceText(traceOf(l), words).contains("broken at 2"))
    }

    /** On a crew, phones work at the same time (a fix race has a lane on each), so model time added up over every phone can pass the total time: the line says it adds up every phone. */
    @Test fun theModelLineSaysItIsASum() {
        val said = mapOf("values" to "Model time, all phones added up", "values-hi" to "मॉडल का समय, सभी फ़ोनों का जोड़")
        val names = said.keys.associateWith { dir -> Regex("<string name=\"([^\"]+)\"").findAll(File("src/main/res/$dir/strings.xml").readText()).map { it.groupValues[1] }.toList() }
        for ((dir, words) in said) {
            val line = File("src/main/res/$dir/strings.xml").readLines().single { "\"trace_model_time\"" in it }
            assertTrue(line, ">$words<" in line)
        }
        assertTrue(names.getValue("values").size > 300)
        assertEquals("each string once, in both languages", names.getValue("values").sorted(), names.getValue("values-hi").sorted())
        assertEquals(names.getValue("values").size, names.getValue("values").toSet().size)
    }
}
