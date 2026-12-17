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
