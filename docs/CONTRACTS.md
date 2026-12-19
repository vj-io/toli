# Contracts between modules

The types in `core/src/main/kotlin/dev/toli/core` are the contract. This page says who does what with them. Change a type only with the orchestrator's agreement.

## Modules and owners

| Area | Path | Job |
|---|---|---|
| Link engine | `core/.../link` | Sessions, TLS, framing, heartbeat, path change. Pure JVM, tested on loopback. |
| Link paths | `app/.../link` | Wi-Fi Direct, LAN discovery, QR payload, foreground service, permissions. Gives sockets to the engine. |
| Crew engine | `core/.../job`, `crew`, `agent` | Job log, roles, lead loop, checks, fix race, takeover. Pure JVM. |
| Runtime and prover | `app/.../runtime` | WebView sandbox, `AppDriver`, real touches, screenshots, measurements. |
| Models | `core/.../model`, `app/.../model` | Cloud client (OpenAI-compatible), model on the phone, key storage. |
| Screens | `app/.../ui` | Compose. Reads `CrewUiState`, calls `CrewActions`. |

## Rules that hold everywhere

1. The request is pinned first. The Prover writes checks from the pinned request before any code exists.
2. The Lead receives the list of test ids (`UiId`) but not the checks. After a failure it sees only the failed check, its expected value and the measured value.
3. "Done" needs a `Proof` with `pass == true` for that exact version hash. No other code path may append `JobEvent.Done`.
4. Everything that matters is in the job log. A phone that has the log can resume the job.
5. A cloud key stays on the phone where it was entered. Other phones borrow the model with `Think`.
6. Generated apps run with no network, no files and no contacts. Camera, microphone and sensors need a tap from the phone's owner.
7. Every number shown to a user or written in a document was measured by this app on a named phone.
8. One phone alone must finish a job. Extra phones add an independent tester and parallel fixes.
9. Model output is untrusted text. Parse it defensively and never pass it to a shell, a file path outside the bundle or an intent.

## Order of one job

`Pinned`, `ChecksReady`, `Planned`, `Built(round 0)`, `Proved`. When the proof fails: `RaceStarted(n)`, one `Built(round n, lane k)` per lane, `Proved` for each, `FixKept`. Up to three rounds, then `Stopped`. When a proof passes: `Done`.

Before the crew stops because every fix failed a check the same way, the Lead's own model judges each such check once in the job: one `CheckReviewed` per check. A check judged wrong is replaced (same id) or taken out, the old proofs and rounds no longer count, and the same version is proved again with no new build. When the corrected check needs elements the list lacked, the review adds them (at most 5) and a fix round builds them before the next proof. Otherwise `Stopped` follows as before.

Each check that caught a bug is marked `source = "regression"` and runs again for every later version of the same app.
