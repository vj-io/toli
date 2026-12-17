# Move Toli to a new phone

Toli contains nothing made for one phone model. It measures each phone itself. This list takes a phone from its box to a tested member of the crew. It was used on two phones so far, a OnePlus 10T and a Galaxy A17 5G. The steps for iQOO and vivo phones come from public documentation and were not tried on one yet.

## Get it running

1. Check the phone: 64-bit, Android 10 or newer. For a model on the phone: 4 GB of memory for the small one, 10 GB for the large one.
2. Turn on USB debugging. Phones by iQOO and vivo may also ask for "Install via USB".
3. Install: `adb install -r app-release.apk`
4. Copy a model file instead of downloading it at the venue:
   `adb push gemma-4-E4B-it.litertlm /sdcard/Android/data/dev.toli.crew/files/models/`
   Toli checks its size and SHA-256 at the next start. Phones with less than 10 GB take `gemma-4-E2B-it.litertlm`.
5. Open Toli, go to its settings and follow the hints for this phone maker: no battery limit for Toli, and "autostart" allowed on iQOO and vivo phones. Without this the system may stop the link when the screen is off.
6. Add the phone to the crew with the code of the first phone. Let the strongest phone show the code: it then hosts Wi-Fi Direct.

## Measure it

The tests need the debug build and its test APK. They keep the app's data.

```
./gradlew :app:installDebug :app:installDebugAndroidTest
T=dev.toli.crew.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class dev.toli.crew.runtime.WebAppDriverTest $T     # touches, checks, closed box
adb shell am instrument -w -e class dev.toli.crew.model.LocalModelTest $T         # model on CPU and GPU
adb shell am instrument -w -e class dev.toli.crew.JobTest -e toliUrl local $T     # one whole job, no internet
```

| Look at | Good sign | If not |
|---|---|---|
| Model speed in the app's settings | The GPU writes faster than the CPU and gives the same text | Toli stays on the CPU by itself |
| Wi-Fi Direct channel and delay: `adb logcat -s ToliLink` prints the channel trial of the first link | 5 GHz kept, echo well below 100 ms | Let another phone host |
| Heat after a whole job | No "hot" mark on the proof card | Take off the case, unplug fast charging, pause between jobs |
| The link with the screen off | The other phone stays in the crew for 10 minutes | Repeat step 5 |

Write the results into `docs/bench/` with the phone, the Android version, the commit and the date.
