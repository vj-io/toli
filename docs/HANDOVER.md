# Handover: where Toli stands and how to carry on

Written 19 December 2026 for the teammate who continues the build. Read `README.md` first for what Toli is; this page is what the README does not say: the state of the work, how to build and test it, the rules the team works under, and what is open.

## Dates that matter

- Round 2 submission: Sunday 20 December 2026, 23:59 IST (prototype link, demo video, team video 60 to 120 s with every member on camera, public repo, pitch deck, optional note up to 1000 characters). Submitting on the portal needs the team lead's OK.
- Top 15 announced 22 December. Final 26 and 27 December in Bengaluru, on an iQOO 16 handed out there.
- Scoring, Round 2: technical merit 35, innovation 20, business 20, phone readiness 15, team video 10. Final: working on the iQOO 16 30, use of AI and the phone 20, HackTracker 10 (battery, heat, memory, CPU/GPU, frame rate, phone features, agent behaviour), innovation 15, business 15, pitch 10.

## State of `main` (local, 19 Dec)

`main` holds everything below. It was last pushed to `github.com/vj-io/toli` at v0.2.0 (18 Dec); nothing after that is pushed. Ask the team lead before any push, tag or release.

Proven on the two test phones (OnePlus 10T, Galaxy A17):
- Two phones pair with four digits and share jobs; a job is written, built and tested across both; a failed check starts a fix race between the phones.
- The OnePlus's own model (Gemma 4 E4B, CPU) writes the checks while the cloud model builds; if the phone model fails, the Lead writes them.
- The kv-cache crash on the phone model is fixed (0 failures in 9 calls after, 3 crashes in 3 runs before).
- GitHub: see the README section "Toli and GitHub" for what ran on a phone on 19 Dec.
- A phone that changed a finished job while alone keeps that change when it pairs again (fix merged 19 Dec; a theme change survived).
- Showcase: a kirana udhaar book (customers, credit, payments, balances, total owed, search, saved) proved 5 of 5 in 7 min 51 s. See `briefs/showcase/results.md` in the project folder.

- Share to Toli (text): text shared from another app lands in the request field with "Shared text added. Read it, then tap Build it."; nothing starts by itself (OnePlus, 19 Dec, shared by an adb intent rather than from WhatsApp itself).

Built and tested on the computer only (gate green), not yet on a phone:
- Check review: when a check fails the same way on every fix, the Lead's model judges whether the check or the app is wrong; a wrong check is repaired or taken out, shown on the card as "Toli fixed N wrong check(s)", and the same version is proved again. Once per check per job. Made after the tuition register stopped on two checks that used a student they never added. This added a log event, so pairing protocol is 4; 5 since a review can add elements the corrected check needs, which a fix round then builds.
- Share to Toli (one image): goes through the camera photo path.
- `toli.share(text)`: built apps can open the share sheet (owner allows first; one sheet at a time, three a minute; test runs only record it).
- The "Phone load" tile on a finished job (where the model ran, job time, heat, battery, Toli's peak memory, last on-phone model speed).
- The memory figure on the card is labelled "Toli memory": it is the whole Toli process, model included, not the built app. Android gives no public way to measure the app's own WebView process.
- A stopped GitHub issue gets a closing comment when the job finishes another way; commit trailers name the phone instead of its id.
- Role score in shadow mode (branch `roles`). Each phone's status now also carries its own model's write speed (live and stored), its time to the first words, its last six heat readings and its round trip to the Lead. These are new optional fields, so phones with and without them still link and no protocol change is needed. `core/.../crew/Fit.kt` scores each phone for each role from these values, with fixed limits and the weights in `briefs/features/roles-plan.md` section 1.3. The engine works out what the score would pick, shows it in `EngineState.shadow`, and counts each new disagreement with the real roles in `shadowDiffers`. The crew sheet shows each phone's strongest point (English and Hindi) and, in debug builds, what the score would give it. The app logs one `ToliRoles` line per change. Roles still come only from `assignRoles`, and a test over 50 random crews shows the new fields do not move them. The score keeps its own previous picks on each phone, so two phones can show different "would give" lines for a while. Not approved yet: letting the score decide (step 7), luck per phone (step 9). Luck stays fixed at 0.5 until then.

## Build and test

- JDK 17, Android SDK platform 36. `local.properties` with `sdk.dir=...` (git-ignored).
- The gate the team runs before every merge commit:
  `./gradlew :core:test --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:compileDebugAndroidTestKotlin`
  Last green on `main` de94f7b: core 510 tests, app 249 tests, 0 failed. Merge with `git merge --no-commit --no-ff <branch>`, run the gate, then commit.
- Install: `adb install -r app/build/outputs/apk/debug/app-debug.apk` on every phone of a crew. All phones of a crew need the same build (pairing protocol 5 since a check review can add elements, 19 Dec).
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

1. Weak checks from a small model: in the khata run the search check had one customer (does not prove filtering) and the "saved" check re-added the customer after the reload. Checks are the product's promise. The check review (above) repairs checks only once they block the crew; checks that pass but prove too little (one row for a search, re-adding data after a reload) are still not caught. A rule for search and reload checks in the checks writer's prompt is the next step, but it changes the benchmarked prompt.
2. Speed: in the khata run the phone model took 375 s of 471 s writing checks. A faster path (the Lead writes checks when the phone model is slow, as a setting) trades independence for speed; decide on purpose.
3. A phone stopped for more than 15 minutes does not rejoin its crew; pair again.
4. Rejoin fix limits (see `fix-solo-tail` merge): work is still lost if both phones changed the job while apart, and only a line's writer and proof tester are checked.
5. Not yet on a phone: share sheet, Phone load tile, Publish a live link, Sign out, issue closing comment.
6. Unmerged branches: `w/mtp` (speculative decoding on the GPU; text changed, so not used) and `w/paired` (a paired repeat run that drops model values from a phone-state log). Read their last commits before merging or deleting.

## Ideas ranked for the final

`briefs/research/feature-ideas-19dec.md` in the project folder holds 21 ideas with sizes and risks. The strongest for 26-27 Dec: a home-screen widget for an app's key number, "Share to Toli" (share a message or photo into a request), a tuition register requested in Hindi, and an offline "Test again" demo (airplane mode on, checks run again without any model).

## Where things are outside the repository

The project folder (`Iqoo/`) around this repository holds `briefs/` (worker briefs, phone-session notes, research, showcase results), `deliverables/` (mentor-call brief, video plans, release builds) and `wt/` (git worktrees of branches). They are working files, not part of the public repo.
