// The Prover's eyes inside the page. Runs before any script of the app and is called from WebAppDriver only.
(() => {
  'use strict';
  const log = window.toliLog;
  delete window.toliLog;
  const style = window.getComputedStyle.bind(window);
  const squash = (s) => (s || '').replace(/\s+/g, ' ').trim();
  const short = (s) => { s = squash(s); return s.length > 60 ? s.slice(0, 59) + '…' : s; };

  // An app may hide its own errors with window.onerror, so they are also reported from here.
  const say = (message, file, line) => log && log.postMessage(JSON.stringify({ message: String(message), file: file || '', line: line || 0 }));
  addEventListener('error', (e) => { if (e.message) say(e.message, e.filename, e.lineno); }, true);
  addEventListener('unhandledrejection', (e) => {
    const r = e.reason;
    say('Uncaught (in promise) ' + (r instanceof Error ? r.name + ': ' + r.message : typeof r === 'object' ? '#<' + (r && r.constructor && r.constructor.name || 'Object') + '>' : r));
  }, true);

  let touches = 0, clicks = 0;
  addEventListener('pointerup', (e) => { if (e.isTrusted) touches++; }, true);
  addEventListener('click', (e) => { if (e.isTrusted) clicks++; }, true);

  // The browser itself can refuse to submit a form. The person sees a small bubble; the check would only see that nothing happened.
  let refused = '';
  addEventListener('invalid', (e) => { refused = 'The form refused “' + (e.target.getAttribute('data-testid') || e.target.name || e.target.type) + '”: ' + short(e.target.validationMessage); }, true);
  addEventListener('submit', () => { refused = ''; }, true);

  const all = (id) => [...document.querySelectorAll('[data-testid]')].filter((e) => e.getAttribute('data-testid') === id);
  const find = (target) => {
    const exact = all(target)[0];
    const m = /^(.*)#(\d+)$/.exec(target);
    return exact || (m ? all(m[1])[+m[2]] : undefined);
  };

  // The part of [el] a person can see. With strict = false, parts that scrolling would bring into view count too.
  const seen = (el, strict) => {
    if (!el.checkVisibility({ opacityProperty: true, visibilityProperty: true })) return null;
    const r = el.getBoundingClientRect();
    let x = [r.left, r.right], y = [r.top, r.bottom];
    const cut = (a, lo, hi, scrolls) => {
      const c = [Math.max(a[0], lo), Math.min(a[1], hi)];
      return c[1] - c[0] >= 1 ? c : scrolls && hi - lo >= 1 ? [lo, hi] : null;
    };
    const scrolls = (o) => !strict && (o === 'auto' || o === 'scroll');
    let fixed = false, absolute = false;
    for (let n = el; n && n !== document.body && n !== document.documentElement; n = n.parentElement) {
      const own = style(n).position;
      if (own === 'fixed') { fixed = true; break; }
      if (own === 'absolute') absolute = true;
      const p = n.parentElement;
      if (!p || p === document.body || p === document.documentElement) break;
      const s = style(p);
      if (absolute && s.position === 'static' && s.transform === 'none') continue; // not its containing block, so it does not clip
      absolute = false;
      const b = p.getBoundingClientRect();
      if (s.overflowX !== 'visible' && !(x = cut(x, b.left, b.right, scrolls(s.overflowX)))) return null;
      if (s.overflowY !== 'visible' && !(y = cut(y, b.top, b.bottom, scrolls(s.overflowY)))) return null;
    }
    const root = style(document.documentElement), page = root.overflowY === 'visible' && document.body ? style(document.body) : root;
    const free = !strict && !fixed;
    const e = document.documentElement;
    const canX = free && page.overflowX !== 'hidden' && page.overflowX !== 'clip';
    const canY = free && page.overflowY !== 'hidden' && page.overflowY !== 'clip';
    x = canX ? cut(x, -scrollX, e.scrollWidth - scrollX) : cut(x, 0, innerWidth);
    y = canY ? cut(y, -scrollY, e.scrollHeight - scrollY) : cut(y, 0, innerHeight);
    return x && y ? { x, y } : null;
  };

  // Says what lies over the element: the test id under the finger, or else the text of the whole layer.
  const name = (hit, layer) => {
    const id = hit.closest('[data-testid]');
    if (id && layer.contains(id)) return '“' + id.getAttribute('data-testid') + '”';
    const text = short(layer.getAttribute('aria-label') || layer.innerText);
    return text ? 'a layer that says “' + text + '”' : 'another element (' + layer.tagName.toLowerCase() + (layer.id ? '#' + layer.id : layer.classList[0] ? '.' + layer.classList[0] : '') + ')';
  };

  // What a finger would aim at: the element, or the label that stands in for a styled checkbox or radio button.
  const aim = (el) => {
    if (!el.matches('input[type=checkbox], input[type=radio], input[type=file]')) return el;
    const r = el.getBoundingClientRect();
    return seen(el, false) && r.width >= 12 && r.height >= 12 ? el : [...el.labels].find((l) => seen(l, false)) || el;
  };
  const off = (el) => el.matches(':disabled') || !!el.closest('[inert]') || !!el.closest('[aria-disabled="true"]');

  const point = (el) => {
    if (off(el)) return { s: 'disabled' };
    const t = aim(el);
    if (!seen(t, false)) return { s: 'hidden' };
    const r = t.getBoundingClientRect();
    if (r.width < 12 || r.height < 12) return { s: 'small', w: Math.round(r.width), h: Math.round(r.height) };
    const look = () => {
      const v = seen(t, true);
      if (!v) return { s: 'hidden' };
      const x = (v.x[0] + v.x[1]) / 2, y = (v.y[0] + v.y[1]) / 2;
      const hit = document.elementFromPoint(x, y);
      const label = hit && hit.closest('label');
      const vv = window.visualViewport;
      if (hit && (t.contains(hit) || (label && label.control === el))) {
        return { s: 'ok', x: (x - vv.offsetLeft) / vv.width, y: (y - vv.offsetTop) / vv.height };
      }
      if (!hit || hit.contains(t)) return { s: 'through' };
      let layer = hit;
      while (layer.parentElement && !layer.parentElement.contains(t)) layer = layer.parentElement;
      return { s: 'covered', by: name(hit, layer) };
    };
    const first = look();
    if (first.s === 'ok') return first;
    t.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
    return look();
  };

  const PICKERS = ['date', 'time', 'datetime-local', 'month', 'week', 'color', 'range'];
  const FIELD = 'input:not([type=checkbox]):not([type=radio]):not([type=button]):not([type=submit]):not([type=reset]):not([type=file]), textarea, [contenteditable=""], [contenteditable="true"], [contenteditable="plaintext-only"]';
  const field = (el) => el.matches(FIELD) ? el : el.querySelector(FIELD);
  const valueOf = (el) => el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement || el instanceof HTMLProgressElement || el instanceof HTMLMeterElement ? String(el.value)
    : el instanceof HTMLSelectElement ? (el.selectedOptions[0] ? el.selectedOptions[0].label : '') : el.innerText;
  // The app may have replaced the value property, so the browser's own setter is used.
  const put = (el, value) => {
    const proto = el instanceof HTMLSelectElement ? HTMLSelectElement : el instanceof HTMLTextAreaElement ? HTMLTextAreaElement : HTMLInputElement;
    Object.getOwnPropertyDescriptor(proto.prototype, 'value').set.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
  };
  const key = (el, type) => el.dispatchEvent(new KeyboardEvent(type, { key: 'Unidentified', keyCode: 229, which: 229, bubbles: true, cancelable: true, composed: true }));
  const same = (a, b) => squash(a).toLowerCase() === squash(b).toLowerCase();
  let typed = null;

  const api = {
    boot: Math.random(),
    state: () => ({ boot: api.boot, touches, clicks }),
    opened: () => {
      const n = performance.getEntriesByType('navigation')[0];
      return { host: location.host, ms: document.readyState === 'complete' && n ? n.loadEventEnd : 0 };
    },
    point: (target) => { const el = find(target); return el ? point(el) : { s: 'missing' }; },
    read: (target) => {
      const el = find(target);
      return !el ? { s: document.readyState === 'complete' ? 'missing' : 'loading' } : !seen(el, false) ? { s: el.checkVisibility() && !el.children.length && !squash(valueOf(el)) ? 'empty' : 'hidden' } // an empty line has no height
        : { s: 'ok', text: squash(valueOf(el)).slice(0, 2000) };
    },
    // What a page does not show can only be said when it is complete.
    count: (target) => document.readyState === 'complete' ? all(target).filter((e) => seen(e, false)).length : null,
    // Where to tap before typing. Fields that would open a picker of the phone are set directly and need no tap.
    field: (target) => {
      const el = find(target), f = el && field(el);
      if (!el) return { s: 'missing' };
      if (!f) return { s: 'nofield' };
      if (f.readOnly) return { s: 'readonly' };
      return { ...point(f), picker: PICKERS.includes(f.type), lines: f instanceof HTMLTextAreaElement || f.isContentEditable };
    },
    pick: (target, text) => { const f = field(find(target)); put(f, text); return { value: f.value }; },
    // Replaces the text one character at a time, as a keyboard does. The result is read with typed().
    type: (target, text) => {
      const f = field(find(target));
      if (document.activeElement !== f) f.focus();
      if (f.select) f.select(); else getSelection().selectAllChildren(f);
      typed = null;
      (async () => {
        if (valueOf(f) && !text) { key(f, 'keydown'); document.execCommand('delete'); key(f, 'keyup'); }
        let n = 0;
        for (const c of text) {
          const at = document.activeElement; // the app may move on to the next box by itself
          if (!at || !at.matches(FIELD)) break;
          key(at, 'keydown');
          // execCommand skips this event, and apps filter keys with it.
          if (at.dispatchEvent(new InputEvent('beforeinput', { inputType: 'insertText', data: c, bubbles: true, cancelable: true, composed: true }))) document.execCommand('insertText', false, c);
          key(at, 'keyup');
          n++;
          await null;
        }
        typed = { done: [...text].slice(0, n).join(''), lost: n < [...text].length, value: squash(valueOf(f)) };
      })();
    },
    typed: () => typed,
    refused: () => refused,
    // The words on the page, for whoever repairs the app. When they are too many, messages come first.
    words: () => {
      const all = squash(document.body && document.body.innerText);
      const told = all.length <= 400 ? [] : [...document.querySelectorAll('[role=alert], [role=status], [role=dialog], [aria-live], dialog[open], output')].filter((e) => seen(e, false)).map((e) => squash(e.innerText)).filter(Boolean);
      return [...new Set(told), all].join(' | ').slice(0, 400).replace(/[\uD800-\uDBFF]$/, '');
    },
    leave: () => { if (document.activeElement && document.activeElement !== document.body) document.activeElement.blur(); },
    // Sets a list directly, or says which checkbox, radio button or choice to tap.
    choose: (target, value) => {
      const el = find(target);
      if (!el) return { s: 'missing' };
      const list = el.matches('select') ? el : el.querySelector('select');
      if (list) {
        if (off(list)) return { s: 'disabled' };
        if (!seen(list, false)) return { s: 'hidden' };
        const o = [...list.options].find((o) => o.value === value) || [...list.options].find((o) => same(o.label, value));
        if (!o) return { s: 'nochoice', has: [...list.options].map((o) => short(o.label)).filter(Boolean).slice(0, 8).join(', ') };
        if (o.disabled) return { s: 'disabled' };
        list.focus();
        put(list, o.value);
        return { s: 'done' };
      }
      const set = /^(true|on|yes|checked|1)$/i.test(value) ? true : /^(false|off|no|unchecked|0)$/i.test(value) ? false : null;
      const named = (e) => e.value === value || (e.labels && [...e.labels].some((l) => same(l.innerText, value))) || same(e.getAttribute('aria-label') || e.innerText, value);
      const id = /^(.*)#\d+$/.test(target) && !all(target).length ? null : target;
      const BOX = 'input[type=checkbox], input[type=radio]';
      const own = (id ? all(id) : [el]).flatMap((e) => e.matches(BOX) ? [e] : [...e.querySelectorAll(BOX + ', button, [role=option], [role=radio], [role=tab], [role=checkbox], [role=switch]')]);
      if (!own.length && set === null) return { s: 'nochoice', has: '' };
      const one = own.find(named) || (set !== null && (own.length ? own[0] : el));
      if (!one) return { s: 'nochoice', has: own.map((e) => short((e.labels && e.labels[0] && e.labels[0].innerText) || e.innerText || e.value)).filter(Boolean).slice(0, 8).join(', ') };
      const on = one.matches(BOX) ? one.checked : one.getAttribute('aria-checked') === 'true' || one.getAttribute('aria-selected') === 'true' || one.getAttribute('aria-pressed') === 'true';
      return on === (set === null || named(one) ? true : set) ? { s: 'done' } : point(one);
    },
  };
  Object.defineProperty(window, '__toli', { value: Object.freeze(api) });
})();
