# Toli: build plan

Rule: no product code before 16 December 2026. Start from an empty repository on that day. Confirm with the organisers before reusing any earlier code.

## Dates

| Date | Event |
|---|---|
| 15 Dec | Round 1 idea submission closes at 23:59 IST |
| 16 Dec | Shortlist announced; prototype round starts |
| 16 to 20 Dec | Prototype round on any Android phones |
| 22 Dec | Top 15 announced |
| 26 to 27 Dec | Finale in Bengaluru, 30 hours on the iQOO 16 |

## Day-one checks (16 December) and fallbacks

| # | Check | Pass | Fallback |
|---|---|---|---|
| 1 | Three phones stay linked for 30 minutes with the app open on each | No drop, messages arrive within 1 second | One phone as a local hotspot; star layout with the Lead in the middle; Bluetooth for small messages |
| 2 | An edit on the Lead appears in the live app on the Stage | Under 3 seconds | Send whole files instead of changes; reload on tap |
| 3 | 20 set tasks on one phone and on three, timed and scored | Three phones finish more tasks or finish sooner | Keep the independent tester as the main story; drop the speed claim |
| 4 (bonus) | Build an installable Android app on the phone | One sample app installs | Stay with apps inside Toli's runtime |

Decide by the evening of 16 December which claims survive.

## Workstreams for 16 to 20 December (run in parallel)

| Stream | Owner | Deliverable |
|---|---|---|
| A. Mesh | Builder 1 | QR pairing, encrypted and signed messages, heartbeats |
| B. Scheduler | Builder 1 | Job log copied to all phones, role assignment, Lead takeover |
| C. Agent loop and models | Builder 2 | Plan, edit, run loop; local model and cloud model; router |
| D. Runtime | Builder 3 | Sandboxed app runtime, live reload, permission prompts |
| E. Prover | Builder 3 | Checks from the pinned request, app driving, measurements, evidence card |
| F. Benchmark and video | Builder 2 | 20 tasks, results for 1, 2 and 3 phones, a 3-minute video |

## Day by day

| Day | Goal |
|---|---|
| 16 Dec | Empty repository, day-one checks, pairing works |
| 17 Dec | One-phone loop end to end: request, build, run, check |
| 18 Dec | Three roles on three phones; Prover is independent |
| 19 Dec | Fix race, regression suite, Lead takeover |
| 20 Dec | Benchmark runs, video, README with measured numbers only |

## Finale (30 hours on the iQOO 16)

| Hours | Work |
|---|---|
| 0 to 3 | Install, pair, repeat the day-one checks on the iQOO 16 |
| 3 to 10 | Tune the local model and the router; heat baseline |
| 10 to 18 | Fourth phone joining live; split tests; voice input |
| 18 to 24 | Full benchmark on 1, 2, 3 and 5 phones; lock the numbers |
| 24 to 27 | Rehearse the demo five times, switching off a phone each time |
| 27 to 30 | Freeze, slides, backup recording |

## Repository layout (from 16 December)

```
toli/
  app/          screens for Lead, Stage, Prover, Helper
  mesh/         pairing, links, encryption, heartbeats
  scheduler/    job log, roles, takeover, heat and battery rules
  agent/        loop, tools, model router, plug-in slot
  runtime/      sandbox, live reload, device bridges
  prover/       check writer, app driver, measurements, evidence
  bench/        20 tasks, scripts, results
  docs/         these documents, ATTRIBUTION.md, BUILD_LOG.md
```

## Testing

- Unit tests for message signing, job log merging and takeover.
- A fake phone for mesh tests on one device.
- The 20-task benchmark as the regression suite for the whole product.
- A drill that switches off a random phone every few minutes.
