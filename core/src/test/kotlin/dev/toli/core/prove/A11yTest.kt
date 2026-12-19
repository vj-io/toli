package dev.toli.core.prove

import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.job.Theme
import dev.toli.core.job.baseCss
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class A11yTest {
    private val white = listOf(255.0, 255.0, 255.0, 1.0)
    private val grey = listOf(187.0, 187.0, 187.0, 1.0) // #bbb
    private val black = listOf(0.0, 0.0, 0.0, 1.0)
    private val teal = listOf(15.0, 118.0, 110.0, 1.0) // toli.css teal accent
    /** The planted fault of the phone test: height 24px, font 10px, #bbb on white. */
    private val planted = Seen("save-btn", w = 120.0, h = 24.0, font = 10.0, name = "Save", fg = grey, bg = listOf(white))
    /** A button as toli.css draws it: 44px tall, 16px, white on the teal accent. */
    private val good = Seen("save-btn", w = 120.0, h = 44.0, font = 16.0, bold = true, name = "Save", fg = white, bg = listOf(teal))

    private fun rules(vararg s: Seen, scale: Double = 1.0) = judge(s.toList(), scale).problems.map { it.rule }

    @Test fun `the planted button has exactly three problems, with what was measured`() {
        val r = judge(listOf(planted), 1.0)
        assertEquals(1, r.checked)
        assertEquals(listOf("size", "text", "contrast"), r.problems.map { it.rule })
        assertEquals(listOf(24.0, 10.0, 1.92), r.problems.map { it.got })
        assertEquals(listOf(44.0, 14.0, 4.5), r.problems.map { it.need })
        assertTrue(r.problems.all { it.target == "save-btn" })
    }

    @Test fun `a button as the built-in stylesheet draws it has none`() {
        val r = judge(listOf(good), 1.0)
        assertEquals(1, r.checked)
        assertEquals(emptyList(), r.problems)
        assertEquals(0, r.unmeasured)
    }

    @Test fun `size is measured in dp, on its shorter side, and 44 is enough`() {
        assertEquals(listOf("size"), rules(good.copy(h = 43.9)))
        assertEquals(listOf("size"), rules(good.copy(w = 30.0)))
        assertEquals(emptyList(), rules(good.copy(h = 44.0)))
        assertEquals(emptyList(), rules(good.copy(h = 22.0), scale = 2.0), "22 css px on a page drawn at twice the size is 44 dp")
        assertEquals(listOf("size", "text"), rules(good, scale = 0.5), "a page drawn at half the size")
    }

    @Test fun `text under 14 dp is too small, 14 is enough`() {
        assertEquals(listOf("text"), rules(good.copy(font = 13.5)))
        assertEquals(emptyList(), rules(good.copy(font = 14.0)))
    }

    @Test fun `a control without a name is caught, any name passes`() {
        assertEquals(listOf("name"), rules(good.copy(name = "")))
        assertEquals(listOf("name"), rules(good.copy(name = "  ")))
        assertEquals(emptyList(), rules(good.copy(name = "Add")))
    }

    @Test fun `contrast needs 4·5 to 1, or 3 to 1 for large text`() {
        val mid = listOf(130.0, 130.0, 130.0, 1.0) // about 3.9 to 1 on white
        assertEquals(listOf("contrast"), rules(good.copy(fg = mid, bg = listOf(white))))
        assertEquals(emptyList(), rules(good.copy(fg = mid, bg = listOf(white), font = 24.0)))
        assertEquals(emptyList(), rules(good.copy(fg = mid, bg = listOf(white), font = 19.0, bold = true)), "bold from 18.66")
        assertEquals(listOf("contrast"), rules(good.copy(fg = mid, bg = listOf(white), font = 19.0, bold = false)))
        assertEquals(emptyList(), rules(good.copy(fg = black, bg = listOf(white))))
    }

    @Test fun `see-through backgrounds are laid over each other, over white at the end`() {
        val halfBlack = listOf(0.0, 0.0, 0.0, 0.5)
        // Black text on half-black over white reads on grey (5.3 to 1); taken as solid black it would be 1 to 1.
        assertEquals(emptyList(), rules(good.copy(fg = black, bg = listOf(halfBlack))))
        assertEquals(listOf("contrast"), rules(good.copy(fg = black, bg = listOf(halfBlack, black))))
        assertEquals(listOf("contrast"), rules(good.copy(fg = grey, bg = emptyList())), "nothing behind: the page is white")
        assertEquals(listOf("contrast"), rules(good.copy(fg = listOf(0.0, 0.0, 0.0, 0.2), bg = listOf(white))), "see-through text is laid over its background")
    }

    @Test fun `colours that cannot be read are counted as not measured, never as a problem`() {
        val image = judge(listOf(planted.copy(bg = null)), 1.0)
        assertEquals(listOf("size", "text"), image.problems.map { it.rule })
        assertEquals(1, image.unmeasured)
        assertEquals(1, judge(listOf(good.copy(fg = null)), 1.0).unmeasured)
    }

    @Test fun `a control without text, like a checkbox, is judged on size and name only`() {
        val box = Seen("done", w = 24.0, h = 24.0, text = false, name = "Done", fg = grey, bg = listOf(white), font = 10.0)
        assertEquals(listOf("size"), rules(box))
    }

    @Test fun `the fix request names every element and the size it needs, and nothing when there is nothing to fix`() {
        val r = judge(listOf(planted, good.copy(id = "name-box", name = "")), 1.0)
        val ask = fixRequest(r.problems)!!
        assertContains(ask, "save-btn at least 44 px tall")
        assertContains(ask, "text of save-btn at least 14 px")
        assertContains(ask, "text of save-btn a colour that stands out from its background, contrast at least 4.5 to 1")
        assertContains(ask, "name-box a label")
        assertContains(ask, "change nothing else")
        assertNull(fixRequest(emptyList()))
    }

    @Test fun `the probe's answer is read with the phone's density`() {
        val answer = """{"dpr":2.75,"els":[{"id":"save-btn","w":120,"h":24,"font":10,"bold":false,"text":true,"name":"Save","fg":[187,187,187,1],"bg":[[255,255,255,1]]}]}"""
        assertEquals(listOf(24.0, 10.0, 1.92), readA11y(answer, density = 2.75f)!!.problems.map { it.got })
        assertEquals(emptyList(), readA11y(answer, density = 1.375f)!!.problems.filter { it.rule != "contrast" }, "drawn at twice the size")
        assertNull(readA11y("null", 2.75f))
        assertNull(readA11y("""{"dpr":2}""", 2.75f))
    }

    @Test fun `a value that shows as 44 never fails 44, at the densities of the OnePlus and the Galaxy`() {
        // The page lays out in 1/64 px: a 44 px box can be measured as 43.984375, and 13.98 px text is 14 px text.
        for (density in listOf(2.55f, 2.8125f)) {
            val answer = """{"dpr":$density,"els":[{"id":"bill-amount","w":43.984375,"h":43.984375,"font":13.98,"bold":false,"text":true,"name":"Bill","fg":[0,0,0,1],"bg":[[255,255,255,1]]}]}"""
            assertEquals(emptyList(), readA11y(answer, density)!!.problems, "density $density")
        }
        assertEquals(listOf("size"), rules(Seen("a", 43.9, 60.0, name = "a", fg = listOf(0.0, 0.0, 0.0, 1.0), bg = listOf(listOf(255.0, 255.0, 255.0, 1.0)))), "43.9 shows as 43.9")
    }

    /** tools/a11y_check.py draws its pages with this copy of the built-in stylesheet, as every proof does. */
    @Test fun `the browser check uses the built-in stylesheet as it is`() {
        val now = baseCss(Theme())
        val copy = javaClass.getResource("/toli-base.css")?.readText()
        if (copy != now) java.io.File("build/toli-base.css").writeText(now)
        assertEquals(now, copy, "copy core/build/toli-base.css to core/src/test/resources/toli-base.css and run tools/a11y_check.py again")
    }

    /** Answers that a11y.js gave in headless Chromium (tools/a11y_check.py), on a screen of density 2.75. */
    private fun captured(name: String) = readA11y(checkNotNull(javaClass.getResource("/a11y-$name.json")).readText(), 2.75f)!!

    @Test fun `what the probe read in a real browser is judged as the phone test expects`() {
        val planted = captured("planted")
        assertEquals(listOf("size", "text", "contrast"), planted.problems.map { it.rule })
        assertEquals(listOf(24.0, 10.0, 1.92), planted.problems.map { it.got })
        val good = captured("good")
        assertEquals(2, good.checked)
        assertEquals(emptyList(), good.problems)
        val hard = captured("hard")
        assertEquals(listOf("nameless" to "name"), hard.problems.map { it.target to it.rule })
        assertEquals(2, hard.unmeasured, "a gradient and an oklch colour are not measured")
    }

    /** Apps a model built (the example jobs and the splitter test app), read in a browser with toli.css. Shows what a stock app gets, not a target. */
    @Test fun `apps a model built are judged without surprises`() {
        val apps = ToliJson.parseToJsonElement(checkNotNull(javaClass.getResource("/a11y-apps.json")).readText()) as kotlinx.serialization.json.JsonObject
        val seen = apps.mapValues { (_, v) -> readA11y(v.toString(), 2.75f)!! }
        println(seen.map { (k, v) -> "$k: ${v.checked} controls, ${v.problems.map { "${it.target} ${it.rule} ${it.got}" }}, ${v.unmeasured} not measured" }.joinToString("\n"))
        assertEquals(EXPECTED_APPS, seen.mapValues { (_, v) -> v.problems.map { "${it.target} ${it.rule}" } })
    }

    @Test fun `a proof without a measurement hashes as before, and one with it keeps it`() {
        // The literal was taken at f66496f, before Proof had the a11y field: older log lines must keep their hash.
        val proof = Proof("v1", "a", "Pixel", listOf(CheckResult("c1", true, ms = 5)), Metrics(10, density = 2.5f), emptyList(), "s")
        assertEquals("384fce6750c4dc5d7b232b08d9ba1d3b652ecd6c1574f35b0946777796729d4d", LogEntry("j", 3, 0, 7, "a", "p", JobEvent.Proved(proof)).hash)
        assertFalse("a11y" in ToliJson.encodeToString(Proof.serializer(), proof))
        val measured = proof.copy(a11y = judge(listOf(planted), 1.0))
        assertEquals(measured, ToliJson.decodeFromString(Proof.serializer(), ToliJson.encodeToString(Proof.serializer(), measured)))
        assertTrue(measured.pass, "advisory: problems do not fail the proof")
    }

    private class Driver(val a11y: () -> A11y?) : AppDriver {
        override suspend fun load(bundle: AppBundle) = LoadReport(5, emptyList())
        override suspend fun run(check: Check) = Outcome(CheckResult(check.id, true), null, emptyList())
        override suspend fun screenshot() = ByteArray(1)
        override suspend fun metrics() = Metrics(5)
        override suspend fun a11y() = a11y.invoke()
    }

    @Test fun `the prover puts the measurement in the proof, and a failed measurement changes nothing else`() = runBlocking {
        val check = Check("c1", "t", steps = listOf(Step.ExpectVisible("a")))
        suspend fun prove(d: AppDriver) = d.prove(AppBundle(mapOf("index.html" to "")), listOf(check), "a", "Pixel", "v1", { "s" }) { _, _ -> }
        val r = judge(listOf(planted), 1.0)
        assertEquals(r, prove(Driver { r }).a11y)
        val broken = prove(Driver { error("the page froze") })
        assertNull(broken.a11y)
        assertTrue(broken.pass)
        assertEquals(prove(Driver { null }), broken)
    }

    private companion object { val EXPECTED_APPS = listOf("example-440bf939", "example-9745e2be", "example-c4d81417", "splitter").associateWith { emptyList<String>() } }
}
