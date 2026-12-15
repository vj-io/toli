# Toli: architecture

Everything here is a proposed design. Nothing has been measured yet.

## 1. Layers

| Layer | Job | Proposed parts |
|---|---|---|
| Mesh | Find phones, pair them, carry messages | QR pairing, Google Nearby Connections or Wi-Fi Direct, Bluetooth as backup, encryption plus signatures on every message |
| Scheduler | Decide which phone does what | Capability report per phone (memory, heat, battery, charging), job log copied to every phone, lease so another phone can take over the Lead |
| Model | Run any model | Local models through llama.cpp packaged inside the app; cloud models through a standard chat endpoint; a router that picks per step |
| Agent loop | Plan, edit, run, read results, repeat | File tools, run tool, ask-user tool, plug-in slot |
| Runtime | Run the generated app safely | Sandboxed web view per app, live reload, permissioned bridges for camera, microphone, sensors and storage |
| Prover | Prove the work | Checks written from the pinned request in a separate model context, app driven through runtime hooks, console errors, screenshots, load time, memory and heat recorded |

Why the app runtime is a sandboxed web view: Android blocks apps from running programs they download. Code that is interpreted inside the app avoids that rule and keeps generated code away from the user's data.

## 2. System diagram

```mermaid
flowchart LR
  U[User: spoken or typed request] --> L
  subgraph Crew[Toli crew: encrypted phone-to-phone links, no server]
    L[Lead phone: agent loop, model router, job log]
    S[Stage phone: sandboxed runtime, live app]
    P[Prover phone: independent checks, measurements]
    H[Helper phones: extra fixes, split tests, more screen sizes]
  end
  L -- pinned request --> P
  L -- code changes --> S
  P -- drives and measures --> S
  P -- pass or fail with evidence --> L
  L -- fix attempts --> H
  H -- results --> L
  L -. optional .-> C[(Cloud model)]
  L --> E[Evidence card: checks, screenshots, speed, heat]
```

## 3. One task, step by step

```mermaid
sequenceDiagram
  participant U as User
  participant L as Lead
  participant S as Stage
  participant P as Prover
  participant H as Helper
  U->>L: "Build an expense splitter"
  L->>P: Pin original request
  L->>S: Deploy version 1
  P->>P: Write checks from pinned request
  P->>S: Run checks, measure
  P-->>L: Check 3 failed (totals do not match)
  par Fix race
    L->>S: Try fix A
  and
    L->>H: Try fix B
  end
  P-->>L: Fix B passes all checks
  L->>S: Deploy fix B
  L->>P: Add failed case to regression suite
  L-->>U: Done, with evidence card
  Note over L,P: If Lead stops, the phone with the newest job log takes over
```

## 4. Message format (example)

Every message is encrypted in transit and carries a signature and a sequence number.

```json
{
  "v": 1,
  "job": "t-0042",
  "seq": 187,
  "from": "lead-A",
  "to": "prover-C",
  "type": "check.run",
  "payload": {
    "app_version": "sha256:9ac2",
    "checks": ["add-expense", "split-evenly", "totals-match"],
    "measure": ["load_ms", "memory_mb", "thermal_status"]
  },
  "sig": "ed25519:..."
}
```

```json
{
  "job": "t-0042",
  "type": "check.result",
  "from": "prover-C",
  "payload": {
    "passed": 2,
    "failed": [{"check": "totals-match", "expected": 750, "got": 700, "screenshot": "ev/42-3.png"}],
    "load_ms": 410,
    "memory_mb": 96,
    "thermal_status": 1
  }
}
```

```json
{"type": "heartbeat", "node": "helper-D", "roles": ["tester"], "battery": 71, "charging": true, "thermal_status": 1, "free_memory_mb": 5120}
```

## 5. Data kept on each phone

| Record | Fields |
|---|---|
| Job | id, original request, state, lead, started |
| Step | job, number, kind (plan, edit, deploy, check, fix), input, result, phone, model, time taken |
| Check | job, name, source (pinned request or regression), expected, measured, pass |
| Evidence | job, screenshots, logs, load time, memory, heat |
| Node | id, public key, roles, last seen |

## 6. Security

- Pairing by QR exchanges public keys. A short code is compared on both screens.
- Every message is encrypted and signed. Old messages are rejected by sequence number.
- Generated apps run in a sandbox. Bridges to camera, microphone, sensors and storage each need permission.
- Cloud keys live in the Android Keystore on the Lead and are never sent to other phones.
- A helper's owner sees what is running and can leave. Leaving removes that phone's keys from the crew.

## 7. Sharing work

- Each phone reports memory, heat, battery and charging every few seconds.
- Strong phones run models and builds. Weak phones test.
- A hot phone finishes its step, then takes lighter work.
- If the Lead's lease expires, the phone with the newest job log becomes Lead and resumes from the last recorded step.

## 8. What runs where

| Step | On phones | Cloud (optional) |
|---|---|---|
| Voice input | Yes | No |
| Planning and code writing | Local model for small edits | Cloud model for hard steps |
| Running the app | Yes | No |
| Writing and running checks | Yes | No |
| Measurements and evidence | Yes | No |
