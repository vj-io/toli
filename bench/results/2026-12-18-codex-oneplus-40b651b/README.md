# Scored run: Codex on a OnePlus 10T, commit 40b651b, 18 December 2026

The 16 scored tasks of [bench/README.md](../../README.md), each run once through the real app on one phone. `meta.txt` holds the commit, the model, the phone and the start time; the job logs are the `.jsonl` files, the phone's test output the `.txt` files. The table and totals come from `python3 bench/report.py` on this folder.

- Model: gpt-6-luna through the Codex CLI 0.161.0 (reasoning effort low), served to the phone by `devtools/devmodel.py` as an OpenAI-compatible model.
- Phone: OnePlus 10T (CPH2413, Android 15), alone, on USB power.
- Repeated runs: 13. At 06:43 the model service refused every call (the Codex usage limit of its five-hour window); the 13 jobs then running stopped before any check was written, with "The limit or credit of the model service is used up". Under rule 3 they were run again from 07:11; their first logs are in `repeated/`.
- `tip-09` is not fully unseen (rule 1).

| Task | Checks | First version | Rounds of fixes | Result | Seconds | of them model |
|---|---|---|---|---|---|---|
| attend-05 | 4 | passed | 0 | Done | 88 | 99 |
| bus-17 | 4 | passed | 0 | Done | 79 | 83 |
| cgpa-08 | 4 | passed | 0 | Done | 97 | 97 |
| doodh-12 | 4 | passed | 0 | Done | 98 | 99 |
| emi-14 | 1 | passed | 0 | Done | 111 | 87 |
| fees-02 | 4 | passed | 0 | Done | 107 | 107 |
| habit-20 | 4 | passed | 0 | Done | 94 | 95 |
| meds-18 | 5 | 1 of 5 failed | 1 | Done | 89 | 84 |
| score-13 | 4 | 1 of 4 failed | 1 | Done | 87 | 76 |
| stock-10 | 4 | passed | 0 | Done | 79 | 80 |
| timer-07 | 4 | passed | 0 | Done | 53 | 52 |
| tip-09 | 4 | repaired before its test | 0 | Done | 112 | 88 |
| unit-19 | 4 | passed | 0 | Done | 67 | 70 |
| vote-15 | 4 | passed | 0 | Done | 65 | 67 |
| water-03 | 4 | 2 of 4 failed | 3 | Stopped: 3 rounds of fixes did not pass every check. | 184 | 144 |
| words-16 | 4 | passed | 0 | Done | 71 | 72 |

**First try 12 of 16, finished 15 of 16, caught 3, stopped 1. Median time 88 s.** "Of them model" can exceed the job's time because the checks and the code are written at the same time.

## Model use per app

From the dev model's log, matched to each job's time span: a median of 5 calls, about 3,700 tokens sent and 2,900 received per app (all 16: 75,000 and 48,000). These are estimates (characters divided by 4) of the prompts and replies only. They leave out the model's reasoning and the Codex CLI's own instructions, so the real use is higher. No price is given here: this model was used through a subscription, not billed per token.

## The checks, read after the run

A pass means the app did on a real phone what its checks say (see "What the numbers do not show" in the benchmark page). We, the people who built Toli, read every check of all 16 jobs afterwards. This is our reading, not an independent one, and it changes no number above.

- **The checks covered what was asked** in 6 jobs: fees-02, attend-05, cgpa-08, doodh-12, vote-15, unit-19. Every expected number in them is right.
- **A part of the request was not tested** in 7 jobs, so their Done says less:
  - timer-07: the 5-minute break (only "the timer is visible").
  - stock-10: the red warning below 5 (the check only reads the item's name).
  - words-16: marking the words I know (only "the button is visible").
  - bus-17: which bus comes next from now (checks may not depend on the time of day).
  - habit-20: the streak going back to zero after a missed day (it would need a day to pass).
  - tip-09: rounding up (every test total divides evenly, like 117 / 3).
  - emi-14: the EMI with interest. Only the zero-interest check was left: the others gave the EMI formula, which needs powers, and the check reader drops a calculation it cannot work out exactly.
- **The checks were wrong** in 2 jobs:
  - water-03 (Stopped): two checks expected 4 glasses after two taps and 5 after one, as if each check went on from the one before. Every check starts on an empty app, so a correct counter failed three rounds of fixes.
  - score-13 (Done, counted as caught): the check expected 1.0 overs after six scoring balls and a wicket. A wicket ball counts in cricket, so the first version's 1.1 was right, and the fix made wickets stop counting as balls.
- **meds-18** (caught): the check wanted "19:30", and the app showed the same time as "शाम 7:30". The fix changed the format. The first version was not wrong.
- **tip-09** (caught): the first version did not start, because of a stray line after the script. Toli repaired it before any check ran.

So of the 3 jobs counted as caught, one was a real defect (tip-09), one a format (meds-18) and one a wrong check (score-13).

## Changed after this run

These changes came from reading this run. Any result with them is a new set of all 16 and goes in a new folder, which will name the tasks seen here.

- 66ef789: the second opinion on expected numbers is told that every item starts on an empty app (water-03). Replayed twice on water-03's checks: with the old prompt the opinions gave 4 and 5 (the wrong values, so they were kept); with the new one 2 and 1, which would have corrected them.
