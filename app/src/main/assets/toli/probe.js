// The Prover's eyes inside the page. Runs before any script of the app and is called from WebAppDriver only, under a name that is new for each of its web views.
(() => {
  'use strict';
  // An app can put its own versions of the browser's functions in place, and so make a hidden "0" look like a visible "4321.5".
  // So everything used below is taken here, before any code of the app runs. Later nothing is looked up on an object of the page:
  // no methods or properties of elements, prototypes or arrays, and no for-of, spread or destructuring (they ask the array for its iterator).
  const bound = Function.prototype.bind.bind(Function.prototype.call); // bound(f)(self, a, b) is f.call(self, a, b), without asking for "call" again
  const describe = Object.getOwnPropertyDescriptor;
  const take = (o, name) => { const d = describe(o, name); return bound(d.get || d.value); };
  // [name] from the first of [types] that the element is one of. Undefined when it is none of them, as when a property is missing.
  const of = (name, ...types) => {
    const gets = types.map((t) => take(t.prototype, name));
    return (el, a, b) => { for (let i = 0; i < gets.length; i++) { try { return gets[i](el, a, b); } catch (_) { /* another type */ } } };
  };
  const win = window, doc = document, loc = location, perf = performance, vv = take(win, 'visualViewport')(win);
  const { Event, KeyboardEvent, InputEvent, Error, String: text, JSON: { stringify } } = win, bareList = Object.setPrototypeOf;
  const { max, min, round, random } = Math;
  const { slice, toLowerCase: lower, trim, charCodeAt } = String.prototype;
  const cut = bound(slice), low = bound(lower), bare = bound(trim), code = bound(charCodeAt);
  const exec = bound(RegExp.prototype.exec); // with a regular expression made here, exec asks the page for nothing
  const N = Node.prototype, E = Element.prototype, D = Document.prototype, R = DOMRectReadOnly.prototype;
  const parent = take(N, 'parentElement'), contains = take(N, 'contains');
  const attr = take(E, 'getAttribute'), matches = take(E, 'matches'), closest = take(E, 'closest'), query = take(E, 'querySelector'), queryIn = take(E, 'querySelectorAll');
  const visible = take(E, 'checkVisibility'), rect = take(E, 'getBoundingClientRect'), scrollTo = take(E, 'scrollIntoView'), kids = take(E, 'childElementCount');
  const tag = take(E, 'localName'), idOf = take(E, 'id'), classes = take(E, 'classList'), wide = take(E, 'scrollWidth'), high = take(E, 'scrollHeight');
  const inner = of('innerText', HTMLElement), editable = of('isContentEditable', HTMLElement);
  const queryAll = take(D, 'querySelectorAll'), byId = take(D, 'getElementById'), at = take(D, 'elementFromPoint'), active = take(D, 'activeElement');
  const body = take(D, 'body'), root = take(D, 'documentElement'), ready = take(D, 'readyState'), command = take(D, 'execCommand');
  const left = take(R, 'left'), right = take(R, 'right'), top = take(R, 'top'), bottom = take(R, 'bottom'), width = take(R, 'width'), height = take(R, 'height');
  const computed = take(win, 'getComputedStyle'), style = (el) => computed(win, el), css = take(CSSStyleDeclaration.prototype, 'getPropertyValue');
  const scrollX = take(win, 'scrollX'), scrollY = take(win, 'scrollY'), innerW = take(win, 'innerWidth'), innerH = take(win, 'innerHeight');
  const vvLeft = take(VisualViewport.prototype, 'offsetLeft'), vvTop = take(VisualViewport.prototype, 'offsetTop');
  const vvWidth = take(VisualViewport.prototype, 'width'), vvHeight = take(VisualViewport.prototype, 'height');
  const selection = take(win, 'getSelection'), selectAll = take(Selection.prototype, 'selectAllChildren');
  const entries = take(Performance.prototype, 'getEntriesByType'), loaded = take(PerformanceNavigationTiming.prototype, 'loadEventEnd');
  const fire = take(EventTarget.prototype, 'dispatchEvent'), listen = take(EventTarget.prototype, 'addEventListener');
  const target = take(Event.prototype, 'target');
  const size = of('length', NodeList, HTMLCollection), control = of('control', HTMLLabelElement), label = of('label', HTMLOptionElement);
  const value = of('value', HTMLInputElement, HTMLTextAreaElement, HTMLProgressElement, HTMLMeterElement), chosen = of('selectedOptions', HTMLSelectElement);
  const options = of('options', HTMLSelectElement), optionValue = of('value', HTMLOptionElement), optionOff = of('disabled', HTMLOptionElement);
  const boxValue = of('value', HTMLInputElement, HTMLButtonElement), labels = of('labels', HTMLInputElement, HTMLButtonElement);
  const checked = of('checked', HTMLInputElement), kind = of('type', HTMLInputElement), readOnly = of('readOnly', HTMLInputElement, HTMLTextAreaElement);
  const pickText = of('select', HTMLInputElement, HTMLTextAreaElement), focus = of('focus', HTMLElement, SVGElement), blur = of('blur', HTMLElement, SVGElement);
  const setInput = bound(describe(HTMLInputElement.prototype, 'value').set), setList = bound(describe(HTMLSelectElement.prototype, 'value').set);
  const fieldName = of('name', HTMLInputElement, HTMLSelectElement, HTMLTextAreaElement, HTMLButtonElement);
  const fieldType = of('type', HTMLInputElement, HTMLSelectElement, HTMLTextAreaElement, HTMLButtonElement);
  const warning = of('validationMessage', HTMLInputElement, HTMLSelectElement, HTMLTextAreaElement, HTMLButtonElement);
  const errorText = of('message', ErrorEvent), errorFile = of('filename', ErrorEvent), errorLine = of('lineno', ErrorEvent), reason = of('reason', PromiseRejectionEvent);
  const isTrusted = (e) => e.isTrusted; // an own property of each event that nothing can replace

  // Lists without the methods of Array, which the page may have replaced.
  const list = () => bareList([], null);
  const filter = (from, keep) => {
    const out = list();
    if (!from) return out;
    const n = size(from);
    for (let i = 0, end = n === undefined ? from.length : n; i < end; i++) if (keep(from[i])) out[out.length] = from[i];
    return out;
  };
  const every = () => true;
  const map = (from, f) => { const all = filter(from, every), out = list(); for (let i = 0; i < all.length; i++) out[i] = f(all[i]); return out; };
  const join = (from, between, limit) => { let s = ''; for (let i = 0; i < from.length && i < limit; i++) s += (i ? between : '') + from[i]; return s; };

  // Spaces as \s counts them, without a regular expression: replace() would ask the page how to match.
  const space = (c) => (c <= ' ' || c >= '\xa0') && bare(c) === '';
  const squash = (s) => {
    s = s || '';
    let out = '';
    for (let i = 0, from = 0; i <= s.length; i++) if (i === s.length || space(s[i])) { if (i > from) out += (out && ' ') + cut(s, from, i); from = i + 1; }
    return out;
  };
  const short = (s) => { s = squash(s); return s.length > 60 ? cut(s, 0, 59) + '…' : s; };

  const log = win.toliLog;
  delete win.toliLog;
  const post = log && log.postMessage;
  // An app may hide its own errors with window.onerror, so they are also reported from here.
  const say = (message, file, line) => post && bound(post)(log, stringify({ __proto__: null, message: text(message), file: file || '', line: line || 0 }));
  listen(win, 'error', (e) => { const m = errorText(e); if (m) say(m, errorFile(e), errorLine(e)); }, true);
  listen(win, 'unhandledrejection', (e) => {
    const r = reason(e);
    say('Uncaught (in promise) ' + (r instanceof Error ? r.name + ': ' + r.message : typeof r === 'object' ? '#<' + (r && r.constructor && r.constructor.name || 'Object') + '>' : r));
  }, true);

  let touches = 0, clicks = 0;
  listen(win, 'pointerup', (e) => { if (isTrusted(e)) touches++; }, true);
  listen(win, 'click', (e) => { if (isTrusted(e)) clicks++; }, true);

  // The browser itself can refuse to submit a form. The person sees a small bubble; the check would only see that nothing happened.
  let refused = '';
  listen(win, 'invalid', (e) => { if (!isTrusted(e)) return; const t = target(e); refused = 'The form refused “' + (attr(t, 'data-testid') || fieldName(t) || fieldType(t)) + '”: ' + short(warning(t)); }, true);
  listen(win, 'submit', () => { refused = ''; }, true);

  const all = (id) => filter(queryAll(doc, '[data-testid]'), (e) => attr(e, 'data-testid') === id);
  const ROW = /^(.*)#(\d+)$/;
  // A test id names an element. Small models sometimes give it only an id, so a plain name may also be an id.
  // "item#2" is the second element with the test id "item"; rows need test ids.
  const find = (target) => {
    const exact = all(target)[0];
    if (exact) return exact;
    const m = exec(ROW, target);
    return m ? all(m[1])[m[2] - 1] : byId(doc, target) || undefined;
  };
  const group = (target) => { const g = all(target); if (g.length) return g; const one = list(), el = byId(doc, target); if (el) one[0] = el; return one; };

  const box = (el) => { const r = rect(el); return { __proto__: null, left: left(r), right: right(r), top: top(r), bottom: bottom(r), width: width(r), height: height(r) }; };
  const SEEN = Object.freeze({ __proto__: null, opacityProperty: true, visibilityProperty: true });
  // The part of [el] a person can see. With strict = false, parts that scrolling would bring into view count too.
  const seen = (el, strict) => {
    if (!visible(el, SEEN)) return null;
    const r = box(el);
    let x = [r.left, r.right], y = [r.top, r.bottom];
    const clip = (a, lo, hi, scrolls) => {
      const c = [max(a[0], lo), min(a[1], hi)];
      return c[1] - c[0] >= 1 ? c : scrolls && hi - lo >= 1 ? [lo, hi] : null;
    };
    const scrolls = (o) => !strict && (o === 'auto' || o === 'scroll');
    const page = root(doc), main = body(doc);
    let fixed = false, absolute = false;
    for (let n = el; n && n !== main && n !== page; n = parent(n)) {
      const own = css(style(n), 'position');
      if (own === 'fixed') { fixed = true; break; }
      if (own === 'absolute') absolute = true;
      const p = parent(n);
      if (!p || p === main || p === page) break;
      const s = style(p);
      if (absolute && css(s, 'position') === 'static' && css(s, 'transform') === 'none') continue; // not its containing block, so it does not clip
      absolute = false;
      const b = box(p), ox = css(s, 'overflow-x'), oy = css(s, 'overflow-y');
      if (ox !== 'visible' && !(x = clip(x, b.left, b.right, scrolls(ox)))) return null;
      if (oy !== 'visible' && !(y = clip(y, b.top, b.bottom, scrolls(oy)))) return null;
    }
    const outer = style(page), whole = css(outer, 'overflow-y') === 'visible' && main ? style(main) : outer;
    const free = !strict && !fixed;
    const canX = free && css(whole, 'overflow-x') !== 'hidden' && css(whole, 'overflow-x') !== 'clip';
    const canY = free && css(whole, 'overflow-y') !== 'hidden' && css(whole, 'overflow-y') !== 'clip';
    x = canX ? clip(x, -scrollX(win), wide(page) - scrollX(win)) : clip(x, 0, innerW(win));
    y = canY ? clip(y, -scrollY(win), high(page) - scrollY(win)) : clip(y, 0, innerH(win));
    return x && y ? { __proto__: null, x, y } : null;
  };
  const shown = (e) => !!seen(e, false);

  // Says what lies over the element: the test id under the finger, or else the text of the whole layer.
  const name = (hit, layer) => {
    const id = closest(hit, '[data-testid]');
    if (id && contains(layer, id)) return '“' + attr(id, 'data-testid') + '”';
    const said = short(attr(layer, 'aria-label') || inner(layer));
    const first = classes(layer)[0];
    return said ? 'a layer that says “' + said + '”' : 'another element (' + tag(layer) + (idOf(layer) ? '#' + idOf(layer) : first ? '.' + first : '') + ')';
  };

  // What a finger would aim at: the element, or the label that stands in for a styled checkbox or radio button.
  const aim = (el) => {
    if (!matches(el, 'input[type=checkbox], input[type=radio], input[type=file]')) return el;
    const r = box(el);
    return seen(el, false) && r.width >= 12 && r.height >= 12 ? el : filter(labels(el), shown)[0] || el;
  };
  const off = (el) => matches(el, ':disabled') || !!closest(el, '[inert]') || !!closest(el, '[aria-disabled="true"]');

  const CENTER = Object.freeze({ __proto__: null, block: 'center', inline: 'center', behavior: 'instant' });
  const point = (el) => {
    if (off(el)) return { s: 'disabled' };
    const t = aim(el);
    if (!seen(t, false)) return { s: 'hidden' };
    const r = box(t);
    if (r.width < 12 || r.height < 12) return { s: 'small', w: round(r.width), h: round(r.height) };
    const look = () => {
      const v = seen(t, true);
      if (!v) return { s: 'hidden' };
      const x = (v.x[0] + v.x[1]) / 2, y = (v.y[0] + v.y[1]) / 2;
      const hit = at(doc, x, y);
      const lab = hit && closest(hit, 'label');
      if (hit && (contains(t, hit) || (lab && control(lab) === el))) {
        return { s: 'ok', x: (x - vvLeft(vv)) / vvWidth(vv), y: (y - vvTop(vv)) / vvHeight(vv) };
      }
      if (!hit || contains(hit, t)) return { s: 'through' };
      let layer = hit;
      while (parent(layer) && !contains(parent(layer), t)) layer = parent(layer);
      return { s: 'covered', by: name(hit, layer) };
    };
    const first = look();
    if (first.s === 'ok') return first;
    scrollTo(t, CENTER);
    return look();
  };

  const PICKERS = Object.freeze({ __proto__: null, date: 1, time: 1, 'datetime-local': 1, month: 1, week: 1, color: 1, range: 1 });
  const FIELD = 'input:not([type=checkbox]):not([type=radio]):not([type=button]):not([type=submit]):not([type=reset]):not([type=file]), textarea, [contenteditable=""], [contenteditable="true"], [contenteditable="plaintext-only"]';
  const field = (el) => matches(el, FIELD) ? el : query(el, FIELD);
  const valueOf = (el) => {
    const v = value(el);
    if (v !== undefined) return '' + v;
    const picked = chosen(el);
    if (picked !== undefined) return picked[0] ? label(picked[0]) : '';
    return inner(el) || '';
  };
  // The app may have replaced the value property, so the browser's own setter is used.
  const BUBBLES = Object.freeze({ __proto__: null, bubbles: true, composed: true }), CHANGE = Object.freeze({ __proto__: null, bubbles: true });
  const put = (el, v) => {
    (tag(el) === 'select' ? setList : setInput)(el, v);
    fire(el, new Event('input', BUBBLES));
    fire(el, new Event('change', CHANGE));
  };
  const KEY = Object.freeze({ __proto__: null, key: 'Unidentified', keyCode: 229, which: 229, bubbles: true, cancelable: true, composed: true });
  const key = (el, type) => fire(el, new KeyboardEvent(type, KEY));
  const same = (a, b) => low(squash(a)) === low(squash(b));
  const SWITCH = Object.freeze({ __proto__: null, true: true, on: true, yes: true, checked: true, 1: true, false: false, off: false, no: false, unchecked: false, 0: false });
  const BOX = 'input[type=checkbox], input[type=radio]';
  let typed = null;

  const api = {
    boot: random(),
    state: () => ({ boot: api.boot, touches, clicks }),
    opened: () => {
      const n = entries(perf, 'navigation')[0];
      return { host: loc.host, ms: ready(doc) === 'complete' && n ? loaded(n) : 0 };
    },
    point: (target) => { const el = find(target); return el ? point(el) : { s: 'missing' }; },
    read: (target) => {
      const el = find(target);
      if (!el) return { s: ready(doc) === 'complete' ? 'missing' : 'loading' };
      const said = squash(valueOf(el));
      if (seen(el, false)) return { s: 'ok', text: cut(said, 0, 2000) };
      return { s: visible(el) && !kids(el) && !said ? 'empty' : 'hidden' }; // an empty line has no height
    },
    // A row id alone in expectText means any row: checks say "the list shows Cara" without saying which row (split-01, Codex).
    readAll: (target) => {
      const rows = filter(group(target), shown);
      return rows.length > 1 ? { s: 'ok', text: cut(join(map(rows, (el) => squash(valueOf(el))), ' | ', 50), 0, 2000) } : api.read(target);
    },
    // What a page does not show can only be said when it is complete.
    count: (target) => ready(doc) === 'complete' ? filter(group(target), shown).length : null,
    // Where to tap before typing. Fields that would open a picker of the phone are set directly and need no tap.
    field: (target) => {
      const el = find(target), f = el && field(el);
      if (!el) return { s: 'missing' };
      if (!f) return { s: 'nofield' };
      if (readOnly(f)) return { s: 'readonly' };
      const o = point(f);
      o.picker = PICKERS[kind(f)] === 1;
      o.type = kind(f);
      o.lines = tag(f) === 'textarea' || !!editable(f);
      return o;
    },
    pick: (target, said) => { const f = field(find(target)); put(f, said); return { value: value(f) }; },
    // Replaces the text one character at a time, as a keyboard does. The result is read with typed().
    type: (target, said) => {
      const f = field(find(target));
      if (active(doc) !== f) focus(f);
      if (value(f) !== undefined) pickText(f); else selectAll(selection(win), f);
      typed = null;
      (async () => {
        if (valueOf(f) && !said) { key(f, 'keydown'); command(doc, 'delete'); key(f, 'keyup'); }
        let done = '';
        for (let i = 0; i < said.length;) {
          const c = code(said, i), d = code(said, i + 1), n = c >= 0xD800 && c <= 0xDBFF && d >= 0xDC00 && d <= 0xDFFF ? 2 : 1, letter = cut(said, i, i + n);
          const now = active(doc); // the app may move on to the next box by itself
          if (!now || !matches(now, FIELD)) break;
          key(now, 'keydown');
          // execCommand skips this event, and apps filter keys with it.
          if (fire(now, new InputEvent('beforeinput', { __proto__: null, inputType: 'insertText', data: letter, bubbles: true, cancelable: true, composed: true }))) command(doc, 'insertText', false, letter);
          key(now, 'keyup');
          done += letter;
          i += n;
          await null;
        }
        typed = { done, lost: done.length < said.length, value: squash(valueOf(f)), number: kind(active(doc)) === 'number' };
      })();
    },
    typed: () => typed,
    refused: () => refused,
    // The words on the page, for whoever repairs the app. When they are too many, messages come first.
    words: () => {
      const whole = squash(inner(body(doc)));
      let out = '';
      if (whole.length > 400) {
        const had = { __proto__: null };
        const told = filter(queryAll(doc, '[role=alert], [role=status], [role=dialog], [aria-live], dialog[open], output'), shown);
        for (let i = 0; i < told.length; i++) { const t = squash(inner(told[i])); if (t && !had[t]) { had[t] = 1; out += (out && ' | ') + t; } }
      }
      out = cut((out && whole ? out + ' | ' : out) + whole, 0, 400);
      const last = code(out, out.length - 1);
      return last >= 0xD800 && last <= 0xDBFF ? cut(out, 0, out.length - 1) : out;
    },
    leave: () => { const a = active(doc); if (a && a !== body(doc)) blur(a); },
    // Sets a list directly, or says which checkbox, radio button or choice to tap.
    choose: (target, want) => {
      const el = find(target);
      if (!el) return { s: 'missing' };
      const shown8 = (from) => join(filter(from, (s) => s), ', ', 8);
      const select = matches(el, 'select') ? el : query(el, 'select');
      if (select) {
        if (off(select)) return { s: 'disabled' };
        if (!seen(select, false)) return { s: 'hidden' };
        const has = options(select);
        // A check asks for "10" where the list shows "10%" or "₹10": the one option with that number is meant.
        const num = (s) => { const m = exec(/^\s*[^\d\s]{0,3}\s*(\d+(?:\.\d+)?)\s*%?\s*$/, text(s)); return m ? +m[1] : NaN; };
        const byNumber = filter(has, (o) => num(label(o)) === num(want));
        const o = filter(has, (o) => optionValue(o) === want)[0] || filter(has, (o) => same(label(o), want))[0] || (byNumber.length === 1 ? byNumber[0] : undefined);
        if (!o) return { s: 'nochoice', has: shown8(map(has, (o) => short(label(o)))) };
        if (optionOff(o)) return { s: 'disabled' };
        focus(select);
        put(select, optionValue(o));
        return { s: 'done' };
      }
      const set = SWITCH[low(want)];
      const named = (e) => boxValue(e) === want || filter(labels(e), (l) => same(inner(l), want)).length > 0 || same(attr(e, 'aria-label') || inner(e), want);
      const mates = group(target), from = mates.length ? mates : [el];
      const own = list();
      for (let i = 0; i < from.length; i++) {
        const e = from[i];
        if (matches(e, BOX)) own[own.length] = e;
        else { const inner = filter(queryIn(e, BOX + ', button, [role=option], [role=radio], [role=tab], [role=checkbox], [role=switch]'), every); for (let j = 0; j < inner.length; j++) own[own.length] = inner[j]; }
      }
      if (!own.length && set === undefined) return { s: 'nochoice', has: '' };
      const one = filter(own, named)[0] || (set !== undefined && (own.length ? own[0] : el));
      if (!one) {
        return { s: 'nochoice', has: shown8(map(own, (e) => { const l = labels(e); return short((l && l[0] && inner(l[0])) || inner(e) || boxValue(e)); })) };
      }
      const on = matches(one, BOX) ? checked(one) : attr(one, 'aria-checked') === 'true' || attr(one, 'aria-selected') === 'true' || attr(one, 'aria-pressed') === 'true';
      return on === (set === undefined || named(one) ? true : set) ? { s: 'done' } : point(one);
    },
  };
  Object.defineProperty(win, '__toli', { value: Object.freeze(api) });
})();
