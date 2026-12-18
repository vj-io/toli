# The runs in the Round 2 film

Every scene of the film shows a real run on two phones: a OnePlus 10T (8 GB, Android 15) and a Samsung Galaxy A17 5G (6 GB, Android 16), on the same Wi-Fi, on USB power, 18 December 2026. Both screens were recorded at the same time. Times are seconds on the computer's clock, which the recorder lined up with each phone's clock. "Build it" is the tap. "Done" is when the recorder, which read each screen every second or two, first saw the proof, so it can be up to about 2 s late; times are rounded to whole seconds.

One scene is staged, and the film says so on screen: a test model writes a wrong first version on purpose, so that the check, the red result and the repair race can be shown. Everything else in that scene ran on the phones as usual.

| Scene | Build | Model | Request | What happened | Build it to Done |
|---|---|---|---|---|---|
| Pair | 9acbd65 | none | (pairing) | QR code, four digits on both phones, owner taps yes. In the two recordings the Galaxy shows "Linked" within a second of the yes | not a job |
| Write | 9acbd65 | cloud (gpt-6-luna through Codex) | "GST calculator. I enter a price and choose 5, 12, 18 or 28 percent, and it shows the tax and the total." | The OnePlus writes, the Galaxy shows and tests. First version passed 4 of 4 checks | 66 s |
| Takeover | 9acbd65 | cloud (gpt-6-luna through Codex) | "A to-do list where I can add, tick and delete tasks, with a count of how many are left." | The OnePlus app was stopped by force 7 s after Build it. The Galaxy took the lead about 5 s later, repaired one start-up error and finished with 4 of 4. The OnePlus came back to the same log | 105 s |
| Offline | 7e54957 | Gemma 4 E4B on the OnePlus, no cloud model on either phone (the E4B file was copied onto the phone by hand; see below) | "Tip calculator. I enter the bill and choose 10, 15 or 20 percent, and it shows the tip and the total." | First version passed 4 of 4 checks. The checks and the code were also read by hand afterwards. The phone itself showed "Took 5 min 33 s" | 334 s |
| Caught (staged) | 7e54957 | test model on the computer that leaves the tip out of its first version | "Split a restaurant bill between friends. I enter the bill and the number of people and see what each person pays. Let me add a tip in percent." | Check 2 failed (expected 241.5 per person, got 210). Both phones wrote a fix; the Galaxy's passed 4 of 4 and was kept, the OnePlus's only added a comment | 62 s |

An earlier offline take, not used in the film, had the Galaxy (E2B) as lead after a takeover. Its first check failure came from the test driver, not from the app: the check chose "10" from a list whose option read "10%". That was fixed in 7e54957. The job still reached Done with 5 of 5 after three repair rounds, 794 s after Build it.

On its own, an 8 GB phone such as the OnePlus 10T downloads the smaller model, E2B. It switches to E4B only when the E4B file is already on the phone and runs fast enough there; a phone with 9.5 GiB of memory or more takes E4B from the start. For the offline scene the E4B file had been copied onto the OnePlus beforehand.
