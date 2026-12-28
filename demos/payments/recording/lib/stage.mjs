// @ts-check
// The stage of a UI scene: who is on screen, what they do at a human pace, and what the caption says.
// Frames are taken from the browser itself. Sign-ins, page loads and waits happen with the camera off, so the clip has no dead time.
import { mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { count, room } from './budget.mjs';
import { VIEW, raw, sleep, url } from './env.mjs';
import { daySky, pointer } from './pointer.mjs';
import { Printer, gapPage } from './render.mjs';

/** @typedef {import('playwright-core').Page} Page @typedef {import('playwright-core').Locator} Locator */

const PEOPLE = {
  satish: { name: 'Satish', where: 'Customer app', side: 'customer', user: 'satish', password: 'Satish-demo-1', mock: 'satish' },
  rohan: { name: 'Rohan, another customer', where: 'Customer app', side: 'customer', user: 'rohan', password: 'Rohan-demo-1', mock: 'rohan' },
  maker: { name: 'First operator', where: 'Back office', side: 'bank', user: 'op-maker', password: 'Maker-demo-1', mock: 'aisha' },
  checker: { name: 'Second operator', where: 'Back office', side: 'bank', user: 'op-checker', password: 'Checker-demo-1', mock: 'daniel' },
};
/** Time a person needs to read a caption: about 3.5 words a second, and a moment to look down. @param {string} text */
export const readMs = (text) => 500 + text.split(/\s+/).length * 285;

/** Where the pointer goes on an element. On a wide one it stays right of the middle, so it does not cover the label. @param {{ width: number, height: number }} b */
const aim = (b) => (b.width > 2 * b.height ? { x: Math.min(b.width * 0.8, 320), y: b.height * 0.6 } : { x: b.width / 2, y: b.height / 2 });

/** Words of the two apps for something that went wrong. A refusal by a rule has other words, and so has a hub that did not answer. */
const TROUBLE = /we could not|went wrong|did not go through|cannot reach the bank|not available right now|no internet connection|too many tries/i;

class Camera {
  /** @type {Page | null} */ page = null;
  clock = 0;
  since = 0;
  /** @type {{ t: number, data: Buffer }[]} */ frames = [];
  get now() { return this.page ? this.clock + (performance.now() - this.since) / 1000 : this.clock; }
  /** @param {Page} page */
  async on(page) {
    if (this.page === page) return;
    await this.off();
    await page.bringToFront();
    let started = false;
    let first = () => {};
    const ready = new Promise((r) => { first = () => r(undefined); });
    await page.screencast.start({
      size: VIEW, quality: 92, fps: 25,
      onFrame: ({ data }) => {
        if (!started) { started = true; this.page = page; this.since = performance.now(); first(); }
        this.frames.push({ t: this.now, data });
      },
    });
    // A still page sends no frame by itself: a small move of the pointer asks for one.
    const nudge = setInterval(() => { page.evaluate(() => { const d = document.documentElement; d.style.outlineColor = d.style.outlineColor === 'red' ? 'blue' : 'red'; }).catch(() => {}); }, 120);
    const late = sleep(6000).then(() => { throw new Error('the browser sent no picture'); });
    try { await Promise.race([ready, late]); } finally { clearInterval(nudge); late.catch(() => {}); }
  }
  async off() {
    if (!this.page) return;
    const page = this.page;
    this.clock = this.now;
    this.page = null;
    await page.screencast.stop();
  }
}

export class Actor {
  /** @param {Stage} stage @param {keyof typeof PEOPLE} key @param {Page} page */
  constructor(stage, key, page) { this.stage = stage; this.key = key; this.page = page; this.who = PEOPLE[key]; this.at = { x: 980, y: 560 }; }
  get base() { return this.who.side === 'customer' ? url.customer : url.backOffice; }
  /** @param {string | RegExp} name @param {{ exact?: boolean }} [o] */
  button(name, o = {}) { return this.page.getByRole('button', { name, ...o }).first(); }

  /** @param {number} ms */
  async look(ms) { if (this.stage.camera.page) await sleep(Math.round(ms * 0.6)); }
  /** Moves the pointer the way a hand does: quick in the middle, slow at the end. @param {number} x @param {number} y */
  async moveTo(x, y, ms = 420) {
    const from = this.at;
    const steps = Math.max(6, Math.round(ms / 20));
    for (let i = 1; i <= steps; i++) {
      const k = i / steps;
      const e = k < 0.5 ? 4 * k ** 3 : 1 - (-2 * k + 2) ** 3 / 2;
      await this.page.mouse.move(from.x + (x - from.x) * e, from.y + (y - from.y) * e);
      await sleep(ms / steps - 3);
    }
    this.at = { x, y };
  }
  /** @param {Locator} what */
  async point(what, ms = 420) {
    await what.waitFor({ timeout: 20_000 });
    await what.scrollIntoViewIfNeeded();
    const b = await what.boundingBox();
    if (!b) throw new Error('nothing to point at');
    const to = aim(b);
    await this.moveTo(b.x + to.x, b.y + to.y, ms);
  }
  /** @param {Locator} what @param {{ move?: number, before?: number, after?: number }} [o] */
  async click(what, { move = 420, before = 200, after = 450 } = {}) {
    if (!this.stage.camera.page) { await what.click({ timeout: 20_000 }); return; }
    await this.point(what, move);
    await sleep(before);
    const b = await what.boundingBox();
    await what.click({ timeout: 20_000, ...(b ? { position: aim(b) } : {}) });
    await sleep(after);
  }
  /** @param {string | RegExp} name @param {Parameters<Actor['click']>[1] & { exact?: boolean }} [o] */
  async press(name, { exact, ...o } = {}) { await this.click(this.button(name, { exact }), o); }
  /** @param {Locator} field @param {string} text */
  async type(field, text) {
    if (!this.stage.camera.page) { await field.fill(text); return; }
    await this.click(field, { after: 120 });
    await field.fill('');
    await field.pressSequentially(text, { delay: Math.min(70, 1500 / text.length) });
    await sleep(300);
  }
  /** The amount pad of the app. @param {string} amount */
  async digits(amount) {
    for (const d of amount) await this.click(this.button(d === '.' ? 'Decimal point' : d, { exact: true }), { move: 170, before: 30, after: 60 });
    await sleep(350);
  }
  /** A native list does not open in the picture, so the pointer goes to it and the chosen value appears. @param {Locator} list @param {string | RegExp} label */
  async choose(list, label) {
    const options = await list.locator('option').allInnerTexts();
    const hit = options.find((o) => (typeof label === 'string' ? o === label : label.test(o)));
    if (!hit) throw new Error(`no option ${label} in: ${options.join(', ')}`);
    if (this.stage.camera.page) { await this.point(list); await sleep(200); }
    await list.selectOption({ label: hit });
    await sleep(this.stage.camera.page ? 600 : 0);
  }
  /** Waits for a result. The first moments stay in the picture; a longer wait is cut. @param {Locator} what */
  async see(what, { cut = 1600, timeout = 45_000 } = {}) {
    if (await what.first().waitFor({ timeout: cut }).then(() => true, () => false)) { await sleep(350); return; }
    const filming = this.stage.camera.page !== null;
    if (filming) await this.stage.camera.off();
    await what.first().waitFor({ timeout });
    await sleep(500);
    if (filming) await this.stage.camera.on(this.page);
  }
  /** Goes to a page with the camera off. @param {string} path */
  async open(path) {
    const filming = this.stage.camera.page === this.page;
    if (filming) await this.stage.camera.off();
    await this.page.goto(this.base + path);
    await this.settled();
    if (filming) await this.film();
  }
  async settled() {
    await this.page.waitForLoadState('networkidle', { timeout: 5000 }).catch(() => {});
    await this.page.evaluate(() => document.fonts.ready.then(() => undefined));
    await sleep(400);
  }
  /** Puts this person on screen. The last caption is read to its end over the picture it belongs to. */
  async film() {
    if (this.stage.onScreen !== this) await this.stage.hold();
    this.stage.onScreen = this;
    await this.page.mouse.move(this.at.x, this.at.y);
    await this.stage.camera.on(this.page);
    this.stage.who = `${this.who.name}. ${this.who.where}`;
  }
}

export class Stage {
  /** @param {import('playwright-core').Browser} browser @param {{ mock: boolean, actors?: Map<string, Actor> }} o  `actors` keeps people signed in from one scene to the next. */
  constructor(browser, { mock, actors }) {
    this.browser = browser;
    this.mock = mock;
    this.camera = new Camera();
    /** @type {{ t: number, who: string, text: string }[]} */ this.captions = [];
    /** @type {Map<string, Actor>} */ this.actors = actors ?? new Map();
    for (const a of this.actors.values()) a.stage = this;
    /** @type {string[]} */ this.refusedByEdge = [];
    /** @type {{ at: string, to: string, line: string, times: number }[]} */ this.answers = []; // the HTTP status of every call of the app
    this.troubleExpected = false; // true for the scene that shows the refusal of the edge
    this.who = '';
    /** @type {Actor | null} */ this.onScreen = null;
    this.free = 0; // the clip time from which a new caption may replace the last one
  }
  /** Real value on the stack, stand-in value in a dry run. @template T @param {T} real @param {T} mock @returns {T} */
  pick(real, mock) { return this.mock ? mock : real; }

  /** Signs a person in, off camera, or takes the page they already have back to its start (or to `path`). @param {keyof typeof PEOPLE} key @param {{ path?: string, signIn?: boolean, setup?: () => void }} [o] */
  async person(key, { path, signIn = true, setup } = {}) {
    const known = this.actors.get(key);
    await this.camera.off();
    if (known) {
      if (setup) await known.page.evaluate(setup);
      await known.open(path ?? '/');
      if (await known.page.getByLabel('Password').or(known.page.getByTestId('signin')).first().isVisible().catch(() => false)) { await this.#signIn(known); if (path) await known.open(path); }
      return known;
    }
    const ctx = await this.browser.newContext({ viewport: VIEW, deviceScaleFactor: Number(process.env['DSF'] ?? 1), locale: 'en-SG', timezoneId: 'Asia/Singapore' });
    await ctx.addInitScript(pointer);
    if (process.env['SKY'] !== 'real') await ctx.addInitScript(daySky);
    if (setup) await ctx.addInitScript(setup);
    const page = await ctx.newPage();
    const actor = new Actor(this, key, page);
    this.actors.set(key, actor);
    if (actor.who.side === 'customer') {
      page.on('request', (r) => { if (new URL(r.url()).origin === new URL(url.customer).origin) count(r.method()); });
      page.on('response', (r) => { if (r.status() === 429 && r.request().method() === 'POST') actor.stage.refusedByEdge.push(new URL(r.url()).pathname); });
      page.on('response', (r) => { void actor.stage.note(r); });
    }
    if (signIn) await this.#signIn(actor);
    if (path) await actor.open(path);
    await actor.settled();
    return actor;
  }
  /** @param {Actor} a */
  async #signIn(a) {
    const p = a.page;
    for (let i = 1; ; i++) {
      try {
        await p.goto(a.base + '/');
        if (a.who.side === 'customer') {
          const as = this.mock ? PEOPLE.satish : a.who; // the mock server knows one customer
          await p.getByLabel('Username').fill(as.user);
          await p.getByLabel('Password').fill(as.password);
          await p.getByRole('button', { name: 'Log in' }).click();
          await p.getByRole('navigation', { name: 'Main' }).waitFor({ timeout: 20_000 });
        } else {
          await p.getByTestId('signin').click();
          if (this.mock) await p.locator(`[data-user="${a.who.mock}"]`).click();
          else {
            await p.locator('#username').fill(a.who.user);
            await p.locator('#password').fill(a.who.password);
            await p.locator('#kc-login').click();
          }
          await p.getByTestId('who-name').waitFor({ timeout: 20_000 });
        }
        return;
      } catch (e) {
        // Right after a reset Keycloak can still answer 503 with a Retry-After.
        if (i === 3) throw e;
        await sleep(this.mock ? 500 : 20_000);
      }
    }
  }
  /** Puts a caption up. It stays until the next one, and long enough to be read. @param {string} text */
  async say(text) {
    await this.hold();
    this.captions.push({ t: this.camera.now, who: this.who, text });
    this.free = this.camera.now + readMs(text) / 1000;
  }
  /** A scene can go on and pass over an error message, so what is on screen is read at every caption and at the end. */
  async #noTrouble() {
    if (!this.camera.page || this.troubleExpected) return;
    const body = await this.camera.page.locator('body').innerText({ timeout: 2000 }).catch(() => '');
    // The page of a refused payment ("Nothing was sent", then "We could not move it") is what a scene about a refusal shows on purpose.
    const refusal = /^Nothing was sent$/m.test(body);
    const line = body.split('\n').find((l) => TROUBLE.test(l) && !(refusal && /^we could not move it$/i.test(l.trim())));
    if (line) throw new Error(`the screen shows "${line.trim()}"`);
  }
  /** Keeps the picture until the last caption has been read. */
  async hold() {
    await this.#noTrouble();
    const left = this.free - this.camera.now;
    if (left <= 0 || this.captions.length === 0) return;
    if (this.camera.page) await sleep(left * 1000); else { this.camera.clock += left; }
  }
  /** Keeps the status of each answer, without names, numbers or amounts. The same answer again only counts. @param {import('playwright-core').Response} r */
  async note(r) {
    const path = new URL(r.url()).pathname;
    if (!path.startsWith('/v1/') || path.endsWith('/stream')) return;
    const at = new Date().toISOString().slice(11, 19);
    const b = await r.json().catch(() => ({}));
    const told = ['status', 'code', 'reasonCode'].filter((k) => typeof b[k] === 'string').map((k) => `${k}=${b[k]}`).concat(['hold', 'duplicate', 'authentication'].filter((k) => b[k]));
    const line = [r.request().method(), path.replace(/_[0-9A-Z]{20,}/g, '_…').replace(/\d{4,}[-\d]*/g, '…'), r.status(), ...told].join(' ');
    const last = this.answers[this.answers.length - 1];
    if (last?.line === line) { last.times += 1; last.to = at; } else this.answers.push({ at, to: at, line, times: 1 });
  }
  /** Everything between the braces is done with the camera off. @param {() => Promise<void>} work */
  async offCamera(work) {
    const page = this.camera.page;
    if (page) await this.hold();
    await this.camera.off();
    await work();
    if (page) { const a = [...this.actors.values()].find((x) => x.page === page); await a?.settled(); await this.camera.on(page); }
  }
  /** Waits, off camera, until the edge takes this many more commands. @param {number} posts */
  async breathe(posts) { await this.offCamera(() => (this.mock ? Promise.resolve() : room(posts))); }
  /** A long wait that was cut, said on screen: a plain page with the minutes that really passed. @param {number} since  when the wait began (ms) */
  async gap(since) {
    await this.hold();
    await this.camera.off();
    const minutes = this.mock ? 5 : Math.floor((Date.now() - since) / 60_000);
    if (minutes < 1) throw new Error('there was no wait to cut');
    const text = minutes === 1 ? '1 minute later' : `${minutes} minutes later`;
    const file = resolve(raw, 'gap.jpg');
    mkdirSync(raw, { recursive: true });
    const printer = new Printer(this.browser);
    await printer.print(gapPage(text), file, VIEW.height);
    await printer.page?.close();
    this.camera.frames.push({ t: this.camera.clock, data: readFileSync(file) });
    this.captions.push({ t: this.camera.clock, who: 'The wait is cut', text: `${text}.` });
    this.camera.clock += 1.8;
    this.free = this.camera.clock;
    this.onScreen = null;
  }
  /** Closes the app of a person for good. The next `person()` signs in anew, with nothing kept. @param {keyof typeof PEOPLE} key */
  async forget(key) {
    const a = this.actors.get(key);
    if (this.camera.page === a?.page) { await this.hold(); await this.camera.off(); }
    await a?.page.context().close();
    this.actors.delete(key);
  }
  async end() { await this.hold(); if (this.camera.page) await sleep(500); await this.#noTrouble(); await this.camera.off(); }

  /** @param {string} dir @param {object} meta */
  save(dir, meta) {
    rmSync(dir, { recursive: true, force: true });
    mkdirSync(dir, { recursive: true });
    const frames = [];
    for (const f of this.camera.frames) {
      const last = frames[frames.length - 1];
      if (last && f.t - last.t < 0.02) last.data = f.data; else frames.push({ t: f.t, data: f.data });
    }
    const list = frames.map((f, i) => { const file = `f${String(i).padStart(5, '0')}.jpg`; writeFileSync(resolve(dir, file), f.data); return { t: Number(f.t.toFixed(3)), file }; });
    writeFileSync(resolve(dir, 'meta.json'), JSON.stringify({ ...meta, seconds: Number(this.camera.clock.toFixed(2)), captions: this.captions, frames: list }, null, 1));
    return this.camera.clock;
  }
  async close() { for (const a of this.actors.values()) await a.page.context().close(); }
}
