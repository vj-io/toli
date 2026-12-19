# Handover: where Toli stands and how to carry on

Written 19 December 2026 for the teammate who continues the build. Read `README.md` first for what Toli is; this page is what the README does not say: the state of the work, how to build and test it, the rules the team works under, and what is open.

## Dates that matter

- Round 2 submission: Sunday 20 December 2026, 23:59 IST (prototype link, demo video, team video 60 to 120 s with every member on camera, public repo, pitch deck, optional note up to 1000 characters). Submitting on the portal needs the team lead's OK.
- Top 15 announced 22 December. Final 26 and 27 December in Bengaluru, on an iQOO 16 handed out there.
- Scoring, Round 2: technical merit 35, innovation 20, business 20, phone readiness 15, team video 10. Final: working on the iQOO 16 30, use of AI and the phone 20, HackTracker 10 (battery, heat, memory, CPU/GPU, frame rate, phone features, agent behaviour), innovation 15, business 15, pitch 10.

## State of `main` (19 Dec)

- `main` is at `5f9d82d` (19 Dec). Gate green: core 610 tests, app 270 tests, 0 failed. Pairing PROTOCOL 6. **v0.3.1 is released** (`088c2d0`, `toli-0.3.1.apk`, sha256 365f7ab7…, same release key) and holds every feature below; v0.3.0 (`a6e04cc`) predates learn, improve, a11y, mutate and roles.
- Release check, learned the hard way: the R8 release build of 0.3.1 first crashed at launch (WorkManager's Room database stripped; fixed with two keep rules in `app/proguard-rules.pro`). Debug builds do not run R8, so phone tests cannot catch this. Before every release, build `./gradlew :app:assembleRelease -Prc`, install it on a phone and open it.
- Round 2 links: film https://youtu.be/o-rGz3ysTXU (unlisted), deck `toli-round2-deck.pdf` on the v0.3.1 release.
- Merged branches: `github`, `fix-solo-tail`, `fix-memory`, `fix-issue-close`, `share-bridge`, `load-card`, `share-in`, `check-repair`, `review-trigger`, `review-reply`, `learn`, `improve`, `a11y`, `mutate`, `roles`. Not merged: `w/mtp`, `w/paired`.
- Tested on the two phones on 19 Dec (logs: `briefs/features/ptest-logs/` in the project folder): checks that bite (2 of 4 deliberate breakages caught, about 16 s more), the accessibility check and "Fix these" (3 problems, then none, 4 of 4 checks proved, about 3 min), a kept "Something's wrong?" report ("1 thing to improve tonight"), the learned line on the crew sheet (97 fix rounds), and each phone's strongest point. Crew vs one phone, one run each: GST app 53 s vs 61 s; to-do app 66 s with 0 fix rounds vs 115 s with 2 (`briefs/features/roles-logs/cloud/score.txt`).
- Known limits from that session:
  - the improve test built nothing twice, because the model said no change was needed, so no overnight improvement has been shown to succeed;
  - the OnePlus measures 10 dp text as 9 dp, probably because of the system font scale;
  - the learned numbers did not get the re-pair test.

`main` holds everything below. It is pushed to `github.com/vj-io/toli`; released as v0.3.0 and then v0.3.1 on 19 Dec 2026 (lead approved). Ask the team lead before any later push, tag or release.

Proven on the two test phones (OnePlus 10T, Galaxy A17):
- Two phones pair with four digits and share jobs; a job is written, built and tested across both; a failed check starts a fix race between the phones.
- The OnePlus's own model (Gemma 4 E4B, CPU) writes the checks while the cloud model builds; if the phone model fails, the Lead writes them.
- The kv-cache crash on the phone model is fixed (0 failures in 9 calls after, 3 crashes in 3 runs before).
- GitHub: see the README section "Toli and GitHub" for what ran on a phone on 19 Dec.
- A phone that changed a finished job while alone keeps that change when it pairs again (fix merged 19 Dec; a theme change survived).
- Showcase: a kirana udhaar book (customers, credit, payments, balances, total owed, search, saved) proved 5 of 5 in 7 min 51 s. See `briefs/showcase/results.md` in the project folder.

- Share to Toli (text): text shared from another app lands in the request field with "Shared text added. Read it, then tap Build it."; nothing starts by itself (OnePlus, 19 Dec, shared by an adb intent rather than from WhatsApp itself).

Built on the computer with the gate green; the items named in the 19 Dec phone-test line above (deliberate breakages, accessibility, improve reports, learned line, role strongest point) have since run on the phones, the rest not yet:
- Check review: when a check fails the same way on every fix, the Lead's model judges whether the check or the app is wrong; a wrong check is repaired or taken out, shown on the card as "Toli fixed N wrong check(s)", and the same version is proved again. Once per check per job. Made after the tuition register stopped on two checks that used a student they never added. This added a log event, so pairing protocol is 4; 5 since a review can add elements the corrected check needs, which a fix round then builds; 6 since proofs carry the accessibility measurement.
- Accessibility advice: each test run measures the app's first screen against four rules (44 dp to tap, 14 dp text, a name for screen readers, colour contrast) and the card shows "Accessibility: N problems" with a "Fix these" button that sends a change request. Advice only, `Proof.pass` ignores it. The rules are in `core/.../prove/A11y.kt`, the page reader in `assets/toli/a11y.js`; `python tools/a11y_check.py` runs the reader in desktop Chromium with toli.css (a pinned copy) and refreshes the fixtures the core tests judge; there the three example apps and the splitter test app gave no problems, and the planted button gave three. Toli.css gives buttons and fields 44 px, so a planted fault must undo `min-height` and the accent background. Checkboxes and radios in toli.css are 24 px and are reported as small to tap. On a phone: `WebAppDriverTest.thePlantedButtonHasThreeAccessibilityProblemsAndAGoodOneNone`, not yet run. Proofs carry the measurement, so the pairing protocol is 6.
- Share to Toli (one image): goes through the camera photo path.
- `toli.share(text)`: built apps can open the share sheet (owner allows first; one sheet at a time, three a minute; test runs only record it).
- Self-improving apps (branch `improve`): a running app's page errors and a "Something's wrong?" report are kept per app on the phone (moderated: repeats, junk, length, at most 8; emails, long numbers and keys replaced), shown on the card with Remove and "Improve now", and sent once a night by WorkManager (charging, idle, unmetered for a cloud model) as one "Change something" request. Only a version that passes every check replaces the app's kept copy (Open and the shortcut). Core tests: `ImproveTest`; app: `ImproveRulesTest`. Added library: androidx.work 2.9.1. Open: a failed night leaves the job showing the failed change as "Not proved" (no automatic restore, because a restore would start fix rounds against the new checks); the release build with WorkManager has not been started on a phone (WorkManager once broke the start of the shrunk app, through Play's model delivery).
- Deliberate breakages ("Checks caught N of M deliberate breakages" on the card, `core/.../prove/Mutate.kt`): after a pass the testing phone runs the checks on up to six broken copies of the app and records the result on the proof (`Proof.strength`). It answers open problem 1 by showing when checks prove too little; it does not fix them. Tested on the computer with scripted drivers only. On a phone: run `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.toli.crew.runtime.MutateOnPhoneTest` (weak checks must miss saving and filtering; strong checks must catch every copy) and `BreakagesShownTest` (the card's words), then a real job (steps in the `mutate` branch report). A proof now carries a new field, so pairing protocol is 6.
- The "Phone load" tile on a finished job (where the model ran, job time, heat, battery, Toli's peak memory, last on-phone model speed).
- The memory figure on the card is labelled "Toli memory": it is the whole Toli process, model included, not the built app. Android gives no public way to measure the app's own WebView process.
- Learning which fix approach to try first (README, "Which fix to try first"): Thompson sampling over the four fix approaches, counts kept in `learned.json` beside the job logs, counted only by the phone that wrote the race's `FixKept` line and keyed by that line's hash, shared with paired phones as per-phone rows on the status message (largest number per row, then summed). Without a store (`CrewEngine(learning = null)`, as in the older tests) lanes stay round robin. Code: `core/.../job/Learn.kt`, `core/.../store/FileLearnStore.kt`; tests: `LearnTest`, `LearnCrewTest`, app `LearnedLineTest`. No speed or quality claim: no run has measured whether it finds fixes sooner. The app now draws lanes this way from the first race, so the benchmark figures (15 of 16, 88 s) belong to the old round-robin lane order; re-run before quoting them for this build.
- A stopped GitHub issue gets a closing comment when the job finishes another way; commit trailers name the phone instead of its id.
- Role score in shadow mode (branch `roles`). Each phone's status now also carries its own model's write speed (live and stored), its time to the first words, its last six heat readings and its round trip to the Lead. These are new optional fields, so phones with and without them still link and no protocol change is needed. `core/.../crew/Fit.kt` scores each phone for each role from these values, with fixed limits and the weights in `briefs/features/roles-plan.md` section 1.3. The engine works out what the score would pick, shows it in `EngineState.shadow`, and counts each new disagreement with the real roles in `shadowDiffers`. The crew sheet shows each phone's strongest point (English and Hindi) and, in debug builds, what the score would give it. The app logs one `ToliRoles` line per change. Roles still come only from `assignRoles`, and a test over 50 random crews shows the new fields do not move them. The score keeps its own previous picks on each phone, so two phones can show different "would give" lines for a while. Not approved yet: letting the score decide (step 7), luck per phone (step 9). Luck stays fixed at 0.5 until then.

## Build and test

- JDK 17, Android SDK platform 36. `local.properties` with `sdk.dir=...` (git-ignored).
- The gate the team runs before every merge commit:
  `./gradlew :core:test --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:compileDebugAndroidTestKotlin`
  Last green on `main` 088c2d0: core 610 tests, app 270 tests, 0 failed. Merge with `git merge --no-commit --no-ff <branch>`, run the gate, then commit.
- Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk` on every phone of a crew. All phones of a crew need the same build (pairing protocol 6 since a proof can carry the accessibility measurement and its deliberate breakages; 5 since a check review can add elements, 19 Dec).
- On-phone tests: `./gradlew :app:connectedDebugAndroidTest`.
- Cloud model during development: an OpenAI-compatible endpoint on the laptop (the team used a local proxy on port 8791). The $50 contest credits were not spent; do not spend them on development.

## Rules the team works under

From `CLAUDE.md` and team decisions:
- Measured claims only: no speed, accuracy or battery figure in a README, slide or video unless a recorded run backs it.
- Fresh code only; libraries go in `docs/ATTRIBUTION.md`. Never copy from Ustaad (no licence).
- No keys in the repository, the APK or chat. The GitHub token lives encrypted on one phone only; never read or print it.
- A feature is done when its test passes on a phone, not when it compiles.
- Phones: the Galaxy A17 is a personal daily phone: never clear its data, change permissions or settings, or reboot it; check it is not in a call before touching it. No injected taps on consent or Play Protect dialogs. No iQOO or vivo logos or device images (contest terms).
- Changing `core/.../agent/Prompts.kt` or the checks writer changes the benchmark: the 15 of 16 and 88 s figures belong to the prompt as of 18 Dec. One line was added on 19 Dec (the share call); re-run the benchmark before quoting new numbers.

## Open problems, most important first

1. Weak checks from a small model: in the khata run the search check had one customer (does not prove filtering) and the "saved" check re-added the customer after the reload. Checks are the product's promise. The check review (above) repairs checks only once they block the crew; checks that pass but prove too little (one row for a search, re-adding data after a reload) are still not repaired; the card now names some of them through deliberate breakages ("Not caught: the app stopped saving"), not yet run on a phone. A rule for search and reload checks in the checks writer's prompt is the next step, but it changes the benchmarked prompt.
2. Speed: in the khata run the phone model took 375 s of 471 s writing checks. A faster path (the Lead writes checks when the phone model is slow, as a setting) trades independence for speed; decide on purpose.
3. A phone stopped for more than 15 minutes does not rejoin its crew; pair again.
4. Rejoin fix limits (see `fix-solo-tail` merge): work is still lost if both phones changed the job while apart, and only a line's writer and proof tester are checked.
5. Not yet on a phone: share sheet, Phone load tile, Publish a live link, Sign out, issue closing comment, accessibility advice.
6. Unmerged branches: `w/mtp` (speculative decoding on the GPU; text changed, so not used) and `w/paired` (a paired repeat run that drops model values from a phone-state log). Read their last commits before merging or deleting.

## Ideas ranked for the final

`briefs/research/feature-ideas-19dec.md` in the project folder holds 21 ideas with sizes and risks. The strongest for 26-27 Dec: a home-screen widget for an app's key number, "Share to Toli" (share a message or photo into a request), a tuition register requested in Hindi, and an offline "Test again" demo (airplane mode on, checks run again without any model).

## Where things are outside the repository

The project folder (`Iqoo/`) around this repository holds `briefs/` (worker briefs, phone-session notes, research, showcase results), `deliverables/` (mentor-call brief, video plans, release builds) and `wt/` (git worktrees of branches). They are working files, not part of the public repo.
