"""Checks probe.js choose() in headless Chromium: "10" picks the option labelled "10%" (value 0.10), exact values still win,
and two options with the same number pick nothing. 
Run: python tools/probe_select_check.py app/src/main/assets/toli/probe.js (needs Playwright and its Chromium)."""
import sys
from playwright.sync_api import sync_playwright

probe = open(sys.argv[1]).read()
page_html = """<!doctype html><select id="tip"><option value="0">0%</option><option value="0.10">10%</option>
<option value="0.15">15%</option><option value="0.20">20%</option></select>
<select id="pay"><option value="10">Ten</option><option value="x">10%</option></select>
<select id="two"><option value="a">10%</option><option value="b">₹10</option></select>"""
with sync_playwright() as p:
    b = p.chromium.launch(); pg = b.new_page(); pg.add_init_script(probe); pg.on('pageerror', lambda e: print('pageerror', e)); pg.route('http://toli.test/', lambda r: r.fulfill(body=page_html, content_type='text/html; charset=utf-8')); pg.goto('http://toli.test/')
    r = pg.evaluate("[__toli.choose('tip', '10'), document.getElementById('tip').value, __toli.choose('tip', '15'), document.getElementById('tip').value]")
    print('tip', r); assert r[0]['s'] == 'done' and r[1] == '0.10' and r[3] == '0.15', r
    r = pg.evaluate("[__toli.choose('pay', '10'), document.getElementById('pay').value]")
    print('pay', r); assert r[1] == '10', r  # an exact value comes first
    r = pg.evaluate("__toli.choose('two', '10')")
    print('two', r); assert r['s'] == 'nochoice', r  # two options with the number 10: none is guessed
    r = pg.evaluate("__toli.choose('tip', '12')")
    print('tip 12', r); assert r['s'] == 'nochoice', r
    b.close()
print('ok')
