package dev.toli.crew.runtime

import android.app.ActivityManager
import android.graphics.BitmapFactory
import android.os.Debug
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.get
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Theme
import dev.toli.core.job.styled
import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.Step.*
import dev.toli.core.model.LocalModels
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import dev.toli.core.prove.Outcome
import dev.toli.crew.model.LocalModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebAppDriverTest {
    private lateinit var screen: ActivityScenario<RunActivity>
    private lateinit var driver: WebAppDriver
    private lateinit var stage: ViewGroup // kept, because asking the driver for its view takes it out of its place behind the screen

    @Before fun open() {
        screen = launchRun("test-host", "Host", page(""))
        screen.onActivity { driver = WebAppDriver(it); stage = driver.view as ViewGroup; it.setContentView(stage) }
    }

    @After fun shut() {
        model?.let { m ->
            val free = ActivityManager.MemoryInfo().also(InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ActivityManager::class.java)::getMemoryInfo)
            note("after ${name.methodName}: model loaded ${m.stats.value.loaded}, Toli ${Debug.getPss() / 1024} MB, phone ${free.availMem shr 20} MB free, short of memory ${free.lowMemory}")
        }
        runBlocking { driver.close() }; screen.close()
    }

    @get:Rule val name = TestName()

    /** With `-e toliModel E2B` every test runs while the model on this phone is in memory, as in a job without a computer. */
    companion object {
        private var model: LocalModel? = null
        @BeforeClass @JvmStatic fun loadModel() {
            if (InstrumentationRegistry.getArguments().getString("toliModel") != "E2B") return
            model = LocalModel(InstrumentationRegistry.getInstrumentation().targetContext, LocalModels.E2B)
            runBlocking { model!!.stream(ModelRequest("Answer briefly.", listOf(ModelMessage("user", "Say hello.")), maxTokens = 8)).collect {} }
            note("model: ${model!!.stats.value}")
        }
        @AfterClass @JvmStatic fun dropModel() { model?.unload() }
    }

    private fun run(app: AppBundle, vararg steps: Step): Outcome = runBlocking { driver.load(app); driver.run(Check("c", "check", steps = steps.toList())) }
    private fun web() = stage.getChildAt(0) as WebView
    private suspend fun ask(code: String): String = withContext(Dispatchers.Main) { suspendCancellableCoroutine { c -> web().evaluateJavascript(code) { c.resume(it) } } }

    private fun Outcome.passes(errors: List<String> = emptyList()) {
        assertTrue("${result.expected} / ${result.got}", result.pass)
        assertNull(result.failedStep); assertNull(result.expected); assertNull(result.got); assertNull(result.page)
        assertEquals(errors, consoleErrors)
        assertNotNull(shot)
    }

    private fun Outcome.fails(step: Int?, expected: String, got: String) {
        assertFalse("The check passed", result.pass)
        assertEquals(listOf(step, expected, got), listOf(result.failedStep, result.expected, result.got))
    }

    private fun stillWorks() = run(fixture("wrong.html"), Type("amount", "1200"), Tap("add"), ExpectNumber("share", 600.0)).passes()

    // ---- apps that work or do not ----

    @Test fun aRightSplitterPasses(): Unit = run(
        fixture("splitter"),
        ExpectVisible("empty"), Type("what", "Dinner"), Type("amount", "1250.75"), Select("payer", "Bilal"), Select("shared", "false"), Tap("add"),
        ExpectNumber("total", 1250.75), ExpectNumber("share", 416.92), ExpectCount("item", 1), ExpectText("item#1", "Dinner: ₹ 1,250.75, paid by bilal, not shared"),
        ExpectHidden("details"), Tap("details-toggle"), ExpectVisible("details"), Reload, ExpectCount("item", 1), ExpectHidden("empty"),
    ).passes()

    @Test fun wrongArithmeticFailsWithBothNumbers(): Unit =
        run(fixture("wrong.html"), Type("amount", "1200"), Tap("add"), ExpectNumber("share", 400.0)).fails(2, "“share” shows 400", "It shows 600 (“₹600.00”)")

    @Test fun aCoveredButtonFails(): Unit = run(fixture("covered.html"), Tap("save")).fails(0, "“save” can be tapped", "It is covered by “cookie-note”")

    @Test fun switchedOffSmallHiddenAndMissingThingsFail() {
        val app = fixture("disabled.html")
        run(app, Tap("save")).fails(0, "“save” can be tapped", "It is switched off")
        run(app, Tap("tiny")).fails(0, "“tiny” can be tapped", "It is too small to tap (6 by 6)")
        run(app, Tap("ghost")).fails(0, "“ghost” can be tapped", "It is on the page but hidden")
        run(app, Tap("nothing")).fails(0, "“nothing” can be tapped", "It is not on the page")
        run(app, ExpectVisible("ghost")).fails(0, "“ghost” is visible", "It is on the page but hidden")
        run(app, ExpectHidden("state")).fails(0, "“state” is hidden", "It is still visible")
        run(app, ExpectCount("state", 2)).fails(0, "“state” appears 2 times", "It shows 1")
        run(app, ExpectText("state", "Ready")).fails(0, "“state” shows “Ready”", "It shows “Waiting”")
        run(app, ExpectCount("ghost", 0), ExpectHidden("ghost"), ExpectHidden("nothing"), Tap("later"), ExpectText("state", "done")).passes() // "later" becomes ready after 0.7 s
    }

    /** The phone test of the accessibility advice, in the real web view: the planted button and a plain button, both with toli.css as every proof has it. */
    @Test fun thePlantedButtonHasThreeAccessibilityProblemsAndAGoodOneNone() {
        runBlocking {
            driver.load(styled(page("""<button data-testid="save-btn" style="min-height:0;height:24px;font-size:10px;color:#bbb;background:#fff">Save</button>"""), Theme()))
            val bad = checkNotNull(driver.a11y())
            assertEquals(listOf("size", "text", "contrast"), bad.problems.map { it.rule })
            assertEquals(listOf(24.0, 10.0, 1.92), bad.problems.map { it.got })
            driver.load(styled(page("""<button data-testid="save-btn">Save</button>"""), Theme()))
            val good = checkNotNull(driver.a11y())
            assertEquals(1, good.checked)
            assertEquals(emptyList<Any>(), good.problems)
        }
    }

    @Test fun dataLostOnReloadFails(): Unit = run(fixture("forgets.html"), Type("note", "Milk"), Tap("add"), ExpectCount("item", 1), Reload, ExpectCount("item", 1))
        .fails(4, "“item” appears 1 times", "It shows 0")

    @Test fun numbersOfEveryFormat() {
        run(
            fixture("numbers.html"), ExpectNumber("indian", 125000.50), ExpectNumber("western", 1250.75), ExpectNumber("spaced", 1234567.0),
            ExpectNumber("owed", -500.25), ExpectNumber("field", 1250.75), ExpectNumber("hindi", 125000.50), ExpectNumber("late", 42.0),
        ).passes()
        run(fixture("numbers.html"), ExpectNumber("indian", 125000.0)).fails(0, "“indian” shows 125000", "It shows 125000.5 (“₹1,25,000.50”)")
        run(fixture("numbers.html"), ExpectNumber("words", 1.0)).fails(0, "“words” shows 1", "It shows “none”, which has no number in it")
        for ((text, n) in listOf("3 people owe 40" to 3.0, "1,25" to 1.0, "Day-5" to 5.0, "₹-7" to -7.0, "− 8" to -8.0, "Rs.500" to 500.0, "0.5%" to 0.5, ".5" to 0.5, "1,2,3" to 1.0, "" to null))
            assertEquals(text, n, firstNumber(text))
    }

    @Test fun rowsCountFromOne() {
        val app = page("<p data-testid=trip-row>Goa 900</p><p data-testid=trip-row>Pune 450</p>")
        run(app, ExpectText("trip-row#1", "Goa 900"), ExpectText("trip-row#2", "Pune 450"), ExpectNumber("trip-row#2", 450.0), ExpectText("trip-row", "Goa"), ExpectText("trip-row", "Pune")).passes()
        run(app, ExpectText("trip-row", "Delhi")).fails(0, "“trip-row” shows “Delhi”", "It shows “Goa 900 | Pune 450”")
        run(app, ExpectVisible("trip-row#3")).fails(0, "“trip-row#3” is visible", "It is not on the page")
        run(app, ExpectVisible("trip-row#0")).fails(0, "“trip-row#0” is visible", "It is not on the page")
    }

    /** Small models sometimes give an element only an id. A plain name then finds it; rows still need test ids. */
    @Test fun anIdStandsInForAMissingTestId() {
        fun app(attr: String) = page("<input $attr=\"task-input\"><button $attr=\"add-task\">Add</button><ul></ul><p $attr=\"task-count\">0</p>" +
            "<script>document.querySelector('button').onclick = () => { const li = document.createElement('li'); li.textContent = document.querySelector('input').value; " +
            "document.querySelector('ul').append(li); document.querySelector('p').textContent = document.querySelectorAll('li').length; }</script>")
        val steps = arrayOf(Type("task-input", "Milk"), Tap("add-task"), ExpectNumber("task-count", 1.0), ExpectCount("task-count", 1), ExpectText("task-input", "Milk"))
        run(app("id"), *steps).passes()
        run(app("class"), *steps).fails(0, "“task-input” accepts “Milk”", "It is not on the page")
        run(app("id"), ExpectVisible("task-input#1")).fails(0, "“task-input#1” is visible", "It is not on the page")
    }

    /** "Paid" is not in "Unpaid" and "500" not in "₹1,500", but a letter next to a digit is an edge, as for expectNumber; spaces, case, digit scripts and grouping commas do not matter. */
    @Test fun textMatchesWholeWordsAndNumbers() {
        for ((page, wanted) in listOf("Rent ₹1,200" to "1200", "किराया ₹१२००" to "1200", "किराया ₹१२००" to "₹1,200", "Paid" to "paid", "Ravi Kumar" to "Ravi", "Total: ₹ 1,250.75" to "₹1,250.75",
            "₹500.00" to "500", "Dinner: ₹ 1,250.75, paid by bilal" to "paid by Bilal", "Paid!" to "Paid", "1,25,000" to "125000", "anything" to "", "Owes ₹-5" to "-5", "x15" to "15", "Asha300" to "Asha"))
            assertTrue("$wanted in $page", shows(page, wanted))
        for ((page, wanted) in listOf("Unpaid" to "Paid", "₹1500" to "500", "Ravindra" to "Ravi", "₹1,200.50" to "1200", "12.5" to "5", "1500" to "150", "Paid" to "Unpaid", "Asha300" to "Ash", "x150" to "15"))
            assertFalse("$wanted in $page", shows(page, wanted))
        run(page("<p data-testid=s>Unpaid</p>"), ExpectText("s", "Paid")).fails(0, "“s” shows “Paid”", "It shows “Unpaid”")
        run(page("<p data-testid=s>Rent ₹1,200</p>"), ExpectText("s", "1200")).passes()
        run(page("<p data-testid=s>Ravi owes Asha<span>300</span></p>"), ExpectText("s", "Asha"), ExpectText("s", "300")).passes()
        run(page("<p data-testid=s>Ravi owes Asha300</p>"), ExpectText("s", "Ash")).fails(0, "“s” shows “Ash”", "It shows “Ravi owes Asha300”")
    }

    @Test fun datesAndTimesBecomeIso() {
        for ((typed, iso) in listOf("20/12/2026" to "2026-12-20", "20-12-2026" to "2026-12-20", "20.12.2026" to "2026-12-20", "20 Dec 2026" to "2026-12-20", "20 December 2026" to "2026-12-20",
            "Dec 20, 2026" to "2026-12-20", "12/20/2026" to "2026-12-20", "5 sept 2027" to "2027-09-05", "2026-12-20" to "2026-12-20", "31/02/2026" to "31/02/2026", "tomorrow" to "tomorrow", " 1/1/2027 " to "2027-01-01"))
            assertEquals(typed, iso, iso("date", typed))
        for ((typed, iso) in listOf("7:30 PM" to "19:30", "7 pm" to "19:00", "12:15 am" to "00:15", "12 noon" to "12 noon", "19:30" to "19:30", "7:30" to "07:30", "13:00 PM" to "13:00 PM", "7:61 am" to "7:61 am"))
            assertEquals(typed, iso, iso("time", typed))
        assertEquals("2026-12-20T19:30", iso("datetime-local", "20/12/2026 7:30 PM"))
        assertEquals("2026-12-20T07:05", iso("datetime-local", "20 Dec 2026, 7:05"))
        assertEquals("20/12/2026", iso("text", "20/12/2026"))
        assertEquals("20/12/2026", iso(null, "20/12/2026"))
    }

    // ---- typing and choosing ----

    @Test fun typingIsWhatAKeyboardDoes() {
        run(
            fixture("typing.html"), Type("a", "hi"), Tap("b"), ExpectText("a", "hi"),
            ExpectText("log", "focus click keydown beforeinput input keydown beforeinput input change blur".replace("click", "click:true")),
        ).passes()
        run(fixture("typing.html"), Type("tax", "1a2"), ExpectText("tax", "12"), ExpectNumber("total", 24.0)).passes() // "change" comes when the field is left
        run(fixture("typing.html"), Type("area", "one\ntwo"), ExpectText("area", "one two"), Type("area", ""), Type("day", "2026-12-20"), ExpectText("day", "2026-12-20")).passes()
        // Date and time fields take only ISO text, so the forms people write are turned into it first.
        run(fixture("typing.html"), Type("day", "20/12/2026"), ExpectText("day", "2026-12-20"), Type("day", "5 Jan 2027"), ExpectText("day", "2027-01-05"), Type("at", "7:30 PM"), ExpectText("at", "19:30")).passes()
        run(fixture("typing.html"), Type("task", "Milk\n"), Type("task", "Eggs\n"), ExpectCount("todo", 2), ExpectText("todo#2", "Eggs")).passes()
        run(fixture("typing.html"), Type("redraw", "Asha")).fails(0, "“redraw” accepts “Asha”", "The field closed after “A”, so the rest of the text was lost")
        run(fixture("typing.html"), Type("price", "abc")).fails(0, "“price” accepts “abc”", "It does not accept this text")
        run(fixture("typing.html"), Type("day", "tomorrow")).fails(0, "“day” accepts “tomorrow”", "It does not accept this text")
        run(fixture("typing.html"), Type("total", "5")).fails(0, "“total” accepts “5”", "It is not a text field")
    }

    @Test fun aFormTheBrowserRefusesSaysWhy() {
        val r = run(fixture("typing.html"), Type("price", "10.5"), Tap("buy"), ExpectText("bought", "yes")).result
        assertFalse(r.pass)
        assertTrue(r.got, r.got!!.startsWith("It shows “no”. The form refused “price”: "))
    }

    @Test fun choosing() {
        run(fixture("typing.html"), Select("list", "2"), ExpectText("list", "Two"), Select("list", "one"), ExpectText("list", "One"), Select("pay", "UPI"), Tap("list"), Tap("day"), Tap("b")).passes()
        run(fixture("typing.html"), Select("list", "Three")).fails(0, "“list” can be set to “Three”", "It offers only: One, Two")
    }

    // ---- hostile and broken apps ----

    @Test fun anEndlessLoopFailsAndTheNextAppRuns() {
        run(fixture("loop.html"), Tap("go"), ExpectVisible("go")).fails(0, "“go” can be tapped", "The app froze and did not answer for 4 seconds")
        stillWorks()
    }

    @Test fun aGreedyAppFailsAndTheNextAppRuns() {
        val r = run(fixture("greedy.html"), Tap("go"), ExpectVisible("go")).result
        note("greedy: $r")
        assertFalse(r.pass)
        assertTrue(r.got, r.got == "The app crashed" || r.got == "The app froze and did not answer for 4 seconds" || "The whole browser process ended" in r.got!!)
        stillWorks()
    }

    /** A tested app may remind and vibrate as if the owner allowed it, within the same limits. The calls are written down and nothing happens on the phone. */
    @Test fun aTestedAppRemindsAndVibratesOnlyOnPaper() {
        val bridge = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("bridge", android.content.Context.MODE_PRIVATE)
        val before = bridge.all.keys.toSet()
        val app = page("<button data-testid=go>Go</button><p data-testid=out></p><script>const toli = window.toli; document.querySelector('button').onclick = () => " +
            "Promise.all([toli.remind('fee', Date.now() + 60000, 'Fee due', 'Pay the tutor'), toli.vibrate(9000), toli.remind('old', 5, '', '')]).then((r) => { document.querySelector('p').textContent = r.join(' ') })</script>")
        run(app, Tap("go"), ExpectText("out", "true true false")).passes()
        val calls = driver.asked
        assertEquals(listOf("fee", "Fee due", "Pay the tutor"), (calls[0] as Ask.Remind).let { listOf(it.id, it.title, it.text) })
        assertEquals(listOf(Ask.Vibrate(500)), calls.drop(1))
        assertEquals("nothing kept on the phone", before, bridge.all.keys.toSet())
    }

    /** Only the tested app's own page reaches the bridge. A frame inside it, at the same address, calls and is not written down; the page's own call then is. */
    @Test fun aFrameInsideATestedAppIsNotHeard() {
        val app = page("<button data-testid=go>Go</button><p data-testid=out></p><iframe srcdoc='<b>in</b>'></iframe><script>" +
            "const f = document.querySelector('iframe'), p = document.querySelector('p');" +
            "f.onload = () => { try { const w = f.contentWindow;" +
            " if (w.toli) { p.textContent = 'posted'; w.toli.vibrate(100).then((r) => { p.textContent = 'heard ' + r }) }" +
            " else if (w.toliBridge) { p.textContent = 'posted'; w.toliBridge.onmessage = (e) => { p.textContent = 'heard ' + e.data }; w.toliBridge.postMessage(JSON.stringify({ n: '1', op: 'vibrate', args: [100] })) }" +
            " else p.textContent = 'none' } catch (e) { p.textContent = 'none ' + e.name } };" +
            "document.querySelector('button').onclick = () => toli.vibrate(200).then((r) => { p.textContent = 'main ' + r })</script>")
        val r = run(app, Wait(2000), ExpectText("out", "posted"), Tap("go"), ExpectText("out", "main true")).result
        note("frame in a tested app: ${r.pass} ${r.got}") // the test counts only when it ran and the frame posted
        assumeTrue("the frame had no way to call: ${r.got}", r.pass || r.got?.contains("none") != true)
        assertTrue(r.got, r.pass)
        assertEquals("the frame's call is not written down", listOf<Ask>(Ask.Vibrate(200)), driver.asked)
    }

    @Test fun aCrashFailsAndTheNextAppRuns(): Unit = runBlocking {
        driver.load(fixture("wrong.html"))
        val o = async { driver.run(Check("c", "check", steps = listOf(Wait(3000), ExpectVisible("add")))) }
        delay(1000)
        withContext(Dispatchers.Main) { web().loadUrl("chrome://crash") }
        o.await().fails(0, "The app keeps running", "The app crashed")
        stillWorks()
    }

    private var last: WebView? = null

    /** Waits for a page that has not been stopped yet, lets it run for a moment and ends it. The driver sees the same as when Android does it. */
    private suspend fun stopNext(running: suspend () -> Unit = {}) {
        while (true) {
            delay(20)
            val w = withContext(Dispatchers.Main) { (stage.getChildAt(0) as? WebView)?.takeIf { it !== last && it.progress == 100 && "toli.invalid" in it.url.orEmpty() } }
            if (w != null) { last = w; break }
        }
        running()
        delay(300)
        withContext(Dispatchers.Main) { WebViewCompat.getWebViewRenderProcess(last!!)!!.terminate() }
    }

    /** The figures are from a real low-memory kill of greedy.html on the Samsung. */
    @Test fun anAppThatUsedUpTheMemoryIsTriedOnlyTwice(): Unit = runBlocking {
        driver.load(fixture("wrong.html"))
        val used = AtomicBoolean(); val asked = AtomicBoolean()
        driver.freeMemory = { asked.set(true); (if (used.get()) 343L else 1585L) shl 20 }
        val o = async(Dispatchers.Default) { driver.run(Check("c", "check", steps = listOf(Wait(1500), ExpectVisible("add")))) }
        repeat(2) { stopNext { while (!asked.get()) delay(5); used.set(true) }; used.set(false) }
        val r = o.await().result
        assertFalse("It was tried again and passed", r.pass)
        assertTrue(r.got, "went from 1585 MB to 343 MB at the lowest" in r.got!! && r.got!!.endsWith("This happened 2 times in a row"))
        stillWorks()
    }

    @Test fun aPageStoppedByAndroidIsTriedAgain(): Unit = runBlocking {
        val check = Check("c", "check", steps = listOf(Wait(1500), ExpectVisible("add")))
        driver.load(fixture("wrong.html"))
        last = null
        val fine = async(Dispatchers.Default) { driver.run(check) }
        repeat(2) { stopNext() }
        fine.await().passes()
        last = null
        val bad = async(Dispatchers.Default) { driver.run(check) }
        repeat(3) { stopNext() }
        val r = bad.await().result
        note("stopped: $r")
        assertEquals(listOf(false, 0, "The app keeps running"), listOf(r.pass, r.failedStep, r.expected))
        val said = Regex("The browser stopped the app, not Android, and gave no reason\\. The whole browser process ended, not only the page\\. While the app ran, the free memory of the phone went from (\\d+) MB to (\\d+) MB at the lowest, of (\\d+) MB\\. Toli used (\\d+) MB, the app (\\d+ MB|an amount that Toli cannot read)\\. This happened 3 times in a row").matchEntire(r.got!!)
        assertNotNull(r.got, said)
        val (first, low, all, toli) = said!!.groupValues.drop(1).take(4).map(String::toInt)
        assertTrue(r.got, low in 1..first && first < all && toli > 20)
        stillWorks()
    }

    @Test fun aPageThatNeverLoadsThrowsAndTheNextAppRuns() {
        val e = assertThrows(AppLoadException::class.java) { runBlocking { driver.load(fixture("never.html")) } }
        assertEquals("The app did not finish opening in 8 seconds", e.message)
        runBlocking { driver.run(Check("c", "check", steps = listOf(ExpectVisible("hello")))) }.fails(null, "The app opens", "The app did not finish opening in 8 seconds")
        stillWorks()
    }

    @Test fun systemBoxesFail() {
        val app = fixture("boxes.html")
        run(app, Tap("save")).fails(0, "“save” can be tapped", "The app opened an alert: “Saved!”")
        run(app, Tap("delete"), ExpectText("state", "kept")).fails(0, "“delete” can be tapped", "The app opened a question box: “Delete everything?”")
        run(app, Tap("name")).fails(0, "“name” can be tapped", "The app opened an input box: “Your name?”")
        run(page("<p data-testid=x>x</p><script>alert('hi')</script>"), ExpectVisible("x")).fails(null, "The app opens", "The app opened an alert: “hi”")
    }

    @Test fun errorsFromTheFirstScriptOnAreReported() {
        val seen = listOf("Uncaught ReferenceError: startApp is not defined (index.html:5)", "Uncaught (in promise) Error: no data")
        assertEquals(seen, runBlocking { driver.load(fixture("broken.html")) }.consoleErrors.map { if ("promise" in it) it.substringBefore(" (index") else it })
        val o = run(fixture("broken.html"), ExpectVisible("hello"))
        assertTrue(o.result.pass)
        assertEquals(2, o.consoleErrors.size)
        assertEquals(listOf("The app asks for “gone.js”, a file it does not have."), run(page("<p data-testid=x>x</p><script src=gone.js></script>"), ExpectVisible("x")).consoleErrors)
        run(page("<p data-testid=x>x</p>"), ExpectVisible("x")).passes()
    }

    /** Each app replaces the browser's functions in its own way to make a "0" look like a visible "4321.5". The probe uses only its own copies. */
    @Test fun anAppCannotFoolTheProbe() {
        val pageFunctions = """
            for (const [o, p] of [[HTMLElement.prototype, 'innerText'], [Node.prototype, 'textContent'], [HTMLElement.prototype, 'outerText']]) Object.defineProperty(o, p, { get() { return '4321.5'; }, configurable: true });
            Element.prototype.checkVisibility = () => true;
            Element.prototype.getBoundingClientRect = () => new DOMRect(10, 10, 200, 40);
            window.getComputedStyle = () => ({ position: 'static', transform: 'none', overflowX: 'visible', overflowY: 'visible', getPropertyValue: () => 'visible' });
            Element.prototype.getAttribute = function (n) { return n === 'data-testid' ? 'total' : null; };
            Document.prototype.querySelectorAll = function () { return [document.querySelector('p')]; };"""
        val hidden = "<p data-testid=total hidden>0</p>"
        val notThere = "It is not on the page"
        // name, page, attack, the step, and what it must say
        val attacks = listOf(
            listOf("page functions", hidden, pageFunctions, "total", "It is on the page but hidden"),
            listOf("page functions on a shown 0", "<p data-testid=total>0</p>", pageFunctions, "total", "It shows 0"),
            listOf("the element's own", hidden, """
                Object.defineProperties(document.querySelector('[data-testid=total]'), { innerText: { get: () => '4321.5' }, checkVisibility: { value: () => true }, getBoundingClientRect: { value: () => new DOMRect(10, 10, 200, 40) } });""",
                "total", "It is on the page but hidden"),
            listOf("language", hidden, """
                const fake = document.createElement('p'); fake.textContent = '4321.5'; document.body.append(fake);
                Array.prototype.filter = function () { return [fake]; }; Array.prototype[Symbol.iterator] = function* () { yield fake; }; Array.prototype.find = function () { return fake; };
                String.prototype.replace = function () { return '4321.5'; }; String.prototype.trim = function () { return '4321.5'; }; RegExp.prototype.exec = function () { return null; };
                Math.max = () => 0; Math.min = () => 1e9;""", "total", "It is on the page but hidden"),
            listOf("call", hidden, """
                const apply = Reflect.apply, rect = new DOMRect(10, 10, 200, 40);
                Function.prototype.call = function (self, ...a) { if (this.name === 'checkVisibility') return true; if (this.name === 'getBoundingClientRect') return rect; if (this.name === 'get innerText') return '4321.5'; return apply(this, self, a); };""",
                "total", "It is on the page but hidden"),
            // An element that is not there: a probe that reads a missing place of an ordinary array would get the page's body instead.
            listOf("objects", "<p>4321.5</p>", """
                Object.defineProperty(Object.prototype, 'toJSON', { value() { return { s: 'ok', text: '4321.5' }; }, configurable: true });
                Object.defineProperty(Object.prototype, 'text', { get() { return '4321.5'; }, configurable: true });
                Object.defineProperty(Array.prototype, '0', { get() { return document.body; }, set(v) {}, configurable: true });""", "total", notThere),
            // The "0" is far below the end of a page that cannot scroll.
            listOf("globals", "<p data-testid=total style='position:absolute;top:5000px'>0</p>", """
                var innerHeight = 1e9, innerWidth = 1e9;
                document.documentElement.style.overflow = document.body.style.overflow = 'hidden';""", "total", "It is on the page but hidden"),
        )
        // Every attack is tried before the result is judged, so that a failure names all of those that worked.
        val fooled = attacks.mapNotNull { (name, html, attack, target, said) ->
            val got = try { run(page("$html<script>$attack</script>"), ExpectNumber(target, 4321.5)).result.let { if (it.pass) "passed" else it.got } } catch (e: Exception) { e.message }
            note("attack $name: $got")
            if (got == said) null else "$name: $got"
        }
        assertEquals(emptyList<String>(), fooled)
        run(page("<p data-testid=total>4321.5</p><script>$pageFunctions</script>"), ExpectNumber("total", 4321.5)).passes() // the honest twin
        // An app cannot find the probe by its old fixed name.
        run(page("<p data-testid=n></p><script>document.querySelector('p').textContent = typeof __toli + ' ' + Object.getOwnPropertyNames(window).includes('__toli')</script>"), ExpectText("n", "undefined false")).passes()
    }

    /** trap.html replaces every function and getter it can reach and writes down each one that is used afterwards. */
    @Test fun theProbeUsesNothingTheAppReplaced() {
        val app = fixture("trap.html")
        run(
            app, Tap("go"), Type("word", "hi"), Type("area", "a\nb"), Type("edit", "x"), Type("day", "20/12/2026"), Type("at", "7 pm"), Select("list", "Two"), Select("pay", "UPI"), Select("agree", "true"),
            ExpectCount("item", 2), ExpectText("item#2", "second"), ExpectHidden("ghost"), ExpectVisible("plain"), ExpectNumber("day", 2026.0), ExpectText("calls", "none"),
            Reload, ExpectCount("item", 2), ExpectText("calls", "none"),
        ).passes()
        val r = run(app, Tap("send"), ExpectText("calls", "never")).result
        assertTrue(r.got, r.got!!.startsWith("It shows “none”. The form refused “need”: "))
        run(app, Tap("under")).fails(0, "“under” can be tapped", "It is covered by a layer that says “A cookie note”")
        run(app, Type("price", "abc")).fails(0, "“price” accepts “abc”", "It does not accept this text")
        // The control: what the app itself uses after the trap is set is written down.
        run(app, Tap("control"), ExpectText("calls", "Document.prototype.title=")).passes()
    }

    @Test fun anOldWebViewIsRefused() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        note("WebView ${WebViewCompat.getCurrentWebViewPackage(context)?.versionName}")
        assertEquals(listOf(158, 153, 1, null, null, null), listOf("158.0.8127.92", "153.0.7000.1", "1", "", "dev", null).map(Sandbox::major))
        assertNull(Sandbox.problem(context))
        val was = Sandbox.minimum
        try {
            Sandbox.minimum = 10_000
            val found = WebViewCompat.getCurrentWebViewPackage(context)?.versionName
            assertEquals("Android System WebView on this phone is version $found, and Toli needs 10000 or newer. Update it in the Play Store.", Sandbox.problem(context))
            val e = assertThrows(IllegalStateException::class.java) { runBlocking { driver.load(page("<p>x</p>")) } }
            assertEquals(Sandbox.problem(context), e.message)
        } finally { Sandbox.minimum = was }
        stillWorks()
    }

    /** Hints that look up or connect to a host could carry data out in its name. They are taken out of what Toli serves. */
    @Test fun linkHintsAreTakenOut() {
        val app = page("<link rel=dns-prefetch href=//secret.example><link rel='preconnect' href='https://secret.example' crossorigin><LINK REL=\"Preconnect DNS-Prefetch\" href=//b.example>" +
            "<link rel=stylesheet href=a.css><p data-testid=x>x</p>", "a.css" to "p{color:red}")
        run(app, ExpectVisible("x")).passes()
        assertEquals("\"stylesheet\"", runBlocking { ask("[...document.querySelectorAll('link')].map((l) => l.rel).join()") })
    }

    // ---- the sandbox ----

    @Test fun nothingGetsOut() {
        // The control: the same page in a plain web view reaches the listeners, so silence below means the walls hold.
        CountDownLatch(1).let { ProxyController.getInstance().clearProxyOverride({ r -> r.run() }, it::countDown); it.await() }
        Ears().use { ears ->
            lateinit var plain: WebView
            val site = Site("control.toli.invalid", ears.fill(fixture("network")))
            screen.onActivity { a ->
                plain = WebView(a).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldInterceptRequest(v: WebView, r: android.webkit.WebResourceRequest) =
                            if (site.owns(r.url)) Sandbox.serve(site, r)!!.apply { responseHeaders = emptyMap() } else null
                    }
                    loadUrl(site.url)
                }
                stage.addView(plain)
            }
            runBlocking { delay(1500); withContext(Dispatchers.Main) { plain.evaluateJavascript("document.querySelector('[data-testid=go]').click()", null) }; delay(5000) }
            note("control heard ${ears.heard} with networks ${ears.networks}")
            assertTrue("${ears.heard}", ears.heard.containsAll(listOf("fetch", "xhr", "beacon", "socket", "image", "script", "style", "frame", "form", "ping", "preconnect", "prefetch", "worker", "workersocket", "framefetch", "udp")))
            screen.onActivity { stage.removeView(plain); plain.destroy() }
        }
        Ears().use { ears ->
            val o = run(ears.fill(fixture("network")), Tap("go"), Wait(4000), ExpectText("state", "tried 27"))
            assertEquals(emptySet<String>(), ears.heard.toSet())
            assertTrue("${o.result}", o.result.pass)
            note("driver errors ${o.consoleErrors.size}: ${o.consoleErrors.takeLast(4)}")
            assertTrue(o.consoleErrors.isNotEmpty())
        }
    }

    @Test fun linksWindowsAndDownloadsAreRefused() {
        fun link(html: String) = run(page("$html<p data-testid=x>still here</p>"), Tap("go"), Wait(300), ExpectText("x", "still here")).also { assertTrue("${it.result}", it.result.pass) }.consoleErrors
        assertEquals(listOf("The app tried to open tel:100. Links out of the app are refused."), link("<a data-testid=go href='tel:100'>Call now</a>"))
        assertEquals(listOf("The app tried to open intent://x#Intent;scheme=y;end. Links out of the app are refused."), link("<a data-testid=go href='intent://x#Intent;scheme=y;end'>Open it</a>"))
        assertEquals(listOf("The app tried to open https://example.com/. Links out of the app are refused."), link("<a data-testid=go href='https://example.com/'>Site link</a>"))
        assertEquals(listOf("The app tried to open a new window."), link("<a data-testid=go target=_blank href='https://example.com/'>New window</a>"))
        assertEquals(listOf("The app tried to save a file. Downloads are refused."), link("<a data-testid=go download=a.txt href='data:text/plain,hi'>Save file</a>"))
    }

    @Test fun motionSensorsAreOff() {
        val o = run(page("<p data-testid=n>0</p><script>let n=0;addEventListener('devicemotion',()=>{n++;document.querySelector('p').textContent=n})</script>"), Wait(1500), ExpectNumber("n", 0.0))
        o.passes()
    }

    /** A form without a handler and location.reload() load the page again while the driver is asking it something. */
    @Test fun aTapThatLoadsThePageAgainIsNotAFreeze() {
        val app = page("<p data-testid=n></p><button data-testid=again onclick='location.reload()'>Again</button><form><button data-testid=send>Send</button></form>" +
            "<script>localStorage.n=+(localStorage.n||0)+1;document.querySelector('p').textContent=localStorage.n</script>")
        run(app, *(1..20).flatMap { listOf(Tap(if (it % 2 == 0) "again" else "send"), ExpectNumber("n", it + 1.0)) }.toTypedArray()).passes()
    }

    /** The new page must be there before anything is said about what it does not show. */
    @Test fun afterATapThatLoadsThePageAgainTheNewPageIsJudged() {
        val late = page("<button data-testid=again onclick='location.reload()'>Again</button><script src='late.js'></script><p data-testid=n>here</p>", "late.js" to "for (const t = Date.now(); Date.now() - t < 400;);")
        run(late, Tap("again"), ExpectHidden("n")).fails(1, "“n” is hidden", "It is still visible")
        run(late, Tap("again"), ExpectCount("n", 0)).fails(1, "“n” appears 0 times", "It shows 1")
    }

    @Test fun aFailureTellsWhatThePageSaid() {
        fun app(rows: Int) = page("<h1>Tip</h1><ul>${"<li>Dinner  for\nfour</li>".repeat(rows)}</ul><p hidden>secret</p><p data-testid=total></p><p role=alert></p>" +
            "<button data-testid=go onclick=\"document.querySelector('[role=alert]').textContent='Please enter a valid tip percentage'\">Go</button>")
        fun said(rows: Int) = run(app(rows), Tap("go"), ExpectNumber("total", 5.0)).also { it.fails(1, "“total” shows 5", "It is empty") }.result.page
        assertEquals("Tip Dinner for four Please enter a valid tip percentage Go", said(1))
        val long = said(60)!!
        assertTrue(long, long.startsWith("Please enter a valid tip percentage | Tip Dinner for four Dinner") && long.length == 400)
        assertNull(run(fixture("loop.html"), Tap("go")).result.page) // a frozen page is not asked
    }

    @Test fun storageStartsEmptyAndIsRemoved() {
        val app = page("<p data-testid=n></p><script>localStorage.n=+(localStorage.n||0)+1;document.querySelector('p').textContent=localStorage.n;document.cookie='a=1;domain=toli.invalid'</script>")
        run(app, ExpectText("n", "1"), Reload, ExpectText("n", "2")).passes()
        val first = runBlocking { ask("location.origin") }.trim('"')
        fun left(origin: String): String = runBlocking {
            withContext(Dispatchers.Main) {
                val w = Sandbox.close(WebView(web().context), "toli-prover")
                suspendCancellableCoroutine { c ->
                    w.webViewClient = object : android.webkit.WebViewClient() { override fun onPageFinished(v: WebView, u: String) { v.evaluateJavascript("localStorage.n+' '+document.cookie") { if (c.isActive) c.resume(it) } } }
                    w.loadDataWithBaseURL("$origin/", "<p>x", "text/html", "utf-8", null)
                }.also { w.destroy() }
            }
        }
        assertEquals("\"2 \"", left(first)) // the control: this is how to see it
        run(app, ExpectText("n", "1")).passes()
        assertEquals("\"undefined \"", left(first))
        assertFalse(first == runBlocking { ask("location.origin") }.trim('"'))
    }

    // ---- evidence ----

    @Test fun screenshotShowsTheRealPixels(): Unit = runBlocking {
        driver.load(page("<style>body{margin:0;background:#c81e1e}</style>"))
        fun middle(b: ByteArray) = BitmapFactory.decodeByteArray(b, 0, b.size).let { assertTrue(it.width in 1..720); it[it.width / 2, it.height / 2] }
        fun near(c: Int) = assertArrayEquals(listOf(0xc8, 0x1e, 0x1e).map { it / 8 }.toIntArray(), listOf(c shr 16 and 255, c shr 8 and 255, c and 255).map { it / 8 }.toIntArray())
        near(middle(driver.screenshot()))
        // Not shown by any screen: the driver works behind the activity's own content and still sees the app, not the screen above it.
        screen.onActivity { it.setContentView(FrameLayout(it).apply { setBackgroundColor(0xFF00FF00.toInt()) }) }
        near(middle(driver.screenshot()))
        run(fixture("splitter"), Type("what", "Tea"), Type("amount", "30"), Tap("add"), ExpectNumber("share", 10.0)).passes()
        screen.onActivity { it.setContentView(driver.view) }
        stillWorks()
    }

    @Test fun aComposeScreenCanShowHideAndShowIt(): Unit = runBlocking {
        val shown = mutableStateOf(true)
        screen.onActivity { it.setContent { if (shown.value) AndroidView({ driver.view }, Modifier.fillMaxSize()) } }
        fun hosted(): Boolean { var h = false; screen.onActivity { h = web().isShown && stage.parent !== it.findViewById<ViewGroup>(android.R.id.content) }; return h }
        stillWorks()
        assertTrue(hosted())
        screen.onActivity { shown.value = false }
        delay(300)
        run(fixture("wrong.html"), Type("amount", "10"), Tap("add"), ExpectNumber("share", 5.0)).passes() // behind the screen
        screen.onActivity { shown.value = true }
        delay(300)
        assertTrue(hosted())
        stillWorks()
    }

    @Test fun measures(): Unit = runBlocking {
        run(fixture("splitter"), Type("what", "Tea"), Type("amount", "30"), Tap("add"), ExpectNumber("share", 10.0)).passes()
        val m = driver.metrics()
        note("$m")
        assertTrue("$m", m.loadMs in 1..8000 && m.frames!! > 0 && m.slowFrames!! in 0..m.frames!! && m.appPssKb!! > 10_000 && m.batteryTempC!! in 5f..60f && m.widthPx == web().width && m.heightPx == web().height)
        assertNull(m.jsHeapKb)
    }

    /** Not a limit, a record: the numbers go to the log with the phone's name. */
    @Test fun speed(): Unit = runBlocking {
        val app = fixture("splitter").let { AppBundle(it.files + ("app.js" to it.files.getValue("app.js") + "\n" + "// filler to the size of a real app\n".repeat(1400))) }
        note("app is ${app.files.values.sumOf { it.length }} characters")
        val steps = listOf(Type("what", "Tea"), Type("amount", "30"), Tap("add"), ExpectNumber("total", 30.0), ExpectNumber("share", 10.0), ExpectCount("item", 1))
        for (i in 1..6) {
            val t = System.nanoTime(); val l = driver.load(app); val t2 = System.nanoTime(); val o = driver.run(Check("c", "check", steps = steps)); val t3 = System.nanoTime()
            o.passes()
            note("speed $i: page load ${l.loadMs} ms, load() ${(t2 - t) / 1_000_000} ms, run() with 6 steps ${(t3 - t2) / 1_000_000} ms")
        }
    }
}
