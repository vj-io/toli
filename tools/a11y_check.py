"""Runs app/src/main/assets/toli/a11y.js in headless Chromium, with the built-in stylesheet linked first in the head as every proof has it
(a copy pinned by A11yTest in core/src/test/resources/toli-base.css), on: the planted page of the phone test, a good page, a page of hard cases,
the three example apps that ship with Toli and the splitter test app. It checks what it read and writes the answers to core/src/test/resources/a11y-*.json,
where A11yTest judges them with the rules. Desktop Chromium, not Android WebView. Run: python tools/a11y_check.py (needs Playwright and its Chromium)."""
import glob, json, os, re, sys
from playwright.sync_api import sync_playwright

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
probe = open(os.path.join(root, "app/src/main/assets/toli/a11y.js")).read()
css = open(os.path.join(root, "core/src/test/resources/toli-base.css")).read()

def page(body): return {"index.html": '<!doctype html><html lang="en"><head><meta name="viewport" content="width=device-width, initial-scale=1"></head><body>' + body + "</body></html>"}

pages = {
    # The phone test's planted fault. toli.css gives buttons min-height 44px and the accent colour, so both are undone first.
    "planted": page('<button data-testid="save-btn" style="min-height:0;height:24px;font-size:10px;color:#bbb;background:#fff">Save</button>'),
    # Plain controls as toli.css draws them.
    "good": page('<label for="amount">Amount</label><input id="amount" data-testid="amount" inputmode="decimal"><button data-testid="save-btn">Save</button>'),
    "hard": page(
        '<button data-testid="on-gradient" style="min-height:48px;font-size:16px;color:#fff;background:linear-gradient(#000,#333);border:0">Go</button>'
        '<button data-testid="oklch" style="min-height:48px;font-size:16px;color:oklch(0.3 0 0);background:#fff;border:0">Go</button>'
        '<button data-testid="icon" aria-label="Delete" style="width:48px;height:48px;border:0;background:#fff"><svg width="20" height="20"></svg></button>'
        '<input data-testid="nameless" style="min-height:48px;font-size:16px;color:#000;background:#fff">'
        '<button data-testid="hidden" style="display:none">Hidden</button>'
        '<div aria-hidden="true"><button data-testid="aria-hidden">X</button></div>'
        '<div style="background:rgba(0,0,0,0.5)"><button data-testid="see-through" style="min-height:48px;font-size:16px;color:#000;background:transparent;border:0">Ok</button></div>'),
}
# Apps a model built: the last version in each example job, and the splitter of the on-phone tests.
for f in sorted(glob.glob(os.path.join(root, "app/src/main/assets/examples/jobs/*.jsonl"))):
    last = [e for e in (json.loads(l)["event"] for l in open(f)) if e["t"] in ("built", "edited")][-1]
    pages["example-" + os.path.basename(f)[:8]] = last["bundle"]["files"]
split = os.path.join(root, "app/src/androidTest/assets/splitter")
pages["splitter"] = {n: open(os.path.join(split, n)).read() for n in os.listdir(split)}

def styled(files):  # as BaseStyle.styled: a link to toli.css first in the head
    html = re.sub(r"(<head(\s[^>]*)?>)", r'\1<link rel="stylesheet" href="toli.css">', files["index.html"], count=1, flags=re.I)
    return {**files, "index.html": html, "toli.css": css}

out = {}
with sync_playwright() as p:
    b = p.chromium.launch()
    pg = b.new_page(viewport={"width": 393, "height": 851}, device_scale_factor=2.75, color_scheme="light")
    pg.on("pageerror", lambda e: print("pageerror", e))
    now = {}
    kind = lambda u: "text/css" if u.endswith(".css") else "application/javascript" if u.endswith(".js") else "text/html; charset=utf-8"
    pg.route("**/*", lambda r: r.fulfill(body=now.get(r.request.url.split("?")[0].split("/")[-1] or "index.html", ""), content_type=kind(r.request.url.split("?")[0])))
    for name, files in pages.items():
        now.clear(); now.update(styled(files))
        print(name, flush=True)
        pg.goto("http://toli.test/index.html", timeout=10000)
        out[name] = pg.evaluate(probe)
    b.close()

def el(page, id): return next(e for e in out[page]["els"] if e["id"] == id)

assert out["planted"]["dpr"] == 2.75, out["planted"]["dpr"]
s = el("planted", "save-btn"); assert (s["h"], s["font"], s["fg"], s["bg"], s["name"]) == (24, 10, [187, 187, 187, 1], [[255, 255, 255, 1]], "Save"), s
assert [e["id"] for e in out["good"]["els"]] == ["amount", "save-btn"], out["good"]
assert el("good", "amount")["name"] == "Amount" and el("good", "save-btn")["h"] == 44 and el("good", "save-btn")["bg"] == [[15, 118, 110, 1]], out["good"]
ids = [e["id"] for e in out["hard"]["els"]]
assert "hidden" not in ids and "aria-hidden" not in ids, ids
assert el("hard", "on-gradient")["bg"] is None and el("hard", "oklch")["fg"] is None
assert el("hard", "icon")["name"] == "Delete" and el("hard", "icon")["text"] is False
assert el("hard", "nameless")["name"] == ""
assert el("hard", "see-through")["bg"] == [[0, 0, 0, 0.5], [248, 250, 252, 1]], el("hard", "see-through")
for name in ("planted", "good", "hard"):
    with open(os.path.join(root, f"core/src/test/resources/a11y-{name}.json"), "w") as f: json.dump(out[name], f, indent=1)
with open(os.path.join(root, "core/src/test/resources/a11y-apps.json"), "w") as f: json.dump({k: v for k, v in out.items() if k not in ("planted", "good", "hard")}, f, indent=1)
print("ok", {k: len(v["els"]) for k, v in out.items()})
