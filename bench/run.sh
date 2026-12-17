#!/bin/bash
# Runs tasks one by one on one phone and saves each job's log. See README.md in this folder.
set -u
out=$1 url=$2 model=$3; shift 3
here=$(cd "$(dirname "$0")" && pwd); adb="${ADB:-adb} -s $SERIAL"
mkdir -p "$out"
field() { python3 -c 'import json,sys; print(next(t[sys.argv[2]] for t in json.load(open(sys.argv[1])) if t["id"] == sys.argv[3]))' "$here/tasks.json" "$1" "$2"; }
for id in "$@"; do
  [ -s "$out/$id.jsonl" ] && { echo "$id: already there"; continue; }
  ask=$(field request "$id" | base64 | tr -d '\n')
  $adb logcat -c
  $adb shell am instrument -w -e class dev.toli.crew.JobTest -e toliUrl "$url" -e toliModel "$model" -e toliCrew alone -e toliAsk "$ask" \
    dev.toli.crew.test/androidx.test.runner.AndroidJUnitRunner > "$out/$id.txt" 2>&1 < /dev/null
  $adb logcat -d -v time -s ToliTest:V AndroidRuntime:E >> "$out/$id.txt"
  job=$(sed -n 's/.*ToliTest.*: job \([0-9a-f-]*\).*/\1/p' "$out/$id.txt" | tail -1)
  [ -n "$job" ] && $adb exec-out run-as dev.toli.crew cat "files/crew/jobs/$job.jsonl" > "$out/$id.jsonl"
  echo "$id: $(wc -l < "$out/$id.jsonl" 2>/dev/null || echo 0) log entries"
done
