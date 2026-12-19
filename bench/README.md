# Benchmark: 20 everyday app requests

`tasks.json` holds 20 requests of the kind a student, tutor or shopkeeper would type, 17 in English and 3 in Hindi. They were written before Toli could build anything.

This page was committed before the first run. Its rules do not change after results exist.

## What is measured

Each task is one whole job on a real phone, through the real app: the model writes the checks from the request, writes the app, the phone taps and types through every check, and failed checks start at most three rounds of fixes.

| Number | Meaning |
|---|---|
| First try | Jobs whose first version passed every check |
| Finished | Jobs that ended as Done, which needs a proof with every check passed |
| Caught | Jobs whose first version failed at least one check and that ended as Done after a fix |
| Stopped | Jobs that ended without a proof |

Times come from the job log: from the pinned request to the last entry.

## Rules

1. Four tasks are for tuning and may be run any number of times: `split-01`, `gst-04`, `todo-06`, `kharcha-11`. Results on them are never reported as a score. The request used in the device tests, "Split a restaurant bill between friends ... a tip in percent", is close to `tip-09`. It ran many times before the benchmark and the instructions to the model were changed after it, so `tip-09` is not fully unseen; the report names it.
2. The other 16 tasks are scored once, on their first complete run. A change to the app, the prompts or the model after that run needs a new set of results for all 16, and the older results stay in the folder.
3. A run counts when the log has at least one check list and one version of the app. A run that ends earlier because the model service or the phone link failed is repeated, and the number of such runs is reported.
4. Every results folder names the commit, the model, the phone and the date.

## What the numbers do not show

The checks and the app come from the same model. A pass means that the app does on a real phone what the checks say. It does not mean that a person agreed with the checks. No person has judged these apps unless a results page says so.

## Run it

```
TOLI_KEY=<key> ADB=adb SERIAL=<phone> bench/run.sh --cap <US dollars> <results folder> <address>/v1 <model> split-01 gst-04
python3 bench/report.py <results folder>
```

The run needs a debug build and its test APK on the phone. An address on your own computer works over `adb reverse`.

The cap holds back each call's input cost while the call runs, not its output cost. So the spend can pass the cap by the output cost of the calls still running when the cap is reached: one call's when calls do not overlap, more when they do.

## One phone against a crew

`run2.sh` runs the same requests on the OnePlus alone and on a crew of the OnePlus and the Galaxy. There are five arms. A: one phone, cloud model. B: crew, the Galaxy on its own E2B, which may write the checks. C: crew, both on the cloud model. D: one phone, E2B. E: crew, E2B on both. Before every job the script waits for the phones to cool down, and it saves both phones' job logs and their battery temperature before and after the job. `score2.py <folder>` prints one row per job and one row per request and arm. A row shows the seconds to proved for Done jobs only, the rounds of fixes, whether the checks came from a different model than the app, and the battery rise. It says "faster" only when each cell has at least two jobs, every one of them ended Done, and the ranges do not overlap. On a run.sh folder it prints the same counts as `report.py`. These runs use only the tuning tasks and are never scored. Test without a phone: `bench/run2_test.sh`.

```
ADB=adb OP=<OnePlus> SS=<Galaxy> bench/run2.sh state <folder>
LOCK="<locker>" ADB=adb OP=<OnePlus> SS=<Galaxy> bench/run2.sh series <folder> <order file>
python3 bench/score2.py <folder>
```
