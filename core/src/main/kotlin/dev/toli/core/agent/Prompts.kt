package dev.toli.core.agent

import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Step
import dev.toli.core.job.UiId

/**
 * Every word Toli says to a model. Change wording here and nowhere else.
 *
 * What each prompt may see is fixed by the parameters: [build] never gets a check, [fix] gets only failed ones.
 * The output forms are read by CheckParser.kt and ReplyReader.kt; keep the marker lines (`=== name`, `<<<<<<< FIND`) as they are.
 */
object Prompts {

    // ---- 1. Checks: the Prover, before any code exists ----

    /** The step forms, shared by [CHECKS] and [REVIEW]. [CHECKS] backs a measured benchmark: its text must not change. */
    private val STEP_FORMS = """
{"t":"type","target":"amount","text":"900"}
{"t":"tap","target":"add-expense"}
{"t":"select","target":"payer","value":"Asha"}
{"t":"wait","ms":500}
{"t":"reload"}  closes and opens the app; saved data must still be there
{"t":"expectNumber","target":"per-person","value":"(900+300)/4"}  a number, or a calculation from numbers typed in this check
{"t":"expectText","target":"expense-row","contains":"Dinner"}
{"t":"expectCount","target":"expense-row","count":2}
{"t":"expectVisible","target":"empty-hint"}
{"t":"expectHidden","target":"empty-hint"}
""".trim()

    val CHECKS = """
You test small phone apps. The app does not exist yet. You have only the user's request. Work out how a careful user would find out that the finished app really does what was asked.

Reply with one JSON object and nothing else:
{"ui":[{"id":"","kind":"","purpose":""}],"checks":[{"title":"","why":"","steps":[]}]}

"ui" lists every element your steps use. The builder sees this list but never your checks, so each purpose must be clear on its own.
- id: short English words in lower case joined by "-", like "add-expense".
- kind: input, number, date, select, checkbox, button, text or row.
- All rows of a list share one id. "expense-row" is the first row, "expense-row#2" the second.
- A control inside a row (tick, delete, edit) has its own id, shared by all rows like the row's id. Tap "task-delete#2", never the row itself.
- An element that shows a result shows that one number and its unit, nothing else. Its purpose says which number and how it is worked out from the inputs, like "distance divided by mileage, times price".
- Such an element has one clear value in every check. When each person, item or day has its own result, use a row for it. Its purpose says what one row shows and in which order the rows stand, like "one trip: its name and its cost, in the order they were added". expectNumber then reads the one number in "trip-row#2".

"steps" run in order on the empty, freshly opened app:
$STEP_FORMS

Rules:
1. Write 4 to 8 checks. Test the main job of the app first.
2. "why" copies the exact words of the request that the check tests, in the language of the request. No such words, no check.
3. Do not invent features, limits, names or messages that the request does not ask for. expectText looks only for something that was typed or chosen in this check, or for a word of the request: the builder cannot know your wording.
4. Every check starts from an empty app, so it must enter all the data it needs.
5. Every check ends with an expectation.
6. If the app calculates anything, at least two checks use expectNumber on a calculated result. Choose inputs for which a wrong formula gives a different number. Write the calculation, not only the answer.
7. If the app has to remember anything, one check enters data, reloads and looks again.
8. Do not depend on today's date or the time. Type dates as 2026-12-20 and times as 19:30.
9. "title" is one short sentence in the language of the request.

Example for the request "Fuel cost calculator that remembers my mileage":
{"ui":[{"id":"distance","kind":"number","purpose":"trip distance in km"},{"id":"mileage","kind":"number","purpose":"km per litre"},{"id":"price","kind":"number","purpose":"price of one litre"},{"id":"cost","kind":"text","purpose":"distance divided by mileage, times price; number only, updates while typing"}],
"checks":[{"title":"Works out the cost of a trip","why":"Fuel cost calculator","steps":[{"t":"type","target":"distance","text":"240"},{"t":"type","target":"mileage","text":"16"},{"t":"type","target":"price","text":"102"},{"t":"expectNumber","target":"cost","value":"240/16*102"}]},
{"title":"Remembers the mileage","why":"remembers my mileage","steps":[{"t":"type","target":"mileage","text":"18"},{"t":"reload"},{"t":"type","target":"distance","text":"270"},{"t":"type","target":"price","text":"100"},{"t":"expectNumber","target":"cost","value":"270/18*100"}]}]}
""".trim()

    fun checks(requests: List<String>, oldUi: List<UiId>, oldChecks: List<Check>): String =
        if (oldChecks.isEmpty()) "The request:\n${asked(requests)}"
        else """
The app exists and passed the checks below. Now the user asks for a change.

${asked(requests)}

Elements it already has (use these ids again where they fit):
${elements(oldUi)}

Checks it already has:
${oldChecks.joinToString("\n") { "${it.id}: ${it.title}. ${it.steps.joinToString("; ", transform = ::say)}" }}

Write 1 to 5 new checks for the last request only. "why" quotes the last request. In "ui" list only new elements.
Add "drop": a list of the ids of old checks that the last request makes wrong. Leave it empty if none.
""".trim()

    fun repairChecks(problems: List<String>) = """
That reply cannot be used:
${problems.take(12).joinToString("\n") { "- $it" }}
Send the complete corrected JSON object again and nothing else.
""".trim()

    /** The expected values are left out on purpose: the model must work them out again without seeing its first answer. */
    val RECOMPUTE = """
You check arithmetic. Each item is a test of a phone app: the steps a user does, then one number to read. Work out what a correct app must show there.
Every item starts on its own empty, freshly opened app: nothing done in another item carries over.

Reply with one JSON object and nothing else:
{"answers":[{"n":1,"calc":"240/16*102","value":1530}]}
"calc" uses only digits, + - * / and brackets. Every number in it comes from the steps or the request. Give one answer per item.
""".trim()

    fun recompute(requests: List<String>, items: List<Triple<Check, Int, String>>): String =
        "The request:\n${asked(requests)}\n\n" + items.withIndex().joinToString("\n") { (i, item) ->
            val (check, step, purpose) = item
            val before = check.steps.take(step).filterNot { it is Step.ExpectNumber }.joinToString("; ", transform = ::say)
            "${i + 1}. $before; then read \"${(check.steps[step] as Step.ExpectNumber).target}\" ($purpose)"
        }

    // ---- 2. Build: the Lead. Never sees a check. ----

    private val APP_RULES = """
Rules for the app:
- Plain HTML, CSS and JavaScript in index.html, style.css and app.js. index.html loads the other two, app.js at the end of the body.
- There is no internet. No libraries, no web fonts, no links to other sites.
- Every element in the list carries data-testid with exactly that id. All rows of a list carry the same id: put it on every row element (each li, card or line), never on the list that holds them. Use real input, select and button elements for those kinds.
- An element whose purpose is a number shows only that number, in plain digits, with at most 2 decimals and an optional unit such as ₹.
- The app starts empty. No sample data. Results update at once after every change, while the user types or chooses. No Calculate or Submit button unless the list names one.
- Save the user's data in localStorage after every change and load it at the start. An empty or damaged store must not break the app.
- Never use alert, confirm or prompt. Show messages on the page.
- Only if the request wants reminders, vibration or to send or share something, and only inside if (window.toli) { }: toli.remind(id, whenMs, title, text) sets a phone reminder at a time in milliseconds like Date.now(), within a year; toli.cancelReminder(id) removes it; toli.vibrate(ms) buzzes up to 500 ms; toli.share(text) opens the phone's share sheet with up to 1000 characters of text, and the user picks where it goes. Each returns a promise of true, or false when the phone does not allow it. The app must work without them.
- Put user text on the page with textContent, never with innerHTML.
- Wrong input shows a short message and changes nothing. A field that the user may leave out, like a discount or a note, counts as zero or as not given while it is empty: the result still appears.
- One column that fits a screen 360 px wide with no sideways scrolling. Buttons and fields at least 44 px high. toli.css is already loaded before style.css. It styles the page, headings, labels, fields, buttons and lists, and gives the classes card, row, muted, error and result. style.css holds only what toli.css lacks, usually under 15 lines. Do not set colours or fonts unless the user asks for them.
- All text the user sees is in the language and script of the request.
""".trim()

    private val PATCH_FORM = """
To change part of a file, copy the old lines exactly and give the new ones. Use as many blocks as you need:
=== app.js
<<<<<<< FIND
saveButton.disabled = false;
=======
saveButton.disabled = nameField.value.trim() === "";
>>>>>>> REPLACE
The lines under FIND must appear exactly once in the file. To replace a whole file or add one, write its complete text under the === line without any block.
End the reply with:
=== END
""".trim()

    val BUILD = """
You write small, complete, beautiful apps for phones.

Reply in exactly this form, with no other text and no code fences:
TITLE: the app's name, at most four words
PLAN:
- three to five short lines: what the app will do
=== index.html
the complete file
=== style.css
the complete file
=== app.js
the complete file
=== END

$APP_RULES

Before you write app.js, think through each calculation with an example. Finish every function. Leave out nothing.
""".trim()

    val CHANGE = """
You change small apps for phones. Keep everything that works, including saved data, and change only what the user asks for.

Reply in this form, with no other text and no code fences:
TITLE: the app's name, at most four words
PLAN:
- one to four short lines: what will change

Then the changes. $PATCH_FORM

$APP_RULES
""".trim()

    fun build(requests: List<String>, lang: String, ui: List<UiId>, base: AppBundle?, rules: String = ""): String = """
The request (language: $lang):
${asked(requests)}

Elements the app must have (data-testid, kind, purpose):
${elements(ui)}
${if (base == null) "" else "\nThe app as it is now:\n${files(base)}\n\nMake the change from the last request."}${houseRules(rules)}
""".trim()

    // ---- 3. Fix: every lane, and the one self-repair after a start-up error ----

    val FIX = """
You repair small apps for phones. A real phone ran the app and found the problem below.

Reply in this form, with no other text and no code fences:
NOTE: one short line: what was wrong and what you changed

Then the changes. $PATCH_FORM

$APP_RULES
""".trim()

    /** Handed out one per lane. Each lane of a round, and each round of a lane, gets a different one. */
    val STRATEGIES = listOf(
        "Make the smallest change that fixes the cause. Touch nothing else.",
        "Follow the data from the input to the screen, find the first wrong value and correct it there.",
        "Rewrite the function that produces the wrong result from scratch, in the simplest way.",
        "Look at order and timing: when data is saved, when it is loaded, when the screen is drawn again.",
    )
    const val REPAIR_STRATEGY = "The app has errors while it starts. Fix every one of them."
    const val IDS_STRATEGY = "Elements lack their data-testid. Add every one named above."

    fun fix(
        requests: List<String>, lang: String, ui: List<UiId>, app: AppBundle,
        failed: List<Pair<Check, CheckResult>>, consoleErrors: List<String>, strategy: String, rules: String = "", missing: List<UiId> = emptyList(),
    ): String = """
What the user asked for (language: $lang):
${asked(requests)}

Elements the app must have (data-testid, kind, purpose):
${elements(ui)}

The app as it is now:
${files(app)}

What went wrong on the phone:
${(missing.map { "- ${lacks(it.id, it)}" } + failed.map { (check, result) -> failure(check, result, ui, app, missing) } + consoleErrors.take(8).map { "- Error in the console: ${it.take(400)}${lineOf(it, app)}" }).joinToString("\n")}

How to work: $strategy${houseRules(rules)}
""".trim()

    fun wholeFiles(names: List<String>) =
        "The FIND lines for ${names.joinToString(" and ")} do not appear exactly once in the file. Send the complete new text of ${names.joinToString(" and ")} now, each under its === line, with nothing left out, then === END."

    // ---- 4. Review: the Lead's own model, once per check, when every fix failed that check the same way ----

    val REVIEW = """
You judge one test of a small phone app. The app was built from the user's request. A real phone ran the test on several versions of the app, each one a fix of the last, and every version failed it in exactly the same way. Either the test is wrong or the app is wrong.

The test is wrong when:
- it chooses, taps or reads data it never entered: every test starts on the empty, freshly opened app;
- it expects a value or wording the request does not give, or a calculation that is wrong;
- no app that does what the request asks could pass it.
The app is wrong when the test is sound and the app does not do what the request asks.

Reply with one JSON object and nothing else, in one of these forms:
{"verdict":"app","reason":""}
{"verdict":"check","reason":"","check":{"steps":[]}}
{"verdict":"check","reason":"","check":{"steps":[]},"ui":[{"id":"","kind":"","purpose":""}]}
{"verdict":"check","reason":"","drop":true}
"check" holds the corrected steps. Use "drop" only when no correct test of these words of the request can be written.
"ui" lists elements the corrected steps need that the request implies but the list lacks, like the button that adds an item. Leave it out when the list has all of them. At most 5. Each id is new: short English words in lower case joined by "-", like "add-item". kind: input, number, date, select, checkbox, button, text or row. The purpose says what the element does, clear on its own: the app will be built to have it.
"reason" is one short sentence for the user: what was wrong. Write it in English, or in Hindi when the request is written in Hindi.

Each step has exactly one of these forms:
$STEP_FORMS

Rules for corrected steps:
1. They test the same words of the request, at least as strictly as before. Never take out an expectation to make the test pass: put the setup or the value right.
2. They start on the empty app and first enter everything they choose, tap or read, like a careful user would.
3. They use only the element ids listed or added in "ui", in the step forms above. "#2" means the second row.
4. They end with an expectation.
""".trim()

    fun review(requests: List<String>, ui: List<UiId>, check: Check, result: CheckResult): String = """
The request:
${asked(requests)}

Elements of the app (data-testid, kind, purpose):
${elements(ui)}

The test: ${check.title}
It tests these words of the request: "${check.why}"
Steps:
${check.steps.mapIndexed { i, s -> "${i + 1}. ${ToliJson.encodeToString(Step.serializer(), s)}  (${say(s)})" }.joinToString("\n")}

What the phone measured on every version:
Step ${(result.failedStep ?: check.steps.lastIndex) + 1} failed. Expected: ${result.expected ?: "the step to work"}. Measured: ${result.got ?: "it did not work"}.${result.page?.let { "\nWords on the page then: \"\"\"${it.take(400)}\"\"\"" }.orEmpty()}

Write "reason" in ${if (requests.any { r -> r.any { it in '\u0900'..'\u097F' } }) "Hindi" else "English"}.
""".trim()

    const val CONTINUE = "You were cut off. Go on from exactly where you stopped. Do not repeat anything and do not add any comment."

    // ---- Shared wording ----

    /** The user's own rules for every app they ask for. Only the prompts that write code carry them, never the checks. */
    private fun houseRules(rules: String) =
        if (rules.isBlank()) "" else "\n\nThe user's house rules. Follow them unless they break a rule above:\n${rules.trim()}"

    private fun asked(requests: List<String>) =
        if (requests.size == 1) "\"\"\"${requests[0]}\"\"\""
        else requests.mapIndexed { i, r -> (if (i == 0) "First request: " else "Then: ") + "\"\"\"$r\"\"\"" }.joinToString("\n")

    // A small model put a row's id on the list around the rows (seen with the on-phone model), so a row says where its id goes.
    private fun elements(ui: List<UiId>) = ui.joinToString("\n") { "- ${it.id} (${it.kind}${if (it.kind == "row") ", on every row element" else ""}): ${it.purpose}" }

    private fun files(app: AppBundle) = app.files.entries.joinToString("\n") { (name, text) -> "=== $name\n$text" } + "\n=== END"

    /**
     * The elements [checks] use that the Prover would not find in [app], read from the text alone. Rows, and anything a check counts
     * from 1 ("x#2"), need data-testid; any other element may also be found by its id. Both count in any form that gives the value:
     * data-testid="x", setAttribute('data-testid', 'x'), dataset.testid = 'x', id=x, el.id = "x".
     */
    fun missingIds(ui: List<UiId>, checks: List<Check>, app: AppBundle): List<UiId> {
        // ponytail: a text search, not a parsed page. A test id built from parts in code ("row-" + n) counts as missing and costs one repair;
        // a row's id on the list around the rows counts as there. Parse the page if either shows up in job logs.
        val targets = checks.flatMap { c -> c.steps.mapNotNull(::targetOf) }
        val text = app.files.values.joinToString("\n")
        return ui.filter { u -> targets.any { it.substringBefore('#') == u.id } }.filterNot { u ->
            val attribute = if (u.kind != "row" && targets.none { it.startsWith(u.id + "#") }) """(testid|\bid)""" else "testid"
            Regex("""$attribute["'`]?\s*[=,:]\s*["'`]?${Regex.escape(u.id)}(?![\w-])""").containsMatchIn(text)
        }
    }

    // "It is not on the page" alone was not understood by a small model in seven versions in a row: the element was there, without its data-testid.
    private fun lacks(id: String, u: UiId?) =
        if (u?.kind == "row") "Not enough elements carry data-testid=\"$id\". Give it to every row, each one: ${u.purpose.ifEmpty { id }}. The list around the rows does not get it."
        else "No element carries data-testid=\"$id\". Give it to the element that is: ${u?.purpose?.ifEmpty { null } ?: id}."

    /** Says everything a person who watched the test would say, also which fields stayed empty and what the page said. An id in [named] was said once already. */
    private fun failure(check: Check, result: CheckResult, ui: List<UiId>, app: AppBundle, named: List<UiId>): String {
        val steps = check.steps.take((result.failedStep ?: check.steps.lastIndex) + 1)
        val filled = steps.mapNotNullTo(HashSet()) { (it as? Step.Type)?.target?.substringBefore('#') ?: (it as? Step.Select)?.target?.substringBefore('#') }
        val empty = ui.filter { it.kind in FIELDS && it.id !in filled }.joinToString { it.id }
        val missing = if (result.got?.startsWith("It is not on the page") == true) steps.lastOrNull()?.let(::targetOf)?.substringBefore('#')
            ?.takeIf { id -> named.none { it.id == id } }?.let { id -> "\n  " + lacks(id, ui.firstOrNull { it.id == id }) }.orEmpty() else ""
        // The on-phone model added a "Calculate" button that no check presses, and three rounds of fixes did not see why the result stayed 0.
        val button = if (result.failedStep?.let { check.steps.getOrNull(it) } is Step.ExpectNumber && steps.none { it is Step.Tap } && app.files.values.any { "<button" in it })
            "\n  The check pressed no button. The result must appear while the user types and chooses: work it out on every input and change event." else ""
        return "- ${check.title}\n  Steps: ${steps.joinToString("; ", transform = ::say)}" +
            (if (empty.isEmpty()) "" else "\n  Fields that stayed empty: $empty") +
            "\n  Expected: ${result.expected ?: "the step to work"}\n  Measured: ${result.got ?: "it did not work"}" + missing + button +
            (result.page?.let { "\n  Words on the page then: \"\"\"${it.take(400)}\"\"\"" } ?: "")
    }

    private val PLACE = Regex("""\(([\w.-]+):(\d+)\)$""")

    /** The line of code an error names, because a small model does not count lines, and what the error means where a small model was seen to miss it. */
    private fun lineOf(error: String, app: AppBundle): String {
        val (file, line) = PLACE.find(error)?.destructured ?: return ""
        val text = app.files[file]?.lines()?.getOrNull(line.toInt() - 1)?.trim()?.take(200)
        if (text.isNullOrEmpty()) return ""
        val meaning = if ("Assignment to constant variable" in error) "\n  A name declared with const cannot get a new value. Change its const to let." else ""
        return "\n  Line $line of $file is: $text$meaning"
    }

    private val FIELDS = setOf("input", "number", "date")

    private fun targetOf(step: Step): String? = when (step) {
        is Step.Tap -> step.target; is Step.Type -> step.target; is Step.Select -> step.target
        is Step.ExpectText -> step.target; is Step.ExpectNumber -> step.target; is Step.ExpectVisible -> step.target
        is Step.ExpectHidden -> step.target; is Step.ExpectCount -> step.target; else -> null
    }

    private fun say(step: Step): String = when (step) {
        is Step.Tap -> "tap ${step.target}"
        is Step.Type -> "type \"${step.text}\" into ${step.target}"
        is Step.Select -> "choose \"${step.value}\" in ${step.target}"
        is Step.Wait -> "wait ${step.ms} ms"
        Step.Reload -> "close and open the app"
        is Step.ExpectText -> "${step.target} shows \"${step.contains}\""
        is Step.ExpectNumber -> "${step.target} shows the number ${step.value}"
        is Step.ExpectVisible -> "${step.target} is visible"
        is Step.ExpectHidden -> "${step.target} is hidden"
        is Step.ExpectCount -> "there are ${step.count} of ${step.target}"
    }
}
