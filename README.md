# Toli: a developer crew made of phones

**iQOO Builders Cup 2026 · Productivity track · Round 2 prototype**

> **For judges**
> - **Start here:** [JUDGES.md](JUDGES.md) (install with a QR code, a five-minute try, every link)
> - **Install:** [toli-0.3.1.apk](https://github.com/vj-io/toli/releases/download/v0.3.1/toli-0.3.1.apk) (direct download, Android 10+, 64-bit). Notes: [v0.3.1 release](https://github.com/vj-io/toli/releases/tag/v0.3.1).
> - **Demo film (4 min):** https://youtu.be/o-rGz3ysTXU
> - **Pitch deck:** [view in the browser](docs/round2/DECK.md) · [PDF](https://github.com/vj-io/toli/releases/download/v0.3.1/toli-round2-deck.pdf)
> - **Team video:** https://youtu.be/IYZGnHbfLF0
> - **Try it in five minutes:** one phone is enough. Tap a starter or type a request, tap "Build it", and pick the on-phone model (one download, works offline) or your own AI key. See [Try it](#try-it).

Toli (टोली, Hindi for "crew") builds small apps on phones, with no computer. You say what you need in your own words. One phone writes the app, one shows it running, one tests it. A phone that is alone does all three jobs. Toli says "done" only when a real phone has tapped and typed through every check and every check passed.

## Why

Most Indian homes have a phone and no computer (95.1% against 9.9% in 2022-23, government survey CAMS; see [docs/SOURCES.md](docs/SOURCES.md)). AI tools that write software expect a laptop. They also stop when the model says "done", and nobody checks the result on a real device.

## How a job runs

1. **The request is pinned.** Toli stores your exact words with their hash.
2. **Checks come first.** Before any code exists, the testing phone turns the request into checks: what to tap, what to type, what must be on the screen. Each check quotes the words of the request that it tests. Expected numbers are worked out a second time, without showing the first answer. When no two results agree, the check is thrown away.
3. **The lead phone writes the app.** It gets the names of the elements it must build. It never sees the checks.
4. **The app runs in a closed box.** It has no network, no files and no contacts.
5. **A phone tests it with real touches.** Not with script calls: the touches go through the same path as a finger, so a button covered by a note fails, as it would for you.
6. **Failed checks start a race.** Each phone that has a model tries a different fix. The smallest change that passes every check wins. After three rounds without success Toli stops and says what is still wrong.
7. **Done needs a proof.** The proof names the exact version, the phone, every result, load time, memory and heat. The job's log is a chain of hashes, so a line that is lost or damaged on the way shows. Lines are not signed, so the crew trusts its paired phones: a phone refuses a proof in its own name that it did not make, and only the Lead adds to a finished job. The one exception: a paired phone that changed a finished job while it was alone brings those lines back when the crew forms again, if each line and each proof is its own.

8. **The checks are tested too.** After a phone's checks pass, it makes up to six deliberately broken copies of the app, each broken one way (saving removed, every list filter keeping everything, one + or − turned around, one comparison turned around, one number raised by 1, one button that no longer hears taps), and runs the checks on each copy until one fails. The card says how many copies the checks caught and names the ones they did not, for example "Checks caught 1 of 3 deliberate breakages" and "Not caught: the app stopped saving". A copy no check notices may be harmless, so the card says "not caught", not "wrong". No model is used. Copies that do not open cleanly are not counted, and copies that would not finish within 150 seconds of the start of the test are counted as not tried.

You can drag a slider through the finished job and see every step again, run the checks again without any model, change the app in words, share it as one file, or pin it to the home screen.

## What more phones add

| Phones | What changes |
|---|---|
| 1 | Everything works, one step after the other |
| 2 | A phone that did not write the app tests it |
| 3 | Writing, showing and testing on three phones |
| more | More fixes tried at the same time, on more kinds of hardware |

The phones talk to each other directly over Wi-Fi Direct and the local network, with no server of ours in between. They pair with a QR code and four digits, over mutual TLS 1.3 with pinned keys. A link outlives its sockets: when one path breaks, the session goes on over the other. When the lead phone leaves, another phone takes over the job from the shared log. A phone without a model can borrow one from a phone that has it; the key never leaves the phone where it was entered.

**Who does what.** The rules that give out roles are unchanged. The Lead is a phone that has a model, preferring a cloud model, then more memory. The tester is a second phone in the foreground. A hot or nearly empty phone gives its role away. Every phone also sends what a new role score needs: how fast its own model writes, how long it takes to start answering, its last six heat readings and its delay to the Lead. A score from 0 to 1 per role turns these into a ranking: speed and coolness for the Lead, a different AI and a quick link for the tester, a big screen for the phone that shows the app. The score decides nothing yet. It runs in shadow mode: the crew sheet shows each phone's strongest point for its roles, and in debug builds also the roles the score would have given. `adb logcat -s ToliRoles` prints one line each time the real roles or the score's picks change, with a count of how often they differed. The weights are guesses that have not been tuned on data, and nothing is claimed for them yet.

## Models

- **Any OpenAI-compatible service.** Enter its address, a model name and a key. The key is stored encrypted on the phone. A spending limit stops calls when it is reached.
- **On the phone.** Gemma 4 E2B or E4B through LiteRT-LM, chosen by the phone's memory: E4B from 9.5 GiB, otherwise E2B. A phone with E2B switches to E4B only when the E4B file is already on it and runs fast enough there. It works without internet after one download.

A crew uses its strongest model. A request from a phone with its own on-phone model can therefore go to the cloud model of another phone in the crew. To keep everything on the phones, choose the on-phone model on every phone.

Requests can be typed or spoken, in English or Hindi.

## Try it

1. Install the APK from [Releases](https://github.com/vj-io/toli/releases) on a 64-bit phone with Android 10 or newer. Android asks for permission to install from your browser.
2. Type or say what you need and tap "Build it". The first time, choose a model: the one on the phone (one download) or a cloud model with an `https://` address and a key.
3. When the job is done, drag the slider through it, or tap "Test again": your phone runs every check again, without a model.
4. To add a phone, tap "Add a phone" on the first one and scan its code with the other.
5. In any app (WhatsApp, Gmail, Gallery), tap Share and choose Toli. Shared text is added to the request field and a shared image is read like a photo of a register; nothing is built until you tap "Build it".
6. To change how the finished app looks, edit its code, or edit its checks, use the buttons on the job's card (next section). To give every build the same instructions, tap "House rules" on the home screen.

## Which fix to try first

Each lane of a fix race gets one of four fix approaches ("Make the smallest change…", "Follow the data…", "Rewrite the function…", "Look at order and timing…"). Toli learns which of them work.

- **What counts.** A lane wins when its fix passed every check and was kept. A lane loses when its fix was tested and did not win. A lane cancelled before its test counts nothing. There is no partial credit.
- **How lanes are chosen.** This is a multi-armed bandit with Thompson sampling: for each approach Toli draws a number from Beta(wins + 1, losses + 1) and gives the lanes the approaches with the highest draws. An approach that never won keeps a chance to be drawn, so it is still tried now and then.
- **The same on every phone.** The draw is seeded from the job, the round, the version and the counts, so two phones with the same counts pick the same lanes. The chosen approaches are written into the job's log, and a phone that takes over reads them there instead of drawing again.
- **Kept on the phone.** Each phone keeps its counts in a small file (`learned.json`) next to its job logs. A phone counts only the races it closed itself, and remembers which ones, so opening a log again never counts a race twice.
- **Shared with the crew.** Paired phones send each other only these counts: no requests, code or app data. This is federated aggregation of the bandit's statistics, not training of a model. Each phone keeps one row per phone that counted, takes the larger number when it hears a row again, and adds the rows up, so hearing the same counts again and again adds nothing. The counts ride the status message phones already send, so the protocol stays 5.
- **On screen.** "Phones in your crew" shows one line, for example "Toli has learned from 3 fix rounds: best fix approach now “Follow the data…” (won 2 of 3 tries)". The best approach is the one with the highest Beta mean among those tried.

Tested on the computer only (core and app unit tests), not yet on a phone. No claim is made that it finds working fixes sooner.

## Make the app yours

Open a job that has an app, finished or stopped. Its card has the buttons "Change something" (describe a change in words), "Theme", "Versions", "Code" and "Checks", one under the other. The last four are the screens below.

- **Theme.** Choose a colour (teal, blue, violet, rose, orange or green), Light, Dark or Auto, Large text, and Square corners. The app shows the new look the next time it opens, on every phone in the crew, without being built again. Every app also gets a built-in stylesheet, `toli.css`, so the model writes less CSS of its own. Exports carry the theme.
- **Code.** One tab per file of the app, with colouring and Copy. "Edit" turns a tab into a text field with a row of symbols above the keyboard. "Save" makes your change a new version, and the crew tests it with real touches like any other. If it fails a check, the job stops and says so: change it again, or tap "Try again" to let the crew fix it. "Export zip" shares the app and its checks as one file.
- **Versions.** Every version of the app, with how many checks it passed. "Compare" shows the lines added and removed since the version before. "Restore" makes an earlier version current again, and the crew tests it again.
- **Checks.** Every check in plain words. "Remove" takes one out, except the last one: a job always keeps at least one check. "Add a check" takes a sentence, sends it as the change "Check that ...", and the testing phone writes the new checks for it. "Edit as JSON" shows the checks as text; "Save" tests the result against the rules of the checks (at most 40 checks, 100 element names and 40 steps in a check, and 128,000 characters) and says why if it refuses (every unusable check is named).
- **Accessibility.** Every test run also opens the app once more and measures its first screen against four rules: each button and field is at least 44 by 44 dp, its text is at least 14 dp, it has a name a screen reader can say, and its text stands out from its background (contrast 4.5 to 1, or 3 to 1 for large text). The card shows "Accessibility: N problems" with each element and the numbers measured; colours over a gradient or picture are counted as not measured. It is advice: the checks alone decide "Proved". "Fix these" sends the problems as a change request, and the crew tests the new version as usual. Tested on the computer only (the rules, and the page reader in desktop Chromium), not yet on a phone. Four rules measured, not a claim of WCAG compliance.
- **House rules.** Up to 400 characters, kept on the phone, sent with every build, change and retry, for example "All labels in Hindi". They go to the model that writes the app and never to the one that writes the checks.

## Apps that improve themselves

**Built and tested on the computer only; not yet run on a phone.**

While a built app runs (from "Open app" or its home-screen shortcut), Toli notes its mistakes, on this phone only:
- errors on the app's page, from the same browser messages the test runs read. The same error is kept once, with a count;
- what its user reports. A line under the app, outside the app's own page, says "Something's wrong?". The person types what went wrong or what is missing.

Before anything is used, Toli checks the list: empty or junk text, repeats and anything too long are dropped, at most 8 items wait per app, an error is cut to 300 characters and a report may have 400. Anything that looks like an email address, a phone or card number or a key is replaced before it is kept. Toli does not read the app's fields; an error message can still contain words the app itself put into it.

The app's card shows the list ("2 things to improve tonight"), each item with "Remove", and "Improve now".

Once a night, while the phone is charging and resting (and on Wi-Fi when the model is in the cloud), Toli sends each list as one "Change something": errors become "Fix this error" lines, and the person's words go in quoted, as a wish for the app, never as an instruction to Toli. The crew writes checks for it, builds and tests it as for any change. "Improve now" does the same at once.

- If every check passes, old and new, the new version becomes the app's version: Open and the home-screen shortcut run it, and Versions keeps the old one. The card says, for example, "Improved overnight: fixed 2 errors, added ‘a search box’. All 6 checks passed."
- If not, the app that Open and the shortcut run stays as it was and the list stays, with the reason on the card. The job's card shows the failed change as "Not proved", like a failed "Change something", with "Open the last proved version".

Only a finished app with a proved version is improved, and only while the crew is free and has a model. The nightly run changes the app's code and version only, never what the app saved on the phone.

## Toli and GitHub

**Tested on a phone on 19 December 2026** (OnePlus 10T paired with a Galaxy A17, private test repositories, results in the team's phone-session notes): signing in with a pasted token, linking (a private repository is made), one commit per version with its proof and the `toli/proved` status, a laptop commit tested on the phones and marked green in about 70 s, an issue labelled `toli` answered with a pull request in about 2.5 minutes (6 of 6 checks proved), and the merge commit marked green. Not yet run on a phone: "Publish a live link", "Sign out", and a stopped issue's closing comment.

GitHub is optional. Nothing is sent to GitHub for a job until you tap "Link to GitHub" on it, and "Unlink" stops all traffic for that job.

**Sign in.** On the home screen, tap "GitHub".
- *Paste a token (the way that is built).* Make a fine-grained token on GitHub, copy it, and tap "Paste from clipboard" in the "Paste a token" field, then "Save". Toli checks the token with GitHub and keeps it encrypted on this phone only: "The token is kept encrypted on this phone only." (`github_kept`). It is never sent to another phone or written to the log (`github_about`). Which permissions the token needs, in the app's own words: "A token limited to chosen repositories is the narrower choice. It needs the Contents, Commit statuses, Issues, Pull requests and Pages permissions." (`github_scope`). "You can also revoke a token on GitHub." (`github_revoke`).
- *"Sign in with GitHub" (a code, not finished).* The code has the loop that waits for you to approve a code, but not yet the calls that ask GitHub for one. The button shows only in a build made with a GitHub app's client id (Gradle property `toli.githubClientId`), and tapping it today shows "Signing in with a code is not ready yet. Paste a token instead." (`github_code_later`). Until it is finished, paste a token.

**Link a job.** Open a job that has an app and tap "Link to GitHub": "Toli makes a private repository named after this app and sends it every version with its proof. Unlink stops it." (`github_link_about`). Each version becomes one commit, one on top of the other. A commit holds the app's files, `checks.json`, a `README.md` (title, your request, and "N/M checks proved"), and the newest proof of that version in `.toli/proof.json`. The commit message ends with the version hash, the phone and the model. The same proof is posted as a commit status named `toli/proved`. The Versions screen shows "GitHub <short id>" (`version_commit`), "Not sent to GitHub" (`version_not_sent`) or "Not on GitHub yet" (`version_not_yet`) for each version. Toli never force-pushes or rewrites history: it writes only on top of a commit it already knows. Only the phone that signed in talks to GitHub.

**Publish a live link.** "Publish a live link" asks first: "Publish on GitHub?" (`github_publish_title`). It turns on GitHub Pages for the same private repository. It never changes the repository to public. If GitHub refuses, Toli says so and shows GitHub's own message: "GitHub did not turn the page on. You can turn it on yourself on GitHub's site, in the repository's Settings under Pages, then publish again. GitHub said: ..." (`github_publish_refused`). A first page can take a few minutes: "GitHub is still building the page. Try publishing again in a few minutes." (`github_page_building`). When it is up, the app shows the address, a QR code and Copy: "Anyone with this address can open the app:" (`github_page_live`). The question reads "This makes the app and its code public on GitHub. Publish?" (`github_publish_ask`). The page is public, so anyone with its address can open the app and read its files, while the repository itself stays private.

**Edit on a laptop.** Toli checks the repository about once a minute while it is in front. A commit you push from a laptop to a linked, finished job comes back as an edit, like a change made in "Code". The crew tests it on the phones, and the commit shows a status while that happens ("Testing on the phones"). A commit that cannot be taken in (for example a file that is too big, a symlink or a submodule) is refused with a failure status that says why. If the phones have versions not yet pushed when a laptop commit lands, the laptop commit wins and those versions stay in Versions.

**Issues.** On a finished, linked job, an open issue with the label `toli`, opened by the repository owner, a member of its organisation or a collaborator, becomes a change request. Toli comments on the issue, the crew builds and tests the change, and then:
- *Pass:* Toli opens a pull request "Fixes #n" from the branch `toli/issue-n`, with a success status on its commit and the checks that passed in its text. Toli comments on the issue with the pull request's number.
- *Stop:* Toli comments on the issue with the reason, and opens no pull request.

The versions made for an issue reach `main` only when you merge the pull request on GitHub. Issues from anyone else are ignored, because an issue's text becomes a request to the model.

**What is not built.** Signing in with a code (above) is cut for lack of time and is on the roadmap. A person on a free plan whose account will not serve Pages from a private repository must turn Pages on at github.com and then publish again.

## Build it

JDK 17 and the Android SDK (platform 36) are enough.

```
./gradlew :core:test            # logic, on any computer
./gradlew :app:assembleRelease  # the APK
```

Without a `keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) next to `settings.gradle.kts`, the release APK is signed with the debug key.

Tests on a phone: `./gradlew :app:connectedDebugAndroidTest`. The test driver's list choice has a headless check: `python3 tools/probe_select_check.py` (needs Playwright).

To try the release build on a phone that already has Toli, build it as `dev.toli.crew.rc` with `./gradlew :app:assembleRelease -Prc`; it installs beside the other copy as "Toli RC". The release build accepts only `https://` cloud model addresses.

## Measured, not promised

| Page | What is in it |
|---|---|
| [docs/bench/link.md](docs/bench/link.md) | Speed, delay and recovery of the link between two phones |
| [docs/bench/model.md](docs/bench/model.md) | Speed and memory of the models that run on the phone |
| [bench/README.md](bench/README.md) | 20 app requests, the rules of the benchmark and its results |
| [bench/results/2026-12-18-codex-oneplus-40b651b](bench/results/2026-12-18-codex-oneplus-40b651b/README.md) | First scored run: 15 of 16 requests finished on a OnePlus 10T with a cloud model, every check read afterwards |
| [docs/bench/style.md](docs/bench/style.md) | The built-in stylesheet: with it, the first build took 0.51 to 0.52 times as long in three paired runs and `style.css` was 91 to 94 percent shorter. One run per request and arm, cloud model `codex`, so the speed is not a promise; one of the six runs stopped because its checks were wrong |
| [docs/bench/film-runs.md](docs/bench/film-runs.md) | The five runs in the Round 2 film, with times, including one whole job on the phone's own model in 334 s. One scene is staged and marked as such |

## Known limits

- "Improve now" can stop with "The model did not write any files." when the model decides the app already does what was asked (seen twice on 19 Dec: the requested search box already existed). The card does not yet show the model's reason.
- On the OnePlus 10T, the accessibility check read text styled at 10 dp as 9 dp, probably because of the phone's font size setting.
- While the lead phone repairs an app that fails to start, the testing phone only shows "Opening the app for the first check". The repair is in the log, but not on that screen.
- After a takeover the new lead stays lead for later jobs, even when the phone that left comes back with a stronger on-phone model. Leaving the crew and pairing again resets the roles.
- Checks mostly type, choose and read the screen. They seldom press a button such as "Calculate", so that path is tested less.
- A phone whose Toli was stopped for more than 15 minutes does not rejoin its crew when it starts again: pair the phones again with a new code. Within 15 minutes it rejoins by itself, as in the takeover run of the film.
- A wrong check can still stop the crew, not the app. In [docs/bench/style.md](docs/bench/style.md) one job stopped because two of its checks expected the wrong numbers. Now, when every fix fails a check the same way, the Lead's own model judges that check once per job. A check it finds wrong is put right or taken out, with the old and new steps in the log and "Toli fixed 1 wrong check" on the card, and the same app is tested again. When the corrected check needs an element the list lacked, like an Add button, the judge adds it (at most 5) and a fix round builds it first. A check it finds sound, or an answer it cannot give, stops the crew as before, and the Checks screen is the way out: remove or edit them. The judge is one model call and can be wrong either way. It has run only in tests with scripted models, not yet on phones.
- A person cannot remove the last check. A new request can still replace all of them.
- House rules are a request to the model, not a guarantee. "All labels in Hindi" was followed in the one run we made of it; Hindi output quality is not claimed.
- Every phone in a crew needs the same version of Toli. A phone with another version is refused when it tries to join, and the joining phone says why. Facing an owner with the current Toli, it shows "The other phone runs another version of Toli". Facing an owner on 0.1.0, a phone with the current Toli shows that the connection was refused and asks to install the same version on both phones. An older phone may show only that the connection was refused, and the owner's screen gives no reason, so update every phone before linking them.
- Phones with different Toli builds do not link: the connection protocol is 6 since a proof can carry the accessibility measurement and its deliberate breakages (5 since a check review can add elements). Install the same Toli on every phone.
- "Improved overnight" means every check passed. It does not prove the reported error is gone, because the checks may not reach the place where it happened.
- A night's improvement runs for at most nine minutes in the background job; a longer job goes on only while Android keeps Toli running.
- Deliberate breakages make every passing test take longer, also "Test again", because each copy is opened and checked; the time has not been measured on a phone yet. They change only the app's own `.js` files, at text level, so an app whose script sits inside `index.html` gets none. Only the first place of each kind is changed (all places for saving and filtering), and that place is often code that checks saved data, so a "not caught" line can be about a path no person would notice. The tests that run real copies in a real WebView (`MutateOnPhoneTest`) have been written but not yet run on a phone.
- Publishing a live link and signing out have not been run on a phone, and signing in with a code is not finished: see "Toli and GitHub".
- The release build accepts only `https://` model addresses. A model served on the same computer over plain `http://` works only in the debug build.

## Repository

| Path | Content |
|---|---|
| `core/` | Job log, crew, link, prompts, checks. Plain Kotlin, tested without Android |
| `app/` | Screens, Wi-Fi paths, test driver, on-phone model |
| `docs/NEW_PHONE.md` | How to bring another phone into the crew and measure it |
| `docs/CONTRACTS.md` | Who does what, and the rules that hold everywhere |
| `docs/ATTRIBUTION.md` | Libraries, fonts and models by others |
| `docs/round1/` | The idea as it was submitted in Round 1 |

Toli's code was written for this contest from 17 December 2026, with AI coding tools. Earlier commits hold only the Round 1 documents. The [Round 1 concept film](https://youtu.be/YTdntgObiXg) shows drawings, not the app.

## Licence

Apache License 2.0, in [LICENSE](LICENSE). Libraries, fonts and models by others keep their own licences, listed in [docs/ATTRIBUTION.md](docs/ATTRIBUTION.md).
