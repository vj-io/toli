# Built-in stylesheet: build time and code size

Date: 18 December 2026. Phones: Samsung Galaxy A17 5G (Lead, cloud model `codex` through the development endpoint) and OnePlus 10T (stage, model on the phone). In every run the crew sent the checks and the build to `codex`, the strongest model in the crew, so both arms use the same model. Each run is one request typed on the OnePlus and left to finish on its own. Script: `stylebench.py` (taps only Toli's own buttons, reads the job log from the phone afterwards).

- **Before:** debug build of d8cca9a. Its `app` and `core` code is the same as v0.1.0 (a72e7c8): the model writes all of `style.css`.
- **After:** debug build of e0d09a9. The page gets the built-in `toli.css` (base rules and theme variables) before `style.css`, and the build rules tell the model so (`APP_RULES`, Task 3).

"Build" is the `ms` the app recorded for the model call that wrote the first version. Characters are counted per file of that first version.

| Request | Arm | Job | Start (IST) | Build | index.html | style.css | app.js | Total | First test | End |
|---|---|---|---|---|---|---|---|---|---|---|
| Tip calculator | before | f1966ffa | 11:35 | 50.0 s | 2243 | 2937 | 2193 | 7373 | 4 of 4 | done |
| Tip calculator | after | 175701fe | 12:18 | 25.6 s | 1369 | 215 | 2617 | 4201 | 4 of 4 | done |
| Trip expense split | before | 4c555b90 | 11:37 | 58.6 s | 2071 | 3798 | 4175 | 10044 | 4 of 4 | done |
| Trip expense split | after | 50946c8e | 12:20 | 29.8 s | 1309 | 325 | 3708 | 5342 | 2 of 4 | stopped |
| Length converter | before | 53aca544 | 11:40 | 40.9 s | 1736 | 1771 | 2319 | 5826 | 4 of 4 | done |
| Length converter | after | ee4f59f9 | 12:23 | 21.2 s | 1160 | 99 | 1878 | 3137 | 4 of 4 | done |

Every run is listed. Per request, the build took 0.51, 0.51 and 0.52 times as long, `style.css` shrank by 91 to 94 percent, and the whole first version by 43 to 47 percent.

**The stopped run.** The checks for the expense split were wrong, not the app. Check c2 expected a balance of 70 after Asha paid 100 and Ben paid 40; the app showed "Asha 30 to get back, Ben 30 owes", which is right for an even split. Check c3 expected 90 for a single payer; the app showed "Mina 0 settled", also right. The crew's fixes could not satisfy wrong checks, so the job stopped. This is the case the checks screen (Task 11) is for.

**What this does not show.**
- One run per request and arm, six runs in all. A cloud model's speed changes with its load; the two arms ran 40 minutes apart.
- The two builds differ in more than the prompt (theme plumbing in the job log), but only the prompt sentence and `toli.css` reach the model or the tested page.
- The model on the phone was not measured in this pair: the Galaxy was in a call when that run was due, and the script waits for no call before it starts a job.
- Whether the apps look better is not measured here.
