"""Runs app/src/main/assets/toli/a11y.js in headless Chromium on the planted page of the phone test, a good page and a page of hard cases,
checks what it read, and writes the answers to core/src/test/resources/a11y-*.json, where A11yTest judges them with the rules.
Desktop Chromium, not Android WebView. Run: python tools/a11y_check.py (needs Playwright and its Chromium)."""
import json, os, sys
from playwright.sync_api import sync_playwright

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
probe = open(os.path.join(root, "app/src/main/assets/toli/a11y.js")).read()
head = '<!doctype html><html lang="en"><head><meta name="viewport" content="width=device-width, initial-scale=1"></head><body style="margin:16px;background:#f8fafc;font-family:sans-serif">'
pages = {
    # The phone test's planted fault: height 24px, font 10px, #bbb on white.
    "planted": head + '<button data-testid="save-btn" style="height:24px;font-size:10px;color:#bbb;background:#fff;border:0">Save</button>',
    # The same controls as toli.css draws them.
    "good": head + '<label for="amount" style="display:block;font-size:14px;color:#475569">Amount</label>'
        '<input id="amount" data-testid="amount" style="display:block;min-height:44px;padding:10px 12px;font-size:16px;color:#0f172a;background:#fff;border:1px solid #cbd5e1">'
        '<button data-testid="save-btn" style="min-height:44px;padding:10px 16px;font-size:16px;font-weight:600;color:#fff;background:#0f766e;border:0">Save</button>',
    "hard": head +
        '<button data-testid="on-gradient" style="min-height:48px;font-size:16px;color:#fff;background:linear-gradient(#000,#333);border:0">Go</button>'
        '<button data-testid="oklch" style="min-height:48px;font-size:16px;color:oklch(0.3 0 0);background:#fff;border:0">Go</button>'
        '<button data-testid="icon" aria-label="Delete" style="width:48px;height:48px;border:0;background:#fff"><svg width="20" height="20"></svg></button>'
        '<input data-testid="nameless" style="min-height:48px;font-size:16px;color:#000;background:#fff">'
        '<button data-testid="hidden" style="display:none">Hidden</button>'
        '<div aria-hidden="true"><button data-testid="aria-hidden">X</button></div>'
        '<div style="background:rgba(0,0,0,0.5)"><button data-testid="see-through" style="min-height:48px;font-size:16px;color:#000;background:transparent;border:0">Ok</button></div>',
}
out = {}
with sync_playwright() as p:
    b = p.chromium.launch()
    pg = b.new_page(viewport={"width": 393, "height": 851}, device_scale_factor=2.75)
    pg.on("pageerror", lambda e: sys.exit(f"pageerror {e}"))
    for name, html in pages.items():
        pg.set_content(html)
        out[name] = pg.evaluate(probe)
    b.close()

def el(page, id): return next(e for e in out[page]["els"] if e["id"] == id)

assert out["planted"]["dpr"] == 2.75, out["planted"]["dpr"]
s = el("planted", "save-btn"); assert (s["h"], s["font"], s["fg"], s["bg"], s["name"]) == (24, 10, [187, 187, 187, 1], [[255, 255, 255, 1]], "Save"), s
assert [e["id"] for e in out["good"]["els"]] == ["amount", "save-btn"], out["good"]
assert el("good", "amount")["name"] == "Amount" and el("good", "save-btn")["h"] >= 44
ids = [e["id"] for e in out["hard"]["els"]]
assert "hidden" not in ids and "aria-hidden" not in ids, ids
assert el("hard", "on-gradient")["bg"] is None and el("hard", "oklch")["fg"] is None
assert el("hard", "icon")["name"] == "Delete" and el("hard", "icon")["text"] is False
assert el("hard", "nameless")["name"] == ""
assert el("hard", "see-through")["bg"] == [[0, 0, 0, 0.5], [248, 250, 252, 1]], el("hard", "see-through")
for name, answer in out.items():
    with open(os.path.join(root, f"core/src/test/resources/a11y-{name}.json"), "w") as f: json.dump(answer, f, indent=1)
print("ok", {k: len(v["els"]) for k, v in out.items()})
