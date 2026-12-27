import { expect, test, type Browser, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createServer, request as httpRequest } from 'node:http';
import { resolve } from 'node:path';

const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/mvp-screens');
const code = '246810';
const run = process.env['RUN'] ?? 'R1';
test.setTimeout(240_000);
test.beforeEach(async ({ page }) => { if (process.env['SPACE']) await page.waitForTimeout(Number(process.env['SPACE'])); });
test.use({ deviceScaleFactor: 1, viewport: { width: 1440, height: 900 } });
test.afterEach(async ({ page }, info) => { if (info.status !== info.expectedStatus) await snap(page, 'FAIL-' + (info.title.split(' ')[0] ?? 'test').toLowerCase()).catch(() => {}); });

async function snap(page: Page, name: string) {
  mkdirSync(out, { recursive: true });
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(300);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
}

async function signIn(page: Page, user = 'satish', password = 'Satish-demo-1') {
  await page.goto('/');
  await page.getByLabel('Username').fill(user);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor({ timeout: 20_000 });
}
const type = async (page: Page, digits: string) => {
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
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
const askedForCode = async (page: Page) => {
  const sent = page.getByText('Sent', { exact: true });
  const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  await expect(sheet.or(sent).first()).toBeVisible({ timeout: 40_000 });
  await expect(sheet, 'the code is asked for').toBeVisible();
  await stepUp(page);
};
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
  await expect(page.getByText(sgd(core.available)).first()).toBeVisible({ timeout: 10_000 });
  console.log(`FRESH ${name}: core ${core.available}, on Home at first paint: ${first.includes(sgd(core.available))}, seen after ${Date.now() - t0} ms, page loads ${loads}`);
  page.off('domcontentloaded', onLoad);
  expect(loads).toBe(0);
}
async function second(browser: Browser) { const ctx = await browser.newContext({ baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:8080', viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 }); return ctx.newPage(); }

test.describe('R1 customer app', () => {
  test.skip(run !== 'R1');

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
    await snap(page, 'at03-3-unknown');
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

});

const logPaymentReads = (page: Page) => page.on('response', async (r) => {
  const p = new URL(r.url()).pathname;
  if (/\/v1\/payments\/pmt_[A-Z0-9]+$/.test(p)) { const b = await r.json().catch(() => null); if (b?.status === 'REJECTED') console.log(`READ ${p} ${r.status()} ${JSON.stringify({ reasonCode: b.reasonCode, reasonMessage: b.reasonMessage, limit: b.limit ?? null })}`); }
  else if (r.status() >= 400) console.log(`HTTP ${r.status()} ${r.request().method()} ${p} ${(await r.text().catch(() => '')).slice(0, 300)}`);
});
const reads = async (page: Page) => (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | ');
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
