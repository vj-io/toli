#!/bin/bash
# Tests run.sh and meter.py with a stand-in phone (adb) and stand-in model services on this computer: no phone, no internet.
# With TOLI_STANDIN_URL=<address>/v1 it also sends one call through meter.py to that server. Run: bench/run_test.sh
set -u
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d "${TMPDIR:-/tmp}/toli-bench.XXXXXX")
trap 'kill $(cat "$tmp/pids" 2>/dev/null) 2>/dev/null; rm -rf "$tmp"' EXIT # servers start in subshells, so their ids go to a file
fails=0 ran=0
unset TOLI_KEY # a key of the person running this is never used here
SECRET=sk-test-not-a-real-key-0000
ok() { ran=$((ran + 1)); if "$@"; then echo "ok   $name"; else fails=$((fails + 1)); echo "FAIL $name: $said"; fi; }
has() { [[ $said == *"$1"* ]]; }
lacks_key() { ! grep -rqF "$SECRET" "$@" && [[ $said != *"$SECRET"* ]]; }
port_in() { local p=; for i in $(seq 50); do p=$(sed -n 's/^port //p' "$1" 2>/dev/null | tail -1); [ -n "$p" ] && break; sleep 0.1; done; echo "$p"; }
call() { curl -s -o "$tmp/answer.txt" -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d "{\"model\":\"m\",\"stream\":true,\"messages\":[{\"role\":\"user\",\"content\":\"${2:-hi}\"}]}" "http://127.0.0.1:$1/v1/chat/completions"; }

# A stand-in model service. It writes the Authorization header of each call to its first argument. A second argument changes it:
# nousage (no usage at all), slow (answers after 1.5 s), drip (a word every 0.2 s for 10 s; writes "cut" to the first argument when
# the caller goes away) or redirect:<address> (answers 302 to that address). Each call costs $0.004. UP_PORT sets its port.
cat > "$tmp/up.py" <<'EOF'
import http.server, json, os, sys, time
mode = sys.argv[2] if len(sys.argv) > 2 else ""
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"
    def log_message(self, *a): pass
    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length") or 0))
        with open(sys.argv[1], "a") as f: f.write(self.headers.get("Authorization", "") + "\n")
        if mode.startswith("redirect:"):
            self.send_response(302); self.send_header("Location", mode[9:]); self.end_headers(); return
        if mode == "slow": time.sleep(1.5)
        self.send_response(200); self.send_header("Content-Type", "text/event-stream"); self.end_headers()
        if mode == "drip":
            try:
                for i in range(50):
                    self.wfile.write(b'data: {"choices": [{"delta": {"content": "x"}}]}\n\n'); time.sleep(0.2)
            except OSError:
                with open(sys.argv[1], "a") as f: f.write("cut\n")
            return
        end = {"choices": [{"delta": {}, "finish_reason": "stop"}]}
        if mode != "nousage": end["usage"] = {"prompt_tokens": 10, "completion_tokens": 2, "cost": 0.004}
        for d in ({"choices": [{"delta": {"content": "hello, world"}}]}, end):
            self.wfile.write(b"data: " + json.dumps(d).encode() + b"\n\n")
        self.wfile.write(b"data: [DONE]\n\n")
    do_GET = do_POST  # a followed redirect arrives as GET
s = http.server.HTTPServer(("127.0.0.1", int(os.environ.get("UP_PORT", "0"))), H); print("port", s.server_address[1], flush=True); s.serve_forever()
EOF
start_up() { local log="$tmp/up.$1.log"; shift; python3 "$tmp/up.py" "$@" > "$log" 2>&1 & echo $! >> "$tmp/pids"; port_in "$log"; }
serve() { local dir=$1; shift; mkdir -p "$dir"; python3 "$here/meter.py" serve --spend "$dir/spend.json" "$@" > "$dir/meter.log" 2>&1 & echo $! >> "$tmp/pids"; port_in "$dir/meter.log"; }

# The stand-in phone writes down every adb call. A job (am instrument) makes one model call to the address it was given, as the app would.
cat > "$tmp/adb" <<EOF
#!/bin/bash
echo "\$*" >> "$tmp/adb.log"
prev=; url=
for a in "\$@"; do [ "\$prev" = toliUrl ] && url=\$a; prev=\$a; done
[ -n "\$url" ] && curl -s -o /dev/null -X POST -H 'Content-Type: application/json' -d '{"messages":[{"role":"user","content":"hi"}]}' "\$url/chat/completions"
exit 0
EOF
chmod +x "$tmp/adb"

# Each refusal: its own words, exit 3, and adb never called. SERIAL is unset, so getting past the checks would fail differently.
refused() {
  name=$1 words=$2; shift 2
  rm -rf "$tmp/adb.log" "$tmp/r" # a case that wrongly gets past the checks leaves the folder behind; the next case must not trip on it
  said=$(env -u SERIAL ADB="$tmp/adb" "$here/run.sh" "$@" 2>&1); code=$?
  ok [ $code -eq 3 ]; ok has "$words"; ok [ ! -e "$tmp/adb.log" ]
}
local_url=http://127.0.0.1:9/v1
refused "no cap" "give the spend cap" "$tmp/r" $local_url m fees-02
refused "a cap that is not a number" "invalid float value" --cap ten "$tmp/r" $local_url m fees-02
refused "a cap below 0" "the cap must be" --cap -1 "$tmp/r" $local_url m fees-02
refused "an option without its value" "--cap needs a value" --cap
for p in 0.15 nan/nan -1/2 1/inf 1/2/3 a/b; do refused "the price $p" "the price must be" --cap 5 --price $p "$tmp/r" $local_url m fees-02; done
for p in 0/0 -0.0/-0 1e-400/1e-400 0/1 1/0; do # nothing counted would leave the cap off; 1e-400 is 0 once read
  TOLI_KEY=$SECRET refused "the price $p for a service on the internet" "the price must be" --cap 5 --price $p "$tmp/r" https://models.example/v1 m fees-02
done
said=$(python3 "$here/meter.py" check --spend "$tmp/free/spend.json" --cap 5 --price 0/0 --upstream http://127.0.0.1:9/v1 2>&1); code=$?
name="the price 0/0 for a model on this computer"; ok [ $code -eq 0 ]
refused "no key for a service on the internet" "no key: set TOLI_KEY" --cap 5 "$tmp/r" https://models.example/v1 m fees-02
TOLI_KEY=$SECRET refused "an internet address without https" "must start with https://" --cap 5 "$tmp/r" http://models.example/v1 m fees-02
refused "a key file that cannot be read" "the key file cannot be read" --cap 5 --key-file "$tmp/no-such-file" "$tmp/r" https://models.example/v1 m fees-02
printf 'TOLI_KEY=%s\nOTHER=1\n' "$SECRET" > "$tmp/env"
refused "a key file with more than the key" "the key file holds more than a key" --cap 5 --key-file "$tmp/env" "$tmp/r" https://models.example/v1 m fees-02
name="that refusal does not show the key"; ok [ -n "$said" ]; ok bash -c '[[ $1 != *"$0"* ]]' "$SECRET" "$said"
printf 'sk-test a\n' > "$tmp/spaced"
refused "a key with a space in it" "the key file holds more than a key" --cap 5 --key-file "$tmp/spaced" "$tmp/r" https://models.example/v1 m fees-02
mkdir -p "$tmp/used" "$tmp/bad" "$tmp/nan"
echo '{"usd": 0.5, "calls": 3, "guessed": 0}' > "$tmp/used/spend.json"
echo '{not json' > "$tmp/bad/spend.json"
echo '{"usd": NaN, "calls": 1, "guessed": 1}' > "$tmp/nan/spend.json"
refused "a run name used before" "used before" --cap 5 "$tmp/used" $local_url m fees-02
mkdir -p "$tmp/old" && echo '{}' > "$tmp/old/fees-02.jsonl"
refused "a results folder from before spend files" "used before" --cap 5 "$tmp/old" $local_url m fees-02
refused "already at the cap" 'already spent $0.5000 of the $0.5 cap' --cap 0.5 --again "$tmp/used" $local_url m fees-02
refused "a total that is not a number" "already spent" --cap 5 --again "$tmp/nan" $local_url m fees-02
refused "a damaged spend file" "cannot be read; it stays as it is" --cap 5 --again "$tmp/bad" $local_url m fees-02
ok [ "$(cat "$tmp/bad/spend.json")" = '{not json' ]

# The control: a run that may start reaches the phone, each job's call goes through meter.py with the key, and the run stops at the cap.
upr=$(start_up run "$tmp/auth.txt")
rm -f "$tmp/adb.log"
said=$(TOLI_KEY=$SECRET SERIAL=stub ADB="$tmp/adb" "$here/run.sh" --cap 0.004 "$tmp/ok" "http://127.0.0.1:$upr/v1" some-model fees-02 water-03 2>&1); code=$?
name="a run that may start reaches the phone"
ok [ $code -eq 0 ]; ok has "fees-02: 0 log entries, spent \$0.000000 to \$0.004000"; ok grep -q "am instrument .*-e toliUrl http://127.0.0.1:[0-9]*/v1 -e toliModel some-model" "$tmp/adb.log"
name="the run stops before the next job once the cap is reached"
ok has 'the cap of $0.004 is reached ($0.004000 spent); water-03 and the rest are not started'; ok [ "$(grep -c 'am instrument' "$tmp/adb.log")" -eq 1 ]
name="the service got the key, and it is not in the output, the adb calls or the results folder"
ok [ "$(cat "$tmp/auth.txt")" = "Bearer $SECRET" ]; ok [ -n "$(ls "$tmp/ok")" ]; ok lacks_key "$tmp/ok" "$tmp/adb.log"
refused "the run left its folder, so a second start needs --again" "used before" --cap 1 "$tmp/ok" "http://127.0.0.1:$upr/v1" some-model fees-02
name="a key file works like the variable"
printf '%s\n' "$SECRET" > "$tmp/key"
said=$(env -u TOLI_KEY SERIAL=stub ADB="$tmp/adb" "$here/run.sh" --cap 1 --key-file "$tmp/key" "$tmp/ok2" "http://127.0.0.1:$upr/v1" m fees-02 2>&1); code=$?
ok [ $code -eq 0 ]; ok [ "$(grep -c "^Bearer $SECRET\$" "$tmp/auth.txt")" -eq 2 ]; ok lacks_key "$tmp/ok2"

# meter.py on its own, between a client and a stand-in service.
upc=$(start_up cost "$tmp/auth-m.txt")
mp=$(TOLI_KEY=$SECRET serve "$tmp/m" --cap 0.008 --upstream "http://127.0.0.1:$upc/v1")
said="$(call "$mp") $(call "$mp") $(call "$mp")"
name="calls pass until they reach the cap exactly, then 402"; ok [ "$said" = "200 200 402" ]
said=$(cat "$tmp/m/spend.json")
name="the reported cost is what counts"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 0.008) < 1e-12 and d["calls"] == 2 and d["guessed"] == 0))' "$tmp/m/spend.json"
said=$(cat "$tmp/m/meter.log")
name="the key is not in meter's log"; ok lacks_key "$tmp/m/meter.log"

mkdir -p "$tmp/m2" && echo '{"usd": 0.004, "calls": 1, "guessed": 0}' > "$tmp/m2/spend.json"
mp=$(serve "$tmp/m2" --cap 0.008 --upstream "http://127.0.0.1:$upc/v1")
said="$(call "$mp") $(call "$mp")"
name="meter.py started again goes on from the total in the file"; ok [ "$said" = "200 402" ]

mkdir -p "$tmp/m3" && echo '{"usd": NaN, "calls": 1, "guessed": 1}' > "$tmp/m3/spend.json"
mp=$(serve "$tmp/m3" --cap 5 --upstream "http://127.0.0.1:$upc/v1")
said=$(call "$mp")
name="a total that is not a number counts as the cap reached"; ok [ "$said" = 402 ]

# A service that reports no usage: 12 characters back are 3 tokens out at the given price; "hi" is 0 tokens in.
upn=$(start_up nousage "$tmp/auth-n.txt" nousage)
said="$(call "$(serve "$tmp/n" --cap 1 --price 1/2 --upstream "http://127.0.0.1:$upn/v1")") $(cat "$tmp/n/spend.json")"
name="no usage is counted from the text at --price"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 6e-6) < 1e-12 and d["calls"] == 1 and d["guessed"] == 1))' "$tmp/n/spend.json"
said="$(call "$(serve "$tmp/n2" --cap 1 --price 0.15 --upstream "http://127.0.0.1:$upn/v1")") $(cat "$tmp/n2/spend.json" 2>&1)"
name="a price meter.py cannot read falls back to the assumed one and still counts"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 7.5e-5) < 1e-12 and d["calls"] == 1))' "$tmp/n2/spend.json"

# A call that fails still counts its question: 400 characters are 100 tokens in, at $1 a million.
long=$(printf 'x%.0s' $(seq 400))
said="$(call "$(serve "$tmp/f" --cap 1 --price 1/0 --upstream "$local_url")" "$long") $(cat "$tmp/f/spend.json" 2>&1)"
name="a service that cannot be reached: 502, and the question is counted"; ok has "502"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 1e-4) < 1e-12 and d["calls"] == 1 and d["guessed"] == 1))' "$tmp/f/spend.json"

# Anything else that goes wrong in a call: 502, and meter's log says nothing about it beyond its kind. The path holds the key's
# text, so the error ("unknown url type: '/<path>'") quotes it, as an error that quoted the key would.
ep=$(TOLI_KEY=$SECRET serve "$tmp/e" --cap 1 --upstream "")
said="$(curl -s -o /dev/null -w '%{http_code}' -X POST -d '{}' "http://127.0.0.1:$ep/v1/$SECRET") $(cat "$tmp/e/meter.log")"
name="an unexpected error answers 502 and prints no traceback or key"; ok has "502"; ok bash -c '! grep -q Traceback "$0"' "$tmp/e/meter.log"; ok lacks_key "$tmp/e/meter.log"

# The question is held as spent from the moment it is sent, so calls running at once cannot all pass the cap.
ups=$(start_up slow "$tmp/auth-s.txt" slow)
sp=$(serve "$tmp/h" --cap 1 --price 1/0 --upstream "http://127.0.0.1:$ups/v1")
call "$sp" "$long" > /dev/null & cpid=$!
sleep 0.8; said=$(cat "$tmp/h/spend.json" 2>&1)
name="the question is held as spent while its answer is on the way"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 1e-4) < 1e-12 and d["calls"] == 0))' "$tmp/h/spend.json"
wait $cpid; said=$(cat "$tmp/h/spend.json")
name="then settled to what the service reported"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 0.004) < 1e-12 and d["calls"] == 1))' "$tmp/h/spend.json"

# When the phone hangs up halfway through an answer, the service is cut off too, not left writing for nobody.
upd=$(start_up drip "$tmp/auth-d.txt" drip)
sp=$(serve "$tmp/d" --cap 1 --upstream "http://127.0.0.1:$upd/v1")
curl -s -o /dev/null --max-time 0.5 -X POST -H 'Content-Type: application/json' -d '{"messages":[{"role":"user","content":"hi"}]}' "http://127.0.0.1:$sp/v1/chat/completions"
for i in $(seq 50); do grep -q cut "$tmp/auth-d.txt" && break; sleep 0.1; done
said=$(cat "$tmp/auth-d.txt")
name="a phone that hangs up cuts the service off within 5 s"; ok has cut

# meter.py started on its own with a key file that holds more than a key does not start, and says nothing of the key.
said=$(serve "$tmp/k" --cap 1 --upstream "http://127.0.0.1:$upc/v1" --key-file "$tmp/env"; cat "$tmp/k/meter.log")
name="meter.py refuses such a key file too"; ok has "the key file holds more than a key"; ok bash -c '! grep -q "^port" "$0"' "$tmp/k/meter.log"; ok lacks_key "$tmp/k/meter.log"

# A request path never moves the key to another port or host. Two stand-ins listen on 127.0.0.1:<p> and 127.0.0.1:<p>7, so the
# service http://127.0.0.1:<p> with "7/x" stuck on would be the second one. It must get nothing; the first gets the plain call.
for i in 1 2 3 4 5; do
  p=$((2000 + RANDOM % 4500))
  [ "$(UP_PORT=$p start_up near "$tmp/auth-near.txt")" = $p ] && [ "$(UP_PORT=${p}7 start_up far "$tmp/auth-far.txt")" = ${p}7 ] && break
done
np=$(TOLI_KEY=$SECRET serve "$tmp/x" --cap 1 --upstream "http://127.0.0.1:$p")
to() { curl -s -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{}' --path-as-is "$@"; }
said="$(call "$np") $(to "http://127.0.0.1:$np/v17/x") $(to "http://127.0.0.1:$np/v1http://127.0.0.1:${p}7/x") $(to --request-target "http://127.0.0.1:${p}7/x" "http://127.0.0.1:$np") $(to --request-target 7/x "http://127.0.0.1:$np") $(to -X GET "http://127.0.0.1:$np/v17/x")"
name="a path that would leave the service, or does not start with /, is answered 400"; ok [ "$said" = "200 200 400 400 400 200" ]
said="far: $(cat "$tmp/auth-far.txt" 2>&1) near: $(cat "$tmp/auth-near.txt")"
name="the service next door gets nothing; the service itself gets the key"; ok [ ! -s "$tmp/auth-far.txt" ]; ok grep -q "^Bearer $SECRET\$" "$tmp/auth-near.txt"

# serve on its own reads a 0 price for a service on the internet as no price: a call that fails still counts at the assumed one.
said="$(call "$(TOLI_KEY=$SECRET serve "$tmp/z" --cap 1 --price 0/0 --upstream https://127.0.0.2:9/v1)" "$long") $(cat "$tmp/z/spend.json" 2>&1)"
name="serve does not take 0/0 for a service on the internet"; ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (abs(d["usd"] - 5e-4) < 1e-12 and d["calls"] == 1))' "$tmp/z/spend.json"

# A redirect is never followed: the key must not go to another address.
upt=$(start_up target "$tmp/auth-t.txt")
upd=$(start_up redirect "$tmp/auth-d.txt" "redirect:http://127.0.0.1:$upt/v1/chat/completions")
said=$(call "$(TOLI_KEY=$SECRET serve "$tmp/d" --cap 1 --upstream "http://127.0.0.1:$upd/v1")")
name="a redirect is not followed"; ok [ "$said" != 200 ]; ok [ ! -s "$tmp/auth-t.txt" ]

if [ -n "${TOLI_STANDIN_URL-}" ]; then # a real producer that sends no usage: tokens from the text at the given price
  name="a stand-in that sends no usage is counted from its text"
  said="$(call "$(serve "$tmp/s" --cap 1 --price 1/2 --upstream "$TOLI_STANDIN_URL")") $(wc -c < "$tmp/answer.txt") $(cat "$tmp/s/spend.json")"
  echo "     $TOLI_STANDIN_URL: $said"
  ok python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); sys.exit(not (d["usd"] > 0 and d["calls"] == 1 and d["guessed"] == 1))' "$tmp/s/spend.json"
fi

echo "$((ran - fails)) of $ran checks passed"
[ $fails -eq 0 ]
