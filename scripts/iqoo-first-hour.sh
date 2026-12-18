#!/bin/bash
# The first hour on a new phone, written for the iQOO 16: facts, install, model file, model state.
# Usage: scripts/iqoo-first-hour.sh <device serial> [apk] [folder with the model files]
#   apk     default: app/build/outputs/apk/debug/app-debug.apk of this checkout
#   models  default: ../../models beside this checkout (gemma-4-E4B-it.litertlm, gemma-4-E2B-it.litertlm)
#   ADB=/path/to/adb and PKG=dev.toli.crew.rc may be set in the environment.
# It never uninstalls Toli, changes a setting or presses a key. It stops at the first failure and says why.
# Runbook: docs/IQOO.md.
set -u -o pipefail

SERIAL=${1:-}
[ -n "$SERIAL" ] || { echo "usage: $0 <device serial> [apk] [models folder]   (adb devices lists the serials)" >&2; exit 2; }
ROOT=$(cd "$(dirname "$0")/.." && pwd)
APK=${2:-$ROOT/app/build/outputs/apk/debug/app-debug.apk}
MODELS=${3:-$ROOT/../../models}
SDK_ADB=/Applications/Unity/Hub/Editor/6000.4.6f1/PlaybackEngines/AndroidPlayer/SDK/platform-tools/adb
ADB=${ADB:-$(command -v adb || echo "$SDK_ADB")}
PKG=${PKG:-dev.toli.crew}
WEBVIEW_MIN=152                 # Sandbox.minimum in app/src/main/kotlin/dev/toli/crew/runtime/Sandbox.kt
E4B_FROM_KB=9961472             # 9.5 GiB: pickLocalModel in core/src/main/kotlin/dev/toli/core/model/ModelChoice.kt
NO_MODEL_BELOW_KB=4194304       # 4 GiB: the same policy
E4B=gemma-4-E4B-it.litertlm; E4B_BYTES=3486040064   # sizes pinned in ModelChoice.kt
E2B=gemma-4-E2B-it.litertlm; E2B_BYTES=2481831936
DIR=/sdcard/Android/data/$PKG/files/models

say() { printf '%s\n' "$*"; }
stop() { printf 'STOP: %s\n' "$*" >&2; exit 1; }
on() { "$ADB" -s "$SERIAL" "$@"; }
ask() { on shell "$@" < /dev/null | tr -d '\r'; }  # stdin closed: adb shell must not eat the script's input

[ -x "$ADB" ] || stop "adb not found. Set ADB=/path/to/adb."

say "== Phone"
[ "$(on get-state 2>/dev/null)" = "device" ] || stop "phone $SERIAL is not connected, or USB debugging was not allowed on it. Run adb devices."
sdk=$(ask getprop ro.build.version.sdk)
say "model:   $(ask getprop ro.product.manufacturer) $(ask getprop ro.product.model) ($(ask getprop ro.product.brand))"
say "android: $(ask getprop ro.build.version.release), SDK $sdk, page size $(ask getconf PAGE_SIZE)"
case $sdk in ''|*[!0-9]*) stop "could not read the Android version." ;; esac
[ "$sdk" -ge 29 ] || stop "Toli needs Android 10 (SDK 29) or newer; this phone has SDK $sdk."

say "== Memory"
mem=$(ask cat /proc/meminfo | grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):')
say "$mem"
total=$(printf '%s\n' "$mem" | awk '/^MemTotal:/ {print $2}')
case $total in ''|*[!0-9]*) stop "could not read MemTotal from /proc/meminfo." ;; esac
if [ "$total" -lt "$NO_MODEL_BELOW_KB" ]; then name=; bytes=0; say "Toli runs no model on this phone (under 4 GiB). Use a cloud model."
elif [ "$total" -ge "$E4B_FROM_KB" ]; then name=$E4B; bytes=$E4B_BYTES; say "Toli picks the larger model: $name"
else name=$E2B; bytes=$E2B_BYTES; say "Toli picks the smaller model: $name"
fi

say "== WebView"
wv=$(ask dumpsys webviewupdate | grep -m1 'Current WebView package')
say "${wv:-no line about the current WebView package}"
wv_version=$(printf '%s\n' "$wv" | sed -n 's/.*, *\([0-9][0-9.]*\)).*/\1/p')
wv_major=${wv_version%%.*}
case $wv_major in ''|*[!0-9]*) stop "could not read the WebView version. Look in Settings > Apps > Android System WebView." ;; esac
[ "$wv_major" -ge "$WEBVIEW_MIN" ] || stop "Android System WebView $wv_version is older than $WEBVIEW_MIN, so Toli refuses every job. Update Android System WebView in the Play Store, then run this again."
say "WebView $wv_version: new enough (Toli needs $WEBVIEW_MIN or newer)."

say "== Install"
[ -f "$APK" ] || stop "no APK at $APK. Build it (./gradlew :app:assembleDebug) or pass its path as the second argument."
out=$(on install -r "$APK" 2>&1 < /dev/null); rc=$?
say "$out" | tail -2
if [ $rc -ne 0 ] || ! printf '%s\n' "$out" | grep -q '^Success'; then
    stop "the install failed. INSTALL_FAILED_UPDATE_INCOMPATIBLE means a Toli with another signature is installed: this script never uninstalls it (that would delete its models and jobs), so decide that yourself. vivo phones may also need 'Install via USB' allowed."
fi
# Toli creates its own folder in Android/data on its first start; one created by adb may not be writable by the app.
on shell am start -n "$PKG/dev.toli.crew.MainActivity" < /dev/null > /dev/null 2>&1 || stop "could not open Toli after the install."
say "Toli is open on the phone."

say "== Model file"
if [ -z "$name" ]; then
    say "skipped: no model on this phone."
else
    src=$MODELS/$name
    [ -f "$src" ] || stop "no $name in $MODELS. Pass the folder with the model files as the third argument."
    have=$(stat -f %z "$src" 2>/dev/null || stat -c %s "$src")
    [ "$have" = "$bytes" ] || stop "$src has $have bytes, but Toli expects $bytes. Copy the file again."
    free_kb=$(ask df -k /sdcard | awk 'NR==2 {print $4}')
    case $free_kb in ''|*[!0-9]*) say "could not read the free space; going on." ;;
        *) [ $((free_kb * 1024)) -gt $((bytes + 67108864)) ] || stop "the phone has $((free_kb / 1024)) MB free; the model needs $((bytes / 1048576 + 64)) MB." ;; esac
    there=$(ask stat -c %s "$DIR/$name" 2>/dev/null)
    if [ "$there" = "$bytes" ]; then
        say "$name is already in Toli's folder."
    elif on push "$src" "$DIR/$name" < /dev/null; then
        there=$(ask stat -c %s "$DIR/$name" 2>/dev/null)
        [ "$there" = "$bytes" ] || stop "the copy in $DIR has ${there:-no} bytes instead of $bytes. Run this again."
        say "Copied into Toli's folder. Toli checks it at its next start. Or now: in Toli open Choose a model (tap Build it, or Change beside the model) and tap Download the model; a right file is checked and used, nothing is downloaded."
    else
        say "The phone refused the copy into Android/data. Trying Download instead."
        on push "$src" "/sdcard/Download/$name" < /dev/null || stop "the phone refused the copy into /sdcard/Download too. Copy the file by USB cable in the file manager, then use Import model file in Toli."
        say "The file is in Download. In Toli: Choose a model > Import model file, pick $name. Toli copies it into its folder and checks it."
    fi
fi

say "== Toli's model folder"
if listing=$(ask ls -l "$DIR" 2>&1) && [ -n "$listing" ]; then
    say "$listing"
    if [ -n "$name" ]; then
        if printf '%s\n' "$listing" | grep -q "$name.ok"; then say "model state: $name checked and ready."
        elif printf '%s\n' "$listing" | grep -q " $name\$"; then say "model state: $name copied, not checked yet."
        else say "model state: no $name in Toli's folder yet."
        fi
    fi
else
    say "model state: unknown (adb cannot list $DIR: ${listing:-empty}). Choose a model in Toli shows it."
fi
say "== Done. Next: the steps in docs/IQOO.md from 'Background settings'."
