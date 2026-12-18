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
