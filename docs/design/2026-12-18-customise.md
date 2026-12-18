# Design: customise and own the app (round3)

Date: 18 December 2026. Branch: `round3`, from `a72e7c8` (release v0.1.0). Approved in conversation on 18 December 2026.

## Goal

People who code can shape and own the apps Toli builds: change how an app looks, read and edit its code, go back to any version, and read, add, remove or write its checks. Toli also gets faster on the model that runs on the phone.

Success means:
- Every feature below works on two linked phones (OnePlus 10T and Galaxy A17 5G) with no internet and with the on-phone model.
- The model writes fewer characters for a first version, measured on the phones before and after on the same requests.
- v0.1.0 job logs still open, and the v0.1.0 release stays untouched until this work passes on both phones.

## Non-goals

GitHub sync, accounts, templates, device bridges (camera, sensors), APK export, per-app house rules, a full file tree or terminal. Hindi output quality is not claimed.

## Ground rules

- Every change is a job-log entry, so every phone shows it and any phone can take over. Only the Lead appends; other phones send a wish (existing `want` and `grant` path).
- New fields have defaults, so logs from v0.1.0 still decode.
- Nothing here weakens the sandbox: no network, the same page policy.
- A version hash is still the hash of the bundle the model or the user wrote. The built-in stylesheet and the theme are added when the app is shown, tested or exported, never stored in the version.

## 1. Speed and themes

### Built-in stylesheet

- `core`: `BaseStyle.kt` holds the stylesheet text and `fun styled(bundle: AppBundle, theme: Theme): AppBundle`.
  - It adds `toli.css` (theme variables, then the base rules) to the bundle, replacing any file of that name.
  - It inserts `<link rel="stylesheet" href="toli.css">` as the first element of `<head>` in `index.html` (or at the start of the file when there is no `<head>`).
  - It is pure and has unit tests.
- The base rules style `body`, headings, `label`, `input`, `select`, `textarea`, `button`, `ul`/`ol`/`li`, and the classes `card`, `row`, `muted`, `error` and `result`. They use the variables `--accent`, `--bg`, `--surface`, `--ink`, `--muted`, `--line`, `--radius` and `--scale`.
  - Fields and buttons are at least 44 px high, field text at least 16 px, one column fits 360 px, and the system font is used.
- `app`: every place that builds a `Site` (`WebAppDriver`, `RunActivity`, the stage) and every export (share as HTML, add to home screen, zip) uses `styled(bundle, view.theme)`. The tester phone therefore tests what the user sees.
- `Prompts.APP_RULES`: one short paragraph replaces the styling line.
  - `toli.css` is already loaded before `style.css` and covers those elements and classes.
  - `style.css` holds only what it lacks, usually under 15 lines, with no colours and no fonts.

### Theme

- `core/job/Job.kt`:
  - `@Serializable data class Theme(val accent: String = "teal", val mode: String = "auto", val large: Boolean = false, val square: Boolean = false)`.
  - `accent` is one of `teal`, `blue`, `violet`, `rose`, `orange` or `green`, and `mode` is one of `auto`, `light` or `dark`. An unknown value falls back to the default.
- New event `@SerialName("styled") Styled(val theme: Theme, val by: NodeId)`. Its fold sets `JobView.theme` and changes nothing else: no new version, no new test.
- `CrewEngine.style(job, theme)`: a wish. The Lead appends it at any time and publishes it; it does not interrupt work.
- UI: a Theme sheet on the finished screen with accent swatches, Light/Dark/Auto, Large text and Square corners. The open app reloads at once.

### Measuring the speed

Same phones, model (Gemma 4 E2B on the phone), crew and three requests (tip calculator, expense split, unit converter), before (`a72e7c8`) and after. For each run, record the characters per file of the first version and the build milliseconds from the job log. Report every run. Claim only the measured difference.

## 2. Own the code

### Versions

- `JobView.history`: the main versions in log order: the first build, the self-repair, each kept fix, and each edit or restore. For each one: version, note, phone, model, time, and the newest proof of it (passed / total). Race candidates that were not kept are left out.
- UI: a Versions sheet.
  - *Open* runs that version full screen (existing `runApp(job, version)`).
  - *Compare* shows, per file, lines added and removed against the version before it (a line diff, small files, so a plain LCS is enough).
  - *Restore* makes it current again through the edit path below, with the note "Restored version N".

### Code view and editor

- UI: a Code screen with one tab per file, monospace text, simple colouring (tags, strings, comments, keywords) and Copy.
- *Edit* turns the tab into a text field with a row of symbols above the keyboard: Tab `{ } ( ) [ ] < > / = ; : " ' . , +`.
- *Save* checks the edit (total under 200 KB, the same file names, `index.html` present) and sends it as an edit.

### Edit event

- New event `@SerialName("edited") Edited(val version: Hash, val bundle: AppBundle, val by: NodeId, val note: String)`, where `version = bundle.hash`.
- Its fold:
  - adds the version, makes it current, and sets `built = true`;
  - sets `handmade = true` and `repaired = true` (no automatic start-up repair of a hand edit);
  - clears the races, starts fresh proofs (`freshFrom = proofs.size`), clears `done` and `stopped`, and resets the budget.
- The Lead accepts it only when the job is over and both checks and a build exist. It refuses a bundle over 200 KB or without `index.html`.
- `nextStep`: when the current version is handmade, has a failing proof and no race has started, the job stops with "Your change did not pass every check. Change it again, or tap Try again to let the crew fix it."
  - `Try again` pins the last request again, which clears `handmade`, so the crew fixes it as usual.

### Export zip

The current version through `styled(...)`, plus `checks.json` (the live checks and their elements, in the format the tester writes), shared as `<title>.zip` through the share sheet (`java.util.zip`, the existing file provider).

## 3. Own the tests

### Checks screen

Every live check with its steps in plain words (the wording the fix prompt already uses).

- *Remove*: the existing `dispute(job, checkId, "Removed by you.")`. The app is then tested on the checks that are left (the existing behaviour). The last live check cannot be removed: the Lead refuses a dispute that would leave none, and the button is hidden when one check is left.
- *Add a check in plain words*: sent as a change request, `"Check that " + text`. The tester writes 1 to 5 new checks for it (existing change path). The builder changes the app only where needed.
- *Edit as JSON*: the live checks and their elements, as `{"ui":[...],"checks":[...]}`, in the code editor.
  - Save reads the text with `readChecks`. Anything in `dropped`, a step target that is not in `ui`, no checks left, or a text over 128,000 characters refuses the save and lists the reasons. `readChecks` keeps the job log's own limits (40 checks, 100 ui ids, 40 steps per check).
  - Otherwise it sends a checks-set event.

### Checks-set event

- New event `@SerialName("checksSet") ChecksSet(val by: NodeId, val ui: List<UiId>, val checks: List<Check>, val note: String)`.
- Its fold:
  - replaces `ui` and `checks`, clears `disputed`, and sets `checksReady = true`;
  - clears the races, starts fresh proofs, clears `done` and `stopped`, resets the budget, and sets `handmade = false`.
- The Lead accepts it only when the job is over and a build exists.
- Next: the current version is tested on the new checks. If it fails, the crew fixes the app (the normal race). Writing a failing check and letting the crew make it pass is the point.

### House rules

- A text of up to 400 characters, kept on the phone (shared preferences) and edited in a sheet on the home screen.
- `Pinned` gains `val rules: String = ""`. The request hash still covers only the request, so a retry still matches.
- `JobView.rules` is the newest request's rules.
- `Prompts.build`, `change` and `fix` add, when the rules are not empty: "The user's house rules. Follow them unless they break a rule above:" and the text.
- The checks prompt never gets them, so the tester stays independent of the builder.

## Wishes the Lead accepts

`grant` today accepts `Done`, `Stopped`, `Pinned` and `Disputed`. It also accepts `Styled`, `Edited` and `ChecksSet`.

`granted` treats a wish as done when, since the wish's `prev`, the log holds:
- for `Styled`, the same theme;
- for `Edited`, the same version;
- for `ChecksSet`, the same checks.

`Edited` and `ChecksSet` interrupt the job so that the Lead's loop picks it up.

## Errors

- An edit, restore or JSON that breaks a rule is refused on the phone before it is sent, with the file or line and the reason.
- A refusal by the Lead shows as the existing "could not be saved" message.

## Testing

- `core` unit tests:
  - `styled` (link inserted once, no `<head>` case, file replaced);
  - `Theme` fallback;
  - each new event's fold;
  - `nextStep` for a failing handmade version and for a checks set;
  - `granted` for each new wish;
  - house rules in the build, change and fix prompts and not in the checks prompt;
  - old logs decode.
- On the phones, with the crew linked: theme change shown on both phones; an edit that passes; an edit that fails and stops, then Try again fixes it; restore; compare; zip export opens in a browser; remove a check; add a check in plain words; JSON edit with a failing check leads to a fix; house rules followed. A step counts as tested only when it is seen on a phone.

## Order

1. Speed and themes, with the before-and-after measurement.
2. Own the code.
3. Own the tests.

Each group is committed when its phone steps pass. Release v0.2.0 only with the user's OK.

## Risks

- A small model may still write long CSS or ignore house rules. The measurement shows the first; the house-rules phone step shows the second.
- Editing code on a phone screen is cramped. The editor is a plain text field with a symbol row, not a full IDE.
- Time: the Round 2 deadline is 20 December 2026, 23:59 IST. Groups that do not pass in time stay on `round3` and are not released.
