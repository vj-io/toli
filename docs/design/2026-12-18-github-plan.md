# Toli and GitHub Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Toli job can be mirrored to a GitHub repository (one commit per version, with proof statuses), published as a GitHub Pages link, take back commits made on a laptop for the crew to test on the phones, and answer issues labelled `toli` with a pull request.

**Architecture:** Four new job-log events record what is on GitHub, so every phone shows it and nothing depends on one phone's storage. A small GitHub REST client in `core` (plain `HttpURLConnection`, Git Data API, no git binary) and pure planning functions (what to push, what a pulled commit means) are tested on the JVM against `TestServer`. The app adds a token store (Android Keystore, like the model key), a sign-in sheet (device flow or pasted token), and one sync loop on the phone that signed in.

**Tech Stack:** Kotlin, kotlinx.serialization, Jetpack Compose, `HttpURLConnection`, Android Keystore AES-GCM, zxing (already a dependency for the QR code). No new dependencies.

**Spec:** `docs/design/2026-12-18-github.md` (approved 18 December 2026). It builds on `docs/design/2026-12-18-customise.md`.

**Where this plan refines the spec (the spec is amended in the same commit as this plan):** `Pushed` carries the history row `n` as well as the version, because a restore can repeat a version and rows, not hashes, are what gets mirrored; trees are written without `base_tree`, so a commit holds exactly that version's files and a removed file disappears; only issues by the owner or a collaborator are taken; Link creates a new private repository (linking an existing one is cut) and records GitHub's initial commit as `base`; a laptop commit is taken when a known commit is among its first-parent ancestors (not only its direct parent), and one that arrives while the job runs waits for the job to end instead of being refused; rows made to answer an issue reach `main` only through the merged pull request.

## Global Constraints

- The token is stored only on the phone that signed in, encrypted with an Android Keystore AES-GCM key. It never enters the job log, a crew message, a log line, an exception message, `toString()`, a screenshot taken by Toli, or the repository.
- Nothing is sent to GitHub for a job until the person taps "Link to GitHub" on it; "Unlink" stops all traffic for that job. Publishing asks first and says the code becomes public.
- Toli never force-pushes and never rewrites GitHub history. Every write names its parent commit, and Toli writes only when GitHub's head is a commit Toli already knows.
- Only the Lead appends to the job log; other phones send wishes. Every new event and field has a default, so v0.1.0 logs (`core/src/test/resources/v010-job.jsonl`) fold as before. A version hash stays the hash of the bundle the model or the person wrote.
- Every exhaustive `when` over `JobEvent` gets a branch for each new event: `core/.../job/JobView.kt`, `core/.../job/Admit.kt` (two), `core/.../crew/CrewEngine.kt` (`grant` and wherever `Styled` is special-cased), `app/.../ui/Words.kt`. Any task that changes core types gates on `:app:compileDebugKotlin` too.
- Every screen sentence has Hindi in `values-hi`; engine sentences shown on screen have Hindi in `values-hi/said.xml`.
- Issue text becomes a model request, so only issues opened by the repository owner or a collaborator (`author_association` OWNER, MEMBER or COLLABORATOR) are taken.
- Schedule: built on a branch `github` cut from the customise release candidate; a task is merged into `round3` only after its phone step passes. Hard cut: 19 December 2026, 20:00 IST. Whatever is not merged by then goes on the roadmap slide, cut from the end of the task list.
- Fixtures are recorded from real GitHub responses (`gh api -i`), never written from memory.
- API headers: `Authorization: Bearer <token>`, `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`, `User-Agent: Toli`.

## Review Focus

1. Toli stops between writing a commit and logging `Pushed` (phone killed, network lost): the next run recognises its own commit, records it, and continues without a duplicate commit or a bogus edit. (Task 3 `pullAction` and round-trip tests; Task 5 retry test.)
2. A token is revoked on GitHub: the sync loop stops, the sheet says "Sign in again", and no request is retried in a loop. (Task 2 `Unauthorized` test; Task 5.)
3. Two laptop commits are pushed at once, or a fix is committed on top of a refused commit: the newest is taken; the mirror never needs a force-push to recover. (Task 3 test.)
4. A laptop commit is still being tested when the next poll runs: it is not refused or tested twice. (Task 3 test.)
5. An issue opened by a stranger on a public repository is ignored. (Task 8 test.)

---

### Task 1: GitHub events in the job log (core)

**Files:**
- Modify: `core/.../job/Job.kt`, `JobView.kt`, `Admit.kt`, `core/.../crew/CrewEngine.kt`, `core/.../job/History.kt` (`VersionRow.from`), `app/.../ui/Words.kt`, `values/strings.xml`, `values-hi/strings.xml`
- Test: `JobLogTest.kt`, `CrewTest.kt`, `HistoryTest.kt`

**Interfaces:**
- Produces: `JobEvent.Linked(val repo: String, val by: NodeId, val base: String = "")` `@SerialName("linked")` (`base` = GitHub's initial commit, counted as known); `JobEvent.Unlinked(val by: NodeId)` `@SerialName("unlinked")`; `JobEvent.Pushed(val n: Int, val version: Hash, val commit: String)` `@SerialName("pushed")` (history row `n` is on GitHub as `commit`); `JobEvent.Published(val url: String)` `@SerialName("published")`; `Edited` gains `val from: String = ""` (the GitHub commit an edit came from); `VersionRow` gains `val from: String = ""`.
- `JobView` gains `repo: String = ""`, `base: String = ""`, `githubPhone: NodeId? = null`, `commits: Map<Int, String> = emptyMap()`, `pageUrl: String = ""`. `Unlinked` clears `repo` and `githubPhone`, keeps `commits` and `pageUrl`.
- `CrewEngine.link(job, repo)`, `unlink(job)`, `pushed(job, n, version, commit)`, `published(job, url)`, all through `propose` like `style`; `CrewEngine.edit(job, bundle, note, from: String = "")`.

- [ ] **Step 1: Failing tests.** Fold: `Linked` sets repo and githubPhone; `Pushed(2, v, sha)` adds `2 to sha`; `Unlinked` clears repo, keeps commits; the v0.1.0 log folds as before. Admission (also after the job ended, like `Styled`): `Linked` repo must match `^[A-Za-z0-9-]+/[A-Za-z0-9._-]{1,100}$` and base is "" or 40-hex; `Pushed` needs `n` in `1..history().size`, `history()[n-1].version == version` and a 40-hex `commit`; `Published` needs `https://` and at most 300 characters; `Unlinked` only when linked; `Edited.from` is "" or 40-hex. Engine: a `Pushed` wish from a non-Lead phone is appended once, does not interrupt a running job and does not reset tries (copy the `Styled` test). `history()` copies `Edited.from` into `VersionRow.from`.
- [ ] **Step 2:** Run, expect FAIL. **Step 3:** Implement; `granted` matches by equality; log lines in `Words.kt` ("Linked to GitHub: %1$s", "On GitHub: version %1$d", "Published: %1$s", "Unlinked from GitHub") with Hindi. **Step 4:** `:core:test :app:compileDebugKotlin` PASS. **Step 5:** Commit: "GitHub links, pushes and pages are job-log entries".

### Task 2: GitHub REST client (core)

**Files:**
- Create: `core/src/main/kotlin/dev/toli/core/github/GitHub.kt`
- Test: `core/src/test/kotlin/dev/toli/core/github/GitHubTest.kt` (uses `core/src/test/.../model/TestServer.kt`)

**Interfaces:**
- Produces: `class GitHub(private val token: String, val api: String = "https://api.github.com")` with `override fun toString() = "GitHub($api)"`; `sealed class GitHubError(message: String) : Exception(message)` with `Unauthorized`, `Moved` (the ref update was not a fast-forward: re-read the head, never shown to the person), `RateLimited(val resetAt: Long)`, `NotFound`, `Conflict`, `Invalid(message)`, `Failed(val status: Int, message)`.
- `suspend fun user(): String`; `createRepo(name: String, private: Boolean = true): String` (full name; `auto_init` true); `head(full: String, branch: String = "main", etag: String? = null): Head?` (`Head(sha, etag)`, null on 304); `commit(full, sha): CommitInfo(sha, parents: List<String>, tree: String, message: String)`; `ancestors(full, sha, max: Int = 20): List<String>` (first-parent shas of `sha`, nearest first, not including it); `files(full, treeSha): Map<String, String>` (recursive tree, then blob contents, UTF-8); `write(full: String, branch: String, parent: String, files: Map<String, String>, message: String, newBranch: Boolean = false): String` (blobs, a tree without `base_tree` so removed files disappear, a commit, then `PATCH` or `POST` the ref; returns the commit sha); `status(full, sha, state: String, description: String)` (context `toli/proved`); `setPublic(full)`; `enablePages(full): String` (409 means already on: read it); `pages(full): Pages(url, status)`; `issues(full, label: String = "toli"): List<Issue(number, title, body, association)>` (pull requests left out); `comment(full, number, body)`; `pull(full, head, title, body, base: String = "main"): Int`.
- Device flow: `object DeviceFlow { suspend fun start(clientId: String, web: String = "https://github.com"): DeviceCode(deviceCode, userCode, verificationUri, interval, expiresIn); suspend fun poll(clientId, deviceCode, web = ...): Poll }` with `sealed interface Poll { Token(t); Pending; SlowDown; Expired; Denied }`. Scope `repo`.

- [ ] **Step 0: Record fixtures.** With `gh api -i`, save one real response per call under `core/src/test/resources/github/`: read-only calls against the public `toli` repository now; write calls, Pages and issues against the person's test repository once they have agreed to it. Check live: the device-flow endpoints need `Accept: application/json` and report errors with HTTP 200; a 403 that is not a rate limit (a fine-grained token without the needed permission); the ETag and 304 on the ref call; the 409 for Pages already enabled; the 422 for a ref update that is not a fast-forward. A fixture is never written by hand.
- [ ] **Step 1: Failing tests** against `TestServer` serving the recorded fixtures: every call's method, path and JSON body; `write` sends blobs, then a tree without `base_tree`, then a commit with the given parent, then `PATCH /git/refs/heads/main` (asserted order); `newBranch = true` sends `POST /git/refs`; 401 → `Unauthorized`; 422 on the ref update → `Moved`; a 403 without `x-ratelimit-remaining: 0` → `Failed(403, message)`; 403 with `x-ratelimit-remaining: 0` → `RateLimited` with the reset time; 404, 409, 422 (message passed through); 304 → `head` returns null and sends `If-None-Match`; `issues` drops items with `pull_request`; device poll maps `authorization_pending`, `slow_down`, `expired_token`, `access_denied`; the token appears in no exception message and not in `toString()`.
- [ ] **Step 2:** FAIL. **Step 3:** Implement on `Dispatchers.IO` with `HttpURLConnection` (follow `OpenAiClient.kt`'s style; timeouts 20 s). **Step 4:** `:core:test` PASS. **Step 5:** Commit: "A small GitHub client: repos, commits, statuses, pages, issues, pull requests".

### Task 3: What goes to GitHub and what comes back (core, pure)

**Files:**
- Create: `core/src/main/kotlin/dev/toli/core/github/Mirror.kt`
- Test: `core/src/test/kotlin/dev/toli/core/github/MirrorTest.kt`

**Interfaces:**
- Produces: `fun repoFiles(view: JobView, row: VersionRow, phone: String): Map<String, String>` = `styled(view.versions[row.version]!!, view.theme).files` + `checks.json` (`checksJson(view.ui, view.live)`) + `README.md` + `.toli/proof.json` (the newest proof of that version, left out when none); `fun commitMessage(row: VersionRow, phone: String): String` = the note, a blank line, `Toli-Version: <hash>`, `Toli-Phone: <phone>`, `Toli-Model: <model>` (left out when ""); `fun toPush(view: JobView, skip: Set<Int> = emptySet()): List<VersionRow>` (rows above the highest recorded `n` whose `from` is "" and whose `n` is not in `skip`, in order; `skip` holds rows made for an issue); `fun bundleFromRepo(files: Map<String, String>): AppBundle` (drops `toli.css`, `checks.json`, `README.md` and everything under `.toli/`); `sealed interface Pull { data class Record(val n: Int, val commit: String) : Pull; data class Edit(val bundle: AppBundle, val note: String, val from: String) : Pull; data class Refuse(val reason: String) : Pull; data object Nothing : Pull }`; `fun pullAction(view: JobView, head: CommitInfo, ancestors: List<String>, files: Map<String, String>): Pull` (`ancestors` from `GitHub.ancestors`; known commits = `commits.values` plus `base`).
- `pullAction` rules, in order (bundle = `bundleFromRepo(files)`):
  1. head is known → `Nothing`.
  2. a history row has `from == head.sha` → `Nothing` while the job runs, else `Record(<that row>, head.sha)`.
  3. no known commit in `ancestors` → `Refuse("GitHub has commits Toli does not know. Toli only takes commits made on top of its own.")`.
  4. the job is not over → `Nothing` (the commit waits for the job to end).
  5. bundle hash equals the version of a row above the highest recorded `n` → `Record(<first such row>, head.sha)` (Toli's own commit whose `Pushed` was lost).
  6. bundle hash equals the current version → `Record(<newest row with that version>, head.sha)` (a merged pull request).
  7. `editProblem(bundle)` not null → `Refuse(it)`.
  8. otherwise `Edit(bundle, "<first line of message> (from GitHub <sha7>)", head.sha)`.

- [ ] **Step 1: Failing tests:** `repoFiles` has the app files with `toli.css`, `checks.json` readable by `readChecks`, a README naming the title, the request and "4/4", and no `.toli/proof.json` for an untested row; round trip `bundleFromRepo(repoFiles(view, row, phone)).hash == row.version` for every row; `commitMessage` trailers; `toPush` after `Pushed(1)` and `Pushed(2)` returns rows 3..5; after `Pushed(4)` with row 3 never pushed, row 3 is not returned; a restore row equal to row 1 is still pushed; a row with `from` set and a row in `skip` are not pushed; `bundleFromRepo` drops Toli's files and keeps a file named `toli.css.bak`; each `pullAction` rule, including: the first poll after Link (head = `base`) → `Nothing`; head = Toli's commit for row 3 after `Pushed(2)` → `Record(3)` (Review Focus 1); two laptop commits on top of a known one → `Edit` of the newest tree (Review Focus 3); a commit on top of a refused one → `Edit`; a laptop commit whose edit is still running → `Nothing` (Review Focus 4); a laptop commit that deletes `index.html` and one that adds a 300 KB file → `Refuse`.
- [ ] **Step 2:** FAIL. **Step 3:** Implement. **Step 4:** `:core:test` PASS. **Step 5:** Commit: "What Toli sends to GitHub and what a GitHub commit means for a job".

### Task 4: Sign-in: token store and sheet (app)

**Files:**
- Create: `app/.../model/Seal.kt` (the AES-GCM helper moved out of `BrainStore.kt`), `app/.../github/GitHubStore.kt`, `app/.../ui/GitHubSheet.kt`
- Modify: `BrainStore.kt` (uses `Seal`), `app/build.gradle.kts` (`buildConfigField("String", "GITHUB_CLIENT_ID", ...)` from the Gradle property `toli.githubClientId`, default ""), `State.kt` (`CrewUi.github: GitHubUi`, actions), `Controller.kt`, `Home.kt` (a "GitHub" entry), `ActionsTest.kt`, strings `values`, `values-hi`

**Interfaces:**
- Produces: `class GitHubStore(context)` with `save(token: String, login: String)`, `token(): String` ("" when none or undecryptable), `login(): String`, `clear()`; `data class GitHubUi(val login: String = "", val code: String = "", val waiting: Boolean = false, val problem: String = "", val deviceFlow: Boolean = false)`; `CrewActions.githubSignIn()`, `githubToken(token: String)`, `githubSignOut()`.
- Sheet: signed out shows "Sign in with GitHub" (only when `BuildConfig.GITHUB_CLIENT_ID` is not empty) and "Paste a token" (a password field; Save calls `user()` to check it before storing); the device-flow view shows the code in large type, Copy, "Open GitHub" (`ACTION_VIEW` on the verification address) and "Waiting for you to approve"; signed in shows "Signed in as <login>", the scope note ("A token limited to chosen repositories is the narrower choice"), the note that a token can also be revoked on GitHub, and Sign out.

- [ ] **Step 1:** Tests: `BrainStoreTest` (androidTest) still compiles; a JVM test that the device-flow poll loop in the controller helper adds 5 s on `SlowDown` and stops on `Expired` and `Denied` (put the loop in a small pure function with an injected `poll` and `delay`).
- [ ] **Step 2-4:** Implement; gate `:core:test :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`.
- [ ] **Step 5: Phone steps (the person enters the token or the code; Toli never types a token):** paste-token sign-in shows "Signed in as <login>"; Sign out; device-flow sign-in (when the client id is set). `adb shell run-as dev.toli.crew cat shared_prefs/*.xml` shows no token in clear text. Screenshots.
- [ ] **Step 6:** Commit: "Sign in to GitHub with a code or a token, kept encrypted on one phone".

### Task 5: Link and mirror (app)

**Files:**
- Create: `app/.../github/GitHubSync.kt` (the sync loop)
- Modify: `Controller.kt`, `State.kt` (`JobUi.repo`, `JobUi.commits`, actions), `CrewUi.kt`, `Finished.kt` (a "GitHub" button), `GitHubSheet.kt` (job part), `Versions.kt` (commit sha7 on pushed rows, "Not on GitHub yet" on linked rows not pushed), `ActionsTest.kt`, strings

**Interfaces:**
- Produces: `CrewActions.linkGitHub()` (creates a private repository named after the app: lowercase, spaces to `-`, `-2`..`-9` on "name already exists"; logs `Linked` with its initial commit as `base`); `unlinkGitHub()`; `class GitHubSync(engine, store, scope)` running only on the phone whose `githubPhone == self` and with a token.
- Loop (on each state change and every 60 s while Toli is in front), per linked job: read `head`; if it is not known, run `pullAction` and apply `Record` (`engine.pushed`) and `Nothing` (until Task 7 exists, `Edit` and `Refuse` show "GitHub has changes Toli does not take yet" and skip the job); then, with head known, `write` each row of `toPush` with parent = the current head, logging `engine.pushed(...)` after each; post a status once per (commit, proof) for each row's newest proof. `Moved` re-reads the head on the next pass. Failures: back off 30 s doubling to 10 min; `Unauthorized` stops the loop and shows "Sign in again"; `RateLimited` waits until `resetAt`.

- [ ] **Step 1:** JVM tests with a fake `GitHub` (an interface over the client calls, fake returns what Task 2's fixtures return): five rows become five commits in order with the right parents; a failure after the third commit, then a retry, gives commits 4 and 5 only; a lost `Pushed` after commit 3 is recorded from GitHub's head, not written again (Review Focus 1); a `Moved` ref update is retried after re-reading the head; `Unauthorized` stops without retrying (Review Focus 2); a status is posted once per proof.
- [ ] **Step 2-4:** Implement; same gate as Task 4.
- [ ] **Step 5: Phone steps (crew linked, the person's test repository, with the person's OK for this repository):** Link a finished job; GitHub shows one commit per Versions row with the notes and trailers, `README.md` with the proof table, green and red `toli/proved` statuses; a new hand edit on the phone appears as one more commit; turn Wi-Fi off and on during a mirror, no duplicate commit. Screenshots of the phone and of GitHub.
- [ ] **Step 6:** Commit: "Link a job to GitHub; every version becomes a commit with its proof".

### Task 6: Publish live link (app)

**Files:** Modify `GitHubSync.kt`, `Controller.kt`, `State.kt` (`JobUi.pageUrl`, `CrewActions.publishGitHub()`), `GitHubSheet.kt` (Publish, confirmation, address, QR, Copy), `ActionsTest.kt`, strings.

- [ ] **Step 1:** JVM test with the fake: `publish` calls `setPublic`, then `enablePages`, then polls `pages` until `built` (at most 3 minutes, every 10 s), then `engine.published(url)`; a 409 from `enablePages` reads the existing page.
- [ ] **Step 2-4:** Implement; the confirmation reads "This makes the app and its code public on GitHub. Publish?"; same gate.
- [ ] **Step 5: Phone step:** Publish a proved job; the address and QR show on both phones; the address opens in Chrome on the phone and the app works. Screenshot.
- [ ] **Step 6:** Commit: "Publish a proved app as a GitHub Pages link with a QR code".

### Task 7: Laptop edits come back (app)

**Files:** Modify `GitHubSync.kt`, `Controller.kt` (`engine.edit(..., from = sha)`), strings.

- [ ] **Step 1:** JVM tests with the fake: a laptop commit on top of the last pushed one becomes an edit with `from` set, gets a `pending` status at once and `success` or `failure` when its proof arrives; a commit equal to the current version is recorded (`Pushed`) without an edit; a commit that deletes `index.html` gets a `failure` status naming the reason and no edit; a refused commit gets one `failure` status (a local record per sha) and is not re-posted every minute; a commit that arrives while the job runs gets `pending` only when its edit starts; polling sends `If-None-Match` and a 304 does nothing.
- [ ] **Step 2-4:** Implement; same gate.
- [ ] **Step 5: Phone step (with the person's OK for a test commit, made on the laptop with `gh` or the web editor):** change a label on the laptop; within about a minute the phones test it, the Versions sheet shows the row "(from GitHub <sha7>)", and GitHub shows the green status on that commit. Screenshots.
- [ ] **Step 6:** Commit: "Commits made on a laptop come back to the phones and get a real-phone status".

### Task 8: Issues become requests (app)

**Files:** Modify `GitHubSync.kt`, `Controller.kt`, strings.

- [ ] **Step 1:** JVM tests with the fake: an open issue labelled `toli` by the owner on a finished linked job leads to a comment, `engine.change(job, "#<n> <title>\n\n<body>")`, and when the job is done, one commit of the current version on `toli/issue-<n>` (parent = main head), a pull request "Fixes #<n>" whose body names the checks passed, the phone and the time, and a comment linking it; a stopped job gets a comment with the reason and no pull request; an issue by a `NONE` or `CONTRIBUTOR` author is ignored (Review Focus 5); one issue at a time per job; an issue already answered (local record) is not taken again; the rows made for an issue are kept in `GitHubStore` and passed to `toPush` as `skip`, and nothing is pushed to `main` for that job while the issue's change runs. A phone edit made while the pull request is open goes to `main` and includes the issue's change (accepted edge). After the pull request is merged on GitHub, Task 7's rule records the merge commit without an edit.
- [ ] **Step 2-4:** Implement; same gate.
- [ ] **Step 5: Phone step (with the person's OK):** open an issue labelled `toli` on the test repository ("Add a Clear button"); the crew changes the app, tests it on the phones, and a pull request appears with the evidence; merge it; Toli records the merge. Screenshots.
- [ ] **Step 6:** Commit: "Issues labelled toli become change requests answered with a pull request".

### Task 9: Docs (no code)

- [ ] README: a "Toli and GitHub" section (sign-in both ways, what a commit holds, publish, laptop edits, issues, the token rule). `docs/USER_GUIDE.md` (or the existing user guide) gets the same steps. `CLAIMS.md` gets no number unless measured. Roadmap note in the deck folder for any part cut by time.
- [ ] Commit: "Docs: Toli and GitHub".
