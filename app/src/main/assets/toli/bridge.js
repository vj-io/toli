// Runs before any script of a generated app. Gives it window.toli with three calls: vibrate, remind and cancelReminder.
// The phone checks every call and asks the owner first. This only carries the calls and their answers, true or false.
(() => {
  'use strict';
  const native = window.toliBridge;
  delete window.toliBridge;
  if (!native) return;
  const waiting = new Map();
  let n = 0;
  native.onmessage = (e) => {
    const [id, ok] = String(e.data).split(' ');
    const done = waiting.get(id);
    waiting.delete(id);
    if (done) done(ok === 'true');
  };
  const call = (op, ...args) => new Promise((done) => {
    const id = String(++n);
    waiting.set(id, done);
    native.postMessage(JSON.stringify({ n: id, op, args }));
  });
  // A plain property, so that an app may still declare its own const toli = window.toli. The lock is on the phone, not here.
  window.toli = Object.freeze({
    vibrate: (ms) => call('vibrate', Number(ms)),
    remind: (id, whenMs, title, text) => call('remind', String(id), Number(whenMs), String(title ?? ''), String(text ?? '')),
    cancelReminder: (id) => call('cancel', String(id)),
  });
})();
