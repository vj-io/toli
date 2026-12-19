package dev.toli.core.prove

import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class MutateTest {
    private val js = """
        let items = JSON.parse(localStorage.getItem('items') || '[]');
        const SHARE_BY = 3;
        function total() { let sum = 0; for (const i of items) sum += i.amount; return sum; }
        function shown(q) { return items.filter(i => i.name.includes(q)); }
        function save() { localStorage.setItem('items', JSON.stringify(items)); }
        $('add').addEventListener('click', () => { if (items.length === 0) hint(); items.push(read()); save(); localStorage.setItem('last', Date.now()); });
    """.trimIndent()
    private val app = AppBundle(mapOf("index.html" to "<p>Version 2 of 10</p><script src=\"app.js\"></script>", "app.js" to js, "style.css" to "p{margin:1px}"))

    @Test fun `six kinds, in a fixed order, each a real change to the code only`() {
        val all = mutants(app)
        assertEquals(listOf(SAVE, FILTER, MATH, COMPARE, NUMBER, CLICK), all.map { it.kind })
        assertEquals(all, mutants(app)) // deterministic
        all.forEach { m ->
            assertNotEquals(js, m.bundle.files.getValue("app.js"), m.kind)
            assertEquals(app.files - "app.js", m.bundle.files - "app.js", "only .js files change (${m.kind})")
        }
    }

    @Test fun `what each change does`() {
        val by = mutants(app).associate { it.kind to it.bundle.files.getValue("app.js") }
        // Saving: every setItem call keeps its arguments as a plain expression, so the code still runs and nothing is stored.
        assertFalse("localStorage.setItem(" in by.getValue(SAVE))
        assertTrue("{ void('items', JSON.stringify(items)); }" in by.getValue(SAVE))
        assertTrue("void('last', Date.now());" in by.getValue(SAVE))
        // Filtering: the first argument becomes a callback that keeps everything; the old one is filter's unused second argument.
        assertTrue("items.filter(() => true, i => i.name.includes(q))" in by.getValue(FILTER))
        // Sums: the first + or - with spaces round it (or += / -=) turns around.
        assertTrue("sum -= i.amount" in by.getValue(MATH))
        assertEquals(1, Regex("-=").findAll(by.getValue(MATH)).count())
        // Comparisons: the first === or !== turns around.
        assertTrue("items.length !== 0" in by.getValue(COMPARE))
        // Numbers: the first number in the code (not in a name, a colour or a test id) goes up by one.
        assertTrue("let sum = 1;" !in by.getValue(NUMBER) && "const SHARE_BY = 4;" in by.getValue(NUMBER))
        // Taps: the first click listener listens for an event that never comes.
        assertTrue("addEventListener('toli-never'" in by.getValue(CLICK))
    }

    @Test fun `an app with nothing to change gets no mutants, and names, colours and ids keep their digits`() {
        assertEquals(emptyList(), mutants(AppBundle(mapOf("index.html" to "<p>1 + 1 === 2</p>"))))
        assertEquals(emptyList(), mutants(AppBundle(mapOf("index.html" to "x", "app.js" to "h1.style.color = '#333'; show('item#2'); v2();"))))
        // Inside comments, strings, template literals and regular expressions nothing changes: no check could catch it.
        val quiet = "// a += 1 === b\nconst s = 'x === y + 2'; /* b - c */ t = `${'$'}{a} + b 3`; x = /\\d+ \\+ 4/; q = \"it's 5\";\n"
        assertEquals(emptyList(), mutants(AppBundle(mapOf("app.js" to quiet))))
        assertEquals(listOf(MATH), mutants(AppBundle(mapOf("app.js" to quiet + "n = n + k;"))).map { it.kind })
        assertEquals(listOf(NUMBER), mutants(AppBundle(mapOf("app.js" to "a.x = 2.5;"))).map { it.kind })
        assertEquals("a.x = 3.5;", mutants(AppBundle(mapOf("app.js" to "a.x = 2.5;"))).single().bundle.files["app.js"])
        assertEquals("b.addEventListener('input', f); c.addEventListener(\"toli-never\", go)",
            mutants(AppBundle(mapOf("app.js" to "b.addEventListener('input', f); c.addEventListener(\"click\", go)"))).single().bundle.files["app.js"])
        // An escaped quote does not end a string, a block comment may span lines, and a "/" taken for a regular expression hides one line at most.
        assertEquals(emptyList(), mutants(AppBundle(mapOf("app.js" to "s = 'it\\'s a + b'; /* note:\n n - k */ t = `a \\` + b`;"))))
        assertEquals(listOf(MATH), mutants(AppBundle(mapOf("app.js" to "x = a++ / y;\nn = n + k;"))).map { it.kind })
        // A template inside a template's ${'$'}{ }: its text stays hidden, the code around and inside the braces does not.
        val nested = "el.innerHTML = `<ul>${'$'}{items.map(i => `<li>${'$'}{i.n} - 1</li>`).join('')}</ul>`;\nn = n + k;"
        assertEquals("el.innerHTML = `<ul>${'$'}{items.map(i => `<li>${'$'}{i.n} - 1</li>`).join('')}</ul>`;\nn = n - k;",
            mutants(AppBundle(mapOf("app.js" to nested))).single { it.kind == MATH }.bundle.files["app.js"])
        assertEquals(listOf(MATH), mutants(AppBundle(mapOf("app.js" to nested))).map { it.kind })
        assertEquals("t = `${'$'}{ {a: 1}.a + b } x`;".replace("+", "-"), mutants(AppBundle(mapOf("app.js" to "t = `${'$'}{ {a: 1}.a + b } x`;"))).first { it.kind == MATH }.bundle.files["app.js"])
    }

    // ---- running them ----

    private fun check(id: String, vararg steps: Step) = Check(id, id, steps = steps.toList())
    /** A shop that saves and filters. The reload check passes only while the app saves; the search check passes only while it filters, and only when it has two rows. */
    private val reload = check("saved", Step.Type("name", "Asha"), Step.Tap("add"), Step.Reload, Step.ExpectCount("item", 1))
    private val search1 = check("search1", Step.Type("name", "Asha"), Step.Tap("add"), Step.Type("q", "As"), Step.ExpectCount("item", 1))
    private val search2 = check("search2", Step.Type("name", "Asha"), Step.Tap("add"), Step.Type("name", "Bilal"), Step.Tap("add"), Step.Type("q", "As"), Step.ExpectCount("item", 1))
    private val shop = AppBundle(mapOf("index.html" to "<script src=app.js></script>", "app.js" to "save = () => localStorage.setItem('k', v);\nshow = () => items.filter(i => i.name.includes(q));"))

    /** Judges each check by what the app text still does. [loadErrors] makes a load report an error when the text contains it. */
    private class TextDriver(val time: TestTimeSource? = null, val loadErrors: String? = null, val runErrors: String? = null, val awayAfter: Int = Int.MAX_VALUE, val hangOn: String? = null, val throwOn: String? = null) : AppDriver {
        var text = ""; val loads = ArrayList<String>(); var runs = 0; val events = ArrayList<String>()
        override suspend fun load(bundle: AppBundle): LoadReport {
            if (loads.size >= awayAfter) throw NoScreen()
            text = bundle.files.getValue("app.js"); loads += text; events += "load"; time?.plusAssign(1.seconds)
            return LoadReport(1, if (loadErrors != null && loadErrors in text) listOf("SyntaxError") else emptyList())
        }
        override suspend fun run(check: Check): Outcome {
            runs++; time?.plusAssign(10.seconds)
            if (hangOn != null && hangOn in text) awaitCancellation()
            if (throwOn != null && throwOn in text) error("the check could not run")
            val saves = "localStorage.setItem(" in text
            val filters = "filter(() => true" !in text
            val pass = when (check.id) { "saved" -> saves; "search2" -> filters; else -> true }
            val errors = if (runErrors != null && runErrors in text) listOf("TypeError") else emptyList()
            return Outcome(CheckResult(check.id, pass), ByteArray(1), errors)
        }
        override suspend fun screenshot() = ByteArray(0).also { events += "shot" }
        override suspend fun metrics() = Metrics(1).also { events += "metrics" }
    }

    private suspend fun TextDriver.proof(checks: List<Check>, time: TestTimeSource? = null) =
        prove(shop, checks, "n", "Phone", shop.hash, { "h" }, time ?: TestTimeSource()) { _, _ -> }

    @Test fun `positive control - weak checks let the planted breakages through, strong checks catch them`() = runTest {
        val weak = TextDriver().proof(listOf(search1))
        assertEquals(Strength(tried = 2, caught = 0, missed = listOf(SAVE, FILTER)), weak.strength)
        val strong = TextDriver().proof(listOf(reload, search2))
        assertEquals(Strength(tried = 2, caught = 2), strong.strength)
    }

    @Test fun `each mutant stops at its first failing check`() = runTest {
        val d = TextDriver()
        d.proof(listOf(reload, search2, search1))
        // 3 checks on the app; the save mutant fails the first check; the filter mutant passes "saved" and fails "search2".
        assertEquals(3 + 1 + 2, d.runs)
    }

    @Test fun `a mutant that breaks loading is not counted, an error while a check runs is caught, and the real app is loaded again at the end`() = runTest {
        val noLoad = TextDriver(loadErrors = "() => true").proof(listOf(reload))
        assertEquals(Strength(tried = 1, caught = 1), noLoad.strength)
        val d = TextDriver(runErrors = "() => true")
        assertEquals(Strength(tried = 2, caught = 2), d.proof(listOf(reload)).strength)
        assertEquals(shop.files.getValue("app.js"), d.loads.last())
        assertEquals(Strength(tried = 2, caught = 2), TextDriver(throwOn = "() => true").proof(listOf(reload)).strength, "a check that cannot run on a copy has caught it")
    }

    @Test fun `mutant runs leave the proof as it was - no live results, no kept screenshots, no errors, measured before`() = runTest {
        val d = TextDriver(runErrors = "() => true")
        var heard = 0; var kept = 0
        val p = d.prove(shop, listOf(reload, search2), "n", "Phone", shop.hash, { kept++; "h" }, TestTimeSource()) { _, _ -> heard++ }
        assertEquals(Strength(tried = 2, caught = 2), p.strength)
        assertEquals(2, heard) // one per check of the real app
        assertEquals(3, kept) // two check screenshots and the final one
        assertTrue(p.pass); assertEquals(emptyList(), p.consoleErrors)
        assertEquals(listOf("load", "shot", "metrics", "load"), d.events.take(4))
    }

    @Test fun `a mutant that never finishes is cut off at the limit, counted as skipped, and the real app comes back`() = runTest {
        val d = TextDriver(hangOn = "void(")
        val p = d.prove(shop, listOf(reload), "n", "Phone", shop.hash, { "h" }, TestTimeSource()) { _, _ -> }
        assertEquals(Strength(tried = 0, caught = 0, skipped = 2), p.strength)
        assertEquals(shop.files.getValue("app.js"), d.loads.last())
    }

    @Test fun `a failing proof gets no strength and runs no mutants`() = runTest {
        val d = TextDriver()
        val p = d.prove(AppBundle(shop.files + ("app.js" to "show = () => items.filter(() => true, i => i)")), listOf(search2), "n", "Phone", "v", { "h" }, TestTimeSource()) { _, _ -> }
        assertFalse(p.pass); assertNull(p.strength); assertEquals(1, d.loads.size)
    }

    @Test fun `mutants stop when the next one might not finish in time, and the rest are counted as not tried`() = runTest {
        val clock = TestTimeSource()
        val slow = List(7) { check("c$it") } // one run of the app: 1 s load + 70 s of checks; started at 0, so one mutant fits before 150 s
        val p = TextDriver(clock).proof(slow, clock)
        assertEquals(Strength(tried = 1, caught = 0, missed = listOf(SAVE), skipped = 1), p.strength)
    }

    @Test fun `when Toli leaves the screen during mutants the proof keeps what was found`() = runTest {
        val p = TextDriver(awayAfter = 2).proof(listOf(reload))
        assertTrue(p.pass)
        assertEquals(Strength(tried = 1, caught = 1, skipped = 1), p.strength)
    }

    @Test fun `a proof without strength is written exactly as before, so older log lines keep their hash`() {
        val p = Proof("v", "n", "Phone", listOf(CheckResult("c", true)), Metrics(1))
        assertFalse("strength" in ToliJson.encodeToString(Proof.serializer(), p))
        val with = p.copy(strength = Strength(6, 5, listOf(SAVE)))
        val text = ToliJson.encodeToString(Proof.serializer(), with)
        assertTrue("strength" in text)
        assertEquals(with, ToliJson.decodeFromString(Proof.serializer(), text))
    }
}
