#!/usr/bin/env python3
"""The spend cap of a benchmark run, used by run.sh.

check  says whether a run may start: refused when the cap or the price is not usable, the results folder is not empty (without
       --again), what is already spent reaches the cap, the address is not https (except on this computer), or the model
       service needs a key that cannot be read or is not a key.
serve  stands between the phone and the model service: adds the key, writes what each call cost to the spend file and
       answers 402 once the cap is reached, which the app reads as "the credit is used up".
spent  prints what the spend file holds; with --cap it fails when the cap is reached or the file cannot be read.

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


def reached(usd, cap):
    return not math.isfinite(usd) or usd >= cap  # a total that is not a number never lets a call through


def loopback(url):
    return urllib.parse.urlparse(url).hostname in ("127.0.0.1", "localhost")


def read_key(key_file):
    if key_file:
        with open(key_file) as f:
            return f.read().strip()
    return os.environ.get("TOLI_KEY", "").strip()


def price_of(text, upstream):
    """Two finite numbers above 0, written in/out; 0 too for a service on this computer, since nothing counted leaves the cap off.
    None for anything else."""
    try:
        p = tuple(float(x) for x in text.split("/"))
    except ValueError:
        return None
    return p if len(p) == 2 and all(math.isfinite(x) and (x > 0 or (x == 0 and loopback(upstream))) for x in p) else None


def key_problem(key, upstream):
    if not key:
        return None if loopback(upstream) else "no key: set TOLI_KEY or pass --key-file"
    if any(not 0x21 <= ord(c) <= 0x7E for c in key):  # as OpenAiClient.kt; never says which character, so nothing of the key shows
        return "the key file holds more than a key: give a file with the key alone, on one line"
    return None


def refusal(a):
    if not (a.cap >= 0 and math.isfinite(a.cap)):
        return "the cap must be a number of US dollars, 0 or more"
    if a.price is not None and price_of(a.price, a.upstream) is None:
        return "the price must be two numbers of US dollars per million tokens, above 0, in/out, like 0.15/0.6 (0 only for a model on this computer)"
    folder = os.path.dirname(a.spend) or "."
    if os.path.isdir(folder) and os.listdir(folder) and not a.again:
        return f"this run name was used before ({folder} is not empty); pass --again to go on with it"
    try:
        s = spent(a.spend)
    except (OSError, ValueError, KeyError, TypeError):
        return f"{a.spend} cannot be read; it stays as it is"
    if reached(s, a.cap):
        return f"already spent ${s:.4f} of the ${a.cap:g} cap"
    u = urllib.parse.urlparse(a.upstream)
    if not (u.scheme == "https" or (u.scheme == "http" and loopback(a.upstream))):
        return "the address must start with https:// (http:// only on this computer)"
    try:
        key = read_key(a.key_file)
    except OSError:
        return "the key file cannot be read"
    return key_problem(key, a.upstream)


def save(path, total):
    tmp = path + ".tmp"
    with open(tmp, "w") as f:
        json.dump(total, f)
    os.replace(tmp, path)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):  # the key must never follow a redirect to another address
        return None


def serve(a):
    key = read_key(a.key_file)
    why = key_problem(key, a.upstream)
    if why:
        sys.exit("refused: " + why)
    price = (price_of(a.price, a.upstream) if a.price else None) or ASSUMED
    base = a.upstream.rstrip("/")
    lock = threading.Lock()
    opener = urllib.request.build_opener(NoRedirect)
    old = json.load(open(a.spend)) if os.path.exists(a.spend) else {}
    total = {"usd": float(old.get("usd", 0)), "calls": old.get("calls", 0), "guessed": old.get("guessed", 0)}

    def add(usd, calls=0, guessed=0):
        with lock:
            total.update(usd=total["usd"] + usd, calls=total["calls"] + calls, guessed=total["guessed"] + guessed)
            save(a.spend, total)

    def cost(usage, tokens_in, chars_out):
        """The call's cost and whether it was guessed: the service's usage.cost, else tokens times the price."""
        c = usage.get("cost")
        if isinstance(c, (int, float)) and math.isfinite(c) and c >= 0:
            return c, 0
        t_in, t_out = usage.get("prompt_tokens"), usage.get("completion_tokens")
        t_in = t_in if isinstance(t_in, int) and t_in >= 0 else tokens_in
        t_out = t_out if isinstance(t_out, int) and t_out >= 0 else chars_out // 4
        return t_in * price[0] / 1e6 + t_out * price[1] / 1e6, 1

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.0"  # the connection closes after each answer, so a stream needs no length

        def log_message(self, *args):  # nothing about requests in the log
            pass

        def target(self):
            """Where the call goes: the path joined to the service's address. None, after answering 400, when the path does not start
            with / or the result would leave the service's scheme, host or port: the key goes there."""
            rest = self.path[len("/v1"):] if self.path.startswith("/v1") else self.path
            url = urllib.parse.urljoin(base + "/", rest.lstrip("/"))
            if self.path.startswith("/") and urllib.parse.urlsplit(url)[:2] == urllib.parse.urlsplit(base)[:2]:
                return url
            self.reply(400, {"error": {"message": "That path is not on the model service."}})
            return None

        def do_GET(self):
            url = self.target()
            if url:
                self.forward(url, None)

        def do_POST(self):
            body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
            url = self.target()
            if not url:
                return
            try:
                asked = json.loads(body or b"{}").get("messages") or []
                tokens_in = sum(len(m.get("content") or "") for m in asked if isinstance(m, dict)) // 4
            except (ValueError, AttributeError, TypeError):
                tokens_in = len(body) // 4
            held = tokens_in * price[0] / 1e6  # the question is billed once sent: held now, settled when the answer is in
            with lock:
                over = reached(total["usd"], a.cap)
                if not over:
                    total["usd"] += held
                    save(a.spend, total)
            if over:
                return self.reply(402, {"error": {"message": f"The spend cap of ${a.cap:g} for this run is reached."}})
            usage, chars, ok = {}, 0, False
            try:
                usage, chars, ok = self.forward(url, body)
            finally:
                usd, guessed = cost(usage, tokens_in, chars) if ok else (held, 1)  # a failed call counts its question
                add(usd - held, calls=1, guessed=guessed)

        def reply(self, code, obj):
            data = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(data)

        def forward(self, url, body):
            """Passes the call on and its answer back. Returns the usage and characters of text seen, and whether the answer began with 200."""
            usage, chars, plain, r, code = {}, 0, b"", None, None
            try:
                req = urllib.request.Request(url, data=body, method=self.command)
                req.add_header("Content-Type", "application/json")
                req.add_header("Accept", self.headers.get("Accept") or "application/json")
                if key:
                    req.add_header("Authorization", "Bearer " + key)
                try:
                    r = opener.open(req, timeout=120)  # as long as the phone waits for a word before it gives up
                except urllib.error.HTTPError as e:
                    r = e  # the app reacts to the status itself: 400, 401, 429 and so on
                code = getattr(r, "status", None) or r.code
                self.send_response(code)
                for h in ("Content-Type", "Retry-After"):
                    if r.headers.get(h):
                        self.send_header(h, r.headers[h])
                self.end_headers()
                for line in r:
                    self.wfile.write(line)  # raises once the phone hangs up; then the service is cut off below
                    self.wfile.flush()
                    if not line.startswith(b"data:"):
                        plain += line
                        continue
                    chunk = line[5:].strip()
                    if chunk and chunk != b"[DONE]":
                        try:
                            o = json.loads(chunk)
                        except ValueError:
                            continue
                        usage = o.get("usage") or usage
                        chars += sum(len((c.get("delta") or {}).get("content") or "") for c in o.get("choices") or [])
                if not chars and plain.strip():
                    try:
                        o = json.loads(plain)
                        usage = o.get("usage") or usage
                        chars = sum(len((c.get("message") or {}).get("content") or "") for c in o.get("choices") or [])
                    except (ValueError, AttributeError):
                        pass
                return usage, chars, code == 200
            except Exception as e:  # noqa: BLE001 — whatever it was, the phone gets 502 and the log only its kind, never its text
                print("call failed:", type(e).__name__, file=sys.stderr, flush=True)
                if r is None:
                    try:
                        self.reply(502, {"error": {"message": "The model service cannot be reached."}})
                    except OSError:
                        pass
                return usage, chars, code == 200  # a stream the phone left still costs what was sent
            finally:
                if r is not None:
                    r.close()

    class Server(ThreadingHTTPServer):
        def handle_error(self, request, client_address):  # never a traceback: it could hold a header
            print("request failed:", sys.exc_info()[0].__name__, file=sys.stderr, flush=True)

    server = Server(("127.0.0.1", a.port), Handler)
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
        try:
            s = spent(a.spend)
        except (OSError, ValueError, KeyError, TypeError):
            sys.exit(f"{a.spend} cannot be read")
        print(f"{s:.6f}")
        if a.cap is not None and reached(s, a.cap):
            sys.exit(1)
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
