# Model on the phone: measurements

Date of all runs: 17 and 18 December 2026. Phones: OnePlus 10T (8 GB, Android 15) and Samsung Galaxy A17 5G (6 GB, Android 16), on USB power, screen on. Model files: Gemma 4 E2B and E4B (LiteRT-LM 0.20.1), hash-checked. Test: `LocalBenchTest` (app/src/androidTest). "Read" is prefill tokens per second, "write" is decode tokens per second, as the library reports them for the last call. Memory is the app process's peak resident memory (VmHWM) at the end of the run, so it can only grow within one test process. The battery sensor (30.4 to 32.5 C, read before and after) did not move, so it says nothing about heat and no heat figure is claimed.

## 1. CPU against GPU (prompt of 711 tokens, 64 tokens written, backends alternated)

Every run is listed. Build: round2 plus the tree committed as 92123a0 (copy-and-speed self-test, backends forced by the test).

| Phone | Model | Backend | Warm | Run | Load ms | Read tok/s | Write tok/s | Peak MB |
|---|---|---|---|---|---|---|---|---|
| Samsung | E2B | CPU | no | 1 | 812 | 56.9 | 6.7 | 2477 |
| Samsung | E2B | GPU | no | 1 | 5320 | 102.8 | 5.6 | 2624 |
| Samsung | E2B | CPU | no | 2 | 560 | 59.2 | 7.2 | 2624 |
| Samsung | E2B | GPU | no | 2 | 4975 | 102.1 | 5.7 | 2638 |
| Samsung | E2B | CPU | no | 3 | 534 | 57.4 | 6.8 | 2645 |
| Samsung | E2B | GPU | no | 3 | 5114 | 102.9 | 5.5 | 2645 |
| OnePlus | E2B | CPU | no | 1 | 387 | 131.8 | 12.4 | 1591 |
| OnePlus | E2B | GPU | no | 1 | 5488 | 464.6 | 17.9 | 1591 |
| OnePlus | E2B | CPU | no | 2 | 447 | 125.7 | 14.1 | 1591 |
| OnePlus | E2B | GPU | no | 2 | 5674 | 751.3 | 17.6 | 1591 |
| OnePlus | E2B | CPU | no | 3 | 466 | 124.3 | 14.1 | 1591 |
| OnePlus | E2B | GPU | no | 3 | 6287 | 514.4 | 18.7 | 1591 |
| OnePlus | E4B | CPU | no | 1 | 9092 | 55.8 | 7.0 | 2981 |

Copy test (same greedy text on CPU and GPU): Samsung passed (took 52 s). OnePlus: no result line was captured.
On the Samsung the GPU reads about 1.8 times faster but writes about 18 percent slower, so for a call of 800 tokens read and 1500 written the CPU finishes first (computed from the medians above, not run as such). On the OnePlus the GPU is ahead on both. `selfTestGpu` makes this choice per phone by timing both.

## 2. Warm prefix (same 700-token system prompt, three different questions, 48 tokens written, temperature 0)

Cold = a new conversation each call. Warm = a kept, prefilled conversation copied for each call. "First token" is milliseconds from the call to the first text; "text same" compares warm with cold for the same question. Two series each. Build: 9cbfe0a.

| Phone | Backend | Mode | First token, calls 1 / 2 / 3, ms | Whole call, ms | Text same as other mode | Memory after 3 calls (RSS MB) |
|---|---|---|---|---|---|---|
| OnePlus | CPU | cold | 7667 / 5630 / 6047 and 6395 / 5629 / 5806 | 8666 to 10819 | n/a | 1587, 1639 |
| OnePlus | CPU | warm | 7363 / 1141 / 1173 and 7332 / 1121 / 1176 | 4026 to 10273 | yes, 6 of 6 | 1741, 1674 |
| Samsung | CPU | cold | 13152 / 11945 / 12845 and 12811 / 12856 / 13225 | 18015 to 20333 | n/a | 1539, 1576 |
| Samsung | CPU | warm | 15957 / 2290 / 2349 and 15544 / 2549 / 2555 | 8303 to 22002 | yes, 6 of 6 | 1695, 1690 |
| OnePlus | GPU | cold | 9112 / 969 / 1083 and 7912 / 945 / 972 | 3009 to 11484 | call 1 differed from warm in both series | 737, 752 |
| OnePlus | GPU | warm | 8388 / 3577 / 10118 and 8015 / 3560 / 10144 | 5584 to 12139 | calls 2, 3 yes; call 1 no, both series | 817, 759 |

The first warm call costs about the same as a cold one (it builds the kept conversation). Later calls start 4 to 5 times sooner on the CPU. Cost in memory on the CPU: 35 to 155 MB more resident (four series, E2B). On the GPU warm is slower and changed the text of call 1, so it is used on the CPU only.
Not measured: warm with E4B, warm with other system prompts alternating, the kept conversations after 4 different prompts (the cache holds at most 4).

## 3. Speed test in its own process

`SpeedTestService` (process `:speedtest`) runs the copy test and the timing. The verdict file says "untrusted" before the test starts and stays so if the process dies. Test `LocalModelTest#speedTestProcessDyingDoesNotHurtTheApp` kills that process on purpose after the first write: on both phones the app went on, answered on the CPU, and the verdict file said not trusted (OnePlus 4.6 s, Samsung 5.8 s for the whole test).

## 4. Failed or incomplete runs

- OnePlus, E4B, GPU, run 1: the whole test process crashed (no stack kept; the order of the log lines shows the E4B CPU run finished, then about 70 s later the process was gone with no GPU line). Taken to be a native GPU crash with E4B; not repeated. This is why the test now runs in its own process.
- OnePlus, E4B, first attempt: six "model not checked yet" failures (test did not run the hash check first). Fixed in the test.
- OnePlus, warm test, first attempt: "Process crashed", cause not seen. The same test passed on three later runs.
- Samsung, CPU thread counts 2, 4, 6, 8: not run (another worker replaced the test APK between my phone turns; ClassNotFoundException). The OnePlus E4B 3-run table and the thread-count runs are still open.
- Samsung, E2B, selftest: the one "Process crashed" in dropbox dated 17 December 22:54 is not from these runs.

## 5. Speculative decoding (CPU, greedy, `LocalBenchTest#spec`, build: round2 8de24f6 plus the spec hooks)

Settings: `SpeculativeDecodingMode` OFF (library default), ON, ADAPTIVE; temperature 0; warm prefix off; one fresh engine per mode. "app" asks for one small HTML file (stopped at 450 tokens, so the file is cut and "parses" is false for every row, including OFF); "fix" asks for a patch with the app's FIX prompt (every fix answer has the FIND/REPLACE blocks, so it parses). "Text same" is against the OFF answer for that prompt, character by character. All 1 run each (the gain was above 15 percent every time, so the plan did not call for three).

| Phone | Model | Backend | Mode | Prompt | Write tok/s | First token ms | Tokens out | Peak MB | Text same as OFF |
|---|---|---|---|---|---|---|---|---|---|
| OnePlus | E4B | CPU | off | app | 7.7 | 9914 | 450 | 2538 | n/a |
| OnePlus | E4B | CPU | off | fix | 7.7 | 15503 | 151 | 2686 | n/a |
| OnePlus | E4B | CPU | on | app | 14.8 | 5763 | 450 | 3125 | yes |
| OnePlus | E4B | CPU | on | fix | 14.5 | 14748 | 151 | 3125 | yes |
| OnePlus | E4B | CPU | adaptive | app | 14.7 | 5626 | 450 | 3125 | yes |
| OnePlus | E4B | CPU | adaptive | fix | 15.2 | 14246 | 151 | 3125 | yes |
| OnePlus | E2B | CPU | off | app | 13.6 | 4556 | 450 | 1456 | n/a |
| OnePlus | E2B | CPU | off | fix | 15.1 | 7090 | 156 | 1473 | n/a |
| OnePlus | E2B | CPU | on | app | 19.5 | 3085 | 450 | 1590 | yes |
| OnePlus | E2B | CPU | on | fix | 19.5 | 7592 | 156 | 1636 | yes |
| OnePlus | E2B | GPU | off | app | 19.6 | 8345 | 450 | 795 | n/a |
| OnePlus | E2B | GPU | off | fix | 20.9 | 1052 | 231 | 872 | n/a |
| OnePlus | E2B | GPU | on | app | 37.8 | 10719 | 450 | 872 | app: no (the file's text differs) |
| OnePlus | E2B | GPU | on | fix | 33.9 | 1140 | 103 | 872 | fix: no (a different, shorter patch) |
| Samsung | E2B | CPU | off | app | 7.4 | 5266 | 450 | 1547 | n/a |
| Samsung | E2B | CPU | off | fix | 7.6 | 12613 | 156 | 1563 | n/a |
| Samsung | E2B | CPU | on | app | 11.2 | 3523 | 450 | 1630 | yes |
| Samsung | E2B | CPU | on | fix | 10.4 | 12195 | 156 | 1657 | yes |

Findings: the E4B file runs with the mode on (it is not ignored). On every CPU row the write speed rises by 1.3 to 1.9 times with identical text, for about 80 to 590 MB more peak memory (E4B +587 MB, E2B +83 to +163 MB). On the GPU it is faster still (1.6 to 1.9 times) but the text changed in both prompts, so it is not used there. ADAPTIVE equals ON on E4B (one run, no reason to prefer it). I did not run the GPU OFF mode twice, so I cannot say whether GPU text is stable by itself.

The app uses ON on the CPU only (`LocalModel.specMode`). With the kept prefix (warm) together, E2B on the OnePlus CPU: first token 1124 to 1193 ms and the whole call 2.8 s on later calls, against 5.3 s and 7.0 to 7.1 s cold, text the same as cold in all runs (build: this commit, 1 series of two, 3 calls each). Test `LocalModelTest#speculativeDecodingAndWarmPrefixKeepTheText` checks greedy text with the mode off, on, and on with a reused kept conversation; it passed on the OnePlus.

## 6. Which model the phone uses

`MIN_E4B_DECODE_TPS` is now 5.0 (policy: the larger model writes the correct checks, so about 7 tokens a second is accepted). `Brains` measures E4B in the speed-test process when its file is already verified on a phone in the 6.5 to 9.5 GiB band with 4 GiB or more free swap, stores the speed, and picks E4B if it reaches the limit. Test `LocalModelTest#e4bSpeedIsMeasuredInTheSpeedTestProcessAndDecidesTheModel` on the OnePlus: E4B measured 7.18 tokens/s in that process (48 tokens of the 800-token speed prompt, mode ON) and the pick was E4B. That is much lower than the 14.5 to 15.2 of the app and fix prompts above, so the short free-text answer gains little from the mode; the limit still passes with margin.

Samsung E2B CPU with the mode on and the kept prefix together: later calls first token 2419 to 2487 ms, whole call 6.1 s (cold calls with the mode on were not rerun in that series; earlier cold, mode off: 11.9 to 13.2 s first token, 18.0 to 20.3 s whole), text the same as cold in all runs; `speculativeDecodingAndWarmPrefixKeepTheText` passed on the Samsung (58 s). The E4B speed test and the model pick were run on the OnePlus only.

## 7. Whole jobs with the model on the phone, no cloud model

One phone alone (OnePlus, E4B, CPU, speculative decoding on), no cloud model set, so every call of the job (checks, plan, code, fixes) went to the model on the phone. Tasks: the four tuning requests of [bench/README.md](../../bench/README.md), not the scored ones. "Traffic" is the app's own network use during the job, from Android's per-app counters: a single cloud model call would be several kilobytes, so these jobs called no model outside the phone. Build: round2 at d0bd478 unless marked.

| Task | Result | Seconds | Traffic sent / received | Note |
|---|---|---|---|---|
| gst-04 | Done, 4 of 4 checks on the first version | 235 | 840 B / 560 B | |
| kharcha-11 | Done, 2 of 2 checks on the first version | 295 | 840 B / 560 B | app memory 4.48 GB (PSS), thermal status 2, battery 35.5 C at the end |
| split-01 | Done, after one repair of a syntax error before any test | 447 | 1020 B / 680 B | only one check was written (the total), so this proves little |
| todo-06 | Stopped after 3 rounds of fixes, 0 of 3 checks in all 7 versions | 1080 | 9000 B / 6000 B | the model left out the test ids; the repair note now names the missing attribute |
| tip split (912ceb2) | Done, 4 of 4 checks on the first version | 264 | not measured | |

Later runs of todo-06 with the repair note: at ed265db the ids came back one per round, then a row check failed on a probe bug (rows were counted from 0; fixed). At 69a56c7 the first version passed 3 of 4 checks; the fourth check was itself wrong (it tapped a row twice to delete it, and the request names no delete gesture), and the test's 25-minute limit ended the run during round 3.

So the on-phone model finishes small calculators in 4 to 5 minutes without any cloud call, and is not yet reliable on lists. These are single runs.

## 8. Speculative decoding on the GPU (build 32791ac, 18 December 2026)

Build: `w/mtp` at 32791ac (base v0.2.0, 2f4e4c2). Same phones. In this build the GPU numerics check (the copy prompt) runs with the mode off on CPU and GPU, the timing runs with the mode as each backend will use it, and `LocalModel.gpuSpec` (default `SPEC_ON_GPU`) decides whether the GPU gets the mode. The bench and job tests force it per arm. Logs: [bench/results/2026-12-18-mtp-gpu-32791ac/](../../bench/results/2026-12-18-mtp-gpu-32791ac/): `bench-*.txt` (bench and self-test lines), per job one `.txt` (arm line, temperatures, test output) and one `.jsonl` (the job's own log), `decision-rule.txt`, and `phone-state-OnePlus-10T.txt` / `phone-state-Galaxy-A17.txt` (the app state read over adb at each step: brain settings, speed and verdict files with their times). Every run here used build 32791ac (installed at 18:09; the round-1 runs at 22:28 used the same install). The code changed after these runs: 8.4 describes it as of commits 84a929f to 939a05d, which no phone has run.

### 8.1 Write speed (`LocalBenchTest#spec`, GPU, greedy, warm prefix off, one fresh engine per mode)

Commands (run by a driver script, not committed): `am instrument -w -e class dev.toli.crew.model.LocalBenchTest#spec -e benchSpec E2B -e benchSpecGpu yes -e benchModes off,on -e benchRuns 2` (OnePlus; `-e benchRuns 1` on the Samsung). The test sets `gpuSpec = true`, so the mode named is the one used. Prompts as in section 5. "Text same" is against the OFF answer of run 1, character by character.

| Phone | Model | Backend | Mode | Run | Prompt | Write tok/s | First token ms | Tokens out | Peak MB | Text same as OFF run 1 |
|---|---|---|---|---|---|---|---|---|---|---|
| OnePlus | E2B | GPU | off | 1 | app | 22.8 | 7217 | 450 | 733 | (reference) |
| OnePlus | E2B | GPU | off | 1 | fix | 24.1 | 2065 | 228 | 733 | (reference) |
| OnePlus | E2B | GPU | on | 1 | app | 40.8 | 8598 | 450 | 733 | no |
| OnePlus | E2B | GPU | on | 1 | fix | 43.4 | 2135 | 190 | 752 | no |
| OnePlus | E2B | GPU | off | 2 | app | 23.1 | 6418 | 450 | 752 | yes |
| OnePlus | E2B | GPU | off | 2 | fix | 25.1 | 2127 | 228 | 752 | yes |
| OnePlus | E2B | GPU | on | 2 | app | 43.1 | 9243 | 450 | 752 | no |
| OnePlus | E2B | GPU | on | 2 | fix | 41.9 | 2254 | 190 | 752 | no |
| Samsung | E2B | GPU | off | 1 | app | 5.8 | 6648 | 450 | 2633 | (reference) |
| Samsung | E2B | GPU | off | 1 | fix | 5.9 | 7728 | 190 | 2698 | (reference) |
| Samsung | E2B | GPU | on | 1 | app | 9.9 | 7487 | 450 | 2776 | no |
| Samsung | E2B | GPU | on | 1 | fix | 8.5 | 7334 | 229 | 2776 | no |

On both phones the GPU writes 1.4 to 1.9 times faster with the mode on (OnePlus 40.8 to 43.4 against 22.8 to 25.1 tok/s; Samsung 8.5 to 9.9 against 5.8 to 5.9), for at most 19 MB (OnePlus) and 78 to 143 MB (Samsung) more peak memory. The GPU text with the mode off was the same in both OnePlus series, so the GPU alone is stable here; with the mode on the text differs from it every time (the app file has the same length, the patch is shorter: 190 against 228 tokens). The first token came 1.4 to 2.8 s later on the OnePlus app prompt with the mode on and within 0.13 s on the fix prompt (Samsung: 0.8 s later, 0.4 s sooner); the load took 1.4 to 2.1 s longer on the OnePlus (the drafter loads too). On the Samsung the GPU with the mode on (8.5 to 9.9) is still slower than its CPU with the mode on (10.4 to 11.2, section 5).

### 8.2 Self-test (`selfTestGpu`, in the test process; on this build it wrote the app's own verdict file)

Command: `am instrument -w -e class dev.toli.crew.model.LocalBenchTest#bench -e benchModel E2B -e benchRuns 0 -e benchGpuSpec no|yes`. The copy prompt ran with the mode off on both backends; the timing (800-token prompt, 48 tokens written, the estimate for 800 read and 1500 written) ran with the mode on the CPU, and on the GPU as `benchGpuSpec` says (or as the app decides, when it is not given). One run each.

| Phone | Model | GPU mode in the timing | Copy text same | Typical call, CPU | Typical call, GPU | GPU / CPU | Verdict on this build |
|---|---|---|---|---|---|---|---|
| OnePlus | E2B | off | yes | 158.8 s | 83.2 s | 0.52 | gpu |
| OnePlus | E2B | on | yes | 153.5 s | 86.2 s | 0.56 | gpu |
| OnePlus | E2B | off (app default, 22:28, before the round-1 job) | yes | 162.3 s | 83.2 s | 0.51 | gpu |
| Samsung | E2B | off | yes | 259.3 s | 281.5 s | 1.09 | cpu |
| Samsung | E2B | on | yes | 278.7 s | 285.4 s | 1.02 | cpu |
| Samsung | E2B | off (app default, again 37 min later) | yes | 281.3 s | 279.5 s | 0.99 | gpu |

The 22:28 row is logged in `phone-state-OnePlus-10T.txt`; the others in `bench-selftest-*.txt`. On the OnePlus the GPU passed in all three runs, with or without the mode, taking 51 to 56 percent of the CPU's time. On the Samsung the two estimates were 0.6 to 8.6 percent apart, and the verdict flipped between runs (cpu, cpu, gpu): the timing cannot separate them there, and a "gpu" verdict sends the Samsung to a backend that writes 5.8 tok/s on the app prompt against 10.4 to 11.2 on its CPU with the mode on (section 5). So for step 2 only the OnePlus counts as a phone whose GPU passes. Since 84a929f the GPU must take at most 80 percent of the CPU's time (8.4); under that rule all three OnePlus runs still pick the GPU and all three Samsung runs pick the CPU. In these single runs the timing prompt showed no gain from the mode on the GPU (86.2 against 83.2 s), although the app and fix prompts above gained 1.7 to 1.9 times. One possible reason is that 48 tokens of a short free-text answer are too few to show the drafter's effect (section 6 saw a similar gap on the CPU); that was not tested. Turning the mode on in the timing did not change the OnePlus verdict; on the Samsung the verdict moved between runs either way.

State before the install of this build (versionCode 2) at 18:09: OnePlus brain LOCAL, Samsung brain CLOUD (localhost:8791 through adb reverse) (`phone-state-*.txt`, 18:09 sections). No before-state of the OnePlus owner's versionCode-1 speed files is logged: a test deleted them before the round-0 jobs (the job logs list only versionCode-2 files), and the copies listed at 19:49 and 22:28 (`gemma-4-E4B-1` "untrusted", `gemma-4-E4B-tps-1` 7.1779) were written back by hand from an earlier read that is not logged here (8.5). On the Samsung `gemma-4-E2B-1` "untrusted" (listed at 19:08), so its model on the phone was E2B on the CPU. Under this build the OnePlus measured E4B at 5.32 tok/s in the speed-test process (`gemma-4-E4B-tps-2` 5.3190, listed at 19:36), and the pick was E2B (`LocalModelTest#e4bSpeedIsMeasuredInTheSpeedTestProcessAndDecidesTheModel` failed its last line, `bench-e4bspeed-OnePlus-10T.txt`). The rule in `core/src/main/kotlin/dev/toli/core/model/ModelChoice.kt:34` and :45 also requires 4 GiB of free swap for the E4B trial, which the test does not check; the phone's free swap at that moment was not logged.

### 8.3 Whole jobs, OnePlus E2B, no cloud model, one phone

Command per job (run by a driver script, not committed): `am instrument -w -e class dev.toli.crew.JobTest -e toliUrl local -e toliModel E2B -e toliGpu yes|no -e toliGpuSpec yes|no -e toliArm <arm> -e toliMinutes 15 -e toliAsk <request>`. The test logs the arm, and at the end the backend and write speed the model really used; the job's own log is saved beside it. Arms, same model on all three: **cpu-on** = CPU with the mode on (what the Samsung's model on the phone ran before this install; the OnePlus ran E4B on the CPU, which was not run here); **gpu-off** = GPU with the mode off (what this OnePlus gets under the v0.2.0 rule, since its E2B verdict is "gpu"); **gpu-on** = GPU with the mode on (the candidate). Requests: tuning tasks of bench/README.md. The earlier passing on-phone jobs of section 7 ran E4B on the CPU with the mode on, none on the GPU.

These are observed single runs, in one order that was never reversed: cpu-on gst-04, gpu-off gst-04, gpu-on gst-04, cpu-on kharcha-11, gpu-on kharcha-11 (round 0, 18:14 to 19:33), then one more cpu-on gst-04 (round 1, 22:29, same build). Runs per arm and request: cpu-on gst-04 2; cpu-on kharcha-11, gpu-off gst-04, gpu-on gst-04 and gpu-on kharcha-11 1 each; gpu-off kharcha-11 0. In round 0 the phone cooled before each job to within 2 C of the first job's starting battery temperature (28.1 C), at most 15 minutes; the round-1 run started at 25.8 C, right after the 43-second seed self-test of 8.2 and with no job for the three hours before. "Checks" = checks passed by the last version / checks written; "first" = the first version's result. Each job writes its own checks, so two jobs on the same request are not scored on the same checks. Every `built` event in these logs says "gemma-4-E2B on this phone", and the list of speed files was the same before and after every job (no background speed test).

| Arm | Task | Run | End | Checks | First | Versions built / proved | Seconds | Backend, write tok/s at the end | Battery, thermal status before / after |
|---|---|---|---|---|---|---|---|---|---|
| cpu-on | gst-04 | 1 | done | 4/4 | 4/4 | 1 / 1 | 182 | cpu, 17.2 | 28.1 C, 0 / 30.0 C, 0 |
| gpu-off | gst-04 | 1 | stopped: "The model on this phone stopped with an error." | never proved (5 written) | none | 1 / 0 | 412 | gpu, 21.8 | 30.0 C, 0 / 33.3 C, 2 |
| gpu-on | gst-04 | 1 | stopped after 3 rounds of fixes | 0/4 | 0/4 | 4 / 4 (3 distinct) | 175 | gpu, 33.7 | 30.1 C, 0 / 30.7 C, 0 |
| cpu-on | kharcha-11 | 1 | cut off at the 15-minute limit, in round 1 | 0/2 | 0/2 | 1 / 1 | 806 to the last entry | (not logged: the test stopped at the limit) | 30.1 C, 0 / 35.8 C, 2 |
| gpu-on | kharcha-11 | 1 | stopped after 3 rounds of fixes | 0/3 | 0/3 (after one repair before any test) | 4 / 3 | 701 | gpu, 33.7 | 30.1 C, 0 / 35.2 C, 2 |
| cpu-on | gst-04 | 2 (round 1) | done | 4/4 | 4/4 | 1 / 1 | 183 | cpu, 17.3 | 25.8 C, 0 / 28.0 C, 0 |

What happened in each run: gpu-off gst-04 wrote the same CSS rule again and again (style.css 15,182 characters, no app.js; the build call took 344 s), and the job then stopped with "The model on this phone stopped with an error." gpu-on gst-04 wrote a whole app in 33 s, but it showed the tax rate instead of the tax in all four versions it built and proved (three distinct; for example "5.00" where the check expects 510), and three rounds of fixes did not find it. cpu-on kharcha-11 spent 660 s on the checks (Hindi request), and its first version refused the date its checks typed. gpu-on kharcha-11 wrote its checks in 264 s and a first version in 74 s; it needed a repair before any test (a function declared twice), and in all three proved versions the expense-name field was not a text field. Both cpu-on gst-04 runs passed 4 of 4 on the first version, in 182 and 183 s.

Battery temperature during each job rose by 1.9 C (cpu-on gst-04, run 1), 3.3 C (gpu-off gst-04), 0.6 C (gpu-on gst-04), 5.7 C (cpu-on kharcha-11), 5.1 C (gpu-on kharcha-11) and 2.2 C (cpu-on gst-04, run 2). The cooling waits between the round-0 jobs were 5, 12, 8 and 15 minutes. Not run: gpu-off kharcha-11, all three arms of split-01, and the repeat in reversed order, because round 0 ran out of time. I ran gpu-on kharcha-11 before gpu-off kharcha-11 because it was the candidate arm. A paired, cooled, reversed-order repeat of gst-04 was planned in round 1; after the first job (the cpu-on run above) it was stopped and deferred, because the phone was needed for another test. No run was excluded; no job ended for a phone or link reason.

### 8.4 Decision now in the code

Rule: the GPU gets the mode only if gpu-on proves, summed over its jobs, no more than one check fewer than cpu-on and has no more stopped or cut-off jobs. It is in `decision-rule.txt`, whose first line says it was written before the first whole job. It was committed together with the results (d656c3a), so git cannot show that it came before the first job (18:14).

Result over the round-0 jobs: cpu-on proved 4 checks (4 of 4 on gst-04; 0 of 2 on kharcha-11, cut off by the time limit), gpu-on proved 0 (0 of 4 on gst-04 and 0 of 3 on kharcha-11, both stopped after three rounds of fixes). The checks differ per job, and cpu-on ran first on both requests. So `SPEC_ON_GPU = false`: the GPU keeps the mode off, the CPU keeps it on. This is a smoke result from single runs (one per GPU arm and request), not a rate. To pass the rule, gpu-on kharcha-11 would have needed at least three proved checks (3 of 3) and no stop; it proved none. gpu-off also proved nothing on gst-04 (a different failure, a runaway stylesheet), so the result cannot be pinned on the drafter alone. These runs do not show that the GPU writes worse code than the CPU: there is one run per GPU arm and request, and the order was never reversed; the paired repeat that would test this is deferred (8.3). Under the v0.2.0 rule this OnePlus's E2B verdict is "gpu", so it would get the gpu-off arm. The GPU with the mode wrote at 33.7 tok/s at the end of both its jobs against 17.2 to 17.3 on the CPU (gst-04), but in these runs that speed did not turn into finished apps. In these single runs the 48-token timing showed no gain from the mode on the GPU (8.2), so the self-test's timing may not reflect what the mode does on real prompts; that was not changed or tested further.

What the code does now (`LocalModel`, `w/mtp` after 32791ac):
- The copy check runs with the mode off on both backends (`SpecChoice.forCopyCheck`, always false); answers and the timing use `SpecChoice.forAnswers`: the mode on the CPU always, on the GPU only when `gpuSpec` is true (default `SPEC_ON_GPU = false`; tests and benches can set it). Every engine and conversation config takes the mode only through `SpecChoice`.
- The self-test keeps the GPU only if its typical call takes at most 80 percent of the CPU's (`gpuWins`, 84a929f). The margin comes from 8.2: the Samsung's two estimates were within 8.6 percent and swapped order between runs, while the OnePlus GPU took 51 to 56 percent of the CPU's time.
- The verdict file name now includes the self-test version (`<model>-<versionCode>-t2`, `SELFTEST_VERSION`, 5587413). A verdict that v0.2.0 stored under versionCode 2 is no longer read, so the app runs the self-test once more and then keeps the new verdict. When `SPEC_ON_GPU` or the self-test changes, raise `SELFTEST_VERSION`; a JVM test fails if `SPEC_ON_GPU` flips without it.
- The speed-test process, the "untrusted" verdict written first and the CPU fallback are unchanged. `LocalBenchTest#bench` now puts the app's verdict file back after its self-test, and the two `LocalModelTest` tests that need an empty `files/speed` move the phone's folder aside and back (compiled, not run on a phone).
- JVM tests: `SpecDecisionTest`, `SpecChoiceTest`, `GpuMarginTest`, `VerdictVersionTest`, and `SpecWiringTest` (a text pin that reads LocalModel.kt, because LiteRT's classes cannot load in a JVM test).

### 8.5 Rows not run, and failures

- OnePlus E4B, GPU, mode off and on (`-e benchSpec E4B -e benchRuns 1`): the test process crashed ("Process crashed", no bench line, no Java stack in the log) during the first, mode-off GPU run, after about 2.5 minutes, like the crash in section 4. The cause is not established (it started at 35.2 C, thermal status 2, right after the last job, with no cooling; memory is also possible). Not repeated.
- Samsung whole jobs: not run, because its GPU does not reliably pass the self-test (8.2) and is slower than its CPU on real prompts in either mode.
- Samsung E2B GPU bench: one series only (time).
- OnePlus jobs: see 8.3 (5 jobs in round 0 and 1 in round 1; none excluded).
- `LocalModelTest#e4bSpeedIsMeasuredInTheSpeedTestProcessAndDecidesTheModel` failed on the OnePlus (8.2). It deleted `files/speed` by design, which also removed the owner's versionCode-1 speed files; they were written back by hand afterwards from an earlier read that is not logged here. Since 939a05d the test moves the folder aside and back.
- Phone settings (`phone-state-*.txt`): the brain settings (`toli_brain.xml`) were copied on each phone at 18:09 and compared at the end of round 0 (OnePlus 19:36, Samsung 19:08): unchanged on both (OnePlus LOCAL, Samsung CLOUD at localhost:8791), so nothing had to be put back. The Samsung's three adb reverses (tcp:8791, tcp:8792 and tcp:8793) were not touched. The versionCode-2 speed and verdict files written by these runs were removed. After round 0 the OnePlus app ran its own E4B trial (`gemma-4-E4B-tps-2` 5.8989 tok/s, file time 19:37); at 19:49 and at 22:28 it had no versionCode-2 verdict file yet. Round 1 on the OnePlus (22:28 to 22:35): the brain settings were copied again and found unchanged at the end; the seed self-test's verdict (`gemma-4-E2B-2` "gpu") was removed; the app was opened on its home screen. The six test jobs stay in the OnePlus's app history.

19 December 2026: the default is now that jobs (model answers) run on the CPU on every phone, with speculative decoding on as before. The self-test verdict still decides the backend for reading photos only. Reason: in section 9 the GPU with the mode off finished 0 of 4 whole jobs and ended one request with a model error, while the CPU with the mode on finished 2 of 4 (OnePlus 10T, E2B). That is single runs, not a rate. One constant, `JOBS_ON_GPU` in `LocalModel.kt` (default `false`), decides this; measure again on a new phone and flip it only if the GPU then finishes jobs. A forced backend (`forceGpu`, used by the benchmarks) still wins in both directions. The self-test is unchanged and `SELFTEST_VERSION` stays 2.

## 9. Paired repeat: GPU (mode off) against CPU (mode on) for whole jobs (main e2e9f7e, 18 to 19 December 2026)

Question: as shipped, the OnePlus self-test picks the GPU, which writes with speculative decoding off (gpu-off). Does gpu-off finish whole jobs as well as the CPU with the mode on (cpu-on)? Everything here is in [bench/results/2026-12-19-paired-gpu-e2e9f7e/](../../bench/results/2026-12-19-paired-gpu-e2e9f7e/), whose README.md holds the full report, per-job table, state before and after, and deviations.

Setup: main e2e9f7e with no code changes, APK sha256 5c20513d… (app) and a0591f15… (test), installed on the OnePlus 10T only; E2B, no cloud model, one phone, 15-minute cap. The decision rule (`decision-rule.txt`, sha256 11659f6c…) was committed in 4d29182 at 23:30:08, before the series started (23:32:31). On this build the OnePlus self-test passed the copy check and timed a typical call at 164.5 s on the CPU and 99.6 s on the GPU, so its verdict is gpu. Four pairs, both arms back to back on the same request, the first arm alternating; before every job the battery was cooled to at most 1.0 C above the reference reading (26.3 C) with thermal status 0 (waits 0 to 30.7 minutes, no cap reached).

| Pair | Request | Order | cpu-on | gpu-off |
|---|---|---|---|---|
| 1 | gst-04 | cpu-on first | done, 4/4, 184 s | stopped with a model error, no version proved, 432 s |
| 2 | gst-04 | gpu-off first | done, 4/4, 183 s | stopped with a model error, no version proved, 418 s |
| 3 | kharcha-11 | cpu-on first | cut off at 15 minutes, 0/2 | stopped after 3 rounds of fixes, 0/3, 669 s |
| 4 | kharcha-11 | gpu-off first | cut off at 15 minutes, 0/2 | stopped after 3 rounds of fixes, 0/3, 314 s |

Verdict under the rule: recommend jobs on the CPU (the self-test verdict then governs only reading). gpu-off ended Done in 0 of 4 pairs against 2 of 4 for cpu-on, and stopped with a model error in both gst-04 pairs. All eight jobs passed the arm-identity checks; none was excluded.

These are single runs per arm and pair, and they repeat: the same arm on the same request wrote the same checks and the same app versions in both of its pairs, whichever arm went first, and the cpu-on gst-04, gpu-off gst-04 and cpu-on kharcha-11 versions are the same as in the runs of section 8 on build 32791ac. The sampler's seed is fixed, so the four pairs are two requests' worth of evidence, not four samples. Neither arm finished kharcha-11. Outside any job the app wrote its own E4B verdict twice, once between pair 1 and pair 2 and once after it was opened on its home screen at the end (README, "Deviations"); the cooling rule held before every job.
