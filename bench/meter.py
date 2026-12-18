#!/usr/bin/env python3
"""The spend cap of a benchmark run, used by run.sh.

check  says whether a run may start: refused when the cap is missing, the results folder is not empty (without --again),
       what is already spent reaches the cap, or the model service needs a key that cannot be read.
serve  stands between the phone and the model service: adds the key, writes what each call cost to the spend file and
       answers 402 once the cap is reached, which the app reads as "the credit is used up".
spent  prints what the spend file holds.

The key comes only from the environment variable TOLI_KEY or the file named by --key-file. It is never printed or written.
"""
import argparse, json, math, os, sys, threading, urllib.error, urllib.parse, urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

# US dollars per million tokens in and out when the service reports no cost and no --price is given. High on purpose, as in SpendGuard.kt.
ASSUMED = (5.0, 25.0)


def spent(path):
    """Dollars in the spend file; 0 when there is none. A damaged file raises, so it never reopens the budget."""
    if not os.path.exists(path):
        return 0.0
    with open(path) as f:
        return float(json.load(f)["usd"])


def loopback(url):
    return urllib.parse.urlparse(url).hostname in ("127.0.0.1", "localhost")


def read_key(key_file):
    if key_file:
        with open(key_file) as f:
            return f.read().strip()
    return os.environ.get("TOLI_KEY", "").strip()


def refusal(a):
    if not (a.cap >= 0 and math.isfinite(a.cap)):
        return "the cap must be a number of US dollars, 0 or more"
    folder = os.path.dirname(a.spend) or "."
    if os.path.isdir(folder) and os.listdir(folder) and not a.again:
        return f"this run name was used before ({folder} is not empty); pass --again to go on with it"
    try:
        s = spent(a.spend)
    except (OSError, ValueError, KeyError, TypeError):
        return f"{a.spend} cannot be read; it stays as it is"
    if s >= a.cap:
        return f"already spent ${s:.4f} of the ${a.cap:g} cap"
    try:
        key = read_key(a.key_file)
    except OSError:
        return "the key file cannot be read"
    if not key and not loopback(a.upstream):
        return "no key: set TOLI_KEY or pass --key-file"
    return None


def save(path, total):
    tmp = path + ".tmp"
    with open(tmp, "w") as f:
        json.dump(total, f)
    os.replace(tmp, path)


def serve(a):
    key = read_key(a.key_file)
    price = tuple(float(p) for p in a.price.split("/")) if a.price else ASSUMED
    base = a.upstream.rstrip("/")
    lock = threading.Lock()
    old = json.load(open(a.spend)) if os.path.exists(a.spend) else {}
    total = {"usd": float(old.get("usd", 0)), "calls": old.get("calls", 0), "guessed": old.get("guessed", 0)}
    save(a.spend, total)  # the run name is taken from now on

    def count(usage, tokens_in, chars_out):
        cost = usage.get("cost")
        guessed = not (isinstance(cost, (int, float)) and cost >= 0)
        if guessed:
            cost = (usage.get("prompt_tokens") or tokens_in) * price[0] / 1e6 + (usage.get("completion_tokens") or chars_out // 4) * price[1] / 1e6
        with lock:
            total.update(usd=total["usd"] + cost, calls=total["calls"] + 1, guessed=total["guessed"] + guessed)
            save(a.spend, total)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"  # the connection closes after each answer, so a stream needs no length

        def log_message(self, *args):  # nothing about requests in the log
            pass

        def do_GET(self):
            self.forward(None)

        def do_POST(self):
            body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
            with lock:
                over = total["usd"] >= a.cap
            if over:
                return self.reply(402, {"error": {"message": f"The spend cap of ${a.cap:g} for this run is reached."}})
            self.forward(body)

        def reply(self, code, obj):
            data = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(data)

        def forward(self, body):
            path = self.path[len("/v1"):] if self.path.startswith("/v1") else self.path
            req = urllib.request.Request(base + path, data=body, method=self.command)
            req.add_header("Content-Type", "application/json")
            req.add_header("Accept", self.headers.get("Accept") or "application/json")
            if key:
                req.add_header("Authorization", "Bearer " + key)
            try:
                r = urllib.request.urlopen(req, timeout=300)
            except urllib.error.HTTPError as e:
                r = e  # the app reacts to the status itself: 400, 401, 429 and so on
            except OSError:
                return self.reply(502, {"error": {"message": "The model service cannot be reached."}})
            code = getattr(r, "status", None) or r.code
            self.send_response(code)
            for h in ("Content-Type", "Retry-After"):
                if r.headers.get(h):
                    self.send_header(h, r.headers[h])
            self.end_headers()
            usage, chars, plain = {}, 0, b""
            try:
                for line in r:
                    self.wfile.write(line)
                    self.wfile.flush()
                    if not line.startswith(b"data:"):
                        plain += line
                        continue
                    chunk = line[5:].strip()
                    if chunk and chunk != b"[DONE]":
                        o = json.loads(chunk)
                        usage = o.get("usage") or usage
                        chars += sum(len((c.get("delta") or {}).get("content") or "") for c in o.get("choices") or [])
            except (OSError, ValueError):
                pass  # the phone hung up or a line was not JSON: what was sent is still billed
            finally:
                if body is not None and code == 200:
                    if not chars and plain.strip():
                        try:
                            o = json.loads(plain)
                            usage = o.get("usage") or usage
                            chars = sum(len((c.get("message") or {}).get("content") or "") for c in o.get("choices") or [])
                        except ValueError:
                            pass
                    asked = json.loads(body or b"{}").get("messages") or []
                    count(usage, sum(len(m.get("content") or "") for m in asked) // 4, chars)

    server = ThreadingHTTPServer(("127.0.0.1", a.port), Handler)
    print("port", server.server_address[1], flush=True)
    server.serve_forever()


def main():
    p = argparse.ArgumentParser()
    p.add_argument("what", choices=["check", "serve", "spent"])
    p.add_argument("--spend", required=True)
    p.add_argument("--cap", type=float)
    p.add_argument("--upstream", default="")
    p.add_argument("--key-file")
    p.add_argument("--price", help="US dollars per million tokens in/out, for a service that reports no cost, like 0.15/0.6")
    p.add_argument("--again", action="store_true")
    p.add_argument("--port", type=int, default=0)
    a = p.parse_args()
    if a.what == "spent":
        print(f"{spent(a.spend):.6f}")
    elif a.cap is None:
        sys.exit("refused: give the spend cap in US dollars with --cap, like --cap 5")
    elif a.what == "check":
        why = refusal(a)
        if why:
            sys.exit("refused: " + why)
    else:
        serve(a)


if __name__ == "__main__":
    main()
