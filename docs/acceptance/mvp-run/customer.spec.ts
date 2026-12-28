import { expect, test, type Browser, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createServer, request as httpRequest } from 'node:http';
import { resolve } from 'node:path';

const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/mvp-screens');
const code = '246810';
const run = process.env['RUN'] ?? 'R1';
const WITH = new Set((process.env['ACCEPT_WITH'] ?? '').split(/[\s,]+/).filter(Boolean));
const has = (...prs: number[]) => prs.every((n) => WITH.has(String(n)));
test.setTimeout(240_000);
test.beforeEach(async ({ page }) => { if (process.env['SPACE']) await page.waitForTimeout(Number(process.env['SPACE'])); });
test.use({ deviceScaleFactor: 1, viewport: { width: 1440, height: 900 } });
test.afterEach(async ({ browser }, info) => { if (info.status !== info.expectedStatus) await failurePhotos(browser, info.title, info.errors.map((e) => e.message ?? '')); });

async function failurePhotos(browser: Browser, title: string, errors: string[]) {
  const slug = `${run}-${title}`.toLowerCase().replace(/[^a-z0-9]+/g, '-').slice(0, 70);
  mkdirSync(out, { recursive: true });
  writeFileSync(resolve(out, `FAIL-${slug}.txt`), errors.map((e) => e.replace(/\u001b\[[0-9;]*m/g, '').split('\n').slice(0, 6).join('\n')).join('\n---\n') + '\n');
  for (const [i, p] of browser.contexts().flatMap((c) => c.pages()).entries()) {
    console.log(`FAILED ${title}, page ${i + 1}, headings: ${(await headings(p).catch(() => ['not readable'])).join(' | ')}`);
    await photo(p, `FAIL-${slug}-${i + 1}`).catch((e) => console.log(`FAILED ${title}, no picture of page ${i + 1}: ${String(e).split('\n')[0]}`));
  }
}

const ERROR_WORDS = /could not|cannot reach the bank|went wrong|something stopped|too many tries|did not go through|was not sent|nothing was sent|not get an answer|not on PayNow|has expired|took too long|timed out/i;
const ERROR_PLACES = '.hint.error, .notice.error, .emptyst[role=alert], p.banner[role=alert]:not(.calm), div.banner[role=alert]';
const NOT_SENT = /Nothing was sent|We could not move it|could not be completed/;
function keepPayment(key: string, id: string, minor: number, reference: string) {
  expect(id).toMatch(/^pmt_/);
  mkdirSync(out, { recursive: true });
  writeFileSync(resolve(out, `kept-${key}.json`), JSON.stringify({ id, minor, reference }));
}
async function nextPaymentId(page: Page) {
  const r = await page.waitForResponse((x) => x.request().method() === 'POST' && new URL(x.url()).pathname === '/v1/payments' && x.ok(), { timeout: 60_000 });
  return ((await r.json()) as { paymentId: string }).paymentId;
}
const headings = async (page: Page) => (await page.locator('h1, h2').allInnerTexts()).map((x) => x.replace(/\s+/g, ' ').trim()).filter(Boolean);
/**
 * Nothing is loading, the customer is signed in, and no error is on the screen but the one the step is about. `wanted` has to be there;
 * `known` may be there, for example an older payment in a list. Returns the headings.
 */
async function screenIs(page: Page, name: string, wanted?: RegExp, known?: RegExp) {
  await expect(page.locator('[aria-label="Loading"]'), `${name}: nothing is loading`).toHaveCount(0, { timeout: 15_000 });
  await expect(page.getByRole('button', { name: 'Log in' }), `${name}: signed in`).toHaveCount(0);
  const lines = (await page.locator('body').innerText()).split('\n').map((x) => x.trim()).filter((x) => ERROR_WORDS.test(x));
  const boxes = (await page.locator(ERROR_PLACES).filter({ visible: true }).allInnerTexts()).map((x) => x.replace(/\s+/g, ' ').trim());
  const errors = [...lines, ...boxes];
  const is = (words: RegExp | undefined, x: string) => words !== undefined && new RegExp(words.source, 'i').test(x); // a style may show the words in capitals
  expect(errors.filter((x) => !is(wanted, x) && !is(known, x)), `${name}: no other error is on the screen`).toEqual([]);
  if (wanted) expect(errors.filter((x) => is(wanted, x)).length, `${name}: the screen says ${wanted}`).toBeGreaterThan(0);
  const seen = await headings(page);
  expect(await page.locator('body').innerText(), `${name}: the screen is not empty`).toMatch(/\S/);
  return seen;
}
async function snap(page: Page, name: string, wanted?: RegExp, known?: RegExp) {
  const before = await screenIs(page, name, wanted, known);
  await photo(page, name);
  await page.waitForTimeout(500);
  expect(await screenIs(page, name, wanted, known), `${name}: the same screen after the picture`).toEqual(before);
}
async function photo(page: Page, name: string) {
  mkdirSync(out, { recursive: true });
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(300);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
  writeFileSync(resolve(out, `${name}.page`), await page.locator('body').innerText());
}

async function signIn(page: Page, user = 'satish', password = 'Satish-demo-1') {
  logPaymentReads(page);
  await page.goto('/');
  await page.getByLabel('Username').fill(user);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor({ timeout: 20_000 });
}
const type = async (page: Page, digits: string) => {
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
};
const retype = async (page: Page, digits: string) => {
  for (let i = 0; i < 8; i++) await page.keyboard.press('Backspace');
  await type(page, digits);
};
const home = async (page: Page) => { await page.goto('/'); await page.getByRole('navigation', { name: 'Main' }).waitFor(); };
const pay = (page: Page) => page.getByRole('button', { name: 'Pay', exact: true }).click();
const stepUp = async (page: Page) => {
  await expect(page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ })).toBeVisible({ timeout: 15_000 });
  const alt = page.getByRole('button', { name: 'Use a code instead' });
  await alt.or(page.getByLabel('Code')).first().waitFor({ timeout: 15_000 });
  if (await alt.isVisible().catch(() => false)) await alt.click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
};

const ACC = { satishEveryday: '100-200001-1', satishSavings: '100-200002-9', rohanEveryday: '100-300001-5' } as const;
interface Entry { entryId: string; direction: string; amount: { amountMinor: number }; entryType: string; reference: string; endToEndId?: string; balanceAfter: { amountMinor: number } }
async function book(page: Page, id: string) {
  const kc = 'http://localhost:8180/realms/horus-bank/protocol/openid-connect/token';
  const tok = await (await page.request.post(kc, { form: { grant_type: 'client_credentials', client_id: 'acl-demo', client_secret: process.env['ACL_DEMO_CLIENT_SECRET'] ?? 'horus-acl-demo' } })).json();
  const headers = { Authorization: `Bearer ${tok.access_token}` };
  const core = process.env['CORE_ACL_URL'] ?? 'http://localhost:8091';
  const a = await page.request.get(`${core}/core/v1/accounts/${id}`, { headers });
  expect(a.status()).toBe(200);
  const e = await page.request.get(`${core}/core/v1/accounts/${id}/entries?limit=100`, { headers });
  expect(e.status()).toBe(200);
  const acc = await a.json();
  return { balance: acc.balance.amountMinor as number, available: acc.availableBalance.amountMinor as number, entries: (await e.json()).data as Entry[] };
}
type Book = Awaited<ReturnType<typeof book>>;
function moved(name: string, before: Book, after: Book, minor: number) {
  const known = new Set(before.entries.map((x) => x.entryId));
  const fresh = after.entries.filter((x) => !known.has(x.entryId));
  const net = fresh.reduce((n, x) => n + (x.direction === 'CREDIT' ? 1 : -1) * x.amount.amountMinor, 0);
  console.log(`BOOKS ${name}: ${before.balance} -> ${after.balance}; ` + fresh.map((x) => `${x.direction} ${x.amount.amountMinor} ${x.entryType} ${x.reference} balanceAfter ${x.balanceAfter.amountMinor}`).join('; '));
  expect(after.balance - before.balance).toBe(minor);
  expect(after.available - before.available).toBe(minor);
  expect(net).toBe(minor);
  return fresh;
}
function twoLegs(debits: Entry[], credits: Entry[], minor: number) {
  expect(debits.map((x) => [x.direction, x.amount.amountMinor])).toEqual([['DEBIT', minor]]);
  expect(credits.map((x) => [x.direction, x.amount.amountMinor])).toEqual([['CREDIT', minor]]);
  expect(credits[0]!.reference).toBe(debits[0]!.reference);
}
/**
 * The bank asks for the code, from the first cent, on every payment to a payee that is not known (#762). A payee is known when the customer
 * has saved it and has already confirmed a payment to it: an account number, a PayNow number and a QR code are new each time.
 * A payment that goes on without the code fails here. `next` is what the screen shows when it went on.
 */
const askedForCode = async (page: Page, next?: ReturnType<Page['locator']>) => {
  const sent = next ?? page.getByText('Sent', { exact: true });
  const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  await expect(sheet.or(sent).first()).toBeVisible({ timeout: 40_000 });
  await expect(sheet, 'the code is asked for').toBeVisible();
  await stepUp(page);
};
const NEW_PAYEE = 'New payee. We will ask you to confirm it is you.';
async function newPayeeLine(page: Page, isNew = true) {
  if (!isNew) return expect(page.getByText(NEW_PAYEE), 'a known payee is not called new').toHaveCount(0);
  if (!has(763)) return console.log('NOT ASKED FOR (#762): Review says that the payee is new');
  await expect(page.getByText(NEW_PAYEE, { exact: true })).toBeVisible({ timeout: 15_000 });
}
function codesStarted(page: Page) {
  const paths: string[] = [];
  page.on('request', (q) => { const p = new URL(q.url()).pathname; if (q.method() === 'POST' && p === '/v1/payments/step-ups') paths.push(p); });
  return paths;
}
const receipt = async (page: Page) => {
  await expect(page.getByRole('button', { name: 'Done', exact: true })).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText('Sent', { exact: true })).toBeVisible();
  await expect(page.getByText('Arrived', { exact: true })).toHaveCount(0);
};
const rowsOf = async (page: Page) => (await page.locator('dl .kv, dl > div').allInnerTexts()).map((x) => x.replace(/\n+/g, ' = '));
async function bankReference(page: Page, booked: string) {
  const t0 = Date.now();
  const row = page.locator('.kv').filter({ hasText: 'Bank reference' });
  await expect(row).toBeVisible({ timeout: 10_000 });
  console.log(`bank reference on screen ${Date.now() - t0} ms after the receipt was checked: ${await row.locator('dd').innerText()}`);
  await expect(row.locator('dd')).toHaveText(booked);
}
const sgd = (minor: number) => 'S$' + (minor / 100).toLocaleString('en-SG', { minimumFractionDigits: 2 });
async function doneShowsFreshBalance(page: Page, name: string, account: string) {
  const core = await book(page, account);
  let loads = 0;
  const onLoad = () => { loads += 1; };
  page.on('domcontentloaded', onLoad);
  await page.getByRole('button', { name: 'Done', exact: true }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  const first = (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' ');
  const t0 = Date.now();
  await expect(page.getByText(sgd(core.balance)).first()).toBeVisible({ timeout: 10_000 });
  console.log(`FRESH ${name}: core ${core.balance}, on Home at first paint: ${first.includes(sgd(core.balance))}, seen after ${Date.now() - t0} ms, page loads ${loads}`);
  page.off('domcontentloaded', onLoad);
  expect(loads).toBe(0);
}
async function second(browser: Browser) { const ctx = await browser.newContext({ baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:8080', viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 }); return ctx.newPage(); }

test.describe('R1 customer app', () => {
  test.skip(run !== 'R1');

  test('AT-01 own transfer', async ({ page }) => {
    const codes = codesStarted(page);
    await signIn(page);
    const [e0, s0] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings)];
    await expect(page.getByText('S$5,000.00').first()).toBeVisible();
    await expect(page.getByText('S$10,000.00').first()).toBeVisible();
    await snap(page, 'at01-1-home');
    await pay(page);
    await page.getByRole('button', { name: /Between my accounts/ }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '100');
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText('You are moving')).toBeVisible();
    await newPayeeLine(page, false);
    await snap(page, 'at01-2-review');
    await page.getByRole('button', { name: 'Move S$100.00' }).click();
    await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 20_000 });
    const line = (k: string) => page.locator('dl > *').filter({ has: page.getByText(k, { exact: true }) }).locator('dd');
    await expect(line('Everyday now')).toHaveText('S$4,900.00');
    await expect(line('Savings now')).toHaveText('S$10,100.00');
    expect(codes, 'the customer’s own account asks for no code').toEqual([]);
    await snap(page, 'at01-3-receipt');
    console.log('AT-01 receipt: ' + (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -10_000);
    const c = moved('Satish Savings', s0, await book(page, ACC.satishSavings), 10_000);
    twoLegs(d, c, 10_000);
    await doneShowsFreshBalance(page, 'AT-01 own transfer', ACC.satishEveryday);
    await expect(page.getByText('S$4,900.00').first()).toBeVisible();
    await expect(page.getByText('S$10,100.00').first()).toBeVisible();
    await snap(page, 'at01-4-home-after');
  });

  test('AT-02 pay another bank', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /To an account number/ }).click();
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '120');
    await page.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(page);
    const created = nextPaymentId(page);
    await page.getByRole('button', { name: 'Send S$120.00' }).click();
    const id = await created;
    await askedForCode(page);
    await receipt(page);
    await expect(page.getByRole('button', { name: 'Save Lim Mei Ling as a payee' })).toBeVisible();
    await snap(page, 'at02-2-sent');
    console.log('AT-02 rows: ' + (await rowsOf(page)).join(' | '));
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -12_000);
    expect(d.map((x) => x.direction)).toEqual(['DEBIT']);
    await bankReference(page, d[0]!.reference);
    keepPayment('at02', id, 12_000, d[0]!.reference);
    await snap(page, 'at02-3-bank-reference');
    console.log('AT-02 rows with the reference: ' + (await rowsOf(page)).join(' | '));
    await page.setViewportSize({ width: 390, height: 844 });
    await page.waitForTimeout(400);
    await page.screenshot({ path: resolve(out, '390x844-at02-3-bank-reference.png') });
    const row = page.locator('.kv').filter({ hasText: 'Bank reference' });
    const box = await row.evaluate((el) => {
      const r = el.querySelector('dd')!; const k = el.querySelector('dt')!; const b = r.getBoundingClientRect(); const kb = k.getBoundingClientRect();
      const range = document.createRange(); range.selectNodeContents(r);
      return { pageScroll: document.documentElement.scrollWidth, right: Math.round(b.right), clipped: r.scrollWidth > r.clientWidth + 1, overlap: kb.right > b.left + 1 && kb.bottom > b.top + 1 && kb.top < b.bottom - 1, lines: new Set([...range.getClientRects()].map((q) => Math.round(q.top))).size };
    });
    console.log('AT-02 at 390px: ' + JSON.stringify(box));
    expect(box.pageScroll).toBeLessThanOrEqual(390);
    expect(box.right).toBeLessThanOrEqual(390);
    expect(box.clipped).toBe(false);
    expect(box.overlap).toBe(false);
    await screenIs(page, 'at02-3 at 390');
    await page.setViewportSize({ width: 1440, height: 900 });
    await doneShowsFreshBalance(page, 'AT-02 account', ACC.satishEveryday);
  });

  test('AT-03 PayNow name check and unknown mobile', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /^PayNow/ }).click();
    await page.getByRole('textbox').first().fill('91112222');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await expect(page.getByText('T** W** M***')).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at03-1-name');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '25');
    await page.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(page);
    await page.getByRole('button', { name: 'Send S$25.00' }).click();
    await askedForCode(page);
    await receipt(page);
    await snap(page, 'at03-2-sent');
    console.log('AT-03 rows: ' + (await rowsOf(page)).join(' | '));
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -2_500);
    await bankReference(page, d[0]!.reference);
    await snap(page, 'at03-2-sent');
    await doneShowsFreshBalance(page, 'AT-03 PayNow', ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /^PayNow/ }).click();
    await page.getByRole('textbox').first().fill('80000000');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await page.waitForTimeout(3000);
    await expect(page.getByRole('button', { name: 'Continue' })).toHaveCount(0);
    console.log('AT-03 unknown: ' + (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    await snap(page, 'at03-3-unknown', /That number is not on PayNow/);
  });

  test('AT-04 SGQR', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /Scan or paste a QR/ }).click();
    await page.getByLabel('QR code text').fill('00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40');
    await page.getByRole('button', { name: 'Read the code' }).click();
    await expect(page.getByText(/Kopi Corner/i).first()).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('The code sets this amount.')).toBeVisible();
    await snap(page, 'at04-1-merchant');
    await page.getByRole('button', { name: 'Continue' }).click();
    await newPayeeLine(page);
    await page.getByRole('button', { name: 'Send S$12.50' }).click();
    await askedForCode(page);
    await receipt(page);
    await expect(page.getByRole('button', { name: /as a payee/ })).toHaveCount(0);
    await snap(page, 'at04-2-sent');
    console.log('AT-04 rows: ' + (await rowsOf(page)).join(' | '));
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_250);
    await bankReference(page, d[0]!.reference);
    await snap(page, 'at04-2-sent');
    await doneShowsFreshBalance(page, 'AT-04 QR', ACC.satishEveryday);
  });

  test('AT-05 new payee asks step-up once', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByRole('button', { name: /Add a payee/ }).click();
    await page.getByLabel(/Name/).first().fill('Rohan at DBS');
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('5550001112');
    await page.getByRole('button', { name: /Save payee/ }).click();
    await stepUp(page);
    if (has(758)) await expect(page.locator('.sline').filter({ hasText: 'Payee saved' })).toBeVisible({ timeout: 15_000 });
    await page.waitForTimeout(2000);
    await snap(page, 'at05-1-saved');
    await page.getByText('Rohan at DBS').first().click();
    const payBtn = page.getByRole('button', { name: /^Pay/ }).first();
    if (await payBtn.isVisible().catch(() => false)) await payBtn.click();
    await type(page, '30');
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText(/New payee/)).toBeVisible();
    await snap(page, 'at05-2-newpayee-review');
    await page.getByRole('button', { name: 'Send S$30.00' }).click();
    await stepUp(page);
    await receipt(page);
    await home(page);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByText('Rohan at DBS').first().click();
    if (await payBtn.isVisible().catch(() => false)) await payBtn.click();
    await type(page, '31');
    await page.getByRole('button', { name: 'Review' }).click();
    const send31 = page.getByRole('button', { name: 'Send S$31.00' });
    await expect(send31).toBeVisible();
    await newPayeeLine(page, false);
    const codes = codesStarted(page);
    await send31.click();
    if (await page.getByText('Too many tries').waitFor({ timeout: 3000 }).then(() => true, () => false)) {
      console.log('AT-05: ' + (await reads(page)));
      await waitThenTryAgain(page);
    }
    await receipt(page);
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
    expect(codes, 'saved and confirmed once: no code').toEqual([]);
    await snap(page, 'at05-3-second-sent');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -6_100);
    await doneShowsFreshBalance(page, 'AT-05 saved payee', ACC.satishEveryday).catch((e) => { console.log('AT-05 after Done: ' + String(e).split('\n')[0]); throw e; });
  });

  test('AT-06 PayNow registration', async ({ page, browser }) => {
    await signIn(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /Receive with PayNow/ }).click();
    await expect(page.getByText('Nothing linked yet.')).toBeVisible();
    if (has(758)) { // a number that is too short is said so when the field is left, before anything is sent
      await page.getByLabel('Your mobile number or NRIC').fill('8111');
      await page.getByLabel('Your mobile number or NRIC').blur();
      await expect(page.getByText('A Singapore mobile number has 8 digits.')).toBeVisible();
    }
    await page.getByLabel('Your mobile number or NRIC').fill('91234567');
    await expect(page.getByText('A Singapore mobile number has 8 digits.')).toHaveCount(0);
    await page.getByRole('button', { name: 'Link it' }).click();
    await stepUp(page);
    await expect(page.getByText('PayNow is linked')).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at06-1-linked');
    await page.getByRole('button', { name: 'Done' }).click();
    await expect(page.getByText('Mobile ****4567')).toBeVisible();
    const r = await second(browser);
    await signIn(r, 'rohan', 'Rohan-demo-1');
    await pay(r);
    await r.getByRole('button', { name: /^PayNow/ }).click();
    await r.getByRole('textbox').first().fill('91234567');
    await r.getByRole('button', { name: 'Check the name' }).click();
    await expect(r.getByRole('button', { name: 'Continue' })).toBeVisible({ timeout: 15_000 });
    console.log('AT-06 name check: ' + (await r.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    await snap(r, 'at06-2-rohan-sees-name');
    const [r0, s0] = [await book(r, ACC.rohanEveryday), await book(r, ACC.satishEveryday)];
    await r.getByRole('button', { name: 'Continue' }).click();
    await type(r, '5');
    await r.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(r);
    await r.getByRole('button', { name: 'Send S$5.00' }).click();
    await askedForCode(r);
    await receipt(r);
    await snap(r, 'at06-3-rohan-sent');
    console.log('AT-06 receipt: ' + (await r.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    const debit = moved('Rohan Everyday', r0, await book(r, ACC.rohanEveryday), -500);
    const credit = moved('Satish Everyday', s0, await book(r, ACC.satishEveryday), 500);
    twoLegs(debit, credit, 500);
    await doneShowsFreshBalance(r, 'AT-06 rohan paid', ACC.rohanEveryday);
    await home(page);
    const now = (s0.balance + 500) / 100;
    await expect(page.getByText('S$' + now.toLocaleString('en-SG', { minimumFractionDigits: 2 })).first()).toBeVisible();
    await snap(page, 'at06-4-satish-home-after');
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /Receive with PayNow/ }).click();
    await page.getByRole('button', { name: 'Remove link' }).click();
    await expect(page.getByText('Nothing linked yet.').or(page.getByRole('heading', { name: 'Remove this link?' })).first()).toBeVisible();
    const asksFirst = await page.getByRole('heading', { name: 'Remove this link?' }).isVisible();
    console.log(`AT-06 "Remove this link?" page shown: ${asksFirst}`);
    if (asksFirst) await page.getByRole('button', { name: 'Remove link' }).click();
    await expect(page.getByText('Nothing linked yet.')).toBeVisible({ timeout: 15_000 });
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
    await snap(page, 'at06-5-removed');
    await home(r);
    await pay(r);
    await r.getByRole('button', { name: /^PayNow/ }).click();
    await r.getByRole('textbox').first().fill('91234567');
    await r.getByRole('button', { name: 'Check the name' }).click();
    const unknown = r.getByText(/That number is not on PayNow/);
    const tooMany = r.getByText('Too many tries');
    const answered = unknown.or(tooMany).or(r.getByRole('button', { name: 'Continue' }));
    await expect(answered.first()).toBeVisible({ timeout: 20_000 });
    if (await tooMany.isVisible()) await waitThenTryAgain(r);
    await expect(unknown.first()).toBeVisible({ timeout: 20_000 });
    await expect(r.getByRole('button', { name: 'Continue' })).toHaveCount(0);
    console.log('AT-06 after removal: ' + (await r.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    await snap(r, 'at06-6-rohan-not-found', /That number is not on PayNow/);
  });

  test('AT-09 large payment approval sheet', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /To an account number/ }).click();
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '3000');
    await page.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(page);
    await page.getByRole('button', { name: 'Send S$3,000.00' }).click();
    await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('Your approval covers these details.')).toBeVisible();
    await expect(page.getByText(/scam|risk/i)).toHaveCount(0);
    await snap(page, 'at09-1-approve-sheet');
    await stepUp(page);
    await receipt(page);
    await snap(page, 'at09-2-sent');
    console.log('AT-09 rows: ' + (await rowsOf(page)).join(' | '));
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -300_000);
    await doneShowsFreshBalance(page, 'AT-09 approved', ACC.satishEveryday);
  });
});

test.describe('R2 Money Lock', () => {
  test.skip(run !== 'R2');
  test('AT-12 locked money refuses an own transfer', async ({ page }) => {
    await signIn(page);
    const [e0, s0] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings)];
    await expect(page.getByText('S$4,990.00').first()).toBeVisible();
    await snap(page, 'at12-1-home');
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /^Money Lock/ }).click();
    await expect(page.getByText(/It unlocks on .* Until then it stays locked\./)).toBeVisible();
    await snap(page, 'at12-2-moneylock-unlocking');
    await home(page);
    await pay(page);
    await page.getByRole('button', { name: /Between my accounts/ }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '2500');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Move S$2,500.00' }).click();
    await expect(page.getByRole('heading', { name: 'Some of your money is locked' })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
    await expect(page.getByText('S$3,000.00').first()).toBeVisible();
    await expect(page.getByText('S$1,990.00').first()).toBeVisible();
    await expect(page.getByRole('button', { name: 'Change amount' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Open Money Lock' })).toBeVisible();
    await snap(page, 'at12-3-refusal-money-locked', NOT_SENT);
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    moved('Satish Savings', s0, await book(page, ACC.satishSavings), 0);
  });
});

test.describe('R4 alerts, activity, returned receipt', () => {
  test.skip(run !== 'R4');
  test('AT-18 AT-26 customer screens', async ({ page }) => {
    const older = /was not sent|Nothing was sent|could not be completed/; // the scenes before left refused payments in the lists
    await signIn(page);
    await snap(page, 'r4-1-home', undefined, older);
    interface Alert { alertId: string; kind: string; title: string; body: string; amount?: Minor; paymentId?: string }
    const r = await page.request.get('/v1/payments/alerts?limit=100');
    expect(r.status()).toBe(200);
    const alerts = ((await r.json()) as { data: Alert[] }).data;
    console.log('READ AT-18 alerts of the bank: ' + JSON.stringify(alerts));
    const only = (kind: string, from: number, to: number) => {
      const found = alerts.filter((a) => a.kind === kind && (a.amount?.amountMinor ?? 0) >= from && (a.amount?.amountMinor ?? 0) <= to);
      expect(found, `one ${kind} alert of the scene's amount`).toHaveLength(1);
      return found[0]!;
    };
    const credit = only('CREDIT_RECEIVED', 5_000, 5_899);
    const back = only('PAYMENT_RETURNED', 100_310, 100_399);
    const minor = back.amount!.amountMinor;
    const sign = has(743) ? 'S$' : 'SGD ';
    const plain = (n: number) => (n / 100).toLocaleString('en-SG', { minimumFractionDigits: 2 });
    expect(credit.body).toContain(`${sign}${plain(credit.amount!.amountMinor)} arrived from T** W*** M***`);
    expect(back.body).toContain(`${sign}${plain(minor)} is back in your account`);
    const entries = (await book(page, ACC.satishEveryday)).entries;
    expect(entries.filter((x) => x.direction === 'CREDIT' && x.amount.amountMinor === credit.amount!.amountMinor)).toHaveLength(1);
    expect(entries.filter((x) => x.entryType === 'RETURN' && x.amount.amountMinor === minor).map((x) => x.direction)).toEqual(['CREDIT']);
    const receiptOf = await page.request.get(`/v1/payments/${back.paymentId}/receipt`);
    expect(receiptOf.status()).toBe(200);
    expect(((await receiptOf.json()) as { payment: { paymentId: string; status: string } }).payment).toMatchObject({ paymentId: back.paymentId, status: 'RETURNED' });

    const openAlerts = () => page.getByRole('button', { name: /Alerts|Notifications/ }).first().click();
    const alertRow = (a: Alert) => page.locator('button.alertrow').filter({ hasText: a.title }).filter({ hasText: a.body });
    const returned = async () => {
      await expect(page.getByText('Money came back').first()).toBeVisible({ timeout: 15_000 });
      await expect(page.getByText(`S$${plain(minor)}`).first()).toBeVisible();
      await expect(page.getByText('The money is back in your account.').first()).toBeVisible();
    };
    await openAlerts();
    await expect(alertRow(credit)).toHaveCount(1, { timeout: 15_000 });
    await expect(alertRow(credit)).toContainText('Money received');
    await expect(alertRow(back)).toHaveCount(1);
    await expect(alertRow(back)).toContainText('It came back');
    console.log('READ AT-18 alerts: ' + (await reads(page)));
    const sentence = `${sign}${plain(minor)} is back in your account. The account could not receive it.`;
    expect(back.body).toBe(sentence);
    await snap(page, 'at18-1-alerts', undefined, new RegExp(`${older.source}|^${sentence.replace(/[.$]/g, '\\$&')}$`));
    await alertRow(back).click();
    await returned();
    await snap(page, 'at18-3-payment-from-the-alert');
    await home(page);
    await page.getByRole('button', { name: 'Activity', exact: true }).click();
    const row = page.getByRole('button', { name: new RegExp(plain(minor).replace('.', '\\.')) }).first();
    await expect(row).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at18-2-activity', undefined, older);
    await row.click();
    await returned();
    console.log('READ AT-26 returned payment: ' + (await reads(page)));
    await snap(page, 'at17-26-returned-receipt');
  });
});

test.describe('R2b a blocked customer', () => {
  test.skip(run !== 'R2b');
  test('AT-11 a payment of a blocked customer is refused in general words', async ({ page }) => {
    await signIn(page);
    const [e0, s0, limits] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings), await limitsNow(page)];
    const created = nextPaymentId(page);
    await pay(page);
    await page.getByRole('button', { name: /Between my accounts/ }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '15');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Move S$15.00' }).click();
    const id = await created;
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible({ timeout: 25_000 });
    await expect(page.getByRole('heading', { name: 'We could not move it', exact: true })).toBeVisible();
    await expect(page.getByText('The payment could not be completed. No money moved. Please contact us if you need help.', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Back to home' })).toBeVisible();
    console.log('AT-11 blocked: ' + (await reads(page)) + ' | buttons ' + (await page.getByRole('button').allInnerTexts()).join(', '));
    const cause = page.getByText(/paused|blocked|suspended|on hold|safety check/i);
    await expect(cause).toHaveCount(0);
    await snap(page, 'at11-1-blocked', NOT_SENT);
    const answer = await (await page.request.get(`/v1/payments/${id}`)).json() as { status: string; reasonCode?: string };
    expect(answer).toMatchObject({ status: 'REJECTED', reasonCode: 'PAYMENT_DECLINED' });
    expect(JSON.stringify(answer)).not.toMatch(/paused|blocked|suspended/i);
    await page.getByRole('button', { name: 'Back to home' }).click();
    await page.getByRole('navigation', { name: 'Main' }).waitFor();
    await expect(page.locator('.hbal'), 'Home shows the balance, locked money included').toContainText(sgd(e0.balance), { timeout: 10_000 });
    await expect(cause).toHaveCount(0);
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    moved('Satish Savings', s0, await book(page, ACC.satishSavings), 0);
    expect(await limitsNow(page), 'every limit and what is used of it, as before').toEqual(limits);
    await openLimits(page);
    await limitsAgree(page, {});
    await refusedAtTheStart(page, id, 'S$15.00', 'at11-2-no-row-in-activity');
  });
});

test.describe('R4 direct debit', () => {
  test.skip(run !== 'R4-giro');
  test('AT-15 approve a direct debit with a limit', async ({ page }) => {
    page.on('response', async (r) => { if (r.request().method() === 'POST' && /direct-debits|step-ups/.test(r.url())) console.log('AT-15 http ' + r.status() + ' ' + new URL(r.url()).pathname + ' request limit ' + JSON.stringify(r.request().postDataJSON()?.perDebitLimit ?? null) + ' ' + (r.ok() ? '' : await r.text())); });
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /Direct debits/ }).click();
    await page.waitForTimeout(1500);
    await snap(page, 'at15-1-request-waiting');
    await page.getByRole('button', { name: /Asks to collect|Harbour Life/ }).first().click();
    await expect(page.getByText('Most each time').first()).toBeVisible();
    await snap(page, 'at15-2-request');
    await page.getByRole('button', { name: 'Approve', exact: true }).click();
    await stepUp(page);
    await expect(page.getByText('Direct debit approved')).toBeVisible({ timeout: 20_000 });
    console.log('AT-15 approved: ' + (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    await snap(page, 'at15-3-approved');
  });
});

const toLimMeiLingReview = async (page: Page, digits: string) => {
  await pay(page);
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill('0123456789');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await newPayeeLine(page);
};
const toLimMeiLing = async (page: Page, digits: string, shown: string) => {
  await toLimMeiLingReview(page, digits);
  await page.getByRole('button', { name: `Send ${shown}` }).click();
};
const reads = async (page: Page) => (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | ');
async function refused(page: Page, tag: string) {
  await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible({ timeout: 25_000 });
  await page.waitForTimeout(500);
  console.log(`${tag} customer reads: ${await reads(page)}`);
}
async function refusalShots(page: Page, name: string) {
  await snap(page, name, NOT_SENT);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForTimeout(400);
  await page.screenshot({ path: resolve(out, `390x844-${name}.png`) });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await screenIs(page, `${name} at 390`, NOT_SENT);
  await page.setViewportSize({ width: 1440, height: 900 });
}
const logged = new WeakSet<Page>();
function logPaymentReads(page: Page) {
  if (logged.has(page)) return;
  logged.add(page);
  page.on('response', async (r) => {
    const p = new URL(r.url()).pathname;
    if (/\/v1\/payments\/pmt_[A-Z0-9]+$/.test(p)) { const b = await r.json().catch(() => null); if (b?.status === 'REJECTED') console.log(`READ ${p} ${r.status()} ${JSON.stringify({ reasonCode: b.reasonCode, reasonMessage: b.reasonMessage, limit: b.limit ?? null })}`); }
    else if (r.status() >= 400) console.log(`HTTP ${r.status()} ${r.request().method()} ${p} ${(await r.text().catch(() => '')).slice(0, 300)}`);
  });
}

const APPROVE = /\/v1\/payments\/direct-debits\/[^/]+:approve$/;
async function useUpTheMinute(page: Page) {
  for (let i = 0; i < 40; i++) {
    const r = await page.request.post('/v1/payments/billers/SINGTEL:check-reference', { data: { reference: '1' } });
    if (r.status() !== 429) continue;
    const left = Number(r.headers()['retry-after'] ?? 0);
    console.log(`the edge answers 429 after ${i} more commands, ${left} s left`);
    if (left >= 8) return;
    await page.waitForTimeout((left + 1) * 1000);
  }
  throw new Error('the limit of the edge was not met');
}
test.describe('R4 direct debit with no wait', () => {
  test.skip(run !== 'R4-giro-nowait');
  test('AT-15 cause of the refused first try', async ({ page }) => {
    let posts = 0;
    let wait = 0;
    page.on('response', async (r) => {
      const u = new URL(r.url());
      if (!u.pathname.startsWith('/v1/') && !u.pathname.startsWith('/bff')) return;
      if (r.request().method() !== 'GET') posts += 1;
      if (r.request().method() !== 'GET' || !r.ok()) console.log(`AT-15 cause: ${new Date().toISOString().slice(11, 23)} ${r.request().method()} ${u.pathname} ${r.status()} retry-after ${r.headers()['retry-after'] ?? '-'} ${r.ok() ? '' : (await r.text().catch(() => '')).slice(0, 300)}`);
      if (r.status() === 429) wait = Math.max(wait, Number(r.headers()['retry-after'] ?? 60));
    });
    const approvals: number[] = [];
    page.on('response', (r) => { if (APPROVE.test(r.url())) approvals.push(r.status()); });
    let used = false;
    await page.route(APPROVE, async (route) => { if (!used) { used = true; await useUpTheMinute(page); } await route.continue(); });
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /Direct debits/ }).click();
    await page.getByRole('button', { name: /Asks to collect/ }).first().click();
    await expect(page.getByText('Most each time').first()).toBeVisible();
    await page.getByRole('button', { name: 'Approve', exact: true }).click();
    await stepUp(page);
    await expect(page.getByText('Too many tries')).toBeVisible({ timeout: 30_000 });
    console.log(`AT-15 cause: ${posts} commands from the app; the customer reads: ${(await page.locator('body').innerText()).replace(/\n+/g, ' | ').slice(0, 900)}`);
    await snap(page, 'at15-4-no-wait', /Too many tries|This try did not go through/);
    console.log(`AT-15 cause: refused by the edge limit: ${wait > 0}`);
    expect(wait, 'the edge limit was met, so that the wait is proven').toBeGreaterThan(0);
    await expect(page.getByText('Too many tries')).toBeVisible();
    await expect(page.getByText(/Nothing (was sent|changed)/)).toHaveCount(0);
    await waitThenTryAgain(page);
    await expect(page.getByText('Direct debit approved')).toBeVisible({ timeout: 20_000 });
    await expect(page.getByLabel('Code')).toHaveCount(0);
    expect(approvals, 'refused once by the limit, then accepted').toEqual([429, 200]);
    await snap(page, 'at15-5-approved-after-wait');
  });
});

test.describe('R2c payment over a bank cap', () => {
  test.skip(run !== 'R2c');
  test('AT-07 the customer is refused above the cap, then pays below it', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await toLimMeiLing(page, '250', 'S$250.00');
    await refused(page, 'AT-07');
    await refusalShots(page, 'at07-8-customer-refused');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    await expect(page.getByRole('heading', { name: 'S$250 is above your limit for one payment' })).toBeVisible();
    await expect(page.getByText('You can send up to S$200 in one payment.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Send S$200 now' })).toBeVisible();
    await expect(page.getByText(/today|midnight/i)).toHaveCount(0);
    await page.getByRole('button', { name: 'Back to home' }).click();
    const created = nextPaymentId(page);
    await toLimMeiLing(page, '15', 'S$15.00');
    const id = await created;
    await askedForCode(page);
    await receipt(page);
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_500);
    keepPayment('under-cap', id, 1_500, d[0]!.reference);
    await bankReference(page, d[0]!.reference);
    await snap(page, 'at07-9-fifteen-sent');
    await doneShowsFreshBalance(page, 'AT-07 under the cap', ACC.satishEveryday);
    await openLimits(page);
    await limitsAgree(page, { SG_FAST: SEEDED_TRANSFERS + 1_500 }); // the refused S$250.00 is not counted
    await snap(page, 'at07-10-limits-after');
  });
});

const BILLERS = [
  { biller: /HORUS Card|Card/, ref: '5555555555554444', collection: '100-900001-0', digits: '11', shown: 'S$11.00', minor: 1_100, tag: 'own-card' },
  { biller: /HORUS Loan|Loan/, ref: process.env['LOAN_REF'] ?? 'LN00123456', collection: '100-900002-8', digits: '12', shown: 'S$12.00', minor: 1_200, tag: 'own-loan' },
  { biller: /SP Services/, ref: '1234567890', collection: process.env['SP_ACCOUNT'] ?? 'acc_01JD000000000000000000SP01', digits: '13', shown: 'S$13.00', minor: 1_300, tag: 'sp-services' },
] as const;
test.describe('X bills', () => {
  test.skip(run !== 'X-bills');
  for (const b of BILLERS) {
    test(`AT-13 ${b.tag} in the app`, async ({ page }) => {
      logPaymentReads(page);
      await signIn(page);
      const [e0, c0] = [await book(page, ACC.satishEveryday), await book(page, b.collection)];
      await pay(page);
      await page.getByRole('button', { name: /Pay a bill/ }).click();
      await page.getByRole('button', { name: b.biller }).first().click();
      await page.getByRole('textbox').first().fill(b.ref);
      await page.getByRole('button', { name: 'Continue' }).click();
      const other = page.getByRole('button', { name: /Another amount/ }).or(page.getByRole('radio', { name: /Another amount/ }));
      const review = page.getByRole('button', { name: 'Review' });
      await other.or(review).first().waitFor({ timeout: 15_000 });
      if (await other.isVisible().catch(() => false)) {
        console.log(`AT-13 ${b.tag} how much: ${await reads(page)}`);
        await other.click();
        const go = page.getByRole('button', { name: 'Continue' });
        if (await go.isVisible().catch(() => false)) await go.click();
      }
      await type(page, b.digits);
      await review.click();
      await snap(page, `at13-${b.tag}-1-review`);
      await page.getByRole('button', { name: `Pay ${b.shown}` }).click();
      const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
      const done = page.getByRole('button', { name: 'Done', exact: true });
      await sheet.or(done).first().waitFor({ timeout: 30_000 });
      await expect(sheet, 'the code is asked for').toBeVisible();
      await stepUp(page);
      await expect(done).toBeVisible({ timeout: 30_000 });
      await expect(page.getByText('Paid', { exact: true })).toBeVisible();
      if (has(758)) await expect(page.getByText('It will show on your card soon.')).toHaveCount(b.tag === 'own-card' ? 1 : 0);
      const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -b.minor);
      const c = moved(`collection ${b.tag}`, c0, await book(page, b.collection), b.minor);
      twoLegs(d, c, b.minor);
      await page.waitForTimeout(4000);
      await snap(page, `at13-${b.tag}-2-paid`);
      console.log(`AT-13 ${b.tag} receipt: ${await reads(page)}`);
      await doneShowsFreshBalance(page, `AT-13 ${b.tag}`, ACC.satishEveryday);
    });
  }
});

async function billOfTwentyRefused(page: Page, shot: string, account: string = ACC.satishEveryday) {
  const [e0, c0] = [await book(page, account), await book(page, BILLERS[2].collection)];
  await pay(page);
  await page.getByRole('button', { name: /Pay a bill/ }).click();
  await page.getByRole('button', { name: /SP Services/ }).first().click();
  await page.getByRole('textbox').first().fill('1234567890');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Review' }).waitFor({ timeout: 15_000 });
  await type(page, '20');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Pay S$20.00' }).click();
  const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  const no = page.getByText('Nothing was sent', { exact: true });
  const done = page.getByRole('button', { name: 'Done', exact: true });
  await sheet.or(no).or(done).first().waitFor({ timeout: 30_000 });
  if (await sheet.isVisible()) { console.log('BILL LIMIT step-up asked'); await stepUp(page); }
  await no.or(done).first().waitFor({ timeout: 30_000 });
  await page.waitForTimeout(3000);
  console.log(`BILL LIMIT S$10.00 (${shot}), bill of S$20.00, customer reads: ${await reads(page)}`);
  await snap(page, shot, NOT_SENT);
  moved('payer', e0, await book(page, account), 0);
  moved('SP Services', c0, await book(page, BILLERS[2].collection), 0);
  await expect(no).toBeVisible();
}
async function billPaid(page: Page, digits: string, shown: string, minor: number, shot: string) {
  const [e0, c0] = [await book(page, ACC.satishEveryday), await book(page, BILLERS[2].collection)];
  await pay(page);
  await page.getByRole('button', { name: /Pay a bill/ }).click();
  await page.getByRole('button', { name: /SP Services/ }).first().click();
  await page.getByRole('textbox').first().fill('1234567890');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Review' }).waitFor({ timeout: 15_000 });
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: `Pay ${shown}` }).click();
  const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  const done = page.getByRole('button', { name: 'Done', exact: true });
  await sheet.or(done).first().waitFor({ timeout: 30_000 });
  await expect(sheet, 'the code is asked for').toBeVisible();
  await stepUp(page);
  await expect(page.getByText('Paid', { exact: true })).toBeVisible({ timeout: 30_000 });
  const d = moved('payer', e0, await book(page, ACC.satishEveryday), -minor);
  const c = moved('SP Services', c0, await book(page, BILLERS[2].collection), minor);
  twoLegs(d, c, minor);
  await snap(page, shot);
}
const openLimits = async (page: Page) => {
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: /^Limits/ }).click();
  await expect(page.getByRole('heading', { name: 'Daily limits' })).toBeVisible();
};
interface Minor { currency: string; amountMinor: number }
interface LimitNow { limitType: string; bankMaximum?: Minor; limit?: Minor; used?: Minor; pendingLimit?: Minor }
const limitsNow = async (page: Page) => {
  const r = await page.request.get('/v1/payments/limits');
  expect(r.status()).toBe(200);
  return ((await r.json()) as { limits: LimitNow[] }).limits;
};
const LIMIT_NAMES: Record<string, string> = { SG_P2P: 'PayNow', SG_FAST: 'Bank transfer', BILL_PAYMENT: 'Bills' };
const SEEDED_TRANSFERS = 37_000;
async function limitsAgree(page: Page, used: Record<string, number>) {
  await expect(page.locator('button.limrow').first()).toBeVisible({ timeout: 15_000 });
  const bank = await limitsNow(page);
  expect(bank.map((l) => l.limitType)).toEqual(expect.arrayContaining(Object.keys(LIMIT_NAMES)));
  await expect(page.locator('button.limrow')).toHaveCount(bank.length);
  for (const [limitType, name] of Object.entries(LIMIT_NAMES)) {
    const l = bank.find((x) => x.limitType === limitType)!;
    const row = page.locator('button.limrow').filter({ has: page.locator('b').getByText(name, { exact: true }) });
    const most = (l.limit ?? l.bankMaximum)?.amountMinor;
    if (most === undefined) await expect(row.locator('.amt'), `${name}: no limit`).toHaveText('Not set by you');
    else await expect(row.locator('.amt .sr-only'), `${name}: the limit`).toHaveText(sgd(most));
    await expect(row.locator('.sub').first().locator('.sr-only'), `${name}: used today`).toHaveText(sgd(l.used?.amountMinor ?? 0));
    if (limitType in used) expect(l.used?.amountMinor ?? 0, `${name}: what was sent today`).toBe(used[limitType]);
    console.log(`LIMITS ${name}: ${most ?? 'none'} a day, ${l.used?.amountMinor ?? 0} used`);
  }
}
const setBillsLimit = async (page: Page, digits: string) => {
  await openLimits(page);
  await page.getByRole('button', { name: /^Bills/ }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByText('Your new limit is set')).toBeVisible({ timeout: 15_000 });
};
test.describe('X bank cap on bills', () => {
  test.skip(run !== 'X-billcap');
  test('a bill above the bank cap on Bill payment', async ({ page }) => {
    test.setTimeout(480_000);
    logPaymentReads(page);
    await signIn(page);
    await billOfTwentyRefused(page, 'bank-bill-cap-2-result');
    await expect(page.getByRole('heading', { name: 'S$20 is above your limit for one payment' })).toBeVisible();
    await expect(page.getByText('You can send up to S$10 in one payment.')).toBeVisible();
    await page.getByRole('button', { name: 'Back to home' }).click();
    await billPaid(page, '9', 'S$9.00', 900, 'bank-bill-cap-3-nine-paid');
    await home(page);
    await openLimits(page);
    await limitsAgree(page, { BILL_PAYMENT: 900, SG_FAST: SEEDED_TRANSFERS + 1_500 }); // after run R2c on the same stack; the refused bill is not counted
    await snap(page, 'bank-bill-cap-4-used-today');
  });
});

test.describe('X refusal for one type of payment', () => {
  test.skip(run !== 'X-type');
  test('a refusal by the daily limit of one type of payment', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
    const done = page.getByRole('button', { name: 'Done', exact: true });
    const no = page.getByText('Nothing was sent', { exact: true });
    const fromSavings = async (digits: string, shown: string) => {
      await pay(page);
      await page.getByRole('button', { name: /Between my accounts/ }).click();
      await page.getByRole('button', { name: 'Swap' }).click();
      await page.getByRole('button', { name: 'Continue' }).click();
      await type(page, digits);
      await page.getByRole('button', { name: 'Review' }).click();
      await page.getByRole('button', { name: `Move ${shown}` }).click();
      await sheet.or(done).or(no).first().waitFor({ timeout: 30_000 });
      await expect(sheet, 'the customer’s own account asks for no code').toHaveCount(0);
    };
    await fromSavings('2000', 'S$2,000.00');
    await expect(page.getByText('Moved', { exact: true })).toBeVisible();
    await doneShowsFreshBalance(page, 'S$2,000.00 from Savings', ACC.satishEveryday);
    const e0 = await book(page, ACC.satishEveryday);
    await fromSavings('1500', 'S$1,500.00');
    await refused(page, 'TYPE-DAILY');
    await refusalShots(page, 'refusal-type-daily');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    await expect(page.getByText('You can still send S$1,000 to Everyday today.')).toBeVisible();
  });
});

test.describe('X own limit on bills', () => {
  test.skip(run !== 'X-ownbill');
  test('a bill above the own Bills limit set on the Limits screen', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page, 'rohan', 'Rohan-demo-1');
    await setBillsLimit(page, '10');
    await snap(page, 'own-bill-limit-1-set');
    await home(page);
    await billOfTwentyRefused(page, 'own-bill-limit-2-result', ACC.rohanEveryday);
  });
});

test.describe('X bills used today', () => {
  test.skip(run !== 'X-billsused');
  test('the Limits screen counts the bills, and what is left of the own limit is right', async ({ page }) => {
    test.setTimeout(480_000);
    logPaymentReads(page);
    page.on('response', async (r) => { if (new URL(r.url()).pathname.endsWith('/limits') && r.ok()) console.log('LIMITS API ' + (await r.text()).slice(0, 1500)); });
    await signIn(page);
    await openLimits(page);
    await limitsAgree(page, { BILL_PAYMENT: 3_600 });
    console.log('LIMITS SCREEN ' + (await reads(page)));
    await snap(page, 'bills-used-today');
    await home(page);
    await setBillsLimit(page, '46');
    await home(page);
    await billOfTwentyRefused(page, 'own-bill-limit-3-ten-left');
    await expect(page.getByText(/You can still send S\$10 /)).toBeVisible();
    await page.getByRole('button', { name: 'Back to home' }).click();
    await page.waitForTimeout(62_000);
    await billPaid(page, '10', 'S$10.00', 1_000, 'own-bill-limit-4-ten-paid');
    await home(page);
    await openLimits(page);
    await limitsAgree(page, { BILL_PAYMENT: 4_600 });
  });
});

test.describe('X refusals', () => {
  test.skip(run !== 'X-refusals');
  test('the Limits screen after payments', async ({ page }) => {
    page.on('response', async (r) => { if (new URL(r.url()).pathname.endsWith('/limits') && r.ok()) console.log('LIMITS API ' + (await r.text()).slice(0, 1500)); });
    await signIn(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /^Limits/ }).click();
    await expect(page.getByRole('heading', { name: 'Daily limits' })).toBeVisible();
    await limitsAgree(page, { SG_FAST: Number(process.env['SENT_TRANSFERS'] ?? SEEDED_TRANSFERS) }); // the first run on its stack, or tell it what was sent
    console.log('LIMITS SCREEN ' + (await reads(page)));
    await snap(page, 'limits-after-payments');
  });

  test('a refusal by the customer’s own daily limit, used up', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /^Limits/ }).click();
    await expect(page.getByRole('heading', { name: 'Daily limits' })).toBeVisible();
    await page.waitForTimeout(1500);
    console.log('limits before: ' + (await reads(page)));
    await page.getByRole('button', { name: /Bank transfer/ }).click();
    await type(page, '400');
    await page.getByRole('button', { name: 'Save limit' }).click();
    await expect(page.getByText('Your new limit is set')).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'See my limits' }).click();
    console.log('limits after: ' + (await reads(page)));
    await home(page);
    await toLimMeiLing(page, '30', 'S$30.00');
    await askedForCode(page);
    await receipt(page);
    await doneShowsFreshBalance(page, 'S$30.00 within the own limit', ACC.satishEveryday);
    const e0 = await book(page, ACC.satishEveryday);
    await toLimMeiLing(page, '10', 'S$10.00');
    await refused(page, 'OWN-LIMIT');
    await refusalShots(page, 'refusal-own-limit-used-up');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    const change = page.getByRole('button', { name: 'Change my limit' });
    console.log('"Change my limit" offered: ' + (await change.isVisible()));
    await expect(page.getByText('You have used all of today’s limit.')).toBeVisible();
    await change.click();
    await expect(page.getByRole('heading', { name: 'Limits', exact: true })).toBeVisible();
  });
});

async function waitThenTryAgain(page: Page, shot?: string) {
  await expect(page.getByText(/This try did not go through\.\s*Wait \d+\s(seconds?|minutes?), then try again\./)).toBeVisible();
  const again = page.getByRole('button', { name: 'Try again', exact: true });
  await expect(again).toBeDisabled();
  if (shot) await snap(page, shot, /Too many tries|This try did not go through/);
  await expect(page.getByText(/You can try again now\./)).toBeVisible({ timeout: 75_000 });
  await expect(again).toBeEnabled();
  await again.click();
}
function orderKeys(page: Page) {
  const keys: string[] = [];
  page.on('request', (r) => { if (r.method() === 'POST' && new URL(r.url()).pathname === '/v1/payments') keys.push(r.headers()['idempotency-key'] ?? 'none'); });
  return keys;
}
const ownTransfer = async (page: Page, digits: string) => {
  await pay(page);
  await page.getByRole('button', { name: /Between my accounts/ }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
};
test.describe('W wait, lost answer, leaving the code sheet', () => {
  test.skip(run !== 'W');

  test('WAIT a real 429 on a transfer', async ({ page }) => {
    const keys = orderKeys(page);
    const answers: string[] = [];
    page.on('response', (r) => { if (r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments') answers.push(`${r.status()} retry-after ${r.headers()['retry-after'] ?? '-'}`); });
    await signIn(page);
    const [e0, s0] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings)];
    await ownTransfer(page, '21');
    let used = false;
    await page.route(/\/v1\/payments$/, async (route) => {
      if (route.request().method() === 'POST' && !used) {
        used = true;
        for (let i = 0; i < 15; i++) {
          const r = await page.request.post('/v1/payments/billers/SINGTEL:check-reference', { data: { reference: '1' } });
          if (r.status() === 429) { console.log(`WAIT the edge answers 429 after ${i} more commands`); break; }
        }
      }
      await route.continue();
    });
    await page.getByRole('button', { name: 'Move S$21.00' }).click();
    await expect(page.getByText('Too many tries')).toBeVisible({ timeout: 15_000 });
    console.log('WAIT customer reads: ' + (await reads(page)));
    await expect(page.getByText(/Nothing was sent/)).toHaveCount(0);
    moved('Satish Everyday during the wait', e0, await book(page, ACC.satishEveryday), 0);
    await waitThenTryAgain(page, 'wait-1-too-many-tries');
    await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 30_000 });
    await snap(page, 'wait-2-moved');
    console.log(`WAIT answers: ${answers.join(' | ')}; keys: ${keys.join(' ')}`);
    expect(answers[0]).toMatch(/^429 retry-after \d+$/);
    expect(keys.length).toBe(2);
    expect(keys[0]).not.toBe('none');
    expect(keys[1]).toBe(keys[0]);
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -2_100);
    twoLegs(d, moved('Satish Savings', s0, await book(page, ACC.satishSavings), 2_100), 2_100);
  });

  for (const kind of ['own', 'account'] as const) {
    test(`LOST-${kind.toUpperCase()} the answer to an order is lost`, async ({ browser }) => {
      test.setTimeout(480_000);
      let cutting = true;
      const lost: { key: string; status: number; paymentId: string }[] = [];
      const passed: { key: string; status: number; paymentId: string }[] = [];
      const relay = createServer((req, res) => {
        const order = req.method === 'POST' && req.url === '/v1/payments';
        const up = httpRequest({ host: 'localhost', port: 8080, method: req.method, path: req.url, headers: req.headers }, (answer) => {
          if (!order) { res.writeHead(answer.statusCode ?? 502, answer.headers); answer.pipe(res); return; }
          const parts: Buffer[] = [];
          answer.on('data', (x: Buffer) => parts.push(x));
          answer.on('end', () => {
            const body = Buffer.concat(parts);
            let paymentId = '';
            try { paymentId = JSON.parse(body.toString()).paymentId ?? ''; } catch { /* not a payment */ }
            const seen = { key: String(req.headers['idempotency-key']), status: answer.statusCode ?? 0, paymentId };
            if (cutting) { lost.push(seen); req.socket.destroy(); return; }
            passed.push(seen);
            res.writeHead(answer.statusCode ?? 502, answer.headers);
            res.end(body);
          });
        });
        up.on('error', () => req.socket.destroy());
        res.on('close', () => up.destroy());
        req.pipe(up);
      });
      await new Promise<void>((ok) => { relay.listen(18080, () => ok()); });
      try {
        const ctx = await browser.newContext({ baseURL: 'http://localhost:18080', viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
        const page = await ctx.newPage();
        if (process.env['SPACE']) await page.waitForTimeout(Number(process.env['SPACE']));
        await signIn(page);
        const [e0, s0] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings)];
        const minor = kind === 'own' ? 2_200 : 2_300;
        if (kind === 'own') { await ownTransfer(page, '22'); await page.getByRole('button', { name: 'Move S$22.00' }).click(); }
        else await toLimMeiLing(page, '23', 'S$23.00');
        await expect(page.getByText('We did not get an answer')).toBeVisible({ timeout: 40_000 });
        console.log(`LOST ${kind} customer reads: ${await reads(page)}`);
        await expect(page.getByText(/We do not know yet if this was sent\. Trying again here is safe\. Check Activity before you start a new payment\./)).toBeVisible();
        await expect(page.getByText(/Nothing was sent/)).toHaveCount(0);
        await snap(page, `lost-${kind}-1-no-answer`, /We did not get an answer/);
        cutting = false;
        await page.getByRole('button', { name: 'Try again', exact: true }).click();
        if (kind === 'own') await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 30_000 });
        else { await askedForCode(page); await receipt(page); }
        await snap(page, `lost-${kind}-2-after-try-again`);
        console.log(`LOST ${kind} cut: ${JSON.stringify(lost)}; answered: ${JSON.stringify(passed)}`);
        expect(lost.length).toBeGreaterThan(0);
        expect(lost[0]!.paymentId).toMatch(/^pmt_/);
        expect(new Set([...lost, ...passed].map((x) => x.key)).size).toBe(1);
        expect(new Set([...lost, ...passed].map((x) => x.paymentId)).size).toBe(1);
        await page.waitForTimeout(5000);
        const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -minor);
        expect(d.map((x) => [x.direction, x.amount.amountMinor])).toEqual([['DEBIT', minor]]);
        if (kind === 'own') twoLegs(d, moved('Satish Savings', s0, await book(page, ACC.satishSavings), minor), minor);
        await home(page);
        await page.getByRole('button', { name: 'Activity', exact: true }).click();
        await expect(page.getByText(new RegExp(`${minor / 100}\\.00`)).first()).toBeVisible({ timeout: 15_000 });
        await snap(page, `lost-${kind}-3-activity`);
        console.log(`LOST ${kind} Activity: ${(await reads(page)).slice(0, 700)}`);
      } finally { relay.closeAllConnections(); await new Promise((ok) => { relay.close(ok); }); }
    });
  }

  test('CANCEL on the code sheet while the code is checked', async ({ page }) => {
    test.setTimeout(700_000);
    const sent: string[] = [];
    page.on('request', (r) => { if (r.method() === 'POST') sent.push(new URL(r.url()).pathname); });
    let paymentId = '';
    page.on('response', async (r) => { if (r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments' && r.ok()) paymentId = (await r.json()).paymentId; });
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await toLimMeiLing(page, '3000', 'S$3,000.00');
    await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 15_000 });
    let verified = 0;
    await page.route(/\/step-ups\/[^/]+[:/]verify$/, async (route) => {
      const answer = await route.fetch();
      verified = answer.status();
      await new Promise((ok) => { setTimeout(ok, 6000); });
      await route.fulfill({ response: answer }).catch(() => {});
    });
    await stepUp(page);
    await expect(page.getByRole('button', { name: 'Cancel', exact: true })).toBeVisible();
    await expect.poll(() => verified, { timeout: 5000 }).toBeGreaterThan(0);
    await snap(page, 'cancel-1-code-being-checked');
    await page.getByRole('button', { name: 'Cancel', exact: true }).click();
    await page.waitForTimeout(12_000);
    console.log(`CANCEL verify answered ${verified}; customer reads: ${await reads(page)}`);
    await snap(page, 'cancel-2-after', undefined, /Nothing was sent|was not sent/);
    console.log('CANCEL commands: ' + sent.join(' '));
    expect(verified).toBe(200);
    expect(sent.filter((x) => /^\/v1\/payments\/pmt_[^/]+\/step-up/.test(x))).toEqual([]);
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    const now = await (await page.request.get(`/v1/payments/${paymentId}`)).json();
    console.log(`CANCEL payment ${paymentId}: ${now.status} ${now.reasonCode ?? ''}`);
    expect(now.status).toBe('PENDING_AUTH');
    await expect.poll(async () => { const p = await (await page.request.get(`/v1/payments/${paymentId}`)).json(); return `${p.status} ${p.reasonCode ?? ''}`; }, { timeout: 400_000, intervals: [15_000] }).toBe('REJECTED STEP_UP_EXPIRED');
    moved('Satish Everyday after it closed', e0, await book(page, ACC.satishEveryday), 0);
  });
});

test.describe('S repeat warning, later dates', () => {
  test.skip(run !== 'S');

  test('AT-10 a repeat is asked about, both answers', async ({ page }) => {
    test.setTimeout(480_000);
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await toLimMeiLing(page, '41', 'S$41.00');
    await askedForCode(page);
    await receipt(page);
    await page.getByRole('button', { name: 'Done', exact: true }).click();
    await page.waitForTimeout(62_000);
    await toLimMeiLing(page, '41', 'S$41.00');
    await expect(page.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeVisible({ timeout: 20_000 });
    await snap(page, 'at10-1-repeat-warning');
    await page.getByRole('button', { name: "Don't send it again" }).click();
    await expect(page.getByRole('heading', { name: 'You chose not to send it again' })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
    await snap(page, 'at10-2-not-sent', NOT_SENT);
    moved('Satish Everyday, one of two sent', e0, await book(page, ACC.satishEveryday), -4_100);
    await page.getByRole('button', { name: 'Done', exact: true }).click();
    await page.waitForTimeout(62_000);
    await toLimMeiLing(page, '41', 'S$41.00');
    await expect(page.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeVisible({ timeout: 20_000 });
    await page.getByRole('button', { name: 'Send it again', exact: true }).click();
    await page.getByRole('button', { name: 'Yes, send it again' }).click();
    await askedForCode(page);
    await receipt(page);
    await snap(page, 'at10-3-sent-again');
    moved('Satish Everyday, sent again', e0, await book(page, ACC.satishEveryday), -8_200);
  });

  const review = async (page: Page, digits: string, monthly: boolean) => {
    await pay(page);
    await page.getByRole('button', { name: /^Pay a bill/ }).click();
    await page.getByRole('button', { name: /SP Services/ }).first().click();
    await page.getByLabel('Account number').fill('1234567890');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, digits);
    await page.getByRole('button', { name: /^Today/ }).click();
    await page.getByRole('radio', { name: /On a date/ }).click();
    await page.getByRole('button', { name: 'Later month' }).click();
    await page.locator('.cal button.d').nth(2).click();
    if (monthly) {
      await page.getByRole('button', { name: /^Repeat/ }).click();
      await page.getByRole('radio', { name: 'Every month' }).click();
      await page.getByRole('button', { name: 'Done' }).click();
    }
    await page.getByRole('button', { name: 'Done' }).click();
    await page.getByRole('button', { name: 'Review' }).click();
  };
  const booked = async (page: Page) => {
    const on = page.getByRole('heading', { name: /^Goes on/ });
    await askedForCode(page, on);
    await expect(on).toBeVisible({ timeout: 25_000 });
  };

  test('AT-14 schedule for a later day, then cancel', async ({ page }) => {
    test.setTimeout(300_000);
    logPaymentReads(page);
    await page.waitForTimeout(62_000); // the ten commands of the minute are there again
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await review(page, '42', false);
    await page.getByRole('button', { name: 'Schedule S$42.00' }).click();
    await booked(page);
    await snap(page, 'at14-1-goes-on');
    await page.getByRole('button', { name: 'See upcoming payments' }).click();
    await expect(page.getByRole('heading', { name: 'Upcoming payments' })).toBeVisible();
    await page.getByRole('button', { name: /42\.00/ }).click();
    await page.getByRole('button', { name: 'Cancel this payment' }).click();
    await page.getByRole('button', { name: 'Cancel payment' }).click();
    await expect(page.getByRole('heading', { name: 'This payment is cancelled' })).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at14-2-cancelled', NOT_SENT);
    await page.getByRole('button', { name: 'See upcoming payments' }).click();
    await expect(page.getByRole('heading', { name: 'Upcoming payments' }).or(page.getByRole('heading', { name: 'Nothing scheduled' })).first()).toBeVisible();
    await expect(page.getByRole('button', { name: /42\.00/ })).toHaveCount(0);
    if (has(755)) {
      await home(page);
      await openActivity(page);
      await expect(page.locator('.act-li').first()).toBeVisible({ timeout: 15_000 });
      await expect(page.getByRole('button', { name: /(?<!\d)42\.00/ }), 'what the customer cancelled is not in Activity').toHaveCount(0);
    } else console.log('NOT ASKED FOR (#752): a payment the customer cancelled stays out of Activity');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
  });

  test('AT-14 every month, skip one, stop', async ({ page }) => {
    test.setTimeout(300_000);
    logPaymentReads(page);
    await page.waitForTimeout(62_000); // the ten commands of the minute are there again
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await review(page, '43', true);
    await expect(page.getByText(/Every month/).first()).toBeVisible();
    await page.getByRole('button', { name: 'Schedule S$43.00' }).click();
    await booked(page);
    await snap(page, 'at14-3-every-month-goes-on');
    await page.getByRole('button', { name: 'See upcoming payments' }).click();
    const plan = page.getByRole('button', { name: /43\.00/ });
    await expect(plan.first(), 'the plan is listed').toBeVisible({ timeout: 15_000 });
    await expect(plan.first()).toContainText('SP Services Ltd');
    if (has(742, 751)) await expect(plan, 'the plan and its first payment are one row').toHaveCount(1);
    await plan.first().click();
    await snap(page, 'at14-3-plan');
    await page.getByRole('button', { name: /^Skip / }).click();
    await page.getByRole('button', { name: 'Skip this payment' }).click();
    await expect(page.getByRole('status')).toContainText('Skipped. Next payment', { timeout: 15_000 });
    console.log('AT-14 skip: ' + (await page.getByRole('status').innerText()));
    await snap(page, 'at14-4-skipped');
    if (has(751)) await stopPlan(page, 'S$43.00');
    else {
      await page.getByRole('button', { name: 'Stop all payments' }).click();
      await page.getByRole('button', { name: 'Stop all payments' }).last().click();
      await expect(page.getByRole('heading', { name: 'Your payments have stopped' })).toBeVisible({ timeout: 15_000 });
    }
    await snap(page, 'at14-5-stopped');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
  });
});

const sgToday = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Singapore' }).format(new Date());
interface Plan { instructionId: string; status: string; nextRun?: string; amount: Minor }
const plansOf = async (page: Page, minor: number) => {
  const r = await page.request.get('/v1/payments/standing-instructions');
  expect(r.status()).toBe(200);
  return ((await r.json()) as { data: Plan[] }).data.filter((p) => p.amount.amountMinor === minor && p.status === 'ACTIVE' && p.nextRun);
};
async function stopPlan(page: Page, shown: string) {
  const plan = await plansOf(page, Math.round(Number(shown.replace(/[^\d.]/g, '')) * 100));
  expect(plan, `one active plan of ${shown}`).toHaveLength(1);
  const due = plan[0]!.nextRun! <= sgToday();
  await page.getByRole('button', { name: 'Stop this plan' }).click();
  const sheet = page.getByRole('dialog', { name: 'Stop this repeating payment?' });
  await expect(sheet).toContainText(shown);
  await expect(sheet).toContainText(due ? 'Today’s payment may already be on its way. No more will be sent after it.' : 'No more will be sent.');
  if (!due) await expect(sheet).not.toContainText('may already be on its way');
  await sheet.getByRole('button', { name: 'Stop payments' }).click();
  await expect(page.getByRole('heading', { name: 'Your payments have stopped' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Not moved', { exact: true })).toHaveCount(due ? 0 : 1);
  expect(await plansOf(page, Math.round(Number(shown.replace(/[^\d.]/g, '')) * 100))).toEqual([]);
}
test.describe('S an account later and every month', () => {
  test.skip(run !== 'S' || !has(742, 751));
  const review = async (page: Page, digits: string, day: number | null, monthly: boolean) => {
    await pay(page);
    await page.getByRole('button', { name: /To an account number/ }).click();
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, digits);
    await expect(page.getByText('Sent straight away')).toBeVisible();
    await page.getByRole('button', { name: /^Today/ }).click();
    if (day !== null) {
      await page.getByRole('radio', { name: /On a date/ }).click();
      await page.getByRole('button', { name: 'Later month' }).click();
      await page.locator('.cal button.d').nth(day).click();
    }
    if (monthly) {
      await page.getByRole('button', { name: /^Repeat/ }).click();
      await page.getByRole('radio', { name: 'Every month' }).click();
      await page.getByRole('button', { name: 'Done' }).click();
    }
    await page.getByRole('button', { name: 'Done' }).click();
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText('You are scheduling')).toBeVisible();
    await newPayeeLine(page);
  };
  const start = async (page: Page) => {
    test.setTimeout(300_000);
    await page.waitForTimeout(62_000); // the ten commands of the minute are there again
    await signIn(page, 'rohan', 'Rohan-demo-1');
    return book(page, ACC.rohanEveryday);
  };
  const upcoming = async (page: Page) => { await home(page); await payRow(page, /^Upcoming payments/); await expect(page.getByRole('heading', { name: 'Upcoming payments' }).or(page.getByRole('heading', { name: 'Nothing scheduled' })).first()).toBeVisible({ timeout: 15_000 }); };
  const state = async (page: Page, id: string) => (await (await page.request.get(`/v1/payments/${id}`)).json()) as { status: string; reasonCode?: string };
  const goesOn = async (page: Page) => { const on = page.getByRole('heading', { name: /^Goes on/ }); await askedForCode(page, on); await expect(on).toBeVisible({ timeout: 25_000 }); };

  test('AT-14 an account on a later day, the same one again, then cancel', async ({ page }) => {
    const r0 = await start(page);
    await review(page, '44', 8, false);
    await expect(page.getByText(/^You already have/)).toHaveCount(0);
    const created = nextPaymentId(page);
    await page.getByRole('button', { name: 'Schedule S$44.00' }).click();
    const id = await created;
    await goesOn(page);
    await snap(page, 'at14-6-account-goes-on');
    await home(page);
    await review(page, '44', 8, false);
    const again = page.getByText(/^You already have S\$44\.00 to .+ on \w{3}, \d+ \w+( \d{4})?\.$/); // with the day of the week, as the screen writes a day (#751)
    await expect(again).toBeVisible({ timeout: 15_000 });
    console.log('AT-14 again: ' + (await again.innerText()));
    await expect(page.getByRole('button', { name: 'Schedule S$44.00' }), 'it does not stop the customer').toBeEnabled();
    await snap(page, 'at14-7-already-have');
    await upcoming(page);
    const row = page.getByRole('button', { name: /44\.00/ });
    await expect(row).toHaveCount(1);
    await row.click();
    await page.getByRole('button', { name: 'Cancel this payment' }).click();
    await page.getByRole('button', { name: 'Cancel payment' }).click();
    await expect(page.getByRole('heading', { name: 'This payment is cancelled' })).toBeVisible({ timeout: 15_000 });
    await expect.poll(() => state(page, id), { message: 'the payment is cancelled', timeout: 20_000 }).toMatchObject({ status: 'REJECTED', reasonCode: 'SCHEDULE_CANCELLED' });
    await upcoming(page);
    await expect(row).toHaveCount(0);
    moved('Rohan Everyday', r0, await book(page, ACC.rohanEveryday), 0);
  });

  test('AT-14 an account every month, stopped before the first day', async ({ page }) => {
    const r0 = await start(page);
    const codes = codesStarted(page);
    await review(page, '45', 9, true);
    await expect(page.getByText('Every month, 6 payments')).toBeVisible();
    const created = nextPaymentId(page);
    await page.getByRole('button', { name: 'Schedule S$45.00' }).click();
    const id = await created;
    await goesOn(page);
    await upcoming(page);
    const row = page.getByRole('button', { name: /45\.00/ });
    await expect(row, 'the plan and its first payment are one row').toHaveCount(1);
    await snap(page, 'at14-8-account-every-month');
    await row.click();
    await stopPlan(page, 'S$45.00');
    await snap(page, 'at14-9-account-stopped');
    expect(codes, 'one code for the whole plan').toHaveLength(1);
    await expect.poll(() => state(page, id), { message: 'the first payment, which had not started, is cancelled with the plan', timeout: 20_000 }).toMatchObject({ status: 'REJECTED', reasonCode: 'SCHEDULE_CANCELLED' });
    await upcoming(page);
    await expect(row).toHaveCount(0);
    moved('Rohan Everyday', r0, await book(page, ACC.rohanEveryday), 0);
  });

  test('AT-14 an account every month from today', async ({ page }) => {
    const r0 = await start(page);
    const codes = codesStarted(page);
    await review(page, '46', null, true);
    await page.getByRole('button', { name: 'Schedule S$46.00' }).click();
    const first = page.getByRole('heading', { name: 'The first payment is sent' });
    await askedForCode(page, first);
    await expect(first).toBeVisible({ timeout: 40_000 });
    await expect(page.getByText('The rest go on their day.')).toBeVisible();
    await snap(page, 'at14-10-first-is-sent');
    expect(moved('Rohan Everyday', r0, await book(page, ACC.rohanEveryday), -4_600).map((x) => x.direction)).toEqual(['DEBIT']);
    await upcoming(page);
    const row = page.getByRole('button', { name: /46\.00/ });
    await expect(row).toHaveCount(1);
    expect((await plansOf(page, 4_600)).every((p) => p.nextRun! > sgToday()), 'the next payment is on a later day').toBe(true);
    await row.click();
    await stopPlan(page, 'S$46.00');
    expect(codes, 'one code for the whole plan').toHaveLength(1);
    moved('Rohan Everyday, one payment and no other', r0, await book(page, ACC.rohanEveryday), -4_600);
  });
});

test.describe('O overseas', () => {
  test.skip(run !== 'O');
  test('OVERSEAS a bank transfer to the United States', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /Overseas/ }).click();
    await page.getByRole('button', { name: /United States/ }).click();
    await page.getByLabel('Full name, as on their account').fill('Anand Kumar');
    await page.getByLabel('Town or city').fill('New York');
    await page.getByLabel('Account number').fill('123456789012');
    await page.getByLabel('Bank code (SWIFT)').fill('CHASUS33');
    await page.getByLabel('Routing number').fill('021000021');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByRole('radio', { name: 'Services' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.keyboard.type('1000');
    await page.getByRole('button', { name: 'Get my rate' }).click();
    await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible({ timeout: 20_000 });
    const quote = await reads(page);
    console.log('OVERSEAS quote: ' + quote);
    await snap(page, 'overseas-1-quote');
    await page.getByRole('button', { name: 'Continue' }).click();
    await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 20_000 });
    const pays = (await reads(page)).match(/You pay \| (?:S\$)?\s*\|?\s*([\d,]+\.\d\d)/)?.[1];
    console.log(`OVERSEAS check: ${await reads(page)}; you pay ${pays}`);
    await snap(page, 'overseas-2-check-who');
    await page.getByRole('button', { name: 'Confirm and pay' }).click();
    await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 20_000 });
    await stepUp(page);
    await expect(page.getByText('It should arrive in 1 to 3 working days')).toBeVisible({ timeout: 30_000 });
    await snap(page, 'overseas-3-sent');
    await page.waitForTimeout(5000);
    const e1 = await book(page, ACC.satishEveryday);
    const minor = Number((pays ?? '0').replace(/[^\d]/g, ''));
    expect(minor).toBeGreaterThan(0);
    expect(moved('Satish Everyday', e0, e1, -minor).every((x) => x.direction === 'DEBIT')).toBe(true);
    await page.getByRole('button', { name: 'Track this payment' }).click();
    await page.waitForTimeout(2500);
    console.log('OVERSEAS tracking: ' + (await reads(page)));
    await snap(page, 'overseas-4-tracking');
  });

  (has(766, 769) ? test : test.skip)('OVERSEAS-LOST the answer to the order is lost: checked, found again and paid once', async ({ page }) => {
    const CHECKING = 'We are checking your payment';
    const READ = /\/v1\/payments\/requests\/[^/]+$/;
    await page.waitForTimeout(62_000);
    await signIn(page, 'rohan', 'Rohan-demo-1');
    const r0 = await book(page, ACC.rohanEveryday);
    const keys = orderKeys(page);
    await payRow(page, /Overseas/);
    await page.getByRole('button', { name: /United States/ }).click();
    await page.getByLabel('Full name, as on their account').fill('Anand Kumar');
    await page.getByLabel('Town or city').fill('New York');
    await page.getByLabel('Account number').fill('123456789012');
    await page.getByLabel('Bank code (SWIFT)').fill('CHASUS33');
    await page.getByLabel('Routing number').fill('021000021');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByRole('radio', { name: 'Services' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.keyboard.type('100');
    await page.getByRole('button', { name: 'Get my rate' }).click();
    await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible({ timeout: 20_000 });
    let made = '';
    await page.route(/\/v1\/payments$/, async (route) => {
      if (route.request().method() !== 'POST' || made) return route.continue();
      const answer = await route.fetch();
      expect(answer.ok(), 'the bank took the order').toBe(true);
      made = ((await answer.json()) as { paymentId: string }).paymentId;
      return route.abort('connectionreset');
    });
    await page.route(READ, (route) => route.abort('connectionreset')); // the bank cannot be asked yet
    await page.getByRole('button', { name: 'Continue' }).click();
    await expect(page.getByRole('heading', { name: CHECKING })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('Please do not send it again.')).toBeVisible();
    await expect(page.getByRole('button'), 'nothing here starts a second payment').toHaveText(['Back to home']);
    await expect(page.getByText(/Nothing was sent|was not sent/i)).toHaveCount(0);
    await snap(page, 'overseas-7-checking', undefined, /We cannot reach the bank right now/);
    await home(page);
    await pay(page);
    const row = page.locator('button.prow').filter({ hasText: 'Overseas' });
    await expect(row).toContainText(CHECKING, { timeout: 15_000 });
    await page.unroute(READ);
    await row.click();
    await expect(page.getByText('We found your payment. Nothing has been sent yet. Check who gets it, then confirm to send it once.')).toBeVisible({ timeout: 30_000 });
    const pays = (await reads(page)).match(/You pay \| (?:S\$)?\s*\|?\s*([\d,]+\.\d\d)/)?.[1];
    await page.getByRole('button', { name: 'Confirm and pay' }).click();
    await stepUp(page);
    await expect(page.getByText('It should arrive in 1 to 3 working days')).toBeVisible({ timeout: 30_000 });
    await snap(page, 'overseas-8-found-and-sent');
    await page.waitForTimeout(5000);
    expect(new Set(keys).size, 'one key').toBe(1);
    expect(made).toMatch(/^pmt_/);
    const minor = Number((pays ?? '0').replace(/[^\d]/g, ''));
    expect(minor).toBeGreaterThan(0);
    expect(moved('Rohan Everyday, once', r0, await book(page, ACC.rohanEveryday), -minor).every((x) => x.direction === 'DEBIT')).toBe(true);
  });
});

test.describe('R4 direct debit changes', () => {
  test.skip(run !== 'R4-giro-change');
  test('AT-15 lower the most each time, then cancel', async ({ page }) => {
    await signIn(page);
    await alertOpens(page, 'New direct debit request', /Harbour Life Insurance asks to take payments from your account\. The last day to answer is \d+ \w+ \d{4}\. If you do not know them, decline it\./, page.getByRole('button', { name: /Harbour Life/ }), 'at15-5-request-alert');
    await home(page);
    await pay(page);
    await page.getByRole('button', { name: /Direct debits/ }).click();
    await page.getByRole('button', { name: /Harbour Life/ }).first().click();
    await page.getByRole('button', { name: 'Change the most each time' }).click();
    await retype(page, '50');
    await page.getByRole('button', { name: 'Save', exact: true }).click();
    const saved = 'Saved. It applies from the next debit.';
    await expect(has(758) ? page.locator('.sline').filter({ hasText: saved }) : page.getByText(saved)).toBeVisible({ timeout: 15_000 });
    if (has(758)) await expect(page.locator('.sr-only[role="status"]').filter({ hasText: saved }), 'a screen reader hears it').toHaveCount(1);
    const most = page.locator('.kv').filter({ has: page.locator('dt').getByText('Most each time', { exact: true }) }).locator('dd');
    await expect(most).toHaveText('S$50.00');
    await snap(page, 'at15-6-lowered');
    interface Debit { mandateId: string; status: string; billerName: string; requestedLimit: Minor; perDebitLimit?: Minor; endedBy?: string }
    const debits = async () => {
      const r = await page.request.get('/v1/payments/direct-debits');
      expect(r.status()).toBe(200);
      return ((await r.json()) as { directDebits: Debit[] }).directDebits.filter((x) => /Harbour Life/.test(x.billerName));
    };
    const lowered = await debits();
    console.log('AT-15 lowered: ' + JSON.stringify(lowered));
    const active = lowered.filter((x) => x.status === 'ACTIVE');
    expect(active).toHaveLength(1);
    expect(active[0]!.perDebitLimit?.amountMinor).toBe(5_000);
    const list = async () => { await home(page); await pay(page); await page.getByRole('button', { name: /Direct debits/ }).click(); };
    await list();
    await page.getByRole('button', { name: /Harbour Life/ }).first().click();
    await expect(most).toHaveText('S$50.00', { timeout: 15_000 });
    const mandateId = active[0]!.mandateId;
    const e0 = await book(page, ACC.satishEveryday);
    for (const minor of [2_000, 6_000]) await hub(page, 'POST', '/hub/v1/simulator/debits', { mandateId, amount: { currency: 'SGD', amountMinor: minor }, debitId: `at15-${mandateId.slice(-8)}-${minor}` });
    const recent = page.locator('li.arow').filter({ hasText: 'Harbour Life' });
    await expect(async () => {
      await list();
      await page.getByRole('button', { name: /Harbour Life/ }).first().click();
      await expect(recent).toHaveCount(2, { timeout: 5_000 });
    }).toPass({ timeout: 60_000 });
    await expect(recent.filter({ hasText: '20.00' })).toContainText('Direct debit');
    await expect(recent.filter({ hasText: '60.00' })).toContainText('Refused');
    await snap(page, 'at15-9-debits');
    expect(moved('Satish Everyday, one debit', e0, await book(page, ACC.satishEveryday), -2_000).map((x) => [x.direction, x.amount.amountMinor])).toEqual([['DEBIT', 2_000]]);
    await page.getByRole('button', { name: 'Cancel direct debit' }).click();
    await page.getByRole('button', { name: /^Cancel with/ }).click();
    const sheet = page.getByRole('heading', { name: 'Confirm it’s you' });
    const over = page.getByText('This direct debit is cancelled');
    await sheet.or(over).first().waitFor({ timeout: 15_000 });
    if (await sheet.isVisible()) await stepUp(page);
    await expect(over).toBeVisible({ timeout: 20_000 });
    await snap(page, 'at15-7-cancelled');
    await expect.poll(async () => { const d = (await debits()).find((x) => x.mandateId === active[0]!.mandateId); return `${d?.status} ${d?.endedBy}`; }, { timeout: 20_000 }).toBe('CANCELLED CUSTOMER');
    await list();
    await expect(page.getByRole('heading', { name: 'No direct debits' })).toBeVisible({ timeout: 15_000 });
    await expect(page.getByRole('button', { name: /Harbour Life/ })).toHaveCount(0);
    await snap(page, 'at15-8-no-longer-listed');
  });
});

const root = resolve(process.cwd(), '../..');
const typeSwitch = (verb: 'stop' | 'resume') => console.log(execFileSync('bash', [resolve(root, 'docs/acceptance/mvp-run/type-switch.sh'), verb], { encoding: 'utf8', env: { ...process.env, HORUS_ROOT: root }, timeout: 120_000 }));
test.describe('payment type stopped while the form is open', () => {
  test.skip(run !== 'SWITCH-OPEN');
  test('AT-11 a payment of a type stopped meanwhile is refused', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await toLimMeiLingReview(page, '16');
    const send = page.getByRole('button', { name: 'Send S$16.00' });
    await expect(send).toBeVisible();
    try {
      typeSwitch('stop');
      const created = nextPaymentId(page);
      await send.click();
      const id = await created;
      const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
      const no = page.getByText('Nothing was sent', { exact: true });
      const done = page.getByRole('button', { name: 'Done', exact: true });
      await sheet.or(no).or(done).first().waitFor({ timeout: 30_000 });
      if (await sheet.isVisible()) await stepUp(page);
      await no.or(done).first().waitFor({ timeout: 30_000 });
      console.log(`SWITCH-OPEN customer reads: ${await reads(page)}`);
      await expect(no).toBeVisible();
      await expect(page.getByRole('heading', { name: 'This way to pay is off for now', exact: true })).toBeVisible();
      await snap(page, 'switch-0-refused', NOT_SENT);
      const answer = await (await page.request.get(`/v1/payments/${id}`)).json() as { status: string; reasonCode?: string };
      expect(answer).toMatchObject({ status: 'REJECTED', reasonCode: 'PAYMENT_TYPE_SUSPENDED' });
      moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
      await refusedAtTheStart(page, id, 'S$16.00', 'switch-0-no-row-in-activity');
    } finally {
      typeSwitch('resume');
    }
  });
});

test.describe('payment type switched off', () => {
  test.skip(run !== 'SWITCH');
  test('AT-11 a stopped type cannot be chosen', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    const row = page.locator('button.prow').filter({ has: page.getByText('To an account number', { exact: true }) });
    await expect(row).toHaveCount(1, { timeout: 15_000 });
    await expect(row).toBeDisabled();
    await expect(row).toContainText('Not available at your bank');
    await row.click({ force: true }); // pressed anyway: the page stays as it is
    await page.waitForTimeout(1000);
    await expect(row).toBeDisabled();
    await expect(page.getByRole('button', { name: /Choose a bank/ })).toHaveCount(0);
    for (const other of ['Between my accounts', 'PayNow']) await expect(page.locator('button.prow').filter({ hasText: other }).first(), `${other} still works`).toBeEnabled();
    console.log(`SWITCH customer reads: ${await reads(page)}`);
    await snap(page, 'switch-3-customer');
    expect(types).toEqual([]);
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
  });
});

test.describe('payment type running again', () => {
  test.skip(run !== 'SWITCH-BACK');
  test('AT-11 the same payment after the type is resumed', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await toLimMeiLing(page, '16', 'S$16.00');
    await askedForCode(page);
    await receipt(page);
    console.log(`SWITCH back, customer reads: ${await reads(page)}`);
    await snap(page, 'switch-6-sent-again');
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_600);
    expect(d.map((x) => x.direction)).toEqual(['DEBIT']);
  });
});

const openAbroad = async (page: Page) => {
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Activity' }).click();
  await page.getByRole('button', { name: /Overseas bank transfer/ }).first().click();
};
test.describe('O overseas from Activity', () => {
  test.skip(run !== 'O-activity');
  test('AT-21 details, tracking and back', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await openAbroad(page);
    await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('Your bank has sent the payment.', { exact: true })).toBeVisible();
    await expect(page.getByText('A*** K***').first()).toBeVisible();
    await expect(page.getByText('US$1,000.00').first()).toBeVisible();
    await expect(page.getByText(/Anand|123456789012/)).toHaveCount(0);
    await expect(page.getByText(/reached|arrived|credited/i)).toHaveCount(0);
    console.log('OVERSEAS details: ' + (await reads(page)));
    await snap(page, 'overseas-5-details');
    const track = page.getByRole('button', { name: 'Track this payment' });
    await track.click();
    await expect(page.getByRole('list', { name: 'Where it is' }).getByRole('listitem')).toHaveCount(1, { timeout: 20_000 });
    await expect(page.getByText('You paid')).toBeVisible();
    await expect(page.getByText('US$1,000.00').first()).toBeVisible();
    console.log('OVERSEAS tracking from Activity: ' + (await reads(page)));
    await snap(page, 'overseas-6-tracking-from-activity');
    await page.getByRole('button', { name: 'Back' }).click();
    await expect(track).toBeVisible();
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
  });
  test('ACTIVITY details of a bank transfer in Singapore', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Activity' }).click();
    await page.getByRole('button', { name: /13\.00/ }).first().click();
    await expect(page.getByText(/13\.00/).first()).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('button', { name: 'Track this payment' })).toHaveCount(0);
    await page.getByRole('button', { name: /See receipt/ }).click();
    await expect(page.getByText('Bank reference')).toBeVisible({ timeout: 20_000 });
    console.log('ACTIVITY receipt: ' + (await reads(page)));
    await snap(page, 'activity-receipt');
  });
});
test.describe('O overseas credited', () => {
  test.skip(run !== 'O-credited');
  test('AT-21 the details read Credited', async ({ page }) => {
    logPaymentReads(page);
    await signIn(page);
    await openAbroad(page);
    await expect(page.getByRole('heading', { name: 'Credited' })).toBeVisible({ timeout: 20_000 });
    console.log('OVERSEAS credited: ' + (await reads(page)));
    await snap(page, 'overseas-7-credited');
  });
});

async function pacedReads(page: Page) {
  let start = Date.now(), n = 0, refused = 0;
  page.on('request', (r) => { if (r.method() === 'GET' && new URL(r.url()).pathname.startsWith('/v1/')) { if (n === 0) start = Date.now(); n += 1; } });
  page.on('response', (r) => { if (r.status() === 429) refused += 1; });
  return {
    refused: () => refused,
    pause: async () => { if (n > 30) { const left = start + 62_000 - Date.now(); console.log(`${n} reads, waiting ${Math.max(0, Math.round(left / 1000))} s`); if (left > 0) await page.waitForTimeout(left); n = 0; } },
  };
}
function orderTypes(page: Page) {
  const types: string[] = [];
  page.on('request', (r) => { if (r.method() === 'POST' && new URL(r.url()).pathname === '/v1/payments') types.push(String((r.postDataJSON() as { type?: string } | null)?.type)); });
  return types;
}
const payRow = async (page: Page, name: RegExp) => { await pay(page); await page.locator('button.prow').filter({ hasText: name }).first().click(); };
const openActivity = (page: Page) => page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Activity' }).click();
/**
 * A payment refused at the start is not kept as an order, so Activity has no row of it (#781, a later release). The screen before said
 * "Nothing was sent"; here the list has been read from the bank and the payment is in no part of it.
 */
async function refusedAtTheStart(page: Page, id: string, shown: string, shot: string) {
  await home(page);
  const read = page.waitForResponse((r) => r.request().method() === 'GET' && /\/v1\/payments\/accounts\/[^/]+\/activity$/.test(new URL(r.url()).pathname), { timeout: 15_000 });
  await openActivity(page);
  const answer = await read;
  expect(answer.status()).toBe(200);
  const list = (await answer.json()) as { data: unknown[] };
  expect(Array.isArray(list.data), 'the list was read').toBe(true);
  expect(JSON.stringify(list), 'the refused payment is in no part of the list').not.toContain(id);
  await expect(page.getByRole('heading', { name: 'In progress', exact: true }), 'the list is on the screen').toBeVisible({ timeout: 15_000 });
  await expect(page.getByRole('button').filter({ hasText: new RegExp(`(?<!\\d)${shown.replace(/[$.]/g, '\\$&')}(?!\\d)`) }), 'no row of it').toHaveCount(0);
  await snap(page, shot);
}
async function notSentInActivity(page: Page, id: string, shown: string, shot: string) {
  if (!has(755)) { console.log(`NOT ASKED FOR (#752): ${shown} in Activity as "Not sent"`); return; }
  await home(page);
  await openActivity(page);
  const row = page.getByRole('button').filter({ hasText: new RegExp(`(?<!\\d)${shown.replace(/[$.]/g, '\\$&')}(?!\\d)`) }).filter({ hasText: 'Not sent' }).first();
  await expect(row).toBeVisible({ timeout: 15_000 });
  expect(await row.innerText(), 'nothing left the account').not.toMatch(/[−-]\s*S\$/);
  await expect(row.locator('.ic-arch'), 'the calm icon of something that is over, not the clock').not.toHaveClass(/tone-wait/);
  const read = page.waitForRequest((q) => q.method() === 'GET' && new URL(q.url()).pathname.startsWith(`/v1/payments/${id}`), { timeout: 15_000 });
  await row.click();
  await read;
  await expect(page.getByRole('heading', { name: 'Not sent', exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('The payment was not sent and no money moved.', { exact: true }).first()).toBeVisible();
  console.log(`READ not sent ${shown}: ` + (await reads(page)));
  await snap(page, shot, undefined, /was not sent|Nothing was sent|could not be completed|could not reach you/);
}
async function alertOpens(page: Page, title: string, body: RegExp, opens: ReturnType<Page['locator']>, shot: string) {
  if (!has(767)) { console.log(`NOT ASKED FOR (#767): the alert "${title}"`); return; }
  await home(page);
  await page.getByRole('button', { name: /Alerts|Notifications/ }).first().click();
  const row = page.locator('button.alertrow').filter({ has: page.locator('b').getByText(title, { exact: true }) }).filter({ hasText: body }).first();
  await expect(row).toBeVisible({ timeout: 30_000 });
  console.log(`READ alert "${title}": ` + (await row.innerText()).replace(/\n+/g, ' | '));
  await snap(page, shot, undefined, /We could not (get this payment back|send a repeating payment)|was not sent|Nothing was sent|could not receive it/); // other news in the list
  await row.click();
  await expect(opens.first()).toBeVisible({ timeout: 15_000 });
}
const signIfAsked = async (page: Page, next: ReturnType<Page['locator']>) => {
  const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  await sheet.or(next).first().waitFor({ timeout: 40_000 });
  if (await sheet.isVisible()) { console.log('APP step-up asked'); await stepUp(page); }
};
async function hub(page: Page, method: 'POST' | 'PUT' | 'DELETE', path: string, data?: object) {
  const kc = 'http://localhost:8180/realms/horus-bank/protocol/openid-connect/token';
  const tok = await (await page.request.post(kc, { form: { grant_type: 'client_credentials', client_id: 'acl-demo', client_secret: process.env['ACL_DEMO_CLIENT_SECRET'] ?? 'horus-acl-demo' } })).json();
  const r = await page.request.fetch(`${process.env['PAYMENT_HUB_ACL_URL'] ?? 'http://localhost:8092'}${path}`, { method, headers: { Authorization: `Bearer ${tok.access_token}` }, ...(data ? { data } : {}) });
  expect(r.ok(), `${method} ${path} answered ${r.status()}`).toBe(true);
}
test.describe('APP every row and every type', () => {
  test.skip(run !== 'APP');

  test('ROWS every row of Pay, Limits, Money Lock, Activity and Alerts open', async ({ page }) => {
    test.setTimeout(600_000);
    logPaymentReads(page);
    const read = await pacedReads(page);
    await signIn(page);
    const button = (name: string | RegExp) => page.getByRole('button', { name });
    const rows: ReadonlyArray<readonly [string, ReturnType<Page['locator']>]> = [
      ['Between my accounts', button('Continue')],
      ['To an account number', button(/Choose a bank/)],
      ['PayNow', button('Check the name')],
      ['Scan or paste a QR', page.getByLabel('QR code text')],
      ['Overseas', page.getByText('Where is it going?')],
      ['Saved payees', button(/Add a payee/)],
      ['Receive with PayNow', page.getByLabel('Your mobile number or NRIC')],
      ['Pay a bill', button(/SP Services/)],
      ['Direct debits', page.getByRole('heading', { name: 'No direct debits' })],
      ['Family allowance', button('Check the name')],
      ['Upcoming payments', page.getByRole('heading', { name: 'Nothing scheduled' })],
    ];
    await pay(page);
    await expect(page.locator('button.prow').first()).toBeVisible({ timeout: 15_000 });
    const shown = await page.locator('button.prow').evaluateAll((all) => all.map((b) => `${b.querySelector('b')?.textContent}${(b as HTMLButtonElement).disabled ? ' (off)' : ''}`));
    console.log('APP Pay page: ' + shown.join(' | '));
    await snap(page, 'app-1-pay');
    for (const [name] of rows) expect.soft(shown, `Pay page has the row ${name}, switched on`).toContain(name);
    for (const [name, opened] of rows) {
      if (!shown.includes(name)) continue;
      await read.pause();
      await home(page);
      await pay(page);
      await page.locator('button.prow').filter({ has: page.locator('b').getByText(name, { exact: true }) }).click();
      await expect.soft(opened.first(), `${name} opens`).toBeVisible({ timeout: 15_000 });
      if (name === 'Overseas') for (const c of ['India', 'Malaysia', 'Thailand', 'United States', 'United Kingdom']) await expect.soft(button(new RegExp(c)), `Overseas offers ${c}`).toBeVisible();
      console.log(`APP ${name}: ${(await reads(page)).slice(0, 300)}`);
    }
    await read.pause();
    await home(page);
    await openLimits(page);
    for (const name of [/^PayNow/, /^Bank transfer/, /^Bills/]) await expect.soft(button(name)).toBeVisible({ timeout: 15_000 });
    console.log('APP Limits: ' + (await reads(page)));
    await home(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await button(/^Money Lock/).click();
    await expect.soft(page.getByRole('heading', { name: 'Keep some money out of reach' })).toBeVisible({ timeout: 15_000 });
    await home(page);
    await openActivity(page);
    await expect.soft(page.getByRole('heading', { name: 'Activity' }).first()).toBeVisible();
    await expect.soft(page.getByText('We could not load this')).toHaveCount(0);
    await home(page);
    await button(/Alerts/).first().click();
    await expect.soft(page.getByText(/No alerts yet|received|back in your account/).first()).toBeVisible({ timeout: 15_000 });
    expect(read.refused(), 'no read was refused by the limit, so every page was seen as the customer sees it').toBe(0);
  });

  test('OWN between my accounts', async ({ page }) => {
    const types = orderTypes(page);
    const codes = codesStarted(page);
    await signIn(page);
    const [e0, s0] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings)];
    await ownTransfer(page, '11');
    await page.getByRole('button', { name: 'Move S$11.00' }).click();
    await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 30_000 });
    twoLegs(moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_100), moved('Satish Savings', s0, await book(page, ACC.satishSavings), 1_100), 1_100);
    expect(types).toEqual(['OWN_TRANSFER']);
    expect(codes, 'the customer’s own account asks for no code').toEqual([]);
    await snap(page, 'app-2-own');
  });

  test('INBANK to another customer of this bank', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page);
    const [e0, r0] = [await book(page, ACC.satishEveryday), await book(page, ACC.rohanEveryday)];
    await payRow(page, /To an account number/);
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'Horus Digital Bank' }).click();
    await page.getByLabel('Account number').fill(ACC.rohanEveryday);
    await page.getByRole('button', { name: 'Continue' }).click();
    const holder = page.getByTestId('holder-name');
    await expect(holder).toBeVisible({ timeout: 15_000 });
    console.log('APP in-bank name: ' + (await holder.innerText()));
    await page.getByRole('button', { name: 'This is the right person' }).click();
    await type(page, '12');
    await page.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(page);
    await page.getByRole('button', { name: 'Send S$12.00' }).click();
    await askedForCode(page);
    await receipt(page);
    twoLegs(moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_200), moved('Rohan Everyday', r0, await book(page, ACC.rohanEveryday), 1_200), 1_200);
    expect(types).toEqual(['SG_FAST_ACCOUNT']);
    await snap(page, 'app-3-in-bank');
  });

  test('FAST to another bank, details, receipt, and asking for it back', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const created = nextPaymentId(page);
    await toLimMeiLing(page, '13', 'S$13.00');
    const id = await created;
    await askedForCode(page);
    await receipt(page);
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_300);
    keepPayment('fast', id, 1_300, d[0]!.reference);
    expect(types).toEqual(['SG_FAST_ACCOUNT']);
    await page.getByRole('button', { name: 'Done', exact: true }).click();
    await openActivity(page);
    await page.getByRole('button', { name: /13\.00/ }).first().click();
    const ask = page.getByRole('button', { name: 'Ask for it back' });
    await expect(ask).toBeVisible({ timeout: 20_000 });
    console.log('APP details: ' + (await reads(page)));
    await snap(page, 'app-4-details');
    await page.getByRole('button', { name: 'See receipt' }).click();
    await bankReference(page, d[0]!.reference);
    await snap(page, 'app-5-receipt');
    await page.getByRole('button', { name: 'Back', exact: true }).click();
    await ask.click();
    await expect(page.getByRole('heading', { name: 'Ask for S$13.00 back?' })).toBeVisible({ timeout: 15_000 });
    await page.getByRole('radio', { name: 'I sent it by mistake' }).click();
    await page.getByRole('button', { name: 'Send request' }).click();
    const sent = page.getByRole('heading', { name: 'Request sent' });
    await signIfAsked(page, sent);
    await expect(sent).toBeVisible({ timeout: 20_000 });
    await page.getByRole('button', { name: 'See your request' }).click();
    await expect(page.getByRole('heading', { name: 'We are looking into it' })).toBeVisible({ timeout: 15_000 });
    await snap(page, 'app-6-asked-back');
    moved('Satish Everyday, asking moves nothing', e0, await book(page, ACC.satishEveryday), -1_300);
  });

  test('PAYNOW to a mobile number', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page, 'rohan', 'Rohan-demo-1');
    const r0 = await book(page, ACC.rohanEveryday);
    await payRow(page, /^PayNow/);
    await page.getByRole('textbox').first().fill('91112222');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await expect(page.getByText('T** W** M***')).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '14');
    await page.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(page);
    await page.getByRole('button', { name: 'Send S$14.00' }).click();
    await askedForCode(page);
    await receipt(page);
    expect(moved('Rohan Everyday', r0, await book(page, ACC.rohanEveryday), -1_400).map((x) => x.direction)).toEqual(['DEBIT']);
    expect(types).toEqual(['PAYNOW_PROXY']);
    await snap(page, 'app-7-paynow');
  });

  test('SGQR a merchant code', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page, 'rohan', 'Rohan-demo-1');
    const r0 = await book(page, ACC.rohanEveryday);
    await payRow(page, /Scan or paste a QR/);
    await page.getByLabel('QR code text').fill('00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40');
    await page.getByRole('button', { name: 'Read the code' }).click();
    await expect(page.getByText(/Kopi Corner/i).first()).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Continue' }).click();
    await newPayeeLine(page);
    await page.getByRole('button', { name: 'Send S$12.50' }).click();
    await askedForCode(page);
    await receipt(page);
    expect(moved('Rohan Everyday', r0, await book(page, ACC.rohanEveryday), -1_250).map((x) => x.direction)).toEqual(['DEBIT']);
    expect(types).toEqual(['SGQR']);
    await snap(page, 'app-8-sgqr');
  });

  (has(750) ? test : test.skip)('PAY-LIST the ways to pay cannot be read, then can', async ({ page }) => {
    const path = (u: URL) => u.pathname === '/v1/payments/methods';
    await page.route(path, (x) => x.fulfill({ status: 503, contentType: 'application/problem+json', body: JSON.stringify({ status: 503, code: 'SERVICE_UNAVAILABLE', title: 'Not available' }) }));
    await signIn(page);
    await pay(page);
    const note = page.getByText('We could not load the ways to pay. Some may be missing, and some shown here may be off for now.', { exact: true });
    await expect(note).toBeVisible({ timeout: 15_000 });
    await expect(page.getByRole('button', { name: 'Try again', exact: true })).toBeVisible({ timeout: 15_000 });
    await expect(page.locator('button.prow').filter({ hasText: 'To an account number' })).toBeEnabled();
    await expect(page.locator('button.prow').filter({ hasText: 'Family allowance' })).toHaveCount(0);
    await snap(page, 'app-pay-list-unread', /We could not load the ways to pay/);
    await page.unroute(path);
    await page.getByRole('button', { name: 'Try again', exact: true }).click();
    await expect(note).toHaveCount(0, { timeout: 15_000 });
    for (const back of ['Direct debits', 'Family allowance']) await expect(page.locator('button.prow').filter({ hasText: back }).first()).toBeEnabled({ timeout: 15_000 });
    await snap(page, 'app-pay-list-read-again');
  });

  test('BILL to SP Services', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page);
    await billPaid(page, '16', 'S$16.00', 1_600, 'app-9-bill');
    expect(types).toEqual(['BILL']);
    await home(page);
    await openActivity(page);
    await page.getByRole('button', { name: /SP Services.*16\.00/ }).first().click();
    await expect(page.locator('.amtcard b').getByText('SP Services Ltd', { exact: true })).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'See receipt' }).click();
    const first = page.getByRole('article', { name: 'Payment receipt' }).locator('dl .kv').first();
    await expect(first.locator('dt')).toHaveText('To', { timeout: 15_000 });
    await expect(first.locator('dd')).toContainText('SP Services Ltd');
    await snap(page, 'app-9-bill-receipt');
  });

  test('XB-PAYNOW to India, after the first rate ran out', async ({ page }) => {
    const types = orderTypes(page);
    logPaymentReads(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await payRow(page, /Overseas/);
    await page.getByRole('button', { name: /India/ }).click();
    await page.getByRole('button', { name: /PayNow link/ }).click();
    await page.getByLabel('Mobile number').fill('+919876543210');
    await page.getByRole('button', { name: 'Continue' }).click();
    await expect(page.getByTestId('lookup-name')).toBeVisible({ timeout: 15_000 });
    console.log('APP abroad name: ' + (await page.getByTestId('lookup-name').innerText()));
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.keyboard.type('1000');
    await page.getByRole('button', { name: 'Get my rate' }).click();
    await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('This rate has expired')).toBeVisible({ timeout: 90_000 });
    await expect(page.getByRole('button', { name: 'Continue', exact: true })).toHaveCount(0);
    await snap(page, 'app-10-rate-ran-out', /This rate has expired/);
    await page.getByRole('button', { name: 'Get a new rate' }).click();
    await expect(page.getByText('We hold this rate for you')).toBeVisible({ timeout: 20_000 });
    await page.getByRole('button', { name: 'Continue', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 20_000 });
    const pays = (await reads(page)).match(/You pay \| (?:S\$)?\s*\|?\s*([\d,]+\.\d\d)/)?.[1];
    console.log(`APP abroad check: ${await reads(page)}`);
    await page.getByRole('button', { name: 'Confirm and pay' }).click();
    const arrived = page.getByText('Arrived', { exact: true });
    let last = '';
    page.on('response', async (r) => {
      if (!/\/v1\/payments\/pmt_[A-Z0-9]+$/.test(new URL(r.url()).pathname)) return;
      const b = await r.json().catch(() => null) as { status?: string; reasonCode?: string; hold?: unknown } | null;
      const now = `${r.status()} ${b?.status ?? '-'} ${b?.reasonCode ?? '-'}${b?.hold ? ' waits for the bank' : ''}`;
      if (now !== last) { last = now; console.log(`STATE abroad: ${now}`); }
    });
    await askedForCode(page);
    await expect(arrived.first()).toBeVisible({ timeout: 40_000 });
    const minor = Number((pays ?? '0').replace(/[^\d]/g, ''));
    expect(minor).toBeGreaterThan(0);
    expect(moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -minor).every((x) => x.direction === 'DEBIT')).toBe(true);
    expect(types).toEqual(['SG_XB_PAYNOW']);
    await snap(page, 'app-11-abroad-arrived');
    await page.getByRole('button', { name: 'Track this payment' }).click();
    await expect(page.getByRole('list', { name: 'Where it is' }).getByRole('listitem').first()).toBeVisible({ timeout: 20_000 });
    console.log('APP abroad tracking: ' + (await reads(page)));
    await snap(page, 'app-12-abroad-tracking');
  });

  test('AT-16 a payment the hub has not confirmed', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await hub(page, 'POST', '/hub/v1/simulator/windows', { state: 'STAND_IN', serviceLevels: ['INSTANT'], durationSeconds: 300 });
    try {
      await toLimMeiLing(page, '17', 'S$17.00');
      await askedForCode(page);
      await page.waitForTimeout(5000);
      await home(page);
      await openActivity(page);
      await expect(page.getByRole('heading', { name: 'In progress' })).toBeVisible({ timeout: 20_000 });
      await page.getByRole('button', { name: /17\.00/ }).first().click();
      await expect(page.getByText(/do not pay again/i)).toBeVisible({ timeout: 20_000 });
      console.log('APP waiting: ' + (await reads(page)));
      await snap(page, 'app-13-in-progress');
    } finally {
      await hub(page, 'DELETE', '/hub/v1/simulator/windows');
    }
    await expect(page.getByRole('button', { name: 'Ask for it back' })).toBeVisible({ timeout: 60_000 });
    console.log('APP then: ' + (await reads(page)));
    await snap(page, 'app-14-then-sent');
    moved('Satish Everyday, once', e0, await book(page, ACC.satishEveryday), -1_700);
  });

  test('AT-12 lock, unlock and keep money on Money Lock', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /^Money Lock/ }).click();
    await page.getByRole('button', { name: 'Lock money' }).click();
    await type(page, '100');
    await page.getByRole('button', { name: 'Lock S$100.00' }).click();
    await expect(page.getByText('This money is locked')).toBeVisible({ timeout: 20_000 });
    await snap(page, 'app-15-locked');
    const e1 = await book(page, ACC.satishEveryday);
    console.log(`APP lock: balance ${e0.balance} -> ${e1.balance}, available ${e0.available} -> ${e1.available}`);
    expect(e1.balance).toBe(e0.balance);
    await home(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /^Money Lock/ }).click();
    await expect(page.getByRole('heading', { name: 'Money Lock is on' })).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Unlock money' }).click();
    await stepUp(page);
    await expect(page.getByText(/It unlocks on/).first()).toBeVisible({ timeout: 20_000 });
    await snap(page, 'app-16-unlock-waits');
    await page.getByRole('button', { name: 'Keep it locked' }).click();
    await expect(page.getByRole('heading', { name: 'Money Lock is on' })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('S$100.00 is locked.')).toBeVisible();
    await alertOpens(page, 'An unlock of your money was requested', /We received a request to unlock S\$100\.00\. It unlocks after a waiting time\./, page.getByRole('heading', { name: 'Money Lock is on' }), 'app-16-unlock-alert');
  });

  test('AT-08 a raise of an own limit waits', async ({ page }) => {
    await signIn(page);
    await openLimits(page);
    const row = page.getByRole('button', { name: /^PayNow/ });
    await row.click();
    await type(page, '300');
    await page.getByRole('button', { name: 'Save limit' }).click();
    await expect(page.getByText('Your new limit is set')).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'See my limits' }).click();
    await row.click();
    await type(page, '400');
    await page.getByRole('button', { name: 'Save limit' }).click();
    await stepUp(page);
    await expect(page.getByText(/Your limit goes up on/)).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('Until then it stays S$300.00.')).toBeVisible();
    await snap(page, 'app-17-raise-waits');
    await page.getByRole('button', { name: 'Keep my current limit' }).click();
    await expect(page.getByRole('heading', { name: 'Daily limits' })).toBeVisible({ timeout: 20_000 });
    await expect(row).toContainText('300');
    await expect(page.getByText('Goes up to')).toHaveCount(0);
    await alertOpens(page, 'A higher limit was requested', /We received a request to raise your PayNow limit to S\$400\.00 a day\. It starts after a waiting time\./, page.getByRole('heading', { name: 'Daily limits' }), 'app-17-raise-alert');
  });
});

test.describe('APP offered but not on the screen', () => {
  test.skip(run !== 'APP-offered');
  test('AT-22 family allowance and AT-15 direct debits have a row', async ({ page }) => {
    await signIn(page);
    const methods = await (await page.request.get('/v1/payments/methods')).json() as { data: { type: string; available: boolean }[] };
    console.log('APP the bank offers: ' + methods.data.map((m) => `${m.type}${m.available ? '' : ' (off)'}`).join(', '));
    await pay(page);
    await expect(page.locator('button.prow').first()).toBeVisible({ timeout: 15_000 });
    const shown = await page.locator('button.prow b').allInnerTexts();
    console.log('APP the page shows: ' + shown.join(' | '));
    for (const m of ['SG_SWIFT_OUT', 'SG_XB_PAYNOW', 'FAMILY_ALLOWANCE']) expect.soft(methods.data.find((x) => x.type === m)?.available, `the bank offers ${m}`).toBe(true);
    expect.soft(shown, 'a row for Direct debits').toContain('Direct debits');
    expect.soft(shown.some((x) => /allowance/i.test(x)), 'a row for Family allowance').toBe(true);
  });
});


test.describe('R2b-LIFTED customer payments running again', () => {
  test.skip(run !== 'R2b-LIFTED');
  test('AT-11 the same payment after the block is lifted', async ({ page }) => {
    await signIn(page);
    const [e0, s0] = [await book(page, ACC.satishEveryday), await book(page, ACC.satishSavings)];
    await payRow(page, /Between my accounts/);
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '15');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Move S$15.00' }).click();
    await expect(page.getByRole('button', { name: 'Done', exact: true })).toBeVisible({ timeout: 30_000 });
    await snap(page, 'block-7-paid-again');
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_500);
    twoLegs(d, moved('Satish Savings', s0, await book(page, ACC.satishSavings), 1_500), 1_500);
  });
});

const familyAllowance = async (page: Page, digits: string, shown: string) => {
  await payRow(page, /^Family allowance/);
  await page.getByRole('textbox').first().fill('91112222');
  await page.getByRole('button', { name: 'Check the name' }).click();
  await expect(page.getByText('T** W** M***')).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await newPayeeLine(page);
  await page.getByRole('button', { name: `Send ${shown}` }).click();
};
test.describe('FAMILY a type added by configuration', () => {
  test.skip(run !== 'FAMILY');
  test('AT-22 the most for one payment is sent, and found again in Activity', async ({ page }) => {
    const types = orderTypes(page);
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await familyAllowance(page, '500', 'S$500.00');
    await askedForCode(page);
    await receipt(page);
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -50_000);
    expect(d.map((x) => x.direction)).toEqual(['DEBIT']);
    expect(types).toEqual(['FAMILY_ALLOWANCE']);
    await bankReference(page, d[0]!.reference);
    console.log('READ AT-22 receipt: ' + (await reads(page)));
    await snap(page, 'at22-1-receipt');
    await page.getByRole('button', { name: 'Done', exact: true }).click();
    await openActivity(page);
    await page.getByRole('button', { name: /500\.00/ }).first().click();
    await expect(page.getByText(/Family allowance/).first()).toBeVisible({ timeout: 20_000 });
    console.log('READ AT-22 details: ' + (await reads(page)));
    await snap(page, 'at22-2-details');
  });
  test('AT-22 more than the limit is refused', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const created = nextPaymentId(page);
    await familyAllowance(page, '600', 'S$600.00');
    const id = await created;
    await expect(page.getByRole('heading', { name: 'S$600 is above your Family allowance limit', exact: true })).toBeVisible({ timeout: 30_000 });
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
    console.log('READ AT-22 refusal: ' + (await reads(page)));
    await snap(page, 'at22-3-over-limit', NOT_SENT);
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    await notSentInActivity(page, id, 'S$600.00', 'at22-4-not-sent-in-activity');
  });
});

test.describe('BACK-ASK asking for two payments back', () => {
  test.skip(run !== 'BACK-ASK');
  for (const [digits, shown, minor] of [['13', 'S$13.00', 1_300], ['14', 'S$14.00', 1_400]] as const) {
    test(`AT-17 send ${shown} and ask for it back`, async ({ page }) => {
      await signIn(page, 'rohan', 'Rohan-demo-1');
      const r0 = await book(page, ACC.rohanEveryday);
      await toLimMeiLing(page, digits, shown);
      await askedForCode(page);
      await receipt(page);
      await page.getByRole('button', { name: 'Done', exact: true }).click();
      await openActivity(page);
      await page.getByRole('button', { name: new RegExp(`${digits}\\.00`) }).first().click();
      await page.getByRole('button', { name: 'Ask for it back' }).click();
      await page.getByRole('radio', { name: 'I sent it by mistake' }).click();
      await page.getByRole('button', { name: 'Send request' }).click();
      const sent = page.getByRole('heading', { name: 'Request sent' });
      await signIfAsked(page, sent);
      await expect(sent).toBeVisible({ timeout: 20_000 });
      moved('Rohan Everyday, asking moves nothing', r0, await book(page, ACC.rohanEveryday), -minor);
    });
  }
});
test.describe('BACK-READ the answers', () => {
  test.skip(run !== 'BACK-READ');
  for (const [digits, answer, title, back] of [['13', 'approved', 'Their bank agreed', 1], ['14', 'turned down', 'We turned down your request', 0]] as const) {
    test(`AT-17 S$${digits}.00 was ${answer}`, async ({ page }) => {
      await signIn(page, 'rohan', 'Rohan-demo-1');
      await openActivity(page);
      await page.getByRole('button', { name: new RegExp(`${digits}\\.00`) }).first().click();
      await page.getByRole('button', { name: /^Your request/ }).click();
      await expect(page.getByRole('heading', { name: title })).toBeVisible({ timeout: 90_000 });
      console.log(`READ AT-17 ${answer}: ` + (await reads(page)));
      await snap(page, `at17-${back ? '1-agreed' : '2-turned-down'}`);
      const returned = async () => (await book(page, ACC.rohanEveryday)).entries.filter((x) => x.entryType === 'RETURN' && x.amount.amountMinor === Number(digits) * 100).length;
      await expect.poll(returned, { timeout: back ? 90_000 : 1_000 }).toBe(back);
      if (!back) await alertOpens(page, 'We could not get this payment back', /S\$14\.00 to .+\. Nothing was returned\./, page.getByRole('button', { name: /^Your request/ }), 'at17-3-turned-down-alert');
    });
  }
});

async function sendTo(page: Page, account: string, name: string, digits: string) {
  const created = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments' && r.ok(), { timeout: 60_000 });
  await payRow(page, /To an account number/);
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill(account);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill(name);
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await newPayeeLine(page);
  await page.getByRole('button', { name: `Send S$${digits}.00` }).click();
  return ((await (await created).json()) as { paymentId: string }).paymentId;
}
function decide(kind: 'call-back' | 'check', verb: 'release' | 'cancel' | 'refuse', paymentId: string) {
  const root = resolve('../..');
  console.log(execFileSync('bash', [resolve(root, 'docs/acceptance/mvp-run/held-payment.sh'), kind, verb, paymentId], { encoding: 'utf8', env: { ...process.env, HORUS_ROOT: root }, timeout: 180_000 }));
}
const noReason = async (page: Page) => expect(page.getByText(/scam|fraud|risk|suspicious/i)).toHaveCount(0);
const willCall = (page: Page) => page.getByRole('heading', { name: 'We will call you before sending this' });
const heldPayee = (key: string): [string, string] => {
  const [account, name] = (process.env[key] ?? '').split('|');
  if (!account || !name) throw new Error(`${key} is not set: "account|name"`);
  return [account, name];
};

test.describe('HOLD a payment held for a call', () => {
  test.skip(run !== 'HOLD');
  test.setTimeout(480_000);
  test('AT-10 let go while the customer waits on the screen', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const id = await sendTo(page, ...heldPayee('HELD_FOR_CALL'), '50');
    await expect(willCall(page)).toBeVisible({ timeout: 40_000 });
    await noReason(page);
    console.log('HOLD customer reads: ' + (await reads(page)));
    await snap(page, 'hold-1-we-will-call');
    moved('Satish Everyday, while held', e0, await book(page, ACC.satishEveryday), 0);
    decide('call-back', 'release', id);
    await askedForCode(page);
    await receipt(page);
    await snap(page, 'hold-2-sent');
    expect(moved('Satish Everyday, let go', e0, await book(page, ACC.satishEveryday), -5_000).map((x) => x.direction)).toEqual(['DEBIT']);
  });
  test('AT-10 found on Home and in Activity while held, then cancelled', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const id = await sendTo(page, ...heldPayee('HELD_FOR_CALL'), '51');
    await expect(willCall(page)).toBeVisible({ timeout: 40_000 });
    await page.getByRole('button', { name: 'Done' }).click();
    const banner = page.getByRole('button', { name: 'See the held payment' });
    await expect(banner).toContainText('A payment is on hold', { timeout: 20_000 });
    await snap(page, 'hold-3-home');
    await banner.click();
    const row = page.getByRole('listitem').filter({ hasText: 'On hold' });
    await expect(row).toContainText('−S$51.00');
    await expect(row).toContainText(/If we cannot reach you by .*, we will cancel it/);
    await noReason(page);
    await snap(page, 'hold-4-activity');
    decide('call-back', 'cancel', id);
    await expect(async () => {
      await home(page);
      await openActivity(page);
      await expect(page.getByRole('button', { name: /51\.00/ }).first()).toBeVisible({ timeout: 3_000 });
      await expect(page.getByRole('listitem').filter({ hasText: 'On hold' })).toHaveCount(0);
    }).toPass({ timeout: 90_000 });
    await page.getByRole('button', { name: /51\.00/ }).first().click();
    await expect(page.getByText(/not sent/i).first()).toBeVisible({ timeout: 20_000 });
    await noReason(page);
    console.log('HOLD cancelled, customer reads: ' + (await reads(page)));
    await snap(page, 'hold-5-cancelled', /was not sent|could not reach you|Nothing was sent/);
    moved('Satish Everyday, cancelled', e0, await book(page, ACC.satishEveryday), 0);
    await notSentInActivity(page, id, 'S$51.00', 'hold-6-not-sent-in-activity');
  });
});
interface Waiting { paymentId: string; state: string; confirmBy: string }
const toConfirm = async (page: Page, id: string) =>
  ((await (await page.request.get('/v1/payments/held')).json()) as { toConfirm?: Waiting[] }).toConfirm?.find((x) => x.paymentId === id);
async function openedAgain(browser: Browser, user = 'satish', password = 'Satish-demo-1') {
  const app = await second(browser);
  watchList(app);
  await signIn(app, user, password);
  return app;
}
/** What the app itself reads of the list: the time and the number of items. */
function watchList(app: Page) {
  const at = Date.now();
  app.on('response', async (r) => {
    if (new URL(r.url()).pathname !== '/v1/payments/held') return;
    const b = (await r.json().catch(() => null)) as { data?: unknown[]; toConfirm?: Waiting[] } | null;
    console.log(`PROBE app read at ${((Date.now() - at) / 1000).toFixed(1)} s: HTTP ${r.status()}, held ${b?.data?.length ?? '-'}, to confirm ${b?.toConfirm?.map((x) => x.state).join(',') || 'none'}`);
  });
}
/** Asks the bank every second for 90 s, next to the open page: when the payment is listed, and whether Home shows it. The page is not touched. */
async function probeHome(app: Page, id: string, banner: ReturnType<Page['getByRole']>) {
  const from = Date.now();
  let last = '';
  while (Date.now() - from < 90_000) {
    const r = await app.request.get('/v1/payments/held');
    const b = (await r.json().catch(() => ({}))) as { data?: unknown[]; toConfirm?: Waiting[] };
    const one = (await (await app.request.get(`/v1/payments/${id}`)).json().catch(() => ({}))) as { status?: string };
    const now = `HTTP ${r.status()}, payment ${one.status}, held ${b.data?.length}, to confirm ${b.toConfirm?.length}, this one ${b.toConfirm?.find((x) => x.paymentId === id)?.state ?? 'not listed'}, on Home ${await banner.count()}`;
    if (now !== last) console.log(`PROBE bank at ${((Date.now() - from) / 1000).toFixed(1)} s: ${now}`);
    last = now;
    await app.waitForTimeout(1_000);
  }
  if ((await banner.count()) === 0) {
    await home(app);
    await app.waitForTimeout(5_000);
    console.log(`PROBE opened again: on Home ${await banner.count()}`);
  }
}
async function confirmFromHome(app: Page, id: string, digits: string, shot: string) {
  let sent = 0;
  app.on('request', (q) => { if (q.method() === 'POST' && new URL(q.url()).pathname === `/v1/payments/${id}/step-up`) sent += 1; });
  const banner = app.getByRole('button', { name: new RegExp(`^Confirm (it’s you to send )?S\\$${digits}\\.00`) });
  await probeHome(app, id, banner);
  await expect(banner).toBeVisible({ timeout: 40_000 });
  await expect(banner).toContainText('Confirm by');
  await noReason(app);
  await snap(app, `${shot}-1-home`);
  const listed = await toConfirm(app, id);
  expect(listed?.state).toBe('WAITING');
  const minutes = (Date.parse(listed!.confirmBy) - Date.now()) / 60_000;
  console.log(`${shot}: ${minutes.toFixed(1)} minutes left to confirm`);
  expect(minutes, 'two hours from the release').toBeGreaterThan(110);
  expect(minutes).toBeLessThanOrEqual(120);
  await banner.click();
  await expect(app.getByText('Confirm by', { exact: true })).toBeVisible({ timeout: 20_000 });
  await noReason(app);
  console.log(`${shot} customer reads: ` + (await reads(app)));
  await snap(app, `${shot}-2-details`);
  await app.getByRole('button', { name: 'Confirm it’s you' }).click();
  await stepUp(app);
  return () => sent;
}
async function sentOnce(app: Page, account: string, before: Book, minor: number, confirmations: () => number, shot: string) {
  await expect(app.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible({ timeout: 60_000 });
  await snap(app, `${shot}-3-sent`);
  await app.waitForTimeout(15_000);
  expect(moved(`${shot}, once`, before, await book(app, account), -minor).map((x) => x.direction)).toEqual(['DEBIT']);
  expect(confirmations()).toBe(1);
  await home(app);
  await expect(app.getByRole('button', { name: /^Confirm / })).toHaveCount(0);
}

test.describe('HOLD-LATER the customer comes back after the call', () => {
  test.skip(run !== 'HOLD-LATER');
  test.setTimeout(480_000);
  test('AT-10 let go after the app was closed, found on Home and confirmed', async ({ page, browser }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const id = await sendTo(page, ...heldPayee('HELD_FOR_CALL'), '52');
    await expect(willCall(page)).toBeVisible({ timeout: 40_000 });
    await page.context().close();
    decide('call-back', 'release', id);
    const app = await openedAgain(browser);
    const sent = await confirmFromHome(app, id, '52', 'later');
    await sentOnce(app, ACC.satishEveryday, e0, 5_200, sent, 'later');
  });
});
test.describe('CHECK a payment held for a check', () => {
  test.skip(run !== 'CHECK');
  test.setTimeout(480_000);
  test('AT-10 let go by two people', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const id = await sendTo(page, ...heldPayee('HELD_FOR_CHECK'), '53');
    await page.waitForTimeout(10_000);
    await noReason(page);
    console.log('CHECK customer reads while held: ' + (await reads(page)));
    await snap(page, 'check-1-waiting');
    moved('Satish Everyday, while held', e0, await book(page, ACC.satishEveryday), 0);
    decide('check', 'release', id);
    await askedForCode(page);
    await receipt(page);
    await snap(page, 'check-2-sent');
    expect(moved('Satish Everyday, let go', e0, await book(page, ACC.satishEveryday), -5_300).map((x) => x.direction)).toEqual(['DEBIT']);
  });
  test('AT-10 refused by two people', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const id = await sendTo(page, ...heldPayee('HELD_FOR_CHECK'), '54');
    decide('check', 'refuse', id);
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible({ timeout: 90_000 });
    await noReason(page);
    console.log('CHECK refused, customer reads: ' + (await reads(page)));
    await snap(page, 'check-3-refused', NOT_SENT);
    moved('Satish Everyday, refused', e0, await book(page, ACC.satishEveryday), 0);
  });
});

const paynowPayee = (key: string) => {
  const [number, name, masked, bank] = (process.env[key] ?? '').split('|');
  if (!number || !name || !masked || !bank) throw new Error(`${key} is not set: "number|full name|masked name|bank"`);
  return { number, name, masked, bank };
};
type PaynowPayee = ReturnType<typeof paynowPayee>;
const directory = (page: Page, p: PaynowPayee) =>
  hub(page, 'PUT', '/hub/v1/simulator/proxies', { proxyType: 'MOBILE', proxyValue: `+65${p.number}`, maskedName: p.masked, registeredName: p.name, bankCode: p.bank });
interface Kept { id: string; checkEnds: string; before: Book }
const keptAt = (key: string) => resolve(out, `kept-${key}.json`);
const kept = (key: string) => JSON.parse(readFileSync(keptAt(key), 'utf8')) as Kept;
async function sendPaynow(page: Page, account: string, p: PaynowPayee, digits: string, key: string) {
  const before = await book(page, account);
  await payRow(page, /^PayNow/);
  await page.getByRole('textbox').first().fill(p.number);
  const looked = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments/proxy-lookups' && r.ok(), { timeout: 30_000 });
  await page.getByRole('button', { name: 'Check the name' }).click();
  const { expiresAt } = (await (await looked).json()) as { expiresAt: string };
  await expect(page.getByText(p.masked)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await newPayeeLine(page);
  const created = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments' && r.ok(), { timeout: 60_000 });
  await page.getByRole('button', { name: `Send S$${digits}.00` }).click();
  const id = ((await (await created).json()) as { paymentId: string }).paymentId;
  mkdirSync(out, { recursive: true });
  writeFileSync(keptAt(key), JSON.stringify({ id, checkEnds: expiresAt, before } satisfies Kept));
  console.log(`${key}: ${id}, name check ends ${expiresAt}`);
}
async function nameCheckEnded(page: Page, k: Kept) {
  const left = Date.parse(k.checkEnds) - Date.now();
  expect(left, 'the end of the name check is known and near').toBeLessThan(16 * 60_000);
  if (left > -5_000) await page.waitForTimeout(left + 5_000);
  expect(Date.now()).toBeGreaterThan(Date.parse(k.checkEnds));
}

test.describe('PAYNOW-CHECK let go by two people after the name check ended', () => {
  test.skip(run !== 'PAYNOW-CHECK');
  test.setTimeout(900_000);
  test('AT-10 send the payment that will go out', async ({ page }) => {
    const p = paynowPayee('PAYNOW_CHECK_SAME');
    await directory(page, p);
    await signIn(page);
    await sendPaynow(page, ACC.satishEveryday, p, '56', 'same');
    await page.waitForTimeout(10_000);
    await noReason(page);
    moved('Satish Everyday, while held', kept('same').before, await book(page, ACC.satishEveryday), 0);
  });
  test('AT-10 send the payment whose payee will change', async ({ page }) => {
    const p = paynowPayee('PAYNOW_CHECK_BEFORE');
    await directory(page, p);
    await signIn(page, 'rohan', 'Rohan-demo-1');
    await sendPaynow(page, ACC.rohanEveryday, p, '57', 'changed');
    await page.waitForTimeout(10_000);
    moved('Rohan Everyday, while held', kept('changed').before, await book(page, ACC.rohanEveryday), 0);
  });
  test('AT-10 let go by two people, confirmed from Home and sent once', async ({ page, browser }) => {
    const k = kept('same');
    await nameCheckEnded(page, k);
    decide('check', 'release', k.id);
    const app = await openedAgain(browser);
    const sent = await confirmFromHome(app, k.id, '56', 'paynow-check');
    await sentOnce(app, ACC.satishEveryday, k.before, 5_600, sent, 'paynow-check');
  });
  test('AT-10 the payee changed after the release: refused, nothing is sent', async ({ page, browser }) => {
    const [k, was, now] = [kept('changed'), paynowPayee('PAYNOW_CHECK_BEFORE'), paynowPayee('PAYNOW_CHECK_AFTER')];
    expect([now.number, now.masked, now.bank]).toEqual([was.number, was.masked, was.bank]);
    expect(now.name).not.toBe(was.name);
    await nameCheckEnded(page, k);
    decide('check', 'release', k.id);
    await directory(page, now);
    const app = await openedAgain(browser, 'rohan', 'Rohan-demo-1');
    await confirmFromHome(app, k.id, '57', 'paynow-changed');
    await expect(app.getByText(/The name check timed out\. Nothing was sent\. Check the name again\./)).toBeVisible({ timeout: 60_000 });
    await noReason(app);
    for (const name of [was.name, now.name]) await expect(app.getByText(name)).toHaveCount(0);
    console.log('PAYNOW changed, customer reads: ' + (await reads(app)));
    await snap(app, 'paynow-changed-3-refused', /The name check timed out\. Nothing was sent|Nothing was sent|could not/);
    const status = (await (await app.request.get(`/v1/payments/${k.id}`)).json()) as { status: string; reasonCode?: string };
    expect(status).toMatchObject({ status: 'REJECTED', reasonCode: 'PROXY_LOOKUP_EXPIRED' });
    await app.waitForTimeout(15_000);
    moved('Rohan Everyday, refused', k.before, await book(app, ACC.rohanEveryday), 0);
  });
});

test.describe('PAYNOW-CALL let go after a call and after the name check ended', () => {
  test.skip(run !== 'PAYNOW-CALL');
  test.setTimeout(900_000);
  test('AT-10 confirmed from Home and sent once', async ({ page, browser }) => {
    await signIn(page);
    await sendPaynow(page, ACC.satishEveryday, paynowPayee('PAYNOW_CALL'), '58', 'call');
    await expect(willCall(page)).toBeVisible({ timeout: 40_000 });
    await noReason(page);
    await snap(page, 'paynow-call-0-we-will-call');
    const k = kept('call');
    moved('Satish Everyday, while held', k.before, await book(page, ACC.satishEveryday), 0);
    await nameCheckEnded(page, k);
    await page.context().close();
    decide('call-back', 'release', k.id);
    const app = await openedAgain(browser);
    const sent = await confirmFromHome(app, k.id, '58', 'paynow-call');
    await sentOnce(app, ACC.satishEveryday, k.before, 5_800, sent, 'paynow-call');
  });
});

test.describe('TIME-UP the time to confirm passes', () => {
  test.skip(run !== 'TIME-UP');
  test.setTimeout(900_000);
  test('AT-10 nothing is sent, and Home and the details say so', async ({ page, browser }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    const id = await sendTo(page, ...heldPayee('HELD_FOR_CHECK'), '59');
    decide('check', 'release', id);
    await expect.poll(async () => (await toConfirm(page, id))?.state, { timeout: 40_000 }).toBe('WAITING');
    const by = Date.parse((await toConfirm(page, id))!.confirmBy);
    expect(by - Date.now()).toBeLessThanOrEqual(5 * 60_000);
    await page.goto('about:blank');
    await page.waitForTimeout(Math.max(0, by - Date.now()) + 5_000);
    const app = await openedAgain(browser);
    await expect.poll(async () => (await toConfirm(app, id))?.state, { timeout: 60_000 }).toBe('NOT_CONFIRMED');
    await home(app);
    const all = ((await (await app.request.get('/v1/payments/held')).json()) as { toConfirm: Waiting[] }).toConfirm;
    console.log(`PROBE time up: ${all.map((x) => `${x.state}${x.paymentId === id ? ' (this one)' : ''}`).join(', ')}`);
    const over = app.getByRole('button', { name: /^S\$59\.00 was not sent/ });
    await expect(over).toContainText('The time to confirm has passed.', { timeout: 20_000 });
    await snap(app, 'time-up-1-home', /^S\$59\.00 was not sent/);
    await over.click();
    await expect(app.getByText(/The time to confirm has passed\. Nothing was sent\./)).toBeVisible({ timeout: 20_000 });
    await expect(app.getByRole('button', { name: 'Confirm it’s you' })).toHaveCount(0);
    await expect(app.getByRole('button', { name: 'Start again' })).toBeVisible();
    await noReason(app);
    console.log('TIME-UP customer reads: ' + (await reads(app)));
    await snap(app, 'time-up-2-details', /Nothing was sent|was not sent/);
    moved('Satish Everyday, not confirmed', e0, await book(app, ACC.satishEveryday), 0);
  });
});


const QR_OPEN = '00020101021126370009SG.PAYNOW010120210201912345K030115204000053037025802SG5919KOPI CORNER PTE LTD6009Singapore6304839B';
test.describe('NEW-PAYEE a code for every payee that is not known', () => {
  test.skip(run !== 'NEW-PAYEE');
  test.setTimeout(480_000);
  const cents = async (page: Page, account: string, digits: string, shot: string) => {
    const before = await book(page, account);
    await type(page, digits);
    await page.getByRole('button', { name: 'Review' }).click();
    await newPayeeLine(page);
    await snap(page, `${shot}-1-review`);
    await page.getByRole('button', { name: `Send S$${digits}` }).click();
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' }), `the code is asked for S$${digits}`).toBeVisible({ timeout: 40_000 });
    await snap(page, `${shot}-2-code`);
    await stepUp(page);
    await receipt(page);
    const minor = Math.round(Number(digits) * 100);
    expect(moved(shot, before, await book(page, account), -minor).map((x) => x.direction)).toEqual(['DEBIT']);
    await page.getByRole('button', { name: 'Done', exact: true }).click();
  };
  const paynow = async (page: Page) => {
    await payRow(page, /^PayNow/);
    await page.getByRole('textbox').first().fill('91112222');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await expect(page.getByText('T** W** M***')).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Continue' }).click();
  };
  const account = async (page: Page) => {
    await payRow(page, /To an account number/);
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
  };
  const rohan = (page: Page) => signIn(page, 'rohan', 'Rohan-demo-1');

  test('AT-02 S$0.01 to an account that is not saved', async ({ page }) => {
    await rohan(page);
    await account(page);
    await cents(page, ACC.rohanEveryday, '0.01', 'new-1-account');
  });
  test('AT-02 the same account again, not saved: the code is asked for again', async ({ page }) => {
    await rohan(page);
    await account(page);
    await cents(page, ACC.rohanEveryday, '0.02', 'new-2-account-again');
  });
  test('AT-03 S$0.01 to a PayNow number that is not saved', async ({ page }) => {
    await rohan(page);
    await paynow(page);
    await cents(page, ACC.rohanEveryday, '0.01', 'new-3-paynow');
  });
  test('AT-04 S$0.01 by QR', async ({ page }) => {
    await rohan(page);
    await payRow(page, /Scan or paste a QR/);
    await page.getByLabel('QR code text').fill(QR_OPEN);
    await page.getByRole('button', { name: 'Read the code' }).click();
    await expect(page.getByText(/Kopi Corner/i).first()).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Continue' }).click();
    await cents(page, ACC.rohanEveryday, '0.01', 'new-4-qr');
  });
  const saved = async (page: Page, name: RegExp) => {
    await home(page);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByRole('button', { name }).first().click();
    await page.locator('.dock').getByRole('button', { name: 'Pay', exact: true }).click();
    const go = page.getByRole('button', { name: 'Continue', exact: true });
    await go.or(page.getByRole('button', { name: 'Decimal point' })).first().waitFor({ timeout: 15_000 });
    if (await go.isVisible()) await go.click(); // a PayNow payee shows its name first
  };
  test('AT-05 a saved PayNow payee: the code once, then never for a small amount', async ({ page }) => {
    await signIn(page);
    await saved(page, /Tan Wei Ming/);
    await cents(page, ACC.satishEveryday, '0.01', 'new-5-saved-first');
    const e0 = await book(page, ACC.satishEveryday);
    await page.waitForTimeout(62_000);
    await saved(page, /Tan Wei Ming/);
    await type(page, '0.02');
    await page.getByRole('button', { name: 'Review' }).click();
    const send = page.getByRole('button', { name: 'Send S$0.02' });
    await expect(send).toBeVisible();
    await newPayeeLine(page, false);
    const codes = codesStarted(page);
    await send.click();
    await receipt(page);
    expect(codes, 'saved and confirmed once: no code').toEqual([]);
    await snap(page, 'new-6-saved-second');
    expect(moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -2).map((x) => x.direction)).toEqual(['DEBIT']);
  });
  test('AT-01 AT-05 a known payee and the customer’s own account: no code', async ({ page }) => {
    await signIn(page);
    const codes = codesStarted(page);
    const e0 = await book(page, ACC.satishEveryday);
    await saved(page, /Rohan Nair/);
    await type(page, '0.01');
    await page.getByRole('button', { name: 'Review' }).click();
    const send = page.getByRole('button', { name: 'Send S$0.01' });
    await expect(send).toBeVisible();
    await newPayeeLine(page, false);
    await send.click();
    await receipt(page);
    await home(page);
    await ownTransfer(page, '0.01');
    await page.getByRole('button', { name: 'Move S$0.01' }).click();
    await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 30_000 });
    expect(codes, 'no code').toEqual([]);
    await snap(page, 'new-7-own-no-code');
    moved('Satish Everyday, S$0.01 twice', e0, await book(page, ACC.satishEveryday), -2);
  });
});

test.describe('R4 what the customer sees of a payment with no answer and of a refused one', () => {
  test.skip(run !== 'R4-faults');
  const older = /was not sent|Nothing was sent|could not be completed|could not receive it/;
  const details = async (page: Page, amount: RegExp, state: RegExp) => {
    await signIn(page);
    await openActivity(page);
    const row = page.getByRole('button').filter({ hasText: amount }).filter({ hasText: state }).first();
    await expect(row).toBeVisible({ timeout: 20_000 });
    return row;
  };
  test('AT-24 no answer from the network: it is being checked, and the customer is told not to pay again', async ({ page }) => {
    const row = await details(page, /S\$1,001\.\d\d/, /Checking your payment/);
    await snap(page, 'at24-1-activity', undefined, older);
    await row.click();
    await expect(page.getByText('Do not pay again. We will tell you.').first()).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText(/Nothing was sent|was not sent/)).toHaveCount(0);
    console.log('READ AT-24: ' + (await reads(page)));
    await snap(page, 'at24-2-checking');
  });
  (has(755) ? test : test.skip)('AT-25 refused by the network: not sent, and no money moved', async ({ page }) => {
    const row = await details(page, /S\$1,002\.\d\d/, /Not sent/);
    const minor = Math.round(Number((await row.innerText()).match(/1,002\.\d\d/)![0].replace(',', '')) * 100);
    const legs = (await book(page, ACC.satishEveryday)).entries.filter((x) => x.amount.amountMinor === minor);
    expect(legs.reduce((n, x) => n + (x.direction === 'CREDIT' ? 1 : -1), 0), 'nothing stays booked').toBe(0);
    await row.click();
    await expect(page.getByRole('heading', { name: 'Not sent', exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('The payment was not sent and no money moved.', { exact: true }).first()).toBeVisible();
    console.log('READ AT-25: ' + (await reads(page)));
    await snap(page, 'at25-1-not-sent', undefined, older);
  });
});

test.describe('AT-23 a changed rule, seen by the customer', () => {
  test.skip(run !== 'CHANGED');
  test('AT-23 the payment the changed rule refused is not sent, the ones around it are', async ({ page }) => {
    await signIn(page);
    await openActivity(page);
    const row = (amount: RegExp) => page.getByRole('button').filter({ hasText: amount });
    const refusedRow = row(/S\$41\.\d\d/).filter({ hasText: 'Not sent' }).first();
    await expect(refusedRow).toBeVisible({ timeout: 20_000 });
    for (const sent of [/S\$40\.\d\d/, /S\$42\.\d\d/]) {
      await expect(row(sent).first()).toBeVisible();
      await expect(row(sent).first()).not.toContainText('Not sent');
    }
    await snap(page, 'at23-1-activity', undefined, /was not sent|Nothing was sent/);
    await refusedRow.click();
    await expect(page.getByRole('heading', { name: 'Not sent', exact: true })).toBeVisible({ timeout: 20_000 });
    console.log('READ AT-23: ' + (await reads(page)));
    await snap(page, 'at23-2-not-sent', undefined, /was not sent|Nothing was sent/);
  });
});
