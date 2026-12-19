# The first hour on a new iQOO 16

The iQOO 16 (Android 17, OriginOS 7) arrives fresh at the final. This list takes it from its box to one job on the phone and a crew of two. Each step says whether it was **checked on our phones** (the OnePlus 10T, Android 15, and the Galaxy A17 5G, Android 16, with the evidence named) or is **UNCHECKED**. Nothing here was tried on an iQOO or on Android 17 yet. `docs/NEW_PHONE.md` is the general list for any phone; this one adds what is special to the iQOO.

Set up the Mac once:

```
export JAVA_HOME=/Applications/Unity/Hub/Editor/6000.4.6f1/PlaybackEngines/AndroidPlayer/OpenJDK
export ADB=/Applications/Unity/Hub/Editor/6000.4.6f1/PlaybackEngines/AndroidPlayer/SDK/platform-tools/adb
```

## Minute 0 to 15: facts, install, model file

1. **USB debugging.** Settings > About phone: tap the version number until developer options open; turn on USB debugging. vivo phones may also ask for "Install via USB". Accept the prompt on the phone. UNCHECKED on the iQOO (menu names from public documentation).
2. **Choose the build before the models go on.** The release APK (`toli-0.3.1.apk`, signed CN=Toli) and a debug build have different signatures. One replaces the other only after `adb uninstall dev.toli.crew`, and that deletes the models, the jobs and the GPU result. The tests in step 9 need the debug build. The `-Prc` release build is `dev.toli.crew.rc`, sits beside the debug build and has its own model folder (run the script with `PKG=dev.toli.crew.rc`). Read from `app/build.gradle.kts` and the audit; UNCHECKED on the iQOO.
3. **Run the script.** `adb devices` shows the serial. Then:

   ```
   scripts/iqoo-first-hour.sh <serial> [apk] [folder with the model files]
   ```

   It prints the phone, Android version, memory and WebView version, stops if the WebView is older than 152, installs the APK, opens Toli once (so Toli creates its own folder), copies the model file Toli will pick (E4B from 9.5 GiB of memory, else E2B), and prints the model folder. If the phone refuses the copy into `Android/data`, it copies the file to `Download` instead and says so. It stops at the first failure with the reason. It never uninstalls Toli, changes a setting or presses a key. UNCHECKED on a phone: it was run only against a stand-in for adb on the Mac (five cases: all good, old WebView, refused copy, other signature, smaller phone). By hand, the same steps are in `docs/NEW_PHONE.md` steps 3 and 4 (install: checked on our phones; `adb push` of the model into `Android/data`: checked on the OnePlus, `docs/bench/film-runs.md` "Offline").
4. **If the copy was refused: Import model file.** In Toli, type any request and tap Build it: Choose a model opens (later, tap Change beside the model on Home). Under On this phone tap Import model file and pick the file in Download (or on a USB stick). Toli copies it into its own folder, checks its size and SHA-256, and only then uses it. A wrong file is deleted and nothing else changes: no download starts. UNCHECKED (new in this build; the copy and check are tested on the computer only).
5. **Check the model.** The script's last lines say "checked and ready" when Toli wrote `<model>.ok` beside the file. If it says "copied, not checked yet", close Toli and open it again, or open Choose a model and tap Download the model: a file of the right size is checked and used, and nothing is downloaded. The check at start: checked on our phones (the OnePlus "Offline" run used a copied file, `docs/bench/film-runs.md`). The Download button on a copied file: read from `ModelDownload.kt`, UNCHECKED.

## Minute 15 to 25: WebView, notifications, background settings

6. **WebView.** Toli refuses to run any app when Android System WebView is older than 152 or lacks a part it needs. Home then shows a line with the version found, the minimum, and "update Android System WebView in the Play Store". Update it on mobile data before the final if the script stopped there; the line goes away when you come back to Toli. The line itself: UNCHECKED on a phone (tested with `Sandbox.minimum` raised; our phones have a newer WebView). By adb: `$ADB shell dumpsys webviewupdate | grep 'Current WebView'`.
7. **Notifications.** At the first job Toli asks once whether it may show notifications (the "working" notice that keeps a job alive). Allow it. A phone that says no is not asked again; allow it later in Settings > Apps > Toli > Notifications. UNCHECKED (new in this build).
8. **Background settings (OriginOS).** vivo phones close apps in the background more than most, and dontkillmyapp.com/vivo knows no fix on the app's side. Home shows "Before a long job" with the settings to open; each line goes away once tapped. On a phone that reports vivo or iQOO as its maker, "Let Toli use power in the background" opens Android's battery screen and names the switches below; every line falls back to Android's list of apps without battery limits. Whether the iQOO 16 reports vivo or iQOO in Build.MANUFACTURER and Build.BRAND: UNCHECKED (Toli accepts either). Switch on, by hand:
   - Settings > Battery > High background power consumption: allow Toli.
   - Settings > More settings > Applications > Autostart: allow Toli (the path differs between versions).
   - Settings > Apps > Toli > Battery: unrestricted, or battery optimisation "Not optimized".
   - In Recents, lock Toli (the menu says "Lock" or "Lockdown").
   - Developer options: Stay awake while charging.

   Source: dontkillmyapp.com/vivo, read on 18 Dec 2026; it names no iQOO or OriginOS version. UNCHECKED on the iQOO.

## Minute 25 to 40: GPU self-test and the first jobs

9. **GPU self-test.** It starts by itself 30 s after the model is ready, in its own process `:speedtest`, once per model and app version. Start no job until it ends: a job asked for meanwhile waits behind it. `$ADB shell ps -A | grep dev.toli.crew` shows `dev.toli.crew:speedtest` while it runs. A crash there does not touch the app. Checked on our phones (`docs/bench/model.md` section 3); UNCHECKED on the Adreno of the iQOO.
10. **One cloud job.** Choose a model > Cloud model > Enter a key: address (https), model name, key. Then Home > Build it with "GST calculator. I enter a price and choose 5, 12, 18 or 28 percent, and it shows the tax and the total." Expect Done with all checks passed in about a minute. Checked on our phones (`docs/bench/film-runs.md` "Write", 66 s).
11. **One job on the phone.** Choose a model > Use the model on this phone, then Build it with "Tip calculator. I enter the bill and choose 10, 15 or 20 percent, and it shows the tip and the total." Keep Toli in front and the screen on: the test step waits for the screen. Expect a few minutes. Checked on our phones (OnePlus E4B, 334 s, `docs/bench/film-runs.md` "Offline"); UNCHECKED on the iQOO.
12. **If Android closed Toli.** On the next start a line at the bottom of Home says why when Android closed Toli during a job (low memory, the memory limit of Android 17, or a crash), and that the job is kept and goes on by itself. By adb: `$ADB shell dumpsys activity exit-info dev.toli.crew | head -40` and `$ADB shell am memory-limiter status`. UNCHECKED (new in this build; whether OriginOS 7 turns the memory limit on is not known).

## Minute 40 to 60: two phones

13. **Pair.** On the iQOO: Add a phone. On the second phone: Add a phone, then Scan a code, compare the four digits, tap yes on the iQOO. Let the stronger phone show the code: it hosts Wi-Fi Direct. Checked on our phones (`docs/bench/film-runs.md` "Pair", `docs/bench/link.md` section 3); UNCHECKED with an iQOO.
14. **One crew job.** Build it on the iQOO. Expect the iQOO to write and the other phone to show and test. Checked on our phones (OnePlus and Galaxy, `docs/bench/film-runs.md` "Write" and "Takeover").

## Measure and write down

Debug build and test APK only (`./gradlew :app:installDebug :app:installDebugAndroidTest`), as in `docs/NEW_PHONE.md`. Write the numbers into `docs/bench/` with the phone, Android version, commit and date:

- `$ADB shell grep -E 'MemTotal|MemAvailable|SwapFree' /proc/meminfo` (which memory class the phone is in).
- During a job: `$ADB shell dumpsys meminfo dev.toli.crew | head -40`, `$ADB shell dumpsys thermalservice | head -30`, `$ADB shell dumpsys battery`.
- After a long job: `$ADB shell dumpsys activity exit-info dev.toli.crew | head -40`.
