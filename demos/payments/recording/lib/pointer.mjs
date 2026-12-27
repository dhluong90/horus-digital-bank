// @ts-check
// Runs inside the recorded page. It draws the pointer where the real mouse events are, and a ring on each click.
// It changes nothing else: no clicks are caught, no text is added. Styles go through the CSSOM, so a content policy does not block them.
export const pointer = () => {
  if (window.top !== window) return;
  const put = (/** @type {any} */ el, /** @type {Record<string, string>} */ css) => { for (const k in css) el.style.setProperty(k, css[k], 'important'); };
  /** @type {any} */ let host = null;
  /** @type {any} */ let arrow = null;
  let dialogs = 0;
  const top = () => { try { if (host.matches(':popover-open')) host.hidePopover(); host.showPopover(); } catch { /* the fixed position is enough */ } };
  const make = () => {
    if (host && host.isConnected) return;
    host = document.createElement('div');
    host.setAttribute('aria-hidden', 'true');
    host.setAttribute('popover', 'manual');
    put(host, { all: 'initial', position: 'fixed', inset: '0', width: '100vw', height: '100vh', margin: '0', padding: '0', border: '0', background: 'transparent', 'pointer-events': 'none', 'z-index': '2147483647', overflow: 'hidden', display: 'block' });
    arrow = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    arrow.setAttribute('viewBox', '0 0 28 34');
    put(arrow, { position: 'absolute', left: '0', top: '0', width: '28px', height: '34px', filter: 'drop-shadow(0 2px 3px rgba(13,42,30,.35))' });
    const p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    p.setAttribute('d', 'M3 2 L3 26 L9.4 20.2 L13.6 30 L18.2 28 L14 18.4 L22.6 17.8 Z');
    p.setAttribute('fill', '#0D2A1E');
    p.setAttribute('stroke', '#FFFFFF');
    p.setAttribute('stroke-width', '2');
    p.setAttribute('stroke-linejoin', 'round');
    arrow.append(p);
    host.append(arrow);
    document.documentElement.append(host);
    top();
  };
  addEventListener('mousemove', (e) => {
    make();
    // A modal dialog opens above everything that was there before, so the pointer goes on top again.
    const open = document.querySelectorAll('dialog[open], [popover]:popover-open').length;
    if (open !== dialogs) { dialogs = open; top(); }
    put(arrow, { transform: `translate(${e.clientX - 3}px, ${e.clientY - 2}px)` });
  }, true);
  addEventListener('mousedown', (e) => {
    make();
    const ring = document.createElement('div');
    put(ring, { position: 'absolute', left: `${e.clientX - 24}px`, top: `${e.clientY - 24}px`, width: '48px', height: '48px', 'box-sizing': 'border-box', 'border-radius': '50%', border: '3px solid #0F6B47', background: 'rgba(205,232,217,.55)' });
    host.prepend(ring);
    ring.animate([{ transform: 'scale(.35)', opacity: 1 }, { transform: 'scale(1.15)', opacity: 0 }], { duration: 520, easing: 'ease-out' }).finished.then(() => ring.remove(), () => ring.remove());
  }, true);
};

// The painted sky of the customer app follows the hour. A recording takes hours, so the sky is held at daytime: one picture, light, all through.
// Only the class that paints the sky is changed. The app's clock, its times and its words stay real. SKY=real leaves the sky alone.
export const daySky = () => {
  const hold = () => { for (const e of document.querySelectorAll('.t-night, .t-dusk, .t-morning')) { e.classList.remove('t-night', 't-dusk', 't-morning'); e.classList.add('t-day'); } };
  new MutationObserver(hold).observe(document, { subtree: true, childList: true, attributes: true, attributeFilter: ['class'] });
};
