// Runs before any script of a generated app. Gives it window.toli with four calls: vibrate, remind, cancelReminder and share.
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
  // The phone cuts title and text to 60 and 200 characters, shared text to 1000, and does not read a message over 2048 (Bridge.kt).
  // Cut here too, so that a long note still arrives, and answer false here for what the phone would not read, so that no promise waits forever.
  const call = (op, ...args) => new Promise((done) => {
    const id = String(++n);
    const message = JSON.stringify({ n: id, op, args });
    if (message.length > 2048) return done(false);
    waiting.set(id, done);
    native.postMessage(message);
  });
  // A plain property, so that an app may still declare its own const toli = window.toli. The lock is on the phone, not here.
  window.toli = Object.freeze({
    vibrate: (ms) => call('vibrate', Number(ms)),
    remind: (id, whenMs, title, text) => call('remind', String(id), Number(whenMs), String(title ?? '').slice(0, 60), String(text ?? '').slice(0, 200)),
    cancelReminder: (id) => call('cancel', String(id)),
    share: (text) => call('share', String(text ?? '').slice(0, 1000)),
  });
})();
