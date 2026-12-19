#!/bin/bash
# One phone against a crew of two: arms A to E of the roles plan (briefs/features/roles-plan.md in the project folder; README.md here, "One phone against a crew").
#
#   ADB=adb OP=<OnePlus serial> SS=<Galaxy serial> bench/run2.sh state <folder>                 phones, build and heat, once before a series
#   ADB=adb OP=... SS=... bench/run2.sh heat                                                   one line: battery tenths of C, thermal status, call state
#   ADB=adb OP=... SS=... bench/run2.sh job <folder> <arm A-E> <task> <tag> [<address>/v1]     one job, logs into <folder>/<tag>.*
#   [LOCK="<locker> <name>"] bench/run2.sh series <folder> <order file> [<address>/v1]        every line "<arm> <task> <tag>" of the order file
#
# Arms. Cloud = the model service on this computer through adb reverse (default http://127.0.0.1:8791/v1, model codex).
#   A  OnePlus alone, cloud.                     B  OnePlus leads on cloud, Galaxy joins with its own E2B (it writes the checks).
#   C  OnePlus leads, Galaxy joins, both cloud.  D  OnePlus alone, E2B.            E  OnePlus leads, Galaxy joins, E2B on both.
# The series waits before each job until every phone of the arm has battery <= COOL (tenths of C, default 300) and thermal status 0,
# at most COOL_MIN minutes (default 12), and until the Galaxy's call state is 0. It reads the phones in short calls through $LOCK
# (the phone locker, called as `$LOCK both <command>`), so another user can take the phones between reads.
# The job then runs inside one $LOCK call and reads the heat again first: a phone that warmed up in between is written down, not hidden.
# Nothing here unplugs a phone, changes a setting, clears app data or uninstalls anything.
set -u
here=$(cd "$(dirname "$0")" && pwd)
url_default=http://127.0.0.1:8791/v1
I="am instrument -w -e class dev.toli.crew.JobTest"; T=dev.toli.crew.test/androidx.test.runner.AndroidJUnitRunner
now() { date '+%F %T'; }
sleep_s() { perl -e "select(undef,undef,undef,$1)"; }

# "<tenths of C> <thermal status>" of one phone.
heat_of() {
  local a="$ADB -s $1" b th
  b=$($a shell dumpsys battery | sed -n 's/^ *temperature: *\([0-9]*\).*/\1/p' | head -1)
  th=$($a shell dumpsys thermalservice | sed -n 's/^Thermal Status: *\([0-9]*\).*/\1/p' | head -1)
  echo "${b:-?} ${th:-?}"
}
# The stored model speeds: a self-test that ran during a job would change them.
speed() { $ADB -s "$1" shell run-as dev.toli.crew ls -l files/speed 2>&1 | tr -d '\r' | tr '\n' ' '; }
call_state() { $ADB -s "$SS" shell dumpsys telephony.registry 2>/dev/null | sed -n 's/^ *mCallState=\([0-9]*\).*/\1/p' | head -1; }
heat() { echo "op $(heat_of "$OP") ss $(heat_of "$SS") call $(call_state)"; }

phones_of() { echo both; }   # alone arms too: the Galaxy's call state and heat are read before every job

state() {
  local out=$1; mkdir -p "$out"
  { echo "recorded $(now)"
    for s in "$OP" "$SS"; do
      local a="$ADB -s $s"
      echo "== $s $($a shell getprop ro.product.model | tr -d '\r') Android $($a shell getprop ro.build.version.release | tr -d '\r')"
      $a shell dumpsys package dev.toli.crew | grep -E -m2 'versionName|lastUpdateTime'
      for p in dev.toli.crew dev.toli.crew.test; do
        for f in $($a shell pm path $p | sed 's/^package://' | tr -d '\r'); do echo "sha256 $p $($a shell sha256sum "$f" | tr -d '\r')"; done
      done
      echo "heat $(heat_of "$s")"
      $a shell ls -l /sdcard/Android/data/dev.toli.crew/files/models 2>&1 | tr -d '\r'
      $a reverse --list
    done
    echo "call $(call_state)"; } > "$out/phone-state.txt" 2>&1
  cat "$out/phone-state.txt"
}

job() {
  local out=$1 arm=$2 task=$3 tag=$4 url=${5:-$url_default} h="$ADB -s $OP" j="$ADB -s $SS" ask hurl jurl crew inv pid id
  mkdir -p "$out"
  [ "$(call_state)" = 0 ] || { echo "the Galaxy is in a call; not started"; return 4; }
  ask=$(python3 -c 'import json,sys; print(next(t["request"] for t in json.load(open(sys.argv[1])) if t["id"] == sys.argv[2]))' "$here/tasks.json" "$task" | base64 | tr -d '\n')
  [ -n "$ask" ] || { echo "no task $task"; return 2; }
  case $arm in
    A) hurl=$url crew=alone jurl= ;;
    B) hurl=$url crew=host jurl=local ;;
    C) hurl=$url crew=host jurl=$url ;;
    D) hurl=local crew=alone jurl= ;;
    E) hurl=local crew=host jurl=local ;;
    *) echo "arm A to E"; return 2 ;;
  esac
  local log=$out/$tag.txt
  { echo "ARM $arm task $task tag $tag host $hurl join ${jurl:-none} crew $crew"
    echo "before op $(heat_of "$OP") ss $(heat_of "$SS") $(now)"
    echo "speed files before: op $(speed "$OP") ss $(speed "$SS")"; } > "$log"
  $h reverse tcp:8791 tcp:8791 > /dev/null; $j reverse tcp:8791 tcp:8791 > /dev/null
  $h logcat -c; [ -n "$jurl" ] && $j logcat -c
  # E2B is named on both phones, so a phone never falls back to another model it happens to have.
  $h shell "$I -e toliUrl $hurl -e toliModel $([ "$hurl" = local ] && echo E2B || echo codex) -e toliCrew $crew -e toliArm $arm -e toliAsk $ask $T" > "$out/$tag.host.out" 2>&1 < /dev/null & pid=$!
  if [ -n "$jurl" ]; then
    inv=
    for _ in $(seq 120); do
      inv=$($h logcat -d -v raw -s ToliTest:V | sed -n 's/^invite //p' | tail -1 | tr -d '\r'); [ -n "$inv" ] && break
      kill -0 $pid 2>/dev/null || break; sleep_s 1
    done
    if [ -n "$inv" ]; then
      $j shell "$I -e toliUrl $jurl -e toliModel $([ "$jurl" = local ] && echo E2B || echo codex) -e toliCrew join -e toliArm $arm -e toliInvite '$inv' $T" > "$out/$tag.join.out" 2>&1 < /dev/null
    else echo "no invitation" > "$out/$tag.join.out"; fi
  fi
  wait $pid
  { echo "after op $(heat_of "$OP") ss $(heat_of "$SS") $(now)"
    echo "speed files after: op $(speed "$OP") ss $(speed "$SS")"
    echo "speedtest process after: [$($h shell ps -A | grep -c "dev.toli.crew:speedtest") $($j shell ps -A | grep -c "dev.toli.crew:speedtest")]"
    echo "=== host (OnePlus)"; cat "$out/$tag.host.out"; $h logcat -d -v time -s ToliTest:V AndroidRuntime:E
    if [ -n "$jurl" ]; then echo "=== join (Galaxy)"; cat "$out/$tag.join.out"; $j logcat -d -v time -s ToliTest:V AndroidRuntime:E; fi; } >> "$log"
  rm -f "$out/$tag.host.out" "$out/$tag.join.out"
  id=$(sed -n 's/.*ToliTest.*: job \([0-9a-f-]*\).*/\1/p' "$log" | head -1)
  if [ -n "$id" ]; then
    $h exec-out run-as dev.toli.crew cat "files/crew/jobs/$id.jsonl" > "$out/$tag.jsonl"
    [ -n "$jurl" ] && $j exec-out run-as dev.toli.crew cat "files/crew/jobs/$id.jsonl" > "$out/$tag.galaxy.jsonl"
  fi
  echo "$tag $arm $task: job ${id:-none}, $(wc -l < "$out/$tag.jsonl" 2>/dev/null || echo 0) log entries"
}

series() {
  local out=$1 order=$2 url=${3:-$url_default} lock=${LOCK:-} cool=${COOL:-300} cap=${COOL_MIN:-12}
  run() { local which=$1; shift; if [ -n "$lock" ]; then $lock "$which" "$@"; else "$@"; fi; }
  mkdir -p "$out"
  # The order is read on fd 3: adb reads stdin, and would eat the rest of the order file.
  while read -r -u 3 arm task tag; do
    case $arm in ''|'#'*) continue ;; esac
    while :; do
      [ -s "$out/$tag.jsonl" ] && { echo "$tag: already there"; break; }
      local start=$(date +%s) line ok code
      echo "WAIT start $(now) $tag" >> "$out/series.log"
      while :; do
        line=$(run "$(phones_of "$arm")" "$here/run2.sh" heat < /dev/null)
        echo "  $(now) $line" >> "$out/series.log"
        set -- $line   # op <b> <t> ss <b> <t> call <c>
        ok=1; { [ "${3:-}" = 0 ] && [ "${2:-999}" -le "$cool" ]; } 2>/dev/null || ok=0
        case $arm in A|D) ;; *) { [ "${6:-}" = 0 ] && [ "${5:-999}" -le "$cool" ]; } 2>/dev/null || ok=0 ;; esac
        [ "${8:-}" = 0 ] || { ok=0; start=$(date +%s); }   # a call on the Galaxy, or no reading: wait, and the cooling cap starts again
        [ $ok = 1 ] && { echo "WAIT end $(now) cooling cap: no" >> "$out/series.log"; break; }
        [ $(( $(date +%s) - start )) -ge $(( cap * 60 )) ] && [ "${8:-}" = 0 ] && { echo "WAIT end $(now) cooling cap: yes" >> "$out/series.log"; break; }
        sleep_s "${POLL:-30}"
      done
      run "$(phones_of "$arm")" "$here/run2.sh" job "$out" "$arm" "$task" "$tag" "$url" < /dev/null >> "$out/series.log" 2>&1; code=$?
      tail -1 "$out/series.log"
      case $code in
        4|75) echo "$tag: not started (exit $code: a call on the Galaxy, or the phones stayed locked); waiting and trying again" | tee -a "$out/series.log"; sleep_s "${POLL:-30}"; continue ;;
      esac
      # A job without a check list and an app version is not counted (README rule 3): stop, so a person decides before anything is mixed.
      python3 -c 'import json,sys; t={json.loads(l)["event"]["t"] for l in open(sys.argv[1]) if l.startswith("{")}; sys.exit(not {"checks","built"} <= t)' "$out/$tag.jsonl" 2>/dev/null \
        || { echo "STOP after $tag: no counted job log (exit $code)" | tee -a "$out/series.log"; return 5; }
      break
    done
  done 3< "$order"
}

cmd=${1:-}; shift || true
case $cmd in
  state|heat|job|series) "$cmd" "$@" ;;
  *) sed -n '2,8p' "$0"; exit 2 ;;
esac
