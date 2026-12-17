# Toli: what we may claim

Use this file to keep the pitch honest. Update it with measured numbers from 16 December.

## We may say now

- Toli is a design for sharing one development job across several phones: write, run, prove.
- An independent tester phone writes checks from the original request and runs them on real hardware.
- It works on one phone and adds parallel capacity as phones join.
- Generated apps run in a sandbox.
- Hard coding steps may use a cloud model; building, running and testing happen on phones.

## We may not say until measured

| Claim | Needed first |
|---|---|
| "Three phones are faster than one" | 20-task benchmark on 1 and 3 phones |
| "More phones keep helping" | The same benchmark on 2 and 5 phones |
| "Works offline" | A full task completed with the local model only |
| "Recovers in under 10 seconds" | Lead switched off 10 times, times recorded |
| Any speed, accuracy or battery number | A recorded run on the named phone |

## We must not say

- "Does any task" or "builds anything".
- "Has access to your whole device".
- "The first coding tool on a phone". Others exist.
- Any number from another project presented as ours.

## Existing tools we name ourselves

| Tool | What it does | What Toli adds |
|---|---|---|
| Mobile Harness, AndCode | Coding agent on one Android phone through a Linux layer | No Linux layer, independent proof, several phones |
| AppMama, PocketForge, Acornix | Build an app on one phone from a prompt | Independent testing on real devices, parallel fixes |
| Google AI Studio | Builds Android apps from a prompt in the cloud | Works on phones only, tests on your own devices |
| Ustaad, Maynards | Several phones sharing one model | Phones sharing a job, with verification |

## Background figures (from public sources, see ../SOURCES.md; check each before pitching)

- 97% of Indian households own a mobile phone and 7% a laptop or computer (Household Consumption Expenditure Survey 2023-24, reported by Data for India).
- On three phones, the public Ustaad project measured about 2.5 times the output of one phone for separate jobs, slower output when one model was split across phones, and no accuracy gain from phones voting. These are that project's numbers on an older phone, not ours.

## Hypotheses to test

- Three phones finish more benchmark tasks, or finish sooner, than one.
- An independent Prover catches bugs that the coding model's own tests miss.
- The gain from extra phones flattens after a small number.
- A local model can handle small edits and check writing reliably.
