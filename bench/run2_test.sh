#!/bin/bash
# Tests run2.sh and score2.py with a stand-in adb: no phone. Run: bench/run2_test.sh
set -u
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d "${TMPDIR:-/tmp}/toli-run2.XXXXXX"); trap '[ -n "${KEEP:-}" ] || rm -rf "$tmp"' EXIT; echo "$tmp"
fails=0
ok() { if "$@"; then echo "ok   $name"; else fails=$((fails + 1)); echo "FAIL $name"; fi; }
has() { grep -qE -- "$2" "$1"; }
not() { ! "$@"; }

# One job log per arm, as a phone would write it. op = the OnePlus, ss = the Galaxy.
python3 - "$tmp" <<'EOF'
import json, sys
def log(checks_by, checks_model, built_by, built_model, prover, done=True, secs=90):
    e = [("op", {"t": "pinned", "request": "x", "hash": "h", "lang": "en"}),
         ("op", {"t": "checks", "by": checks_by, "ui": [], "checks": [{"id": "c1"}], "model": checks_model, "ms": 1}),
         ("op", {"t": "built", "version": "v1", "by": built_by, "note": "", "model": built_model, "ms": 1, "round": 0, "lane": 0, "bundle": {}}),
         ("op", {"t": "proved", "proof": {"version": "v1", "by": prover, "device": prover, "results": [{"pass": done}], "metrics": {"loadMs": 1}}})]
    e.append(("op", {"t": "done", "version": "v1"} if done else {"t": "stopped", "why": "no"}))
    return "\n".join(json.dumps({"job": "j", "seq": i, "term": 0, "at": i * secs * 1000 // (len(e) - 1), "node": n, "event": ev}) for i, (n, ev) in enumerate(e))
local = "gemma-4-E2B on this phone"
logs = {"A": log("op", "codex", "op", "codex", "op", secs=80), "B": log("ss", local, "op", "codex", "ss", secs=120),
        "C": log("op", "codex", "op", "codex", "ss", secs=100), "D": log("op", local, "op", local, "op", done=False),
        "E": log("op", local, "op", local, "ss")}
for k, v in logs.items(): open(f"{sys.argv[1]}/{k}.jsonl", "w").write(v + "\n")
EOF

# The stand-in adb. It writes every call to adb.log; heat comes from $tmp/heat-<serial> ("<tenths> <status>"), call state from $tmp/call.
cat > "$tmp/adb" <<EOF
#!/bin/bash
cat > /dev/null # real adb reads stdin too
s=\$2; shift 2; echo "\$s \$*" >> "$tmp/adb.log"
case "\$*" in
  *"dumpsys battery"*) echo "  temperature: \$(cut -d' ' -f1 "$tmp/heat-\$s" 2>/dev/null || echo 250)" ;;
  *"dumpsys thermalservice"*) echo "Thermal Status: \$(cut -d' ' -f2 "$tmp/heat-\$s" 2>/dev/null || echo 0)"; [ -f "$tmp/heat-\$s.next" ] && mv "$tmp/heat-\$s.next" "$tmp/heat-\$s" ;;
  *telephony.registry*) echo "    mCallState=\$(cat "$tmp/call" 2>/dev/null || echo 0)" ;;
  *"am instrument"*) a=\$(echo "\$*" | sed -n 's/.*toliArm \([A-E]\).*/\1/p'); echo \$a > "$tmp/arm"
    case "\$*" in *"toliUrl local"*) echo gemma-4-E2B ;; *) echo null ;; esac > "$tmp/model-\$s"; echo "OK (1 test)" ;;
  *"logcat -d -v raw"*) echo "invite fake-invitation" ;;
  *"logcat -d -v time"*) echo "12-19 10:00:00.000 I/ToliTest( 1): arm \$(cat "$tmp/arm") model \$(cat "$tmp/model-\$s") forceGpu null"
    [ "\$s" = op ] && echo "12-19 10:00:00.000 I/ToliTest( 1): job 1234abcd-0000" ;;
  *"run-as dev.toli.crew cat"*) cat "$tmp/\$(cat "$tmp/arm").jsonl" ;;
esac
exit 0
EOF
chmod +x "$tmp/adb"
export ADB="$tmp/adb" OP=op SS=ss
out=$tmp/out

for arm in A B C D E; do
  : > "$tmp/adb.log"
  "$here/run2.sh" job "$out" $arm gst-04 t-$arm > /dev/null < /dev/null
  name="arm $arm: ARM line and job log saved"; ok has "$out/t-$arm.txt" "^ARM $arm task gst-04 tag t-$arm" && ok [ -s "$out/t-$arm.jsonl" ]
  cp "$tmp/adb.log" "$tmp/calls-$arm"
done
name="A: OnePlus alone on the cloud model, Galaxy never asked to run a job"; ok has "$tmp/calls-A" "^op .*toliUrl http://127.0.0.1:8791/v1 -e toliModel codex -e toliCrew alone" && ok not has "$tmp/calls-A" "^ss .*am instrument"
name="B: Galaxy joins with its own E2B"; ok has "$tmp/calls-B" "^op .*toliModel codex -e toliCrew host" && ok has "$tmp/calls-B" "^ss .*toliUrl local -e toliModel E2B -e toliCrew join .*fake-invitation"
name="C: Galaxy joins on the cloud model"; ok has "$tmp/calls-C" "^ss .*toliUrl http://127.0.0.1:8791/v1 -e toliModel codex -e toliCrew join"
name="D: OnePlus alone with E2B"; ok has "$tmp/calls-D" "^op .*toliUrl local -e toliModel E2B -e toliCrew alone" && ok not has "$tmp/calls-D" "^ss .*am instrument"
name="E: E2B on both"; ok has "$tmp/calls-E" "^op .*toliUrl local -e toliModel E2B -e toliCrew host" && ok has "$tmp/calls-E" "^ss .*toliUrl local -e toliModel E2B -e toliCrew join"
name="no job touches settings, app data or the power key"; ok not cat "$tmp"/calls-? | grep -qE "settings put|pm clear|pm grant|pm revoke|uninstall|keyevent|run-as dev.toli.crew rm"

echo 1 > "$tmp/call"; : > "$tmp/adb.log"
name="a Galaxy in a call: the job does not start"; "$here/run2.sh" job "$out" A gst-04 t-call > /dev/null < /dev/null; ok [ $? -eq 4 ] && ok not has "$tmp/adb.log" "am instrument"
echo 0 > "$tmp/call"

s=$(python3 "$here/score2.py" "$out")
name="score: every arm is identified"; ok [ "$(grep -c '| ok |' <<< "$s")" -eq 5 ]
name="score: B's checks come from another model, A's do not"; ok grep -qE '^\| t-B \| B .*\| yes \|' <<< "$s" && ok grep -qE '^\| t-A \| A .*\| no \|' <<< "$s"
name="score: a stopped job has no time to proved"; ok grep -qE '^\| t-D \| D \| gst-04 \| Stopped: no \| - \|' <<< "$s"
name="score: one run per cell gives no faster claim"; ok grep -q "gst-04 A vs B: not compared, fewer than 2 runs in a cell" <<< "$s"
cp "$out/t-A.jsonl" "$out/t-A2.jsonl"; sed 's/tag t-A /tag t-A2 /;s/^ARM A task gst-04 tag t-A$/ARM A task gst-04 tag t-A2/' "$out/t-A.txt" > "$out/t-A2.txt"
cp "$out/t-B.jsonl" "$out/t-B2.jsonl"; sed 's/^ARM B task gst-04 tag t-B/ARM B task gst-04 tag t-B2/' "$out/t-B.txt" > "$out/t-B2.txt"
python3 - "$out/t-B2.jsonl" <<'EOF'
import json, sys; p = sys.argv[1]; e = [json.loads(l) for l in open(p)]; e[-1]["at"] = 70_000
open(p, "w").write("\n".join(map(json.dumps, e)) + "\n")
EOF
s=$(python3 "$here/score2.py" "$out")
name="score: overlapping ranges give no faster claim"; ok grep -q "gst-04 A vs B: ranges overlap" <<< "$s"
cp "$out/t-A.jsonl" "$out/t-A3.jsonl"; sed 's/^ARM A task gst-04 tag t-A$/ARM A task gst-04 tag t-A3/' "$out/t-A.txt" > "$out/t-A3.txt"
cp "$out/t-B.jsonl" "$out/t-B3.jsonl"; sed 's/^ARM B task gst-04 tag t-B/ARM B task gst-04 tag t-B3/' "$out/t-B.txt" > "$out/t-B3.txt"
rm "$out/t-B2.jsonl" "$out/t-B2.txt"
name="score: two runs each that separate allow a faster claim"; ok grep -q "gst-04 A vs B: no overlap, A faster (80 s (80 to 80) against 120 s (120 to 120))" <<< "$(python3 "$here/score2.py" "$out")"
cp "$out/t-D.jsonl" "$out/t-D2.jsonl"; sed 's/^ARM D task gst-04 tag t-D/ARM D task gst-04 tag t-D2/' "$out/t-D.txt" > "$out/t-D2.txt"
cp "$out/t-E.jsonl" "$out/t-E2.jsonl"; sed 's/^ARM E task gst-04 tag t-E/ARM E task gst-04 tag t-E2/' "$out/t-E.txt" > "$out/t-E2.txt"
name="score: D against E is not compared when D stopped"; ok grep -q "gst-04 D vs E: not compared, a job did not end Done" <<< "$(python3 "$here/score2.py" "$out")"
name="score: a job whose Galaxy loaded the wrong model is not counted"; cp "$out/t-C.jsonl" "$out/t-X.jsonl"; sed 's/^ARM C task gst-04 tag t-C/ARM B task gst-04 tag t-X/' "$out/t-C.txt" > "$out/t-X.txt"
ok grep -qE "^\| t-X \| B .*NOT COUNTED: models loaded \(OnePlus, Galaxy\) \('null', 'null'\)" <<< "$(python3 "$here/score2.py" "$out")"
name="score: in B, checks the Lead wrote after all are a result, not a wrong arm"; python3 - "$out" <<'EOF'
import json, sys; d = sys.argv[1]; e = [json.loads(l) for l in open(f"{d}/t-B.jsonl")]
for x in e:
    if x["event"]["t"] == "checks": x["event"].update(by="op", model="codex")
open(f"{d}/t-Y.jsonl", "w").write("\n".join(map(json.dumps, e)) + "\n")
EOF
sed 's/^ARM B task gst-04 tag t-B/ARM B task gst-04 tag t-Y/' "$out/t-B.txt" > "$out/t-Y.txt"
ok grep -qE '^\| t-Y \| B .*\| no \|.*\| ok \|$' <<< "$(python3 "$here/score2.py" "$out")"

# The series: waits for the heat, then runs the job through the locker.
cat > "$tmp/lock" <<EOF
#!/bin/bash
echo "lock \$1" >> "$tmp/locks"; shift; "\$@"
EOF
chmod +x "$tmp/lock"
printf '# arm task tag\nA gst-04 s-A\nC todo-06 s-C\n' > "$tmp/order"
echo "320 0" > "$tmp/heat-op"; echo "290 0" > "$tmp/heat-op.next" # hot at the first reading, cool at the next
LOCK="$tmp/lock" COOL=300 POLL=0.1 "$here/run2.sh" series "$tmp/ser" "$tmp/order" > /dev/null < /dev/null
name="series: waits until the OnePlus is cool, then runs, all through the locker"
ok [ -s "$tmp/ser/s-A.jsonl" ] && ok [ -s "$tmp/ser/s-C.jsonl" ] && ok has "$tmp/ser/series.log" "op 320 0" && ok has "$tmp/ser/series.log" "cooling cap: no" && ok [ "$(grep -vc '^lock both$' "$tmp/locks")" -eq 0 ]
name="series: a job already there is not run again"; ok grep -q "s-A: already there" <<< "$(LOCK="$tmp/lock" "$here/run2.sh" series "$tmp/ser" "$tmp/order" < /dev/null)"
grep -v '"t": "built"' "$tmp/B.jsonl" > "$tmp/B.tmp" && mv "$tmp/B.tmp" "$tmp/B.jsonl"   # B's job now never built an app
printf 'B gst-04 n-B\nA gst-04 n-A\n' > "$tmp/order2"
LOCK="$tmp/lock" POLL=0.1 "$here/run2.sh" series "$tmp/ser2" "$tmp/order2" > /dev/null < /dev/null; code=$?
name="series: a job that is not counted stops the series"; ok [ $code -eq 5 ] && ok [ ! -e "$tmp/ser2/n-A.txt" ] && ok has "$tmp/ser2/series.log" "STOP after n-B"

name="score: run.sh results still give 15 of 16 and 88 s"
ok grep -q "Finished 15/16, first try 12/16. Median time 88 s." <<< "$(python3 "$here/score2.py" "$here/results/2026-12-18-codex-oneplus-40b651b")"
echo "$fails failed"; [ $fails -eq 0 ]
