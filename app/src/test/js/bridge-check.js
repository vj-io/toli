// Checks the page script assets/toli/bridge.js under node, against a stand-in for the object the WebView puts into the page.
// By hand: node app/src/test/js/bridge-check.js app/src/main/assets/toli/bridge.js
// BridgeScriptTest runs it with the unit tests when node is installed, and is skipped where it is not.
'use strict';
const fs = require('fs');
const assert = require('assert');
const source = fs.readFileSync(process.argv[2], 'utf8');
let checks = 0;
const check = (ok, what) => { assert.ok(ok, what); checks++; };

// Loads the script into a fresh window whose injected object is `native`, and returns that window.
const load = (native) => { global.window = native ? { toliBridge: native } : {}; new Function(source)(); return global.window; };

// A window without the injected object gets no toli.
check(!('toli' in load(null)), 'no toli without the injected object');

// What it posts, and how answers find their calls even out of order.
const sent = [];
const quiet = { postMessage: (m) => sent.push(m), onmessage: null };
const w = load(quiet);
check(!('toliBridge' in w), 'the injected object is removed from the page');
check(Object.isFrozen(w.toli), 'toli is frozen');
check(Object.getOwnPropertyDescriptor(w, 'toli').configurable, 'toli is a plain property, so that an app may declare its own');
const calls = [w.toli.remind('fee', new Date(5000), 'Fee due', undefined), w.toli.vibrate('200'), w.toli.cancelReminder(7), w.toli.vibrate(NaN), w.toli.share('Pay ₹450\nby Friday')];
assert.deepStrictEqual(sent, [
  '{"n":"1","op":"remind","args":["fee",5000,"Fee due",""]}',
  '{"n":"2","op":"vibrate","args":[200]}',
  '{"n":"3","op":"cancel","args":["7"]}',
  '{"n":"4","op":"vibrate","args":[null]}',
  '{"n":"5","op":"share","args":["Pay ₹450\\nby Friday"]}',
]); checks++;
['2 true', '1 false', '3 true', '4 false', '5 true'].forEach((data) => quiet.onmessage({ data }));

// A stand-in that answers like Toli's listener: no answer at all for a message over 2048 characters
// (it is refused before it is read, so there is no number to answer under), false for an id over 64, true otherwise. A share's first argument is its text, so it is true.
const posted = [];
const phone = {
  onmessage: null,
  postMessage: (m) => {
    posted.push(m);
    if (m.length > 2048) return;
    const o = JSON.parse(m);
    setTimeout(() => phone.onmessage({ data: o.n + ' ' + (o.op === 'share' || String(o.args[0]).length <= 64) }), 0);
  },
};
const toli = load(phone).toli;
const settles = (p) => Promise.race([p, new Promise((done) => setTimeout(() => done('never settled'), 500))]);
const control = String.fromCharCode(1);
Promise.all([
  Promise.all(calls),
  settles(toli.remind('fee', 5000, 't'.repeat(3000), 'x'.repeat(3000))),
  settles(toli.remind('i'.repeat(3000), 5000, 'Fee due', '')),
  settles(toli.remind('"'.repeat(64), 5000, control.repeat(60), control.repeat(200))),
  settles(toli.share('x'.repeat(3000))),
  settles(toli.share('"\n\\'.repeat(400))),
]).then(([answers, long, hugeId, escaped, longShare, escapedShare]) => {
  assert.deepStrictEqual(answers, [false, true, true, false, true]); checks++;
  check(long === true, 'a long title and text are cut and still arrive: ' + long);
  check(JSON.parse(posted[0]).args[2].length === 60 && JSON.parse(posted[0]).args[3].length === 200, 'title cut to 60, text to 200');
  check(hugeId === false, 'a message the phone would not read is answered false here: ' + hugeId);
  check(posted.length === 4, 'and it is not posted');
  check(escaped === true, 'the longest message that escaping can make still arrives: ' + escaped);
  check(longShare === true && JSON.parse(posted[2]).args[0].length === 1000, 'a long share is cut to 1000 and still arrives: ' + longShare);
  check(escapedShare === true, 'a share of 1000 quotes, line breaks and backslashes still arrives: ' + escapedShare);
  check(posted.every((m) => m.length <= 2048), 'nothing over 2048 characters is posted');
  console.log('bridge.js: ' + checks + ' checks passed');
}).catch((e) => { console.error(e.message); process.exit(1); });
