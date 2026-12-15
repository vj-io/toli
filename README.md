# Toli: a developer crew made of phones

**iQOO Builders Cup 2026 · Productivity track · Round 1 idea**

Toli (टोली, Hindi for "crew") turns the phones in a room into one developer workstation. You speak a request. One phone writes the code, one runs the app live, and one independently tests it on real hardware. Toli cannot say "done" without proof. Every phone that joins adds power.

[![Watch the Toli concept film](media/poster.jpg)](https://youtu.be/YTdntgObiXg)

**[Watch the 55-second concept film](https://youtu.be/YTdntgObiXg)** · **[Read the 8-slide deck (PDF)](media/toli-deck.pdf)** · [Film file](media/toli-concept-film.mp4)

> Toli is at the design stage. This repository holds the idea, the design documents, a deck and a concept film. Every screen in the film is a drawing with example data, not a running app. Product code is written during the Cup, from 16 December 2026.

## The problem

- Most Indian households own a phone but no computer (97% against 7%, Household Consumption Expenditure Survey 2023-24, as reported by Data for India; see `SOURCES.md`).
- AI coding tools assume a laptop. On Android, they are a remote control for a session running elsewhere, or a fragile Linux layer on one phone.
- Existing phone coding apps stop when the model says "done". Nothing checks the result on a real device.

## What Toli does

1. **Speak a request.** "Build an expense splitter for my hostel room."
2. **Lead phone** plans the work and writes the code with any model, on the phone or in the cloud.
3. **Stage phone** runs the app live and updates as the agent edits.
4. **Prover phone** writes its own checks from your original request and runs them on real hardware, measuring speed and heat.
5. **Proof before "done".** If a check fails, phones try different fixes at once and keep the one that passes. Every bug caught becomes a permanent test.

## Why more phones make it better

| Phones | What the crew can do |
|---|---|
| 1 | Everything, one step at a time |
| 2 | Build on one, test on the other |
| 3 | Lead, live app and independent tester in parallel |
| 4 or more | More fixes tried at once, tests split across phones, more screen sizes and Android versions covered, pooled memory for a larger offline model |

More phones mean more work done in parallel. They do not make a single step faster, and Toli does not claim that.

## What the phone does

- **On-device AI:** local models on the phone GPU, with a cloud model for hard steps.
- **Voice:** spoken requests in Hindi and English.
- **Camera and sensors:** tools that built apps can use, and that the Prover tests on real hardware.
- **Phone-to-phone links:** QR pairing, Wi-Fi Direct and Bluetooth, no server.
- **Heat and battery readings:** work moves away from hot or low phones.

## Documents

| File | What it covers |
|---|---|
| `SUBMISSION.md` | Paste-ready answers for the Round 1 form |
| `PRD.md` | Product requirements |
| `ARCHITECTURE.md` | How it works, with diagrams and message formats |
| `DEMO_AND_PITCH.md` | Live demo script, pitch and judge questions |
| `BUILD_PLAN.md` | Plan for 16 to 20 December and the 30-hour finale |
| `AUDIT_AND_RISKS.md` | Loopholes, fixes and risks |
| `CLAIMS.md` | What we may claim, and what is still a hypothesis |
| `SOURCES.md` | References |
| `CLAUDE.md` | Working brief for Claude Code |
