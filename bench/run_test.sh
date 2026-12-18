#!/bin/bash
# Tests run.sh and meter.py with a stand-in adb and a stand-in model service on this computer: no phone, no internet.
# With TOLI_STANDIN_URL=<address>/v1 it also sends one call through meter.py to that server. Run: bench/run_test.sh
set -u
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d "${TMPDIR:-/tmp}/toli-bench.XXXXXX")
pids=
trap 'kill $pids 2>/dev/null; rm -rf "$tmp"' EXIT
fails=0 ran=0
unset TOLI_KEY # a key of the person running this is never used here
SECRET=sk-test-not-a-real-key-0000
printf '#!/bin/bash\necho "$*" >> "%s/adb.log"\n' "$tmp" > "$tmp/adb" && chmod +x "$tmp/adb" # writes down every call, does nothing
ok() { ran=$((ran + 1)); if "$@"; then echo "ok   $name"; else fails=$((fails + 1)); echo "FAIL $name: $said"; fi; }
has() { [[ $said == *"$1"* ]]; }
port_in() { local p=; for i in $(seq 50); do p=$(sed -n 's/^port //p' "$1" 2>/dev/null | tail -1); [ -n "$p" ] && break; sleep 0.1; done; echo "$p"; }

# Each refusal: its own words, exit 3, and adb never called. SERIAL is unset, so getting past the checks would fail differently.
refused() {
  name=$1 words=$2; shift 2
  rm -f "$tmp/adb.log"
  said=$(env -u SERIAL ADB="$tmp/adb" "$here/run.sh" "$@" 2>&1); code=$?
  ok [ $code -eq 3 ]; ok has "$words"; ok [ ! -e "$tmp/adb.log" ]
}
local_url=http://127.0.0.1:9/v1
refused "no cap" "give the spend cap" "$tmp/r" $local_url m fees-02
refused "a cap that is not a number" "invalid float value" --cap ten "$tmp/r" $local_url m fees-02
refused "a cap below 0" "the cap must be" --cap -1 "$tmp/r" $local_url m fees-02
refused "an option without its value" "--cap needs a value" --cap
refused "no key for a service on the internet" "no key: set TOLI_KEY" --cap 5 "$tmp/r" https://models.example/v1 m fees-02
refused "a key file that cannot be read" "the key file cannot be read" --cap 5 --key-file "$tmp/no-such-file" "$tmp/r" https://models.example/v1 m fees-02
mkdir -p "$tmp/used" "$tmp/bad"
echo '{"usd": 0.5, "calls": 3, "guessed": 0}' > "$tmp/used/spend.json"
echo '{not json' > "$tmp/bad/spend.json"
refused "a run name used before" "used before" --cap 5 "$tmp/used" $local_url m fees-02
mkdir -p "$tmp/old" && echo '{}' > "$tmp/old/fees-02.jsonl"
refused "a results folder from before spend files" "used before" --cap 5 "$tmp/old" $local_url m fees-02
refused "already at the cap" 'already spent $0.5000 of the $0.5 cap' --cap 0.5 --again "$tmp/used" $local_url m fees-02
refused "a damaged spend file" "cannot be read; it stays as it is" --cap 5 --again "$tmp/bad" $local_url m fees-02
ok [ "$(cat "$tmp/bad/spend.json")" = '{not json' ]

# The control: a run that may start reaches the phone, with the key in the environment, and the key is nowhere in what it leaves.
name="a run that may start reaches the phone"
rm -f "$tmp/adb.log"
said=$(TOLI_KEY=$SECRET SERIAL=stub ADB="$tmp/adb" "$here/run.sh" --cap 1 "$tmp/ok" https://models.example/v1 some-model fees-02 2>&1); code=$?
ok [ $code -eq 0 ]; ok has "fees-02: 0 log entries"; ok grep -q "am instrument .*-e toliUrl http://127.0.0.1:[0-9]*/v1 -e toliModel some-model" "$tmp/adb.log"
name="the key is not in the output, the adb calls or the results folder"
ok [ -n "$(ls "$tmp/ok")" ]; ok has "fees-02"; ok bash -c '! grep -rq "$0" "$1" "$2" && [[ $3 != *"$0"* ]]' "$SECRET" "$tmp/ok" "$tmp/adb.log" "$said"
name="the run left its folder, so a second start needs --again"
refused "$name" "used before" --cap 1 "$tmp/ok" https://models.example/v1 some-model fees-02
name="a key file works like the variable"
printf '%s\n' "$SECRET" > "$tmp/key"
said=$(env -u TOLI_KEY SERIAL=stub ADB="$tmp/adb" "$here/run.sh" --cap 1 --key-file "$tmp/key" "$tmp/ok2" https://models.example/v1 m fees-02 2>&1); code=$?
ok [ $code -eq 0 ]; ok bash -c '! grep -rq "$0" "$1"' "$SECRET" "$tmp/ok2"

# meter.py between a client and a stand-in service that reports cost: the key goes on, the cost is counted, the cap stops calls.
cat > "$tmp/up.py" <<'EOF'
import http.server, json, sys
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"
    def log_message(self, *a): pass
    def do_POST(self):
        self.rfile.read(int(self.headers["Content-Length"]))
        with open(sys.argv[1], "a") as f: f.write(self.headers.get("Authorization", "") + "\n")
        self.send_response(200); self.send_header("Content-Type", "text/event-stream"); self.end_headers()
        end = {"choices": [{"delta": {}, "finish_reason": "stop"}]}
        if len(sys.argv) < 3: end["usage"] = {"prompt_tokens": 10, "completion_tokens": 2, "cost": 0.004}  # a second argument: no usage at all
        for d in ({"choices": [{"delta": {"content": "hello, world"}}]}, end):
            self.wfile.write(b"data: " + json.dumps(d).encode() + b"\n\n")
        self.wfile.write(b"data: [DONE]\n\n")
s = http.server.HTTPServer(("127.0.0.1", 0), H); print("port", s.server_address[1], flush=True); s.serve_forever()
EOF
python3 "$tmp/up.py" "$tmp/auth.txt" > "$tmp/up.log" 2>&1 & pids="$pids $!"; disown $!
mkdir -p "$tmp/m"
TOLI_KEY=$SECRET python3 "$here/meter.py" serve --spend "$tmp/m/spend.json" --cap 0.008 --upstream "http://127.0.0.1:$(port_in "$tmp/up.log")/v1" > "$tmp/m/meter.log" 2>&1 & pids="$pids $!"; disown $!
mp=$(port_in "$tmp/m/meter.log")
call() { curl -s -o "$tmp/answer.txt" -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"model":"m","stream":true,"messages":[{"role":"user","content":"hi"}]}' "http://127.0.0.1:$1/v1/chat/completions"; }
said="$(call "$mp") $(call "$mp") $(call "$mp")"
name="calls pass until they reach the cap exactly, then 402"; ok [ "$said" = "200 200 402" ]
said=$(cat "$tmp/m/spend.json")
name="the reported cost is what counts"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 0.008) < 1e-12 and d["calls"] == 2 and d["guessed"] == 0))' "$tmp/m/spend.json"
said=$(cat "$tmp/auth.txt")
name="the service gets the key"; ok [ "$said" = "$(printf 'Bearer %s\nBearer %s' "$SECRET" "$SECRET")" ]
said=$(cat "$tmp/m/meter.log")
name="the key is not in meter's log"; ok bash -c '! grep -q "$0" "$1"' "$SECRET" "$tmp/m/meter.log"

# A service that reports no usage: 12 characters back are 3 tokens out at the given price; "hi" is 0 tokens in.
python3 "$tmp/up.py" "$tmp/auth2.txt" nousage > "$tmp/up2.log" 2>&1 & pids="$pids $!"; disown $!
mkdir -p "$tmp/n"
python3 "$here/meter.py" serve --spend "$tmp/n/spend.json" --cap 1 --price 1/2 --upstream "http://127.0.0.1:$(port_in "$tmp/up2.log")/v1" > "$tmp/n/meter.log" 2>&1 & pids="$pids $!"; disown $!
said="$(call "$(port_in "$tmp/n/meter.log")") $(cat "$tmp/n/spend.json")"
name="no usage is counted from the text at --price"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 6e-6) < 1e-12 and d["calls"] == 1 and d["guessed"] == 1))' "$tmp/n/spend.json"

if [ -n "${TOLI_STANDIN_URL-}" ]; then # a real producer that sends no usage: tokens from the text at the given price
  mkdir -p "$tmp/s"
  python3 "$here/meter.py" serve --spend "$tmp/s/spend.json" --cap 1 --price 1/2 --upstream "$TOLI_STANDIN_URL" > "$tmp/s/meter.log" 2>&1 & pids="$pids $!"; disown $!
  name="a stand-in that sends no usage is counted from its text"
  said="$(call "$(port_in "$tmp/s/meter.log")") $(wc -c < "$tmp/answer.txt") $(cat "$tmp/s/spend.json")"
  echo "     $TOLI_STANDIN_URL: $said"
  ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (d["usd"] > 0 and d["calls"] == 1 and d["guessed"] == 1))' "$tmp/s/spend.json"
fi

echo "$((ran - fails)) of $ran checks passed"
[ $fails -eq 0 ]
