// #658 on the real stack: pay abroad, leave, open it again from Activity, and follow it there without a reload until "Credited".
// Needs only a running stack: node reopen.mjs. Exit 0 pass, 1 failed check, 4 the sign-in did not answer.
import { open, signIn, fail, snap as pictures, log, expect } from './common.mjs';
const hub = process.env.HUB_URL ?? 'http://localhost:8092', kc = 'http://localhost:8180/realms/horus-bank/protocol/openid-connect/token';
const PURPOSE = 'Family support';
async function advance() {
  const tok = (await (await fetch(kc, { method: 'POST', body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'acl-demo', client_secret: process.env.ACL_DEMO_CLIENT_SECRET ?? 'horus-acl-demo' }) })).json()).access_token;
  const r = await fetch(`${hub}/hub/v1/simulator/clock:advance`, { method: 'POST', headers: { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ durationSeconds: 86400 }) });
  log('hub clock +1 day, http', r.status);
  if (!r.ok) throw new Error(await r.text());
}
const { browser, page } = await open(() => {
  window.__frames = [];
  const Real = window.EventSource;
  window.EventSource = class extends Real {
    constructor(...a) { super(...a);
      for (const n of ['payment.status', 'payment.tracking']) super.addEventListener(n, (e) => window.__frames.push({ n, data: e.data }));
      super.addEventListener('error', () => window.__frames.push({ n: 'error' })); }
  };
});
const snap = (name) => pictures(page, `reopen-${name}`);
const button = (name, o = {}) => page.getByRole('button', { name, exact: true, ...o });
const head = page.locator('.sthead h2'), steps = page.locator('.tline li');
const step = async (name, fn) => { try { await fn(); log(`STEP ${name}: PASS`); } catch (e) { log(`STEP ${name}: FAIL`); throw e; } };
let code = 0, id = '', navs = 0;
const reads = [], gets = [];
page.on('request', (r) => { if (r.method() === 'GET' && new URL(r.url()).pathname.startsWith('/v1/')) gets.push([Date.now(), new URL(r.url()).pathname.replace(/(pmt|acc)_\w+/, '{id}')]); });
page.on('request', (r) => { if (/\/tracking$/.test(r.url())) reads.push(r.url()); });
page.on('response', async (r) => { if (r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments') id ||= (await r.json().catch(() => ({}))).paymentId ?? ''; });
/** The page must show the next step because of one pushed event for this payment, not because it read by itself. */
async function newStep(want, where) {
  await page.waitForTimeout(6000);
  const r0 = reads.length, f0 = await page.evaluate(() => window.__frames.length), before = await steps.count();
  await page.waitForTimeout(3000);
  if (reads.length !== r0) throw new Error('the page reads tracking on its own: the check would prove nothing');
  await advance();
  await expect(head).toHaveText(want, { timeout: 60000 });
  const frames = (await page.evaluate(() => window.__frames)).slice(f0);
  log(`${where} shows`, JSON.stringify(want), 'steps', before, '->', await steps.count(), 'reads', reads.length - r0, 'frames', JSON.stringify(frames));
  if (!frames.some((f) => f.n === 'payment.tracking' && JSON.parse(f.data).paymentId === id)) throw new Error('no tracking event for this payment');
  if (frames.some((f) => f.n === 'error')) throw new Error('the stream was interrupted');
}
try {
  await signIn(page);
  await step('1 send a payment abroad', async () => {
    await button('Pay').click();
    await page.getByRole('button', { name: /Overseas/ }).click();
    await page.getByRole('button', { name: /United States/ }).click();
    for (const [l, v] of [['Full name, as on their account', 'Maria Gonzalez'], ['Town or city', 'Miami'], ['Account number', '0012 3456 7890'], ['Bank code (SWIFT)', 'BOFAUS3N'], ['Routing number', '026009593']]) await page.getByLabel(l).fill(v);
    await button('Continue').click();
    await expect(page.getByRole('heading', { name: 'What is it for?' })).toBeVisible({ timeout: 20000 });
    await expect(page.getByRole('radio').first()).toBeVisible();
    await page.getByRole('radio', { name: PURPOSE }).click();
    log('purpose:', PURPOSE);
    await button('Continue').click();
    await page.keyboard.type('1000');
    await button('Get my rate').click();
    await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible({ timeout: 20000 });
    await button('Continue').click();
    await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 60000 });
    await button('Confirm and pay').click();
    await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 20000 });
    await button('Use a code instead').click({ timeout: 30000 });
    await page.getByLabel('Code', { exact: true }).fill('246810');
    await button('Confirm').click();
    await expect(button('Track this payment')).toBeVisible({ timeout: 60000 });
    if (!id) throw new Error('no payment id seen');
    log('payment', id);
  });
  await step('2 result after Back from tracking shows what the payee gets', async () => {
    await button('Track this payment').click();
    await expect(head).toHaveText('Sent', { timeout: 60000 });
    await button('Back').click();
    await expect(page.getByText('US$1,000.00').first()).toBeVisible();
    await expect(page.getByText(/^S\$\d/)).toHaveCount(0);
    await snap('1-result-after-back');
    await button('Done').click();
  });
  page.on('framenavigated', (f) => { if (f === page.mainFrame()) navs++; });
  await page.evaluate(() => { window.__same = true; });
  await step('3 opened again from Activity: details', async () => {
    const row = page.getByRole('button', { name: /Overseas bank transfer|M\*\*\* G\*\*\*|Maria/ }).first();
    await expect(async () => { await button('Home').click(); await button('Activity').click(); await expect(row).toBeVisible({ timeout: 3000 }); }).toPass({ timeout: 60000 });
    await snap('2-activity');
    const [read] = await Promise.all([page.waitForRequest((r) => /\/receipt$/.test(r.url())), row.click()]);
    if (!read.url().includes(id)) throw new Error('the row opened another payment');
    await expect(head).toHaveText('Sent', { timeout: 20000 });
    await expect(page.getByText('M*** G***')).toBeVisible();
    await expect(page.getByText('US$1,000.00')).toBeVisible();
    await snap('3-details-sent');
  });
  await step('4 a new step appears on the open details', async () => { await newStep('With another bank', 'details'); await snap('4-details-another-bank'); });
  await step('5 the tracking shows the same', async () => {
    await button('Track this payment').click();
    await expect(head).toHaveText('With another bank', { timeout: 20000 });
    await expect(page.getByText('You paid')).toBeVisible();
    await expect(steps).toHaveCount(2);
    await snap('5-tracking-another-bank');
  });
  await step('6 the open tracking reaches Credited', async () => { await newStep('Credited', 'tracking'); await expect(page.locator('.sttile.moved')).toBeVisible(); await snap('6-tracking-credited'); });
  await step('7 Back shows the same state', async () => {
    await button('Back').click();
    await expect(head).toHaveText('Credited', { timeout: 20000 });
    await expect(page.locator('.sttile.moved')).toBeVisible();
    await snap('7-details-credited');
    // The state has to stay: a page that shows it for a moment and then an error is a failure.
    await expect(head).toHaveText('Credited', { timeout: 1000 });
  });
  await step('8 no reload since Activity was opened', async () => { if (navs || !(await page.evaluate(() => window.__same === true))) throw new Error(`loaded again (${navs})`); });
} catch (e) { code = e.signIn ? 4 : 1; await fail(page, 'LIVE', e); }
const last = gets.filter(([at]) => at > Date.now() - 60000), by = {};
for (const [, p] of last) by[p] = (by[p] ?? 0) + 1;
log('reads of the app in the last minute:', last.length, JSON.stringify(by));
log('LIVE LOOK:', code ? 'FAIL' : 'PASS');
await browser.close(); process.exit(code);
