# Toli: product requirements (final version for Round 1)

## 1. Summary

Toli turns nearby Android phones into one developer workstation. A spoken request is planned, built, run and tested across the phones. An independent tester phone must prove the result on real hardware before Toli reports "done". Every phone that joins adds parallel capacity.

- **Track:** Productivity
- **Users:** students, hackathon teams and indie builders who own phones but no laptop
- **Promise:** apps, built and tested on phones, with proof

## 2. Problem

1. AI coding tools assume a laptop. Most Indian households have a phone and no computer.
2. Phone coding apps today run on one phone, rely on a cloud model and do not verify their work.
3. Real-device testing normally needs a laptop, cables and a device lab.

## 3. Goals

| # | Goal | How we will know |
|---|---|---|
| G1 | A spoken request becomes a working, tested app using only phones | 20-task benchmark pass rate |
| G2 | Nothing is reported "done" without independent proof | Every finished task has an evidence card |
| G3 | More phones do more work in parallel | Same benchmark on 1, 2, 3 and 5 phones |
| G4 | The crew survives a phone leaving | Lead phone switched off mid-task, work resumes |
| G5 | Works with any model | One local and one cloud model run the same task |

## 4. Non-goals (for the Cup)

- "Any task". Toli promises apps. Plug-ins are how it grows later.
- Compiling full native Android apps on the phone. This is tested on day one and treated as a bonus.
- Unlimited phones. Tested with 3, designed for about 8.
- Paying, sending messages or deleting data without a tap. Never automated.
- iOS.

## 5. Users

| Persona | Situation | What they want |
|---|---|---|
| Ananya, second-year student | Phone only, borrows a laptop twice a week | Build her project app without waiting for a laptop |
| Hackathon team of three | Three phones, 30 hours | A working, tested app, fast |
| Imran, indie builder | Mid-range phone, a cloud model key | Check his app on friends' phones before sharing it |

## 6. Roles

Roles are assigned by what each phone can do. One phone can hold several roles.

| Role | What the user sees | What the phone computes |
|---|---|---|
| Lead | Conversation, plan, code changes | Runs the model, owns the job log |
| Stage | The app, live | Builds and runs the app |
| Prover | Checks, logs, measurements | Writes checks from the original request, drives the app, measures speed, memory and heat |
| Helper (4th phone onward) | Its current job | Extra fix attempts, a share of the tests, another screen size, a slice of a larger offline model |

## 7. Core workflow

1. **Pair.** Phones join by scanning a QR code. Messages are encrypted and signed.
2. **Ask.** The user speaks or types a request on the Lead.
3. **Pin the request.** The original request is copied to the Prover before any code is written.
4. **Plan and build.** The Lead writes the app. The Stage shows it live.
5. **Prove.** The Prover writes acceptance checks from the pinned request and runs them on the Stage and on itself.
6. **Fix.** On a failure, available phones each try a different fix. The first to pass every check is kept.
7. **Record.** Each caught bug becomes a permanent test. The task ends with an evidence card: checks passed, screenshots, load time, memory, heat.

## 8. Features

**Must (prototype round, 16 to 20 December)**
- QR pairing with encrypted, signed messages
- Agent loop with file tools on the Lead
- Any model: one local model on the phone, one cloud model, switchable
- App runtime in a sandbox, with live reload on the Stage
- Independent Prover: checks written from the pinned request, run on a real device
- Evidence card for every finished task
- One-phone mode

**Should (finale)**
- Parallel fix race across phones
- Regression suite from caught bugs
- Lead takeover from a copied job log
- Heat and battery aware sharing of work
- Voice input in Hindi and English
- Fourth phone joining live

**Could**
- Camera, sensor and Bluetooth bridges for built apps
- Pooled memory for a larger offline model
- Plug-in tools and a standard endpoint for laptop tools
- Export as an installable Android app

**Will not (for the Cup)**
- Automated payments, messages or deletions
- Access to another app's data
- Background running with the screen off

## 9. Safety and permissions

- Generated code runs in a sandbox with no access to files, contacts or other apps.
- Each device capability (camera, microphone, sensors, storage) is a separate tool that asks permission.
- Risky actions need a tap from the owner.
- A helper phone shows what it is running, and its owner can leave at any time.
- Helper phones join only above a set battery level and step back when hot.
- Cloud model keys are stored in the Android Keystore on the Lead only.

## 10. Success measures (all are targets to test, not results)

| Measure | Target |
|---|---|
| Benchmark pass rate (20 set tasks), 3 phones against 1 | Higher on 3 phones |
| Time to a verified app, 3 phones against 1 | At least 30% shorter |
| Link uptime with the app open on each phone | 30 minutes without a drop |
| Edit to live app on the Stage | Under 3 seconds |
| Resume after the Lead is switched off | Under 10 seconds, no lost step |
| Tasks with a complete evidence card | 100% of finished tasks |

## 11. Roadmap after the Cup

1. Plug-in store for tools and models.
2. Classroom mode: a teacher's phone leads, students' phones test.
3. Installable Android app export.
4. Team memory: a shared project file the crew learns from.
