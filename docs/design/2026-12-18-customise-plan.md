# Customise and own the app: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task by task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** themes and a built-in stylesheet (less model output), versions, code view and editing, zip export, a checks screen with JSON editing, and house rules, all through the crew's job log.

**Architecture:** three new job events (`styled`, `edited`, `checksSet`) and one new `Pinned` field (`rules`), folded by `JobView` and granted by the Lead like the existing wishes. A pure `styled(bundle, theme)` adds `toli.css` wherever an app is shown, tested or exported. The Compose screens only call new `CrewActions`.

**Tech stack:** Kotlin 2, Jetpack Compose, kotlinx.serialization, JUnit in `core`, the existing WebView sandbox. No new dependencies.

**Spec:** `docs/design/2026-12-18-customise.md`. Read it first.

## Global constraints

- Branch `round3`. v0.1.0 (`a72e7c8`) is not touched. No push or release without the user's OK.
- New serialized fields have defaults, so v0.1.0 logs decode.
- Every sentence that reaches a screen has its Hindi: `app/src/main/res/values-hi/strings.xml` for UI strings, `core/.../Translated.kt` for engine messages (`TranslatedTest` enforces this).
- Limits: edited bundle at most 200 KB in total and must contain `index.html`; house rules at most 400 characters.
- Theme values: accent `teal|blue|violet|rose|orange|green`, mode `auto|light|dark`; anything else falls back to the default `Theme()`.
- Build and test with `/Users/mac/Documents/Projects/Iqoo/briefs/gbuild.sh <tree> <log> <tasks>`. Core tests: `:core:test`. App: `:app:assembleDebug`.
- Stage files by explicit path. Never `git add -A`, never bare `git stash`.
- A phone step counts only when seen on a phone (screenshot or job log), with the crew linked.

## Review focus

1. An edit or restore while a job is still running: the Lead refuses it, and the phone says so; nothing half-applies. (Task 6 test.)
2. A JSON checks edit whose step targets an element missing from `ui`: refused with the check and step named. (Task 9 test.)
3. An old v0.1.0 log (no `rules`, no new events) folds to the same view as before. (Task 2 and Task 10 tests.)
4. A theme change during a running job: applied, does not interrupt or restart the job. (Task 2 test.)
5. Restoring the version that is already current: no new event, no re-test. (Task 6 test.)

---

### Task 1: Built-in stylesheet and `styled`

**Files:**
- Create: `core/src/main/kotlin/dev/toli/core/job/BaseStyle.kt`
- Modify: `core/src/main/kotlin/dev/toli/core/job/Job.kt` (add `Theme`)
- Test: `core/src/test/kotlin/dev/toli/core/job/BaseStyleTest.kt`

**Interfaces:**
- Produces: `@Serializable data class Theme(val accent: String = "teal", val mode: String = "auto", val large: Boolean = false, val square: Boolean = false)` with `fun safe(): Theme` (unknown values become defaults); `const val BASE_CSS_NAME = "toli.css"`; `fun styled(bundle: AppBundle, theme: Theme): AppBundle`.

- [ ] **Step 1: Write failing tests** in `BaseStyleTest`:
  - `link goes first in head, once`: `styled(AppBundle(mapOf("index.html" to "<html><head><title>a</title></head><body></body></html>")), Theme())` gives an `index.html` whose `<head>` starts with `<link rel="stylesheet" href="toli.css">`, and the link appears exactly once even when `styled` runs on its own output.
  - `no head`: `"<body>x</body>"` gets the link at the very start.
  - `replaces a model toli css`: a bundle with `"toli.css" to "x"` comes back with the built-in text (contains `--accent`).
  - `theme sets variables`: `Theme(accent = "rose", mode = "dark", large = true, square = true)` gives a `toli.css` containing the rose hex, a dark `--bg`, `--scale: 1.15` and `--radius: 0`.
  - `unknown theme values fall back`: `Theme("pink", "night").safe() == Theme()`.
  - `version hash unchanged`: `bundle.hash` before `styled` equals `bundle.hash` of the same bundle after calling `styled` (styled returns a new bundle and does not change the input).
- [ ] **Step 2:** Run `:core:test --tests '*BaseStyleTest*'`, expect FAIL (unresolved `styled`).
- [ ] **Step 3: Implement.** `BASE_CSS` covers `body`, `h1`-`h3`, `label`, `input`, `select`, `textarea`, `button`, `ul`/`ol`/`li` and the classes `.card .row .muted .error .result`, with every colour and size from `--accent --bg --surface --ink --muted --line --radius --scale`. Fields and buttons have `min-height: 44px`, field text `calc(16px * var(--scale))`, `max-width` one column, `font-family: system-ui`. Mode `auto` uses `@media (prefers-color-scheme: dark)`. Accent hexes: teal `#0f766e`, blue `#1d4ed8`, violet `#6d28d9`, rose `#be123c`, orange `#c2410c`, green `#15803d`.
- [ ] **Step 4:** Run the test, expect PASS.
- [ ] **Step 5:** Commit `BaseStyle.kt`, `Job.kt`, `BaseStyleTest.kt`: "Built-in toli.css and themes, added when an app is shown".

### Task 2: `styled` event, wish, and styled apps on every phone

**Files:**
- Modify: `core/.../job/Job.kt` (event), `core/.../job/JobView.kt` (fold), `core/.../crew/CrewEngine.kt` (wish, grant, granted, `Prove` and `Show` bundles)
- Test: `core/src/test/kotlin/dev/toli/core/job/JobLogTest.kt` (folds and `nextStep`), `core/src/test/kotlin/dev/toli/core/crew/CrewTest.kt` (engine, with `Fakes.kt`); existing files, add cases

**Interfaces:**
- Consumes: `Theme`, `styled` (Task 1).
- Produces: `JobEvent.Styled(val theme: Theme, val by: NodeId)` (`@SerialName("styled")`); `JobView.theme: Theme = Theme()`; `CrewEngine.style(job: String, theme: Theme)`.

- [ ] **Step 1: Failing tests:**
  - `styled changes only the theme`: fold a done job, then `Styled(Theme("blue"), node)`; `done`, `current`, `proofs` and `phase` are unchanged and `theme.accent == "blue"`.
  - `theme wish during a running job does not interrupt it` (engine test): the Lead appends `Styled` while a build is running; the build's `Built` event still lands and no second `Pinned` or `Stopped` appears.
  - `a repeated theme wish is granted once`.
  - `prove and show carry the styled bundle`: the `CrewMsg.Prove` and `CrewMsg.Show` the Lead sends contain `toli.css`. The `TryFix` bundle does not.
  - `old log decodes`: a log JSON captured from v0.1.0 (copy one `checks`, `built` and `done` entry from an existing test fixture) folds to the same `JobView` fields as before.
- [ ] **Step 2:** Run them, expect FAIL.
- [ ] **Step 3: Implement.** In `grant`, accept `Styled` and `publish()` after append without `interrupt`. In `granted`, `Styled` is granted when a later `Styled` with an equal theme exists. Use `styled(bundle, view.theme)` at `CrewEngine.kt:671` (partial show), `:706` (prove ask) and `:772` (present). Leave `:699`, `:752` and `:895` unstyled.
- [ ] **Step 4:** Run `:core:test`, expect PASS (all tests).
- [ ] **Step 5:** Commit: "Theme is a log entry; the tester and the stage get the styled app".

### Task 3: The model writes less CSS

**Files:**
- Modify: `core/.../agent/Prompts.kt` (`APP_RULES`)
- Test: `core/src/test/kotlin/dev/toli/core/agent/PromptsTest.kt`

- [ ] **Step 1: Failing test** `build prompt says toli css is loaded`: `Prompts.BUILD` contains `toli.css`, `card`, `row`, `result`, and does not contain `one accent colour`.
- [ ] **Step 2:** Run, expect FAIL.
- [ ] **Step 3:** In `APP_RULES` replace the last two styling sentences of the "One column" line with: `"toli.css is already loaded before style.css. It styles the page, headings, labels, fields, buttons and lists, and gives the classes card, row, muted, error and result. style.css holds only what toli.css lacks, usually under 15 lines. Do not set colours or fonts."` Keep "One column that fits a screen 360 px wide with no sideways scrolling."
- [ ] **Step 4:** Run `:core:test`, expect PASS.
- [ ] **Step 5:** Commit: "Prompt: toli.css is loaded, so style.css stays short".

### Task 4: Theme sheet and styled exports (app)

**Files:**
- Create: `app/src/main/kotlin/dev/toli/crew/ui/ThemeSheet.kt`
- Modify: `app/.../ui/State.kt` (`CrewActions.setTheme`, `JobUi.theme`), `app/.../Controller.kt` (`withApp` passes `styled(bundle, view.theme)`; `setTheme` calls `engine.style`), `app/.../ui/Finished.kt` (a "Theme" button opens the sheet), `app/.../ui/Derive.kt` (fill `JobUi.theme`), strings in `values` and `values-hi`

**Interfaces:**
- Consumes: `Theme`, `styled`, `CrewEngine.style`.
- Produces: `CrewActions.setTheme(theme: Theme)` (open job); `JobUi.theme: Theme`.

- [ ] **Step 1:** Implement the sheet: six accent swatches, a three-way Light/Dark/Auto choice, switches for Large text and Square corners. Each change calls `setTheme` at once. The running app on the stage reloads when `JobUi.theme` changes (key the stage WebView load on `theme`).
- [ ] **Step 2:** `:app:assembleDebug` and `:core:test` pass (`TranslatedTest` included).
- [ ] **Step 3: Phone step.** Install on both phones (crew linked). Build an app, change the accent and Dark on the OnePlus. Screenshot both phones: both show the new look. Share as HTML and open it in Chrome: it has the theme.
- [ ] **Step 4:** Commit: "Theme sheet; shared and home-screen apps carry the theme".

### Task 5: Measure the speed

**Files:**
- Create: `docs/bench/style.md`

- [ ] **Step 1: Before.** Install the `a72e7c8` debug build on both phones. Model: Codex on the Galaxy (checks), Gemma 4 E2B on the OnePlus (builds). Run the three requests from the spec once each. From each job log record: build ms of the first version and characters per file.
- [ ] **Step 2: After.** Same with the Task 4 build.
- [ ] **Step 3:** Write the table (every run, build commit, phone, model, date) and the median difference to `docs/bench/style.md`. Commit: "Measured: first versions with toli.css".

### Task 6: `edited` event

**Files:**
- Modify: `core/.../job/Job.kt`, `JobView.kt`, `NextStep.kt`, `CrewEngine.kt`, `core/.../Translated.kt`
- Test: `JobLogTest.kt`, `CrewTest.kt`

**Interfaces:**
- Produces: `JobEvent.Edited(val version: Hash, val bundle: AppBundle, val by: NodeId, val note: String)` (`@SerialName("edited")`); `JobView.handmade: Boolean`; `const val EDIT_FAILED = "Your change did not pass every check. Change it again, or tap Try again to let the crew fix it."`; `CrewEngine.edit(job: String, bundle: AppBundle, note: String)`; `fun editProblem(bundle: AppBundle): String?` (null when it may be sent: at most 200 KB total, has `index.html`).

- [ ] **Step 1: Failing tests:**
  - `edit makes a new current version and reopens the job` (fold): after a done job, `Edited` gives `current == bundle.hash`, `done == null`, `handmade`, `repaired`, `phase == PROVE`.
  - `failing handmade version stops` (`nextStep`): with a failing proof of the edited version and no race, `Next.Stop(EDIT_FAILED)`.
  - `try again after a failed edit starts a race`: a repeated `Pinned` clears `handmade`; `nextStep` gives `StartRace`.
  - `lead refuses an edit while the job runs` (engine): no `Edited` in the log; the phone gets the refusal message.
  - `restoring the current version adds nothing`: `edit(job, view.bundle!!, "Restored version 1")` appends no event.
  - `editProblem`: 201 KB bundle and a bundle without `index.html` give a reason; a normal bundle gives null.
- [ ] **Step 2:** Run, expect FAIL.
- [ ] **Step 3: Implement** the fold as the spec says, the `nextStep` line before the race decision, grant (accept only when `over && built && checksReady`, refuse with `Refused` otherwise, skip when `version == current`), `granted` by version, `interrupt` after append. Add `EDIT_FAILED` and the refusal text to `Translated.kt`.
- [ ] **Step 4:** Run `:core:test`, expect PASS.
- [ ] **Step 5:** Commit: "Hand edits and restores are log entries, tested, and never rewritten by the crew".

### Task 7: History, line diff and checks JSON (core)

**Files:**
- Create: `core/src/main/kotlin/dev/toli/core/job/History.kt`
- Test: `core/src/test/kotlin/dev/toli/core/job/HistoryTest.kt`

**Interfaces:**
- Produces:
  - `data class VersionRow(val n: Int, val version: Hash, val note: String, val by: NodeId, val model: String, val at: Long, val passed: Int?, val of: Int?)`;
  - `fun JobView.history(): List<VersionRow>` (round-0 builds, self-repair, kept fixes, edits; in log order; `n` from 1; newest proof of that version);
  - `data class DiffLine(val kind: Char, val text: String)` with kind `' '`, `'+'`, `'-'`; `fun lineDiff(old: String, new: String): List<DiffLine>` (LCS over lines);
  - `fun checksJson(ui: List<UiId>, checks: List<Check>): String` (pretty JSON in the tester's reply format, readable by `readChecks`).

- [ ] **Step 1: Failing tests:** history of a job with a first build, a race with one kept and one lost candidate, and an edit has 3 rows with notes in order and the lost candidate absent; `lineDiff("a\nb\nc", "a\nx\nc")` is `[' ' a, '-' b, '+' x, ' ' c]`; `readChecks(checksJson(ui, checks))` returns the same steps and ui.
- [ ] **Step 2:** Run, expect FAIL.
- [ ] **Step 3:** Implement. `lineDiff` is an O(n·m) LCS table: mark it `// ponytail: O(n*m), fine for apps under 200 KB; Myers if files grow`.
- [ ] **Step 4:** Run, expect PASS. **Step 5:** Commit: "Version history, line diff and checks as JSON".

### Task 8: Versions sheet, code screen and zip (app)

**Files:**
- Create: `app/.../ui/Versions.kt`, `app/.../ui/Code.kt` (tabs, colouring, symbol row, editor), `app/.../runtime/ExportZip.kt`
- Modify: `State.kt` (`JobUi.history`, actions), `Derive.kt`, `Controller.kt`, `Finished.kt` (buttons "Versions", "Code"), strings `values` and `values-hi`

**Interfaces:**
- Consumes: `history()`, `lineDiff`, `checksJson`, `editProblem`, `CrewEngine.edit`, `styled`.
- Produces: `CrewActions.editApp(files: Map<String, String>, note: String)`, `CrewActions.restore(version: Hash, n: Int)`, `CrewActions.exportZip()`; `fun exportZip(bundle: AppBundle, checksJson: String): ByteArray` in `ExportZip.kt`.

- [ ] **Step 1:** Versions sheet: rows from `JobUi.history` with "4/4" or "not tested"; Open (existing `runApp(job, version)`), Compare (diff against the previous row, `+` green and `-` red lines, per file with counts), Restore (`restore`, note "Restored version N").
- [ ] **Step 2:** Code screen: file tabs; read view with colouring by regex (HTML tags, CSS and JS strings, comments, keywords) as `AnnotatedString`; Copy; Edit switches to a monospace `BasicTextField` with the symbol row `Tab { } ( ) [ ] < > / = ; : " ' . , +` inserting at the cursor; Save runs `editProblem` and shows its reason, otherwise calls `editApp`. "Export zip" shares `exportZip(styled(bundle, theme), checksJson(...))` as `<title>.zip` through the existing file provider.
- [ ] **Step 3:** `:app:assembleDebug` and `:core:test` pass.
- [ ] **Step 4: Phone steps (crew linked):** an edit that passes (change a label in `index.html`; the tester runs every check; Done); an edit that fails (break the formula; job stops with `EDIT_FAILED`); Try again (the crew fixes it); Restore version 1 (re-tested, Done); Compare shows the lines; the zip opens in a file manager and its `index.html` runs in Chrome. Screenshots for each.
- [ ] **Step 5:** Commit: "Versions, code view and editor, zip export".

### Task 9: `checksSet` event and JSON validation (core)

**Files:**
- Modify: `Job.kt`, `JobView.kt`, `CrewEngine.kt`, `Translated.kt`
- Create: `core/src/main/kotlin/dev/toli/core/agent/CheckEdit.kt`
- Test: `JobLogTest.kt`, `CrewTest.kt`, `core/src/test/kotlin/dev/toli/core/agent/CheckEditTest.kt`

**Interfaces:**
- Produces: `JobEvent.ChecksSet(val by: NodeId, val ui: List<UiId>, val checks: List<Check>, val note: String)` (`@SerialName("checksSet")`); `CrewEngine.setChecks(job: String, ui: List<UiId>, checks: List<Check>)`; `sealed interface CheckEdit { data class Ok(val ui: List<UiId>, val checks: List<Check>) : CheckEdit; data class Refused(val reasons: List<String>) : CheckEdit }`; `fun readCheckEdit(text: String): CheckEdit`.

- [ ] **Step 1: Failing tests:** `readCheckEdit` refuses text that is not JSON, a check with a broken step (reason from `readChecks.dropped`), a step target missing from `ui` (reason names the check title and step number), and an empty list; accepts `checksJson` output. Fold: `ChecksSet` on a done job replaces checks, clears `disputed`, `done` and `handmade`, and `nextStep` gives `Prove`; a failing proof then gives `StartRace`. Engine: refused while the job runs.
- [ ] **Step 2:** Run, expect FAIL. **Step 3:** Implement as the spec says; grant like `Edited` (over and built), `granted` by equal checks, `interrupt` after append. **Step 4:** `:core:test` PASS. **Step 5:** Commit: "Checks can be set by hand; the crew fixes the app to meet them".

### Task 10: House rules (core)

**Files:**
- Modify: `Job.kt` (`Pinned.rules`), `JobView.kt` (`rules`), `agent/Prompts.kt`, `agent/Agent.kt`, `link/CrewMsg.kt` (`TryFix.rules`), `crew/CrewEngine.kt` (`ask`, `change` take rules; build and fix calls pass `view.rules`)
- Test: `PromptsTest.kt`, `JobLogTest.kt`

**Interfaces:**
- Produces: `JobEvent.Pinned(request, hash, lang, val rules: String = "")`; `JobView.rules: String`; `CrewEngine.ask(request: String, lang: String, rules: String = "")`, `CrewEngine.change(job: String, request: String, rules: String = "")`; `Prompts.build(..., rules: String = "")`, `Prompts.fix(..., rules: String = "")`; `const val MAX_RULES = 400`.

- [ ] **Step 1: Failing tests:** build, change and fix prompts with rules `"Labels in Hindi."` contain `The user's house rules. Follow them unless they break a rule above:` and the text; with empty rules they contain neither; `Prompts.checks(...)` never contains it; a retry `Pinned` with different rules still matches by hash; rules longer than 400 characters are cut to 400 at `pin`.
- [ ] **Step 2:** Run, expect FAIL. **Step 3:** Implement. **Step 4:** `:core:test` PASS. **Step 5:** Commit: "House rules travel with the request to the phone that writes the code".

### Task 11: Checks screen and house rules sheet (app)

**Files:**
- Create: `app/.../ui/ChecksScreen.kt`, `app/.../ui/RulesSheet.kt`
- Modify: `State.kt` (`CrewActions.addCheck(text: String)`, `CrewActions.setChecksJson(text: String)`, `CrewActions.setRules(text: String)`, `CrewUi.rules`), `Controller.kt` (rules in shared preferences `"rules"`, passed to `ask` and `change`), `Finished.kt` (a "Checks" button), `Home.kt` (a "House rules" button), strings `values` and `values-hi`

**Interfaces:**
- Consumes: `checksJson`, `readCheckEdit`, `CrewEngine.setChecks`, `dropCheck` (existing), `changeJob` (existing).

- [ ] **Step 1:** Checks screen: every live check with its steps in plain words; Remove (`dropCheck(id, "Removed by you.")`); a text field "Add a check" sending `changeJob("Check that " + text)`; "Edit as JSON" opens the code editor (Task 8) on `checksJson(...)`; Save runs `readCheckEdit` and lists the reasons or calls `setChecks`.
- [ ] **Step 2:** House rules sheet: a text field with a 400-character counter, saved on close.
- [ ] **Step 3:** `:app:assembleDebug` and `:core:test` pass.
- [ ] **Step 4: Phone steps (crew linked):** remove a check (re-tested on what is left); add a check in plain words (a new check appears, the app changes or passes); JSON edit adding a check the app fails (the crew fixes the app, then Done); house rule "All labels in Hindi" followed by a new build. Screenshots for each.
- [ ] **Step 5:** Commit: "Checks screen and house rules".

### Task 12: Docs and the release candidate

**Files:**
- Modify: `README.md` (features, Try it, known limits), `docs/design/2026-12-18-customise.md` only if behaviour differs

- [ ] **Step 1:** README: what each new screen does, the measured speed from `docs/bench/style.md` (only that number), and any limit seen in the phone steps.
- [ ] **Step 2:** Full `:core:test`, `:app:assembleDebug`, then `:app:assembleRelease -Prc` installed beside the debug app on the OnePlus: starts and builds one app.
- [ ] **Step 3:** Commit. Stop and ask the user before any push, tag or release.
