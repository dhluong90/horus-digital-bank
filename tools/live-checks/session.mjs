// Real back-office sessions on a real Keycloak (the end of a session, #708 fix/back-office/end-session).
//   node session.mjs signout     1  sign-out asks nothing, the Keycloak session is gone, Back shows no data
//   node session.mjs failed      2  a failed sign-out, then another person: password page, never the former operator
//   node session.mjs expiry      3  the token ends: the page empties by itself, Sign in asks for the password
//   node session.mjs reload      4  a reload signs the same person in without a form; an ended session gives no loop
//   node session.mjs fourEyes    5  two tabs: the first empties, the checker approves, the audit names two persons
// Place it in tools/live-checks next to office.mjs (it uses the same common.mjs). Needs the stack up and, for the Keycloak
// session lists and for step 4, KC_ADMIN and KC_ADMIN_PASSWORD of the Keycloak master realm. TOKEN_WAIT_SECONDS (default 960)
// is how long step 3 waits; a test realm with a shorter token life makes it quick. The computer asleep past the end is a
// manual check: nothing here can put a computer to sleep.
import { chromium, expect, log } from './common.mjs';
const part = process.argv[2], office = 'http://localhost:8083', api = 'http://127.0.0.1:8082', kc = 'http://localhost:8180', realm = 'horus-bank';
const PASSWORD = { aisha: 'Aisha-demo-1', daniel: 'Daniel-demo-1' };
const browser = await chromium.launch();
const pages = [];
let code = 0;
const step = async (name, fn) => { try { await fn(); log(`STEP ${name}: PASS`); } catch (e) { log(`STEP ${name}: FAIL`); throw e; } };
const note = (what, got) => log(`NOTE ${what}: ${got}`);

async function adminToken() {
  const { KC_ADMIN: u, KC_ADMIN_PASSWORD: p } = process.env;
  if (!u || !p) return null;
  const r = await fetch(`${kc}/realms/master/protocol/openid-connect/token`, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: new URLSearchParams({ grant_type: 'password', client_id: 'admin-cli', username: u, password: p }) });
  return r.ok ? (await r.json()).access_token : null;
}
/** The Keycloak sessions of a person, from the admin interface; null when no admin login is given. */
async function sessionsOf(username) {
  const t = await adminToken();
  if (!t) return null;
  const h = { Authorization: `Bearer ${t}` };
  const users = await (await fetch(`${kc}/admin/realms/${realm}/users?username=${username}&exact=true`, { headers: h })).json();
  const id = users[0]?.id;
  const list = await (await fetch(`${kc}/admin/realms/${realm}/users/${id}/sessions`, { headers: h })).json();
  return { id, count: list.length, end: async () => { await fetch(`${kc}/admin/realms/${realm}/users/${id}/logout`, { method: 'POST', headers: h }); } };
}

/** A person in a window of their own. `context.route` is how a request is cut. */
async function window_(user) {
  const context = await browser.newContext({ baseURL: office, viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  pages.push(page);
  let bearer = '';
  page.on('request', (r) => { const h = r.headers().authorization; if (h?.startsWith('Bearer ')) bearer = h; });
  const w = {
    context, page, user, calls: [],
    async signInForm(name, password) {
      await page.locator('#username').fill(name);
      await page.locator('#password').fill(password);
      await page.locator('#kc-login').click();
    },
    async signIn() {
      await page.goto('/');
      await page.getByTestId('signin').click();
      await w.signInForm(user, PASSWORD[user]);
      await expect(page.getByTestId('who-name')).toBeVisible({ timeout: 30000 });
    },
    async call(method, path, body, etag) {
      const r = await fetch(api + path, { method, headers: { Authorization: bearer, 'Content-Type': 'application/json', 'Idempotency-Key': `live-${crypto.randomUUID()}`, ...(etag ? { 'If-Match': etag } : {}) }, ...(body ? { body: JSON.stringify(body) } : {}) });
      const text = await r.text(); let json = {};
      try { json = JSON.parse(text); } catch { /* an answer without a body */ }
      return { status: r.status, etag: r.headers.get('etag'), json };
    },
    noData: async () => { await expect(page.getByTestId('who-name')).toHaveCount(0); await expect(page.getByTestId('block-row')).toHaveCount(0); },
  };
  return w;
}
const onKeycloakForm = (page) => page.locator('#username').waitFor({ timeout: 30000 });

/** What a person would see on a page: words (400), the kinds of fields, the link and button names. No address with a query, no cookies. */
async function describe(page, label) {
  const path = new URL(page.url()).pathname;
  const words = (await page.locator('body').innerText({ timeout: 5000 }).catch(() => '')).replace(/\s+/g, ' ').slice(0, 400);
  const fields = await page.locator('input:visible').evaluateAll((l) => l.map((x) => `${x.type}:${x.id || x.name}${x.readOnly ? '(read-only)' : ''}`).join(', ')).catch(() => '');
  const links = await page.locator('a:visible, button:visible').evaluateAll((l) => l.map((x) => `${x.id || ''}|${(x.textContent || '').trim().slice(0, 40)}`).join(' ; ')).catch(() => '');
  log(`SHOWN ${label}: path=${path}`);
  log(`SHOWN ${label} words: ${words}`);
  log(`SHOWN ${label} fields: ${fields}`);
  log(`SHOWN ${label} links: ${links}`);
  if (process.env.OUT_DIR) await page.screenshot({ path: `${process.env.OUT_DIR}/session-${part}-${label.replace(/\W+/g, '-')}.png` }).catch(() => {});
}
/** A second operator on a Keycloak page that may already know the first. Logs each way it tries; returns what the app shows after. */
async function asOther(page, name, label) {
  await describe(page, `${label} first page`);
  const name_ = page.locator('#username');
  if (!(await name_.count())) {
    note(`${label}: the page has no name field`, 'the name is fixed by the Keycloak session');
    const restart = page.locator('#reset-login, a:has-text("Restart login"), a:has-text("Click here to restart"), a:has-text("Back to Login"), a:has-text("Try another way")').first();
    if (await restart.count()) {
      note(`${label}: restart link`, (await restart.innerText().catch(() => '')).trim().slice(0, 60) || (await restart.getAttribute('id')));
      await restart.click();
      await page.waitForLoadState('domcontentloaded');
      await describe(page, `${label} after the restart link`);
    } else note(`${label}: restart link`, 'none');
  }
  if (!(await page.locator('#username').count())) { note(`${label} RESULT`, 'no way to type another name'); return 'no way to type another name'; }
  await page.locator('#username').fill(name);
  await page.locator('#password').fill(PASSWORD[name]);
  await page.locator('#kc-login').click();
  const shown = page.getByTestId('who-name').or(page.locator('#kc-error-message, .kc-feedback-text, .alert-error, [data-testid="signin-message"]')).first();
  await shown.waitFor({ timeout: 30000 }).catch(() => {});
  await describe(page, `${label} after the sign-in`);
  const text = (await shown.innerText().catch(() => '')).trim();
  const outcome = text ? (text.includes(name === 'aisha' ? 'Aisha' : 'Daniel') ? `opens as ${name}` : `shows: ${JSON.stringify(text.slice(0, 200))}`) : 'nothing recognisable';
  note(`${label} RESULT`, outcome);
  return outcome;
}

async function signout() {
  const maker = await window_('aisha');
  await step('1 sign-out asks nothing, the Keycloak session ends, Back shows no data', async () => {
    await maker.signIn();
    const before = await sessionsOf('aisha');
    note('Keycloak sessions of the maker before', before ? before.count : 'not read (no admin login)');
    await maker.page.getByRole('button', { name: 'Sign out' }).click();
    // No confirmation page of Keycloak: the sign-in page of the app comes by itself.
    await expect(maker.page.getByTestId('signin')).toBeVisible({ timeout: 30000 });
    const after = await sessionsOf('aisha');
    if (after) { note('Keycloak sessions of the maker after', after.count); if (after.count !== 0) throw new Error('the Keycloak session of the maker is still there'); }
    await maker.page.goBack();
    await maker.page.waitForTimeout(2000);
    await maker.noData();
  });
}

async function failed() {
  const checker = await window_('daniel');
  let outcome = '';
  await step('2a the sign-out call is cut: the checker still has a Keycloak session', async () => {
    await checker.signIn();
    await checker.context.route('**/openid-connect/logout*', (r) => r.abort());
    await checker.page.getByRole('button', { name: 'Sign out' }).click().catch(() => {});
    await checker.page.waitForTimeout(1500);
    await checker.context.unroute('**/openid-connect/logout*');
    const s = await sessionsOf('daniel');
    note('Keycloak sessions of the checker after the cut sign-out', s ? s.count : 'not read (no admin login)');
  });
  await step('2b Sign in goes to Keycloak and the app shows no operator', async () => {
    await checker.page.goto('/');
    await checker.page.getByTestId('signin').click();
    await checker.page.waitForURL(/openid-connect\/auth/, { timeout: 30000 });
    await expect(checker.page.getByTestId('who-name')).toHaveCount(0);
  });
  await step('2c the maker signs in on that page: which ways exist (name fixed, restart link, another name)', async () => {
    const outcome = await asOther(checker.page, 'aisha', 'maker after a failed sign-out');
    note('RESULT of the maker signing in on the checker\'s Keycloak session', outcome);
    if (/Daniel/.test(outcome)) throw new Error('Keycloak opened the back office as the checker');
  });
}

async function expiry() {
  const maker = await window_('aisha');
  const wait = Number(process.env.TOKEN_WAIT_SECONDS ?? 960);
  const t0 = Date.now(), at = () => `${Math.round((Date.now() - t0) / 1000)}s`;
  const seen = [];
  maker.page.on('request', (r) => { const u = r.url(); if (u.includes('/openid-connect/auth')) seen.push(`${at()} sign-in address`); });
  maker.page.on('response', async (r) => {
    if (!r.url().includes('/openid-connect/token')) return;
    try {
      const j = await r.json();
      const pay = JSON.parse(Buffer.from(j.access_token.split('.')[1], 'base64url').toString());
      seen.push(`${at()} token answer: expires_in=${j.expires_in}s, iat=${pay.iat}, exp=${pay.exp}, life=${pay.exp - pay.iat}s`);
    } catch { seen.push(`${at()} token answer unreadable`); }
  });
  await step(`3a the page empties by itself when the token ends (${wait} s)`, async () => {
    await maker.signIn();
    seen.push(`${at()} signed in`);
    for (let waited = 0; waited < wait + 5; waited += 60) {
      await maker.page.waitForTimeout(Math.min(60, wait + 5 - waited) * 1000);
      const who = await maker.page.getByTestId('who-name').count();
      const msg = await maker.page.getByTestId('signin-message').count();
      const keys = await maker.page.evaluate(() => `session:${Object.keys(sessionStorage).join(',')} local:${Object.keys(localStorage).join(',')}`);
      log(`AT ${at()}: path=${new URL(maker.page.url()).pathname} operator-shown=${who} message-shown=${msg} stored-keys=${keys}`);
    }
    for (const line of seen) log('EVENT', line);
    await describe(maker.page, 'expiry the page after the wait');
    await expect(maker.page.getByTestId('signin-message')).toBeVisible();
    await maker.noData();
  });
  await step('3b Sign in asks for the password', async () => {
    await maker.page.getByTestId('signin').click();
    await onKeycloakForm(maker.page);
    await expect(maker.page.getByTestId('who-name')).toHaveCount(0);
  });
}

async function reload() {
  const maker = await window_('aisha');
  await step('4a a reload signs the same person in again without a form', async () => {
    await maker.signIn();
    await maker.page.reload();
    await expect(maker.page.getByTestId('who-name')).toBeVisible({ timeout: 30000 });
    log('the person after the reload:', await maker.page.getByTestId('who-name').innerText());
  });
  await step('4b with the session ended in the admin console, a reload gives a form or the sign-in page, with no loop', async () => {
    const s = await sessionsOf('aisha');
    if (!s) { note('skipped', 'no KC_ADMIN login given'); return; }
    await s.end();
    let toKeycloak = 0;
    maker.page.on('request', (r) => r.url().includes('/openid-connect/auth') && (toKeycloak += 1));
    await maker.page.reload();
    await maker.page.waitForTimeout(6000);
    log('visits to the Keycloak sign-in address:', toKeycloak);
    if (toKeycloak > 2) throw new Error('a loop of redirects');
    await expect(maker.page.getByTestId('who-name')).toHaveCount(0);
    await expect(maker.page.getByTestId('signin').or(maker.page.locator('#username')).first()).toBeVisible();
  });
}

async function fourEyes() {
  const maker = await window_('aisha'), checker = await window_('daniel');
  let id = '';
  maker.page.on('response', async (r) => { if (r.request().method() === 'POST' && /payment-blocks/.test(r.url()) && r.status() === 201) id = (await r.json().catch(() => ({}))).blockId ?? ''; });
  await step('5a the maker asks for a block and leaves the tab open', async () => {
    await maker.signIn();
    await maker.page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: /^Payment blocks/ }).click();
    await maker.page.getByLabel('Customer number').fill('C-1001');
    await maker.page.getByTestId('find').click();
    await expect(maker.page.getByTestId('found')).toBeVisible({ timeout: 15000 });
    await maker.page.getByLabel('Reason', { exact: true }).fill('Live check: two persons');
    await maker.page.getByTestId('block-now').click();
    await expect.poll(() => id, { timeout: 15000 }).not.toBe('');
  });
  await step('5b the checker signs in in a second window of the same browser profile: the first tab empties by itself', async () => {
    // One profile: the same context holds both tabs, so the sign-in in the second tab is seen by the first.
    const second = await maker.context.newPage();
    pages.push(second);
    await second.goto('/');
    await second.getByTestId('signin').click();
    await second.waitForURL(/openid-connect\/auth/, { timeout: 30000 });
    const outcome = await asOther(second, 'daniel', 'checker in a second window');
    note('RESULT of the checker signing in in a second window', outcome);
    await expect(second.getByTestId('who-name')).toBeVisible({ timeout: 5000 });
    await maker.page.bringToFront();
    await expect(maker.page.getByTestId('signin-message')).toBeVisible({ timeout: 15000 });
    await maker.noData();
    maker.checker = second;
  });
  await step('5c the checker approves and the audit names two different persons', async () => {
    const p = maker.checker;
    let bearer = '';
    p.on('request', (r) => { const h = r.headers().authorization; if (h?.startsWith('Bearer ')) bearer = h; });
    await p.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: /^Approvals/ }).click();
    await p.getByTestId('approval-row').filter({ hasText: 'Live check: two persons' }).first().click();
    await p.getByTestId('approve').click();
    await expect(p.getByTestId('decided')).toContainText('Approved', { timeout: 15000 });
    const r = await fetch(`${api}/api/v1/payment-blocks/${id}`, { headers: { Authorization: bearer } });
    const b = await r.json();
    log('asked by', b.createdBy, 'approved by', b.approvedBy);
    if (!b.createdBy || !b.approvedBy || b.createdBy === b.approvedBy) throw new Error('the audit does not name two persons');
  });
}

try {
  const run = { signout, failed, expiry, reload, fourEyes }[part];
  if (!run) throw new Error('unknown part');
  await run();
  log(`SESSION ${part}: PASS`);
} catch (e) {
  code = 1;
  log(`SESSION ${part}: FAIL`, e.message.split('\n')[0]);
  for (const [i, p] of pages.entries()) log(`page ${i}:`, new URL(p.url()).pathname);
  // What the person would see: the words on each page and a picture. Fixed text only, no address with a query, no tokens.
  for (const [i, p] of pages.entries()) {
    try {
      const words = (await p.locator('body').innerText({ timeout: 3000 })).replace(/\s+/g, ' ').slice(0, 400);
      log(`page ${i} words:`, words);
      log(`page ${i} fields:`, await p.locator('input:visible').evaluateAll((l) => l.map((x) => `${x.type}:${x.id || x.name}`).join(', ')));
      if (process.env.OUT_DIR) await p.screenshot({ path: `${process.env.OUT_DIR}/session-${part}-page${i}.png` });
    } catch { /* the page is gone */ }
  }
}
await browser.close(); process.exit(code);
