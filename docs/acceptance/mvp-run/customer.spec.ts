import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// MVP acceptance run (#344): the customer screens of AT-01 to AT-06, AT-09 (run R1), AT-12 (run R2) and AT-17/18/26 (run R4)
// against the real stack: E2E_BASE_URL=http://localhost:8080 RUN=R1 npx playwright test e2e/customer.spec.ts
// Money cases also read balance and entries from the simulated core (core-acl on 8091), on both sides of a payment inside the bank.
// Also: AT-11 paused (R2b), AT-15 (R4-giro), AT-07 seen by the customer (R2c). Every screen is written at 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/mvp-screens');
const code = '246810';
const run = process.env['RUN'] ?? 'R1';
test.setTimeout(240_000);
test.beforeEach(async ({ page }) => { if (process.env['SPACE']) await page.waitForTimeout(Number(process.env['SPACE'])); });
test.use({ deviceScaleFactor: 1, viewport: { width: 1440, height: 900 } });
test.afterEach(async ({ page }, info) => { if (info.status !== info.expectedStatus) await snap(page, 'FAIL-' + info.title.split(' ')[0].toLowerCase()).catch(() => {}); });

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

// The books: the simulated core, not the screen. Balance and entries of an account in minor units.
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
/** The entries booked since `before`, with the balance move they explain. */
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
/** Both legs of a payment inside the bank: one debit and one credit of the same amount under one reference. */
function twoLegs(debits: Entry[], credits: Entry[], minor: number) {
  expect(debits.map((x) => [x.direction, x.amount.amountMinor])).toEqual([['DEBIT', minor]]);
  expect(credits.map((x) => [x.direction, x.amount.amountMinor])).toEqual([['CREDIT', minor]]);
  expect(credits[0]!.reference).toBe(debits[0]!.reference);
}
const askedForCode = async (page: Page) => {
  const sent = page.getByText('Sent', { exact: true });
  const sheet = page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  await expect(sent.or(sheet).first()).toBeVisible({ timeout: 25_000 });
  const asked = await sheet.isVisible();
  console.log(`step-up asked: ${asked}`);
  if (asked) await stepUp(page);
};
/** The receipt itself: the progress screen also has a step called "Sent", so wait for the receipt's own Done button. */
const receipt = async (page: Page) => {
  await expect(page.getByRole('button', { name: 'Done', exact: true })).toBeVisible({ timeout: 30_000 });
  await expect(page.getByText('Sent', { exact: true })).toBeVisible();
  await expect(page.getByText('Arrived', { exact: true })).toHaveCount(0);
};
const rowsOf = async (page: Page) => (await page.locator('dl .kv, dl > div').allInnerTexts()).map((x) => x.replace(/\n+/g, ' = '));
async function second(browser: Browser) { const ctx = await browser.newContext({ baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:8080', viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 }); return ctx.newPage(); }

test.describe('R1 customer app', () => {
  test.skip(run !== 'R1');

  test('AT-01 own transfer', async ({ page }) => {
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
    await snap(page, 'at01-2-review');
    await page.getByRole('button', { name: 'Move S$100.00' }).click();
    await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 20_000 });
    const line = (k: string) => page.locator('dl > *').filter({ has: page.getByText(k, { exact: true }) }).locator('dd');
    await expect(line('Everyday now')).toHaveText('S$4,900.00');
    await expect(line('Savings now')).toHaveText('S$10,100.00');
    await snap(page, 'at01-3-receipt');
    console.log('AT-01 receipt: ' + (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -10_000);
    const c = moved('Satish Savings', s0, await book(page, ACC.satishSavings), 10_000);
    twoLegs(d, c, 10_000);
    await page.getByRole('button', { name: 'Done' }).click();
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
    await page.getByRole('button', { name: 'Send S$120.00' }).click();
    await askedForCode(page);
    await receipt(page);
    await expect(page.getByRole('button', { name: 'Save Lim Mei Ling as a payee' })).toBeVisible();
    await snap(page, 'at02-2-sent');
    console.log('AT-02 rows: ' + (await rowsOf(page)).join(' | '));
    const d = moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -12_000);
    expect(d.map((x) => x.direction)).toEqual(['DEBIT']);
    const row = page.locator('.kv').filter({ hasText: 'Bank reference' });
    await expect(row).toBeVisible();
    await expect(row.locator('dd')).toHaveText(d[0]!.reference);
  });

  // Layout only. The app's one read of the payment is held back 400 ms so that the reference is there to draw (AT-02 proves the plain path).
  test('AT-02 layout of the Bank reference row at 390px', async ({ page }) => {
    await page.route(/\/v1\/payments\/pmt_/, async (route) => { await new Promise((ok) => setTimeout(ok, 400)); await route.continue(); });
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /To an account number/ }).click();
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '2');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Send S$2.00' }).click();
    await askedForCode(page);
    await receipt(page);
    const row = page.locator('.kv').filter({ hasText: 'Bank reference' });
    await expect(row.locator('dd')).toHaveText(/^HUB-\d{8}-\d+$/);
    await snap(page, 'at02-3-bank-reference-read-delayed');
    // Phone width: the row must sit inside its line, with nothing cut or scrolled sideways.
    await page.setViewportSize({ width: 390, height: 844 });
    await page.waitForTimeout(400);
    await page.screenshot({ path: resolve(out, '390x844-at02-3-bank-reference-read-delayed.png') });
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
    await page.getByRole('button', { name: 'Send S$25.00' }).click();
    await askedForCode(page);
    await receipt(page);
    await snap(page, 'at03-2-sent');
    console.log('AT-03 rows: ' + (await rowsOf(page)).join(' | '));
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -2_500);
    await home(page);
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
    await receipt(page);
    await expect(page.getByRole('button', { name: /as a payee/ })).toHaveCount(0);
    await snap(page, 'at04-2-sent');
    console.log('AT-04 rows: ' + (await rowsOf(page)).join(' | '));
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -1_250);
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
    await send31.click();
    // Three name checks within a minute reach the edge's name-check limit: the app says how long to wait, then the same button works.
    const wait = page.getByText(/Too many name checks\. Wait \d+ seconds/);
    if (await wait.waitFor({ timeout: 3000 }).then(() => true, () => false)) {
      console.log('AT-05: ' + (await wait.innerText()));
      await expect(send31).toBeEnabled({ timeout: 75_000 });
      await send31.click();
    }
    await receipt(page);
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
    await snap(page, 'at05-3-second-sent');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), -6_100);
  });

  test('AT-06 PayNow registration', async ({ page, browser }) => {
    await signIn(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /Receive with PayNow/ }).click();
    await expect(page.getByText('Nothing linked yet.')).toBeVisible();
    await page.getByLabel('Your mobile number or NRIC').fill('91234567');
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
    // Rohan pays Satish S$5.00 on that number: a PayNow payment inside the bank, booked on both sides.
    const [r0, s0] = [await book(r, ACC.rohanEveryday), await book(r, ACC.satishEveryday)];
    await r.getByRole('button', { name: 'Continue' }).click();
    await type(r, '5');
    await r.getByRole('button', { name: 'Review' }).click();
    await r.getByRole('button', { name: 'Send S$5.00' }).click();
    await askedForCode(r);
    await receipt(r);
    await snap(r, 'at06-3-rohan-sent');
    console.log('AT-06 receipt: ' + (await r.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    const debit = moved('Rohan Everyday', r0, await book(r, ACC.rohanEveryday), -500);
    const credit = moved('Satish Everyday', s0, await book(r, ACC.satishEveryday), 500);
    twoLegs(debit, credit, 500);
    await home(page);
    const now = (s0.balance + 500) / 100;
    await expect(page.getByText('S$' + now.toLocaleString('en-SG', { minimumFractionDigits: 2 })).first()).toBeVisible();
    await snap(page, 'at06-4-satish-home-after');
    // Remove the link: a confirmation page, no step-up.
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
    await r.waitForTimeout(3000);
    await expect(r.getByRole('button', { name: 'Continue' })).toHaveCount(0);
    console.log('AT-06 after removal: ' + (await r.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    await snap(r, 'at06-6-rohan-not-found');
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
    await snap(page, 'at12-3-refusal-money-locked');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
    moved('Satish Savings', s0, await book(page, ACC.satishSavings), 0);
  });
});

test.describe('R4 alerts, activity, returned receipt', () => {
  test.skip(run !== 'R4');
  test('AT-17 AT-18 AT-26 customer screens', async ({ page }) => {
    await signIn(page);
    await snap(page, 'r4-1-home');
    const alerts = page.getByRole('button', { name: /Alerts|Notifications/ }).first();
    if (await alerts.isVisible().catch(() => false)) { await alerts.click(); await page.waitForTimeout(1500); await snap(page, 'at18-1-alerts'); await home(page); }
    await page.getByRole('button', { name: 'Activity', exact: true }).click();
    await page.waitForTimeout(2000);
    await snap(page, 'at18-2-activity');
    const back = page.getByText(/came back|Returned/i).first();
    if (await back.isVisible().catch(() => false)) { await back.click(); await page.waitForTimeout(1500); await snap(page, 'at17-26-returned-receipt'); }
  });
});

// On the stack after R2, with the operator block of Satish approved (tools/demo-m2.sh section 6 has the calls).
test.describe('R2b customer payments paused', () => {
  test.skip(run !== 'R2b');
  test('AT-11 paused payment', async ({ page }) => {
    await signIn(page);
    const e0 = await book(page, ACC.satishEveryday);
    await pay(page);
    await page.getByRole('button', { name: /Between my accounts/ }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '15');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Move S$15.00' }).click();
    await expect(page.getByRole('heading', { name: 'This payment is paused' })).toBeVisible({ timeout: 25_000 });
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Back to home' })).toBeVisible();
    console.log('AT-11 paused: ' + (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | ') + ' | buttons ' + (await page.getByRole('button').allInnerTexts()).join(', '));
    await snap(page, 'at11-1-paused');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
  });
});

// After tools/demo-payments.sh scene edda-request.
test.describe('R4 direct debit', () => {
  test.skip(run !== 'R4-giro');
  test('AT-15 approve a direct debit with a limit', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('horus.feature.giro', 'on'));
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

// With a bank cap of S$200.00 a day on Pay Anyone approved by hand (RUN=R2b of the back-office spec) and more than that already sent today.
test.describe('R2c payment over a bank cap', () => {
  test.skip(run !== 'R2c');
  test('AT-07 the customer is refused above the cap', async ({ page }) => {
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
    await type(page, '210');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Send S$210.00' }).click();
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible({ timeout: 25_000 });
    console.log('AT-07 customer reads: ' + (await page.locator('main, #root').first().innerText()).replace(/\n+/g, ' | '));
    await snap(page, 'at07-8-customer-refused');
    moved('Satish Everyday', e0, await book(page, ACC.satishEveryday), 0);
  });
});
