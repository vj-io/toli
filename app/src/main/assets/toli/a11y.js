// What the accessibility rules need from the app's first screen. WebAppDriver evaluates this once on a fresh load; A11y.kt in core judges the answer.
// It only reads. An app could fool it by replacing the browser's functions, but that would only change its own advice, never a check.
(() => {
  const SKIP_TEXT = /^(checkbox|radio|range|color|image|file)$/;
  const rgba = (s) => {
    const m = /^rgba?\(([^)]*)\)$/.exec(s || '');
    if (!m) return null; // oklch(), color() and the like: not measured
    const p = m[1].split(/[\s,/]+/).filter(Boolean).map(Number);
    if (p.length < 3 || p.some((n) => isNaN(n))) return null;
    return [p[0], p[1], p[2], p.length > 3 ? p[3] : 1];
  };
  const say = (s) => (s || '').replace(/\s+/g, ' ').trim().slice(0, 80);
  const name = (el) => {
    const by = el.getAttribute('aria-labelledby');
    const parts = [
      el.getAttribute('aria-label'),
      by && by.split(/\s+/).map((id) => document.getElementById(id)).filter(Boolean).map((e) => e.innerText).join(' '),
      el.labels && Array.from(el.labels).map((l) => l.innerText).join(' '),
      el.localName === 'input' ? (/^(button|submit|reset)$/.test(el.type) ? el.value : el.type === 'image' ? el.alt : '') : el.innerText,
      Array.from(el.querySelectorAll('img[alt]')).map((i) => i.alt).join(' '),
      el.getAttribute('title'),
      el.getAttribute('placeholder'),
    ];
    for (const p of parts) if (say(p)) return say(p);
    return '';
  };
  const behind = (el) => {
    const layers = [];
    for (let e = el; e; e = e.parentElement) {
      const s = getComputedStyle(e);
      if (s.backgroundImage !== 'none') return null; // a gradient or a picture: not measured
      const c = rgba(s.backgroundColor);
      if (!c) return null;
      if (c[3] > 0) layers.push(c);
      if (c[3] >= 1) break;
    }
    return layers;
  };
  const els = [];
  for (const el of document.querySelectorAll('button, a[href], input:not([type=hidden]), select, textarea, [role=button], [onclick]')) {
    if (els.length >= 100) break;
    if (el.closest('[aria-hidden=true]') || !el.checkVisibility({ opacityProperty: true, visibilityProperty: true })) continue;
    const r = el.getBoundingClientRect();
    if (r.width === 0 || r.height === 0) continue;
    const s = getComputedStyle(el);
    const field = el.localName === 'input' || el.localName === 'select' || el.localName === 'textarea';
    els.push({
      id: el.getAttribute('data-testid') || el.id || el.localName,
      w: r.width, h: r.height, font: parseFloat(s.fontSize) || 0, bold: (parseInt(s.fontWeight, 10) || 400) >= 700,
      text: field ? !SKIP_TEXT.test(el.type || '') : say(el.innerText) !== '',
      name: name(el), fg: rgba(s.color), bg: behind(el),
    });
  }
  return { dpr: devicePixelRatio, els };
})()
