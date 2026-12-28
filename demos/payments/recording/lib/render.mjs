// @ts-check
// Pages drawn by the kit itself: the cards, the caption strip and the check pages. Colours and type are those of the product.
import { execFileSync } from 'node:child_process';
import { VIEW, STRIP, ffmpeg } from './env.mjs';

/** Pages are drawn at twice the size and scaled down, so that small text keeps its spaces (a one-to-one render on Linux joins words). */
const SCALE = 2;

const C = { ground: '#F6FAF7', surface: '#FFFFFF', line: '#E3ECE6', mint: '#CDE8D9', ink: '#0D2A1E', soft: '#355043', quiet: '#566D61', green: '#0F6B47', amber: '#8F4A0E' };
/** @param {string} s */
const esc = (s) => s.replace(/[&<>]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' })[c] ?? c);
/** @param {string} body @param {string} css */
const page = (body, css) => `<!doctype html><html lang="en"><meta charset="utf-8">
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans:wght@400;500;600;700;800&display=block">
<style>*{margin:0;box-sizing:border-box}body{font-family:'Plus Jakarta Sans';color:${C.ink};background:${C.surface};-webkit-font-smoothing:antialiased;text-wrap:pretty}${css}</style>${body}`;

/** @typedef {{ n: number, of: number, title: string, lines: string[], covers: string, verdict?: string }} Card */
const cardCss = `body{width:${VIEW.width}px;height:${VIEW.height + STRIP}px;background:${C.ground};position:relative;overflow:hidden}
main{position:absolute;left:150px;top:0;bottom:0;width:1000px;display:flex;flex-direction:column;justify-content:center}
.n{font-size:22px;font-weight:600;color:${C.green};margin-bottom:22px}h1{font-size:64px;line-height:1.12;font-weight:800;letter-spacing:-.02em;word-spacing:.05em;margin-bottom:34px}
p{font-size:29px;line-height:1.45;color:${C.soft};font-weight:500;margin-bottom:12px}.v{margin-top:26px;font-size:25px;font-weight:700;color:${C.green}}
.ids{position:absolute;left:150px;bottom:64px;font-size:20px;color:${C.quiet};font-weight:500}
.leaf{position:absolute;right:-210px;top:-190px;width:640px;height:640px;border-radius:50%;background:${C.mint};opacity:.55}.leaf.b{right:-60px;top:330px;width:240px;height:240px;opacity:.35}`;
/** @param {Card} c */
export const cardPage = (c) => page(`<div class="leaf"></div><div class="leaf b"></div><main><div class="n">Capability ${c.n} of ${c.of}</div><h1>${esc(c.title)}</h1>${c.lines.map((l) => `<p>${esc(l)}</p>`).join('')}${c.verdict ? `<div class="v">${esc(c.verdict)}</div>` : ''}</main><div class="ids">Acceptance ${c.covers.includes(',') ? 'cases' : 'case'} ${esc(c.covers)}</div>`, cardCss);
/** @param {string} title @param {string[]} lines */
export const titlePage = (title, lines) => page(`<div class="leaf"></div><div class="leaf b"></div><main><div class="n">Harbour Bank</div><h1>${esc(title)}</h1>${lines.map((l) => `<p>${esc(l)}</p>`).join('')}</main>`, cardCss);

/** @param {{ who: string, text: string, ids: string, draft: boolean }} s */
export const stripPage = (s) => page(`<div class="s"><div><div class="w">${esc(s.who)}</div><div class="t">${esc(s.text)}</div></div><div class="i">${s.draft ? '<b>DRAFT, mock data</b><br>' : ''}${esc(s.ids)}</div></div>`,
  `body{width:${VIEW.width}px;height:${STRIP}px;overflow:hidden}.s{height:${STRIP}px;border-top:1px solid ${C.line};padding:0 40px;display:flex;justify-content:space-between;align-items:center;gap:40px}
.w{font-size:16px;font-weight:600;color:${C.green};line-height:1.4}.t{font-size:27px;font-weight:600;word-spacing:.04em;line-height:1.4;white-space:nowrap}.i{font-size:16px;line-height:1.5;color:${C.quiet};text-align:right;white-space:nowrap;font-weight:500}.i b{color:${C.amber}}`);

/** The picture of a wait that was cut out. @param {string} text */
export const gapPage = (text) => page(`<div class="leaf"></div><div class="leaf b"></div><main><h1>${esc(text)}</h1></main>`, cardCss);

/** `shown` lines are visible, the others keep their place. @param {{ title: string, command: string, lines: { text: string, evidence?: string }[], shown: number, checks: string }} t */
export const checksPage = (t) => page(`<main><h1>${esc(t.title)}</h1><div class="c"><i>$</i> ${esc(t.command)}</div><ul>${t.lines.map((l, i) => `<li class="${i < t.shown ? '' : 'off'}"><svg viewBox="0 0 24 24"><path d="M4.5 12.5l5 5L19.5 7"/></svg><div>${esc(l.text)}</div></li>`).join('')}</ul></main><footer class="${t.shown >= t.lines.length ? '' : 'off'}">${esc(t.checks)}</footer>`,
  `body{width:${VIEW.width}px;height:${VIEW.height}px;background:${C.ground};position:relative;overflow:hidden}main{padding:76px 150px 0}
h1{font-size:42px;font-weight:800;letter-spacing:-.015em;word-spacing:.05em;line-height:1.2;margin-bottom:22px}.c{font:500 20px/1.5 ui-monospace,Menlo,monospace;color:${C.quiet};padding-bottom:30px;border-bottom:1px solid ${C.mint}}.c i{font-style:normal;color:${C.green}}
ul{list-style:none;padding:0;margin-top:14px}li{display:flex;gap:22px;align-items:flex-start;padding:17px 0;font-size:27px;line-height:1.4;font-weight:500}svg{width:30px;height:30px;margin-top:4px;flex:none;fill:none;stroke:${C.green};stroke-width:3;stroke-linecap:round;stroke-linejoin:round}
.off{visibility:hidden}footer{position:absolute;left:150px;bottom:48px;font-size:18px;color:${C.quiet};font-weight:500}`);

export class Printer {
  /** @param {import('playwright-core').Browser} browser */
  constructor(browser) {
    this.browser = browser;
    /** @type {import('playwright-core').Page | null} */
    this.page = null;
  }
  /** @param {string} html @param {string} file @param {number} height */
  async print(html, file, height) {
    this.page ??= await this.browser.newPage({ viewport: { width: VIEW.width, height }, deviceScaleFactor: SCALE });
    const p = this.page;
    await p.setViewportSize({ width: VIEW.width, height });
    await p.setContent(html, { waitUntil: 'load' });
    const ready = await p.evaluate(async () => {
      const sets = await Promise.all([500, 600, 700, 800].map((w) => document.fonts.load(`${w} 20px 'Plus Jakarta Sans'`)));
      return sets.every((f) => f.length > 0 && f.every((x) => x.status === 'loaded'));
    });
    if (!ready) throw new Error('the typeface Plus Jakarta Sans did not load: the cards need the internet');
    const spill = await p.evaluate(() => { const t = document.querySelector('.t, main'); const i = document.querySelector('.i, .ids, footer'); if (!t || !i) return false; const a = t.getBoundingClientRect(); const b = i.getBoundingClientRect(); return t.matches('.t') ? a.right + 20 > b.left : [...document.querySelectorAll('main > *, li')].some((e) => e.getBoundingClientRect().bottom > b.top - 10); });
    if (spill) throw new Error(`text does not fit on ${file}`);
    const big = file.replace(/(\.\w+)$/, '-big$1');
    await p.screenshot({ path: big, ...(file.endsWith('.jpg') ? { quality: 92 } : {}) });
    execFileSync(ffmpeg, ['-hide_banner', '-v', 'error', '-y', '-i', big, '-vf', `scale=${VIEW.width}:-2:flags=lanczos`, file]);
  }
}
