# Paired GPU job repeat, OnePlus 10T, main e2e9f7e (18 to 19 December 2026)

**Question.** As shipped, the OnePlus self-test picks the GPU, and the GPU writes with speculative decoding off (gpu-off). Does gpu-off finish whole jobs as well as the CPU with speculative decoding on (cpu-on)?

**Answer under the pre-registered rule: no. The rule recommends jobs on the CPU** (the self-test verdict then governs only reading). gpu-off ended Done in 0 of 4 pairs, cpu-on in 2 of 4. gpu-off stopped with a model error in both gst-04 pairs. These are single runs per arm and pair, and the runs turned out to be repeatable (see "Repeatability"), so the evidence is two requests, not four independent samples.

## What ran

- **Code.** Branch `w/paired` in wt/mtp2, at main e2e9f7e25e4683e935e88a6d0176ca81b04c6a61, with no code changes.
- **APKs** built from it and installed on the OnePlus with `install -r -d -t` at 23:32:38. Their sha256:
  - app-debug.apk: 5c20513d2a0800b89a6ceccfa879a2e3680e60b75a60f13027bde9f4c93da563
  - app-debug-androidTest.apk: a0591f15476126477a18bd5f1230da26bbc6fe4f5c037718597262815f9201bc
- **Decision rule:** [decision-rule.txt](decision-rule.txt), sha256 11659f6c35045d26d5bff7aa03a1af5a464c0902dae610705f1ae169a3479aa1.
  - Committed in 4d29182 at 23:30:08 +0530, before the series started at 23:32:31. The first job started at 23:43:28.
  - It fixes the pairs and order, the cooling rule, the outcomes, the arm-identity checks, the exclusions and the rule.
- **Phone:** OnePlus 10T only. The Galaxy was not touched.
- **Model and setup:** E2B ("gemma-4-E2B on this phone"), no cloud model, one phone, JobTest with a 15-minute cap.
- **Arms:**
  - cpu-on = `-e toliGpu no -e toliGpuSpec no`
  - gpu-off = `-e toliGpu yes -e toliGpuSpec no`
- **Requests** (`bench/tasks.json`): gst-04 (English), kharcha-11 (Hindi).
- **Series start** ([phone-state-OnePlus-10T.txt](phone-state-OnePlus-10T.txt)):
  1. `am force-stop dev.toli.crew`, once.
  2. On-phone copies of `shared_prefs/toli_brain.xml` and `files/speed`.
  3. Install.
  4. One GPU self-test of E2B in the test process (`LocalBenchTest#bench`).
  5. The seed verdict.
  6. 10 minutes of rest.
  7. T0 = 26.3 C, thermal status 0, read at 23:43:26.
- **Self-test on this build:** copy text the same; typical call CPU 164.5 s, GPU 99.6 s (GPU/CPU 0.61, within the 0.8 margin). Verdict: gpu.
  - The bench puts the verdict file back afterwards, so "gpu" was then written by hand as `files/speed/gemma-4-E2B-2-t2`.
  - That seed only kept the app from starting its own E2B self-test; the forced arms do not read it.
  - The seed was removed at the end.
- **Cooling before every job:** battery at most 27.3 C and thermal status 0, read every 30 s, with a cap of 45 minutes. No wait reached the cap. The waits were 0.0, 10.6, 25.6, 30.7, 16.6, 27.7, 28.1 and 20.6 minutes, in job order.

## Per pair

Each job writes its own checks, so check counts belong to one job and are never added up. "Checks id" and "version ids" are the first 8 hex digits of the sha256 of the job's check list and the app versions' ids.

| Pair | Request | Order | cpu-on | gpu-off |
|---|---|---|---|---|
| 1 | gst-04 | cpu-on first | **done**, 4/4 on the first version, 184 s | **stopped, model error** ("The model on this phone stopped with an error."), 432 s, no version proved |
| 2 | gst-04 | gpu-off first | **done**, 4/4 on the first version, 183 s | **stopped, model error** (same message), 418 s, no version proved |
| 3 | kharcha-11 | cpu-on first | **cut off at 15 min**, 0/2 on its one proved version (checks took about 650 s) | **stopped** after 3 rounds of fixes, 0/3, 669 s |
| 4 | kharcha-11 | gpu-off first | **cut off at 15 min**, 0/2 on its one proved version | **stopped** after 3 rounds of fixes, 0/3, 314 s |

Per job, from [score.py](score.py) run on this folder (`python3 score.py .`):

| Job | Arm | Request | Cooling wait (start-end, cap) | End | Checks passed per proved version | Built (version ids) | Checks id | Seconds | Backend, write tok/s, peak MB at the end | Battery, thermal before / after | Arm identity |
|---|---|---|---|---|---|---|---|---|---|---|---|
| pair1-a-cpu-on-gst-04 | cpu-on | gst-04 | 23:43-23:43, no | done | 4/4 (of 4 written) | 1 (65379920) | dd3e759e | 184 | cpu, 17.2, 2492 | 26.3 C, 0 / 27.6 C, 0 | ok |
| pair1-b-gpu-off-gst-04 | gpu-off | gst-04 | 23:46-23:57, no | stopped: The model on this phone stopped with an error. | - (of 5 written) | 1 (6a19e786) | 421c1060 | 432 | gpu, 20.8, 644 | 27.3 C, 0 / 31.6 C, 1 | ok |
| pair2-a-gpu-off-gst-04 | gpu-off | gst-04 | 00:04-00:30, no | stopped: The model on this phone stopped with an error. | - (of 5 written) | 1 (6a19e786) | 421c1060 | 418 | gpu, 21.4, 562 | 27.3 C, 0 / 31.8 C, 1 | ok |
| pair2-b-cpu-on-gst-04 | cpu-on | gst-04 | 00:37-01:08, no | done | 4/4 (of 4 written) | 1 (65379920) | dd3e759e | 183 | cpu, 17.3, 2380 | 27.3 C, 0 / 28.5 C, 0 | ok |
| pair3-a-cpu-on-kharcha-11 | cpu-on | kharcha-11 | 01:11-01:27, no | cut off at 15 min | 0/2 (of 2 written) | 1 (05b5aecd) | 24a8427f | 794 | not logged | 27.3 C, 0 / 34.0 C, 1 | ok |
| pair3-b-gpu-off-kharcha-11 | gpu-off | kharcha-11 | 01:42-02:10, no | stopped: 3 rounds of fixes did not pass every check. | 0/3 (of 3 written) | 1 (ea8ee3da) | a14dfde5 | 669 | gpu, 21.0, 623 | 27.3 C, 0 / 33.5 C, 2 | ok |
| pair4-a-gpu-off-kharcha-11 | gpu-off | kharcha-11 | 02:21-02:50, no | stopped: 3 rounds of fixes did not pass every check. | 0/3 (of 3 written) | 1 (ea8ee3da) | a14dfde5 | 314 | gpu, 23.0, 896 | 27.3 C, 0 / 29.9 C, 0 | ok |
| pair4-b-cpu-on-kharcha-11 | cpu-on | kharcha-11 | 02:55-03:16, no | cut off at 15 min | 0/2 (of 2 written) | 1 (05b5aecd) | 24a8427f | 785 | not logged | 27.3 C, 0 / 33.6 C, 1 | ok |

Seconds run from the first to the last entry of the job's own log. "Not logged": JobTest stops at its time limit before it prints the model's stats. The two gpu-off gst-04 jobs built one version, `index.html` and a 15,182-character `style.css` with no `app.js` (job logs), and then stopped with the model error. It is the same version id as the 18 December gpu-off gst-04 run, whose `style.css` repeats one CSS rule (docs/bench/model.md 8.3).

## The rule

Over evaluated pairs: keep the GPU for jobs if gpu-off ends Done in at least as many pairs as cpu-on, and no gpu-off job stops with a model error.

- **Evaluated:** 4 of 4 pairs. Excluded jobs: 0. Re-runs: 0. Cooling caps: 0.
- **Done:** cpu-on in 2 pairs (1 and 2), gpu-off in 0 pairs.
- **gpu-off model errors:** 2 (pair1-b, pair2-a).
- **Both conditions fail.** Verdict: recommend jobs on the CPU; the self-test verdict then governs only reading.

## Arm identity

Each job was checked before it was scored, as the rule says, and all eight passed:
- the JobTest arm line shows `forceGpu` matching the arm and `gpuSpec false`. It also shows `specMode ON` in all eight jobs. `SpecChoice.forAnswers` in `LocalModel.kt` uses the mode on the CPU always and on the GPU only when `gpuSpec` is on, so cpu-on wrote with the mode and gpu-off without it;
- every built event says "gemma-4-E2B on this phone";
- the backend at the end matches the arm, where it was logged (6 of 8 jobs; the two cut-off cpu-on jobs have no such line);
- no `dev.toli.crew:speedtest` process was running right after the job;
- the speed files were the same before and after the job.

## Repeatability

The same arm on the same request gave the same output in both pairs, whichever arm went first and at whichever start temperature:
- the same checks id;
- the same version ids;
- the same end state.

The same version ids also appear in the 18 December runs on build 32791ac (`bench/results/2026-12-18-mtp-gpu-32791ac/`):
- cpu-on gst-04 65379920 (two runs there);
- gpu-off gst-04 6a19e786;
- cpu-on kharcha-11 05b5aecd.

The sampler uses a fixed seed (`seed = 0` in `LocalModel`), which fits this. So a second pair on the same request repeats the first; it is not a new sample. Order and heat did not change any outcome here. Seconds did vary: the two gpu-off kharcha-11 jobs wrote the same checks and version, in 669 s and 314 s, and the checks phase alone took 499 s and 149 s. That difference is not explained by these logs.

## Deviations and what was not controlled

- **An app-written verdict appeared between jobs.** A file `files/speed/gemma-4-E4B-2-t2` with file time 00:15 and 9 bytes (the size of "untrusted") was there at the end. It was written during the cooling wait between pair 1 and pair 2 (00:04 to 00:30), not during a job: every job's before/after speed-file lists match. These logs do not show which process of the app wrote it, or why. The same file came back after the series. The app was opened on its home screen at 03:31, and at 03:40 it wrote `gemma-4-E4B-2-t2` "untrusted" again, while the idle phone warmed from 33.6 C to 35.7 C (thermal status 2). This fits the app running its own E4B self-test: the build names verdicts `<model>-<versionCode>-t2`, and no E4B file of that name existed. These logs do not show what started it between pair 1 and pair 2. The next job still started only once the cooling rule held (27.3 C, thermal 0).
- **Charging heat was not controlled.** The phone stayed on USB, as the rule says.
- **The Wi-Fi Direct interface stayed up.** `p2p0` was UP before the force-stop, after it, and after the series. Nothing was changed there.
- **Collected logs are filtered.** The job `.txt` files keep only the wait, arm, temperature, speed-file, test-result and ToliTest/TOLI_MODEL/AndroidRuntime lines, cut to 1,000 characters each. The `.jsonl` files are the jobs' own logs, unchanged. `score.py` reproduces the tables above from this folder.
- **`score.py` changed during the series.** After pair 1, it gained the checks-id and version-id columns and learned to skip a job file that is still cooling. The arm-identity checks and the rule were not changed. The earlier copy is not committed.
- **No serials.** The series scripts wrote the phone name, never its adb serial; a grep of this folder for both serials finds none.

## State before and after

- **Brain settings** (`toli_brain.xml`): copied on the phone at 23:32.
  - At the end only the `working` flag differed: it was `true`, left by the cut-off last job.
  - `baseUrl`, `cap`, `model` and `brain` were unchanged (compared by hash; the values are not printed).
  - At 03:31 the file was restored from the copy and was then byte-identical to it, all keys included. The copy was deleted.
  - Checked again at 04:18, after the app had been open for 47 minutes: `baseUrl`, `cap`, `model` and `brain` match the start by hash, and `working` is `false`, as at the start. `rules` and `key` were not compared then: their start values were never read out.
- **Speed folder:** restored by moving the on-phone copy back. The same four files with their original times:
  - `gemma-4-E4B-1` "untrusted"
  - `gemma-4-E4B-2` "untrusted"
  - `gemma-4-E4B-tps-1` 7.1779…
  - `gemma-4-E4B-tps-2` 5.8988…
  - The seed `gemma-4-E2B-2-t2` and the app-written `gemma-4-E4B-2-t2` were gone after the restore at 03:31.
  - At 03:40 the app, open on its home screen, wrote `gemma-4-E4B-2-t2` "untrusted" again (see "Deviations"). It is the app's own verdict on this build, not a seed, so it was left in place. Deleting it would make the app run its E4B self-test again at the next start.
- **Jobs in the app's history:** 99 before, 107 after. The eight test jobs stay there.
- **App:** opened on its home screen (MainActivity) at 03:31. The build stays main e2e9f7e (installed at 23:32:38).
- **Battery:** 26.2 C, thermal status 0 at the start (23:32:31). After the last job, 33.6 C, thermal status 1; 35.7 C, thermal status 2 at 03:40. Back to 27.2 C, thermal status 0 at 04:14:27, within 1.0 C of the start. Then: USB powered, level 100 of 100, status full, health good. The charge level was not logged at the start. All readings are in `phone-state-OnePlus-10T.txt`.
