package dev.toli.core.agent

import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PromptsTest {
    private val ui = listOf(UiId("bill", "number", ""), UiId("people", "number", ""), UiId("tip", "number", ""), UiId("share", "text", ""))

    private fun fix(steps: List<Step>, result: CheckResult) =
        Prompts.fix(listOf("Split a bill"), "en", ui, AppBundle(mapOf("index.html" to "x")), listOf(Check("c1", "Splits", "Split", steps) to result), emptyList(), "Follow the data.")

    @Test fun `a fix is told which fields stayed empty and what the page said`() {
        val text = fix(
            listOf(Step.Type("bill", "50"), Step.Type("people", "2"), Step.ExpectNumber("share", 25.0)),
            CheckResult("c1", false, 2, "“share” shows 25", "It shows 0", page = "Please enter a tip"),
        )
        assertContains(text, "Fields that stayed empty: tip\n")
        assertContains(text, "Words on the page then: \"\"\"Please enter a tip\"\"\"")
    }

    @Test fun `nothing is said about empty fields or words when there are none`() {
        val text = fix(
            listOf(Step.Type("bill", "50"), Step.Type("people", "2"), Step.Type("tip", "0"), Step.ExpectNumber("share", 25.0)),
            CheckResult("c1", false, 3, "“share” shows 25", "It shows 0"),
        )
        assertFalse("stayed empty" in text || "Words on the page" in text)
    }

    @Test fun `an error in the console comes with the line it happened on`() {
        val app = AppBundle(mapOf("index.html" to "x", "app.js" to "const tip = 1;\n  tip = 0;\n"))
        val text = Prompts.fix(listOf("Split a bill"), "en", ui, app, emptyList(), listOf("Uncaught TypeError: Assignment to constant variable. (app.js:2)", "Gone (app.js:99)", "Odd"), "Follow the data.")
        assertContains(text, "- Error in the console: Uncaught TypeError: Assignment to constant variable. (app.js:2)\n  Line 2 of app.js is: tip = 0;\n  A name declared with const cannot get a new value. Change its const to let.\n- Error in the console: Gone (app.js:99)\n- Error in the console: Odd\n")
    }

    @Test fun `a missing element is named with the attribute it lacks`() {
        val text = fix(listOf(Step.Type("bill", "50")), CheckResult("c1", false, 0, "“bill” accepts “50”", "It is not on the page"))
        assertContains(text, "No element carries data-testid=\"bill\". Give it to the element that is: bill.")
        val rows = Prompts.fix(listOf("A list"), "en", listOf(UiId("task-row", "row", "one task")), AppBundle(mapOf("index.html" to "x")),
            listOf(Check("c1", "Ticks", "Tick", listOf(Step.Tap("task-row#2"))) to CheckResult("c1", false, 0, "“task-row#2” can be tapped", "It is not on the page")), emptyList(), "Follow the data.")
        assertContains(rows, "Give it to every row, each one: one task. The list around the rows does not get it.")
        assertFalse("No element carries" in fix(listOf(Step.Type("bill", "50"), Step.ExpectNumber("share", 25.0)), CheckResult("c1", false, 1, "“share” shows 25", "It shows 0")))
    }

    @Test fun `real apps from phones lack no test id`() {
        var bundles = 0
        for (name in listOf("/v010-job.jsonl", "/v020-edited-job.jsonl")) {
            val entries = checkNotNull(javaClass.getResource(name)).readText().lines().filter { it.isNotBlank() }
                .map { dev.toli.core.ToliJson.decodeFromString(dev.toli.core.job.LogEntry.serializer(), it) }
            var view = dev.toli.core.job.JobView(entries[0].job)
            for (e in entries) {
                view += e
                val app = (e.event as? dev.toli.core.job.JobEvent.Built)?.bundle ?: (e.event as? dev.toli.core.job.JobEvent.Edited)?.bundle ?: continue
                assertEquals(emptyList(), Prompts.missingIds(view.ui, view.live, app), "$name ${e.seq}")
                bundles++
            }
        }
        assertEquals(6, bundles)
    }

    @Test fun `an id the Prover cannot find is missing, also on a row that has only an id`() {
        // As in an on-phone todo app: plain ids, and rows whose test ids are not the one the checks use.
        val ui = listOf(UiId("task-input", "input", "a new task"), UiId("add", "button", ""), UiId("task-row", "row", "one task"), UiId("left", "text", "tasks left"))
        val checks = listOf(Check("c1", "Adds", "add", listOf(Step.Type("task-input", "Milk"), Step.Tap("add"), Step.Tap("task-row#1"), Step.ExpectNumber("left", 0.0))))
        val html = "<h1 data-testid=\"title\">Tasks</h1><input id=\"task-input\"><button>Add</button><ul id=\"task-row\"></ul><span class=\"left\">0</span>"
        val js = "li.setAttribute('data-testid', `task-item-\${n}`);\nconst left = 0;"
        assertEquals(listOf("add", "task-row", "left"), Prompts.missingIds(ui, checks, AppBundle(mapOf("index.html" to html, "app.js" to js))).map { it.id })
        val fixed = AppBundle(mapOf("index.html" to "<input id=\"task-input\"><button data-testid=\"add\">Add</button><ul></ul><b id='left'>", "app.js" to "li.dataset.testid = \"task-row\";"))
        assertEquals(emptyList(), Prompts.missingIds(ui, checks, fixed))
    }

    @Test fun `a result that waits for a button nobody pressed is named`() {
        val steps = listOf(Step.Type("bill", "50"), Step.ExpectNumber("share", 25.0))
        val failed = CheckResult("c1", false, 1, "“share” shows 25", "It shows 0")
        fun withApp(html: String, s: List<Step> = steps, r: CheckResult = failed) = Prompts.fix(listOf("Split a bill"), "en", ui, AppBundle(mapOf("index.html" to html)), listOf(Check("c1", "Splits", "Split", s) to r), emptyList(), "Follow the data.")
        assertContains(withApp("<button>Calculate</button>"), "The check pressed no button.")
        assertFalse("pressed no button" in withApp("<p>no button here</p>"))
        assertFalse("pressed no button" in withApp("<button>Calculate</button>", listOf(Step.Tap("go")) + steps, failed.copy(failedStep = 2)))
    }

    @Test fun `build prompt offers reminders and vibration only behind a guard`() {
        assertContains(Prompts.BUILD, "inside if (window.toli) { }")
        assertContains(Prompts.BUILD, "toli.remind(id, whenMs, title, text)")
        assertContains(Prompts.BUILD, "toli.cancelReminder(id)")
        assertContains(Prompts.BUILD, "toli.vibrate(ms)")
        assertContains(Prompts.BUILD, "toli.share(text)")
    }

    @Test fun `build prompt says toli css is loaded`() {
        assertContains(Prompts.BUILD, "toli.css")
        assertContains(Prompts.BUILD, "classes card, row, muted, error and result")
        assertContains(Prompts.BUILD, "unless the user asks for them")
        assertFalse("one accent colour" in Prompts.BUILD)
    }

    private val houseLine = "The user's house rules. Follow them unless they break a rule above:"
    private val app = AppBundle(mapOf("index.html" to "x"))

    @Test fun `house rules ride on the build, change and fix prompts`() {
        val prompts = mapOf(
            "build" to Prompts.build(listOf("Split a bill"), "en", ui, null, "Labels in Hindi."),
            "change" to Prompts.build(listOf("Split a bill", "Make it blue"), "en", ui, app, "Labels in Hindi."),
            "fix" to Prompts.fix(listOf("Split a bill"), "en", ui, app, emptyList(), listOf("Odd"), "Follow the data.", "Labels in Hindi."),
        )
        prompts.forEach { (name, text) ->
            assertContains(text, "$houseLine\nLabels in Hindi.", message = name)
        }
    }

    @Test fun `without house rules the prompts say nothing about them`() {
        val prompts = listOf(
            Prompts.build(listOf("Split a bill"), "en", ui, null),
            Prompts.build(listOf("Split a bill"), "en", ui, app, ""),
            Prompts.fix(listOf("Split a bill"), "en", ui, app, emptyList(), listOf("Odd"), "Follow the data."),
        )
        prompts.forEach { assertFalse("house rules" in it) }
    }

    @Test fun `the checks prompt never carries house rules`() {
        assertFalse("house rules" in Prompts.checks(listOf("Split a bill"), emptyList(), emptyList()))
    }
}
