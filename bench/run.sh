#!/bin/bash
# Runs tasks one by one on one phone and saves each job's log. See README.md in this folder.
#
#   [TOLI_KEY=<key>] ADB=adb SERIAL=<phone> bench/run.sh --cap <US dollars> [--key-file <path>] [--price <in>/<out>] [--cheap <model>] [--again] \
#       <results folder> <address>/v1 <model> <task>...
#
# The phone talks to meter.py on this computer over adb reverse. meter.py adds the key, writes what each call cost to
# <results folder>/spend.json and refuses calls once the cap is reached. The run does not start when that file already
# holds the cap, nor when the folder already holds anything, unless --again is given. The key comes only from TOLI_KEY or the
# file named by --key-file; it is never printed or written. --price is US dollars per million tokens in and out, for a
# service that reports no cost (without it such calls count at 5 and 25, on purpose too high). --cheap sets a cheaper
# model on the same address for checks and first versions.
set -u
here=$(cd "$(dirname "$0")" && pwd)
refuse() { echo "refused: $*" >&2; exit 3; }
cap= keyfile= price= cheap= again=
while [ $# -gt 0 ]; do
  case $1 in
    --again) again=1; shift ;;
    --cap|--key-file|--price|--cheap)
      [ $# -ge 2 ] || refuse "$1 needs a value"
      case $1 in --cap) cap=$2 ;; --key-file) keyfile=$2 ;; --price) price=$2 ;; --cheap) cheap=$2 ;; esac
      shift 2 ;;
    --*) refuse "unknown option $1" ;;
    *) break ;;
  esac
done
[ $# -ge 4 ] || refuse "give a results folder, an address, a model and at least one task"
[ -n "$cap" ] || refuse "give the spend cap in US dollars with --cap, like --cap 5"
out=$1 url=$2 model=$3; shift 3
spend=$out/spend.json
python3 "$here/meter.py" check --spend "$spend" --cap "$cap" --upstream "$url" ${keyfile:+--key-file "$keyfile"} ${again:+--again} || exit 3

mkdir -p "$out"
python3 "$here/meter.py" serve --spend "$spend" --cap "$cap" --upstream "$url" ${keyfile:+--key-file "$keyfile"} ${price:+--price "$price"} > "$out/meter.log" 2>&1 &
meter=$!
trap 'kill $meter 2>/dev/null' EXIT
port=
for i in $(seq 50); do port=$(sed -n 's/^port //p' "$out/meter.log" | tail -1); [ -n "$port" ] && break; sleep 0.1; done
[ -n "$port" ] || refuse "meter.py did not start; see $out/meter.log"

adb="${ADB:-adb} -s $SERIAL"
$adb reverse tcp:$port tcp:$port
field() { python3 -c 'import json,sys; print(next(t[sys.argv[2]] for t in json.load(open(sys.argv[1])) if t["id"] == sys.argv[3]))' "$here/tasks.json" "$1" "$2"; }
for id in "$@"; do
  [ -s "$out/$id.jsonl" ] && { echo "$id: already there"; continue; }
  before=$(python3 "$here/meter.py" spent --spend "$spend")
  python3 -c 'import sys; sys.exit(0 if float(sys.argv[1]) >= float(sys.argv[2]) else 1)' "$before" "$cap" && { echo "the cap of \$$cap is reached (\$$before spent); $id and the rest are not started"; break; }
  ask=$(field request "$id" | base64 | tr -d '\n')
  $adb logcat -c
  $adb shell am instrument -w -e class dev.toli.crew.JobTest -e toliUrl "http://127.0.0.1:$port/v1" -e toliModel "$model" ${cheap:+-e toliCheap "$cheap"} -e toliCrew alone -e toliAsk "$ask" \
    dev.toli.crew.test/androidx.test.runner.AndroidJUnitRunner > "$out/$id.txt" 2>&1 < /dev/null
  $adb logcat -d -v time -s ToliTest:V AndroidRuntime:E >> "$out/$id.txt"
  job=$(sed -n 's/.*ToliTest.*: job \([0-9a-f-]*\).*/\1/p' "$out/$id.txt" | tail -1)
  [ -n "$job" ] && $adb exec-out run-as dev.toli.crew cat "files/crew/jobs/$job.jsonl" > "$out/$id.jsonl"
  after=$(python3 "$here/meter.py" spent --spend "$spend")
  echo "$id $before $after" >> "$out/spent-by-task.txt"
  echo "$id: $(wc -l < "$out/$id.jsonl" 2>/dev/null || echo 0) log entries, spent \$$before to \$$after"
done
$adb reverse --remove tcp:$port
