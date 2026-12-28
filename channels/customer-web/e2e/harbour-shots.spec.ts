import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// On demand: SHOTS57=1 npm run e2e -- e2e/harbour-shots.spec.ts
// Every state of the payment journey (#57) at the sizes the design review asks for, in the morning and night skies.
// Refusals other than the daily limit are produced by answering the payment read; the screens are the real ones.
test.skip(!process.env['SHOTS57'], 'set SHOTS57=1 to capture the Harbour payment screenshots');
test.setTimeout(240_000);
test.use({ deviceScaleFactor: 1 });

const out = resolve(process.env['SHOTS_DIR'] ?? 'design/57-shots');
type Size = readonly [number, number];
const ALL: Size[] = [[1440, 900], [1440, 1200], [390, 844], [360, 640]];
const SOME: Size[] = [[1440, 900], [1440, 1200], [390, 844], [360, 640]];
const ONE: Size[] = [[390, 844]];

let sizes: Size[] = ALL;
let sky = 'morning';
let only: ReadonlySet<string> | null = null;

async function snap(page: Page, name: string) {
  if (only && !only.has(name)) return;
  const dir = resolve(out, sky);
  mkdirSync(dir, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of sizes) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(250);
    await page.screenshot({ path: resolve(dir, `${w}x${h}-${name}.jpg`), type: 'jpeg', quality: 82 });
  }
  if (keep) await page.setViewportSize(keep);
}

async function signIn(page: Page, hour: number) {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__reset`);
  await page.goto(`/?hour=${hour}`);
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

const type = async (page: Page, digits: string) => {
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
};

async function toAmount(page: Page) {
  await page.getByRole('button', { name: 'Transfer' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
}

/** Answer every read of a payment with a refusal, so the refusal screens can be shown for each reason code. */
async function refuseWith(page: Page, reasonCode: string, reasonMessage: string) {
  await page.route('**/v1/payments/stream', (r) => r.abort());
  await page.route(/\/v1\/payments\/pmt_\w+$/, (r) => {
    const id = r.request().url().split('/').pop() ?? '';
    return r.fulfill({ json: { paymentId: id, status: 'REJECTED', type: 'OWN_TRANSFER', reasonCode, reasonMessage } });
  });
}

async function refusal(page: Page, name: string, digits: string, code: string, message: string, heading: RegExp, check?: () => Promise<void>) {
  await toAmount(page);
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await refuseWith(page, code, message);
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await expect(page.getByRole('heading', { name: heading })).toBeVisible({ timeout: 15_000 });
  if (check) await check();
  await snap(page, name);
  await page.unroute(/\/v1\/payments\/pmt_\w+$/);
  await page.unroute('**/v1/payments/stream');
  await page.getByRole('button', { name: 'Back to home' }).or(page.getByRole('button', { name: 'Open Money Lock' })).first().click();
}

const keyBack = (page: Page) => page.locator('.key[aria-label="Back"]');
const stalled = (page: Page) => page.route(/\/v1\/payments\/pmt_\w+$/, (r) => r.fulfill({ json: { paymentId: r.request().url().split('/').pop(), status: 'PENDING', type: 'OWN_TRANSFER' } }));

async function payScreens(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('status')).toBeVisible();
  await snap(page, '01-pay-loading');
  await page.waitForTimeout(5000);
  await page.unroute('**/v1/payments/methods');
  await page.getByRole('button', { name: 'Home', exact: true }).click();
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /Between my accounts/ })).toBeVisible();
  await snap(page, '02-pay');
  await page.getByRole('button', { name: 'Home', exact: true }).click();
  await page.route('**/v1/payments/methods', (r) =>
    r.fulfill({ json: { data: [{ type: 'OWN_TRANSFER', available: true }, { type: 'SG_FAST_ACCOUNT', available: true }, { type: 'PAYNOW_PROXY', available: true }, { type: 'SGQR', available: false }] } }),
  );
  await page.reload();
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /Scan or paste a QR/ })).toBeDisabled();
  await snap(page, '03-pay-unavailable');
  await page.unroute('**/v1/payments/methods');
  await page.getByRole('button', { name: 'Home', exact: true }).click();
}

async function transferScreens(page: Page) {
  await page.getByRole('button', { name: 'Transfer' }).click();
  await snap(page, '04-accounts');
  await page.locator('.acct').first().click();
  await snap(page, '05-pick-list');
  await page.locator('.jlist .lrow').first().click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await snap(page, '06-amount-empty');
  await type(page, '200');
  await snap(page, '07-amount-typed');
  await keyBack(page).click();
  await keyBack(page).click();
  await keyBack(page).click();
  await type(page, '1234567.89');
  await snap(page, '08-amount-long');
  for (let i = 0; i < 10; i++) await keyBack(page).click();
  await type(page, '200');
  await page.getByRole('button', { name: 'Review' }).click();
  await snap(page, '10-review');
  await page.route('**/v1/payments', (r) => (r.request().method() === 'POST' ? r.fulfill({ status: 503, json: { title: 'Unavailable', status: 503, code: 'UNAVAILABLE' } }) : r.continue()));
  await page.getByRole('button', { name: 'Move S$200.00' }).click();
  await expect(page.getByRole('alert')).toBeVisible();
  await snap(page, '11-review-failed');
  await page.unroute('**/v1/payments');
  await page.route('**/v1/payments/stream', (r) => r.abort());
  await stalled(page);
  await page.getByRole('button', { name: 'Move S$200.00' }).click();
  await page.getByText('Moving S$200.00').waitFor();
  await snap(page, '12-sending');
  await page.waitForTimeout(10_500);
  await snap(page, '13-sending-slow');
  await page.unroute(/\/v1\/payments\/pmt_\w+$/);
  await page.getByText('Moved', { exact: true }).waitFor({ timeout: 15_000 });
  await page.getByText(/Savings now/).waitFor();
  await snap(page, '14-receipt');
  await page.getByRole('button', { name: 'Done' }).click();
  await page.unroute('**/v1/payments/stream');
  await page.getByRole('button', { name: 'Transfer' }).waitFor();
}

async function refusalScreens(page: Page) {
  // Daily limit with some left, then with none left (real stand-in: SGD 3,000 a day).
  await toAmount(page);
  await type(page, '6000');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await expect(page.getByRole('heading', { name: /is more than today allows/ })).toBeVisible({ timeout: 15_000 });
  await snap(page, '20-refusal-limit-some-left');
  await page.getByRole('button', { name: /^Send S\$/ }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await page.getByText('Moved', { exact: true }).waitFor({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Done' }).click();
  await toAmount(page);
  await type(page, '6000');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await expect(page.getByRole('heading', { name: /more than today allows/ })).toBeVisible({ timeout: 15_000 });
  // Nothing left today: every amount would be refused, so home is the only way on.
  await expect(page.locator('.result .opts').getByRole('button')).toHaveText(['Back to home']);
  await snap(page, '21-refusal-limit-none-left');
  await page.getByRole('button', { name: 'Back to home' }).click();

  await refusal(page, '22-refusal-per-payment', '2000', 'PER_PAYMENT_LIMIT_EXCEEDED', 'Send S$1,000 or less in one payment.', /one payment/);
  await refusal(page, '24-refusal-insufficient', '300', 'INSUFFICIENT_FUNDS', 'Your account does not have enough for this.', /Not enough money/);
  await refusal(page, '25-refusal-paused', '300', 'PAYMENT_BLOCKED', 'Payments are paused on your account.', /paused/);
  await refusal(page, '26-refusal-other', '300', 'SOMETHING_NEW', 'Something stopped this payment.', /could not move it/);
  // Locked money: a real lock, so the three rows are the customer's own figures. Everyday has S$2,000.00 left here.
  const lock = await page.request.post('/v1/payments/money-locks', { data: { accountId: '100-200001-1', amount: { currency: 'SGD', amountMinor: 100000 } }, headers: { 'Idempotency-Key': crypto.randomUUID() } });
  expect(lock.status(), await lock.text()).toBe(201);
  await refusal(page, '23-refusal-locked', '1500', 'FUNDS_LOCKED', 'This payment needs money you have locked. No money moved.', /locked/, async () => {
    const rows = page.locator('.jrows.plain');
    await expect(rows.locator('.jrow').filter({ hasText: 'Locked' })).toContainText('S$1,000.00');
    await expect(rows.locator('.jrow').filter({ hasText: 'Available' })).toContainText('S$1,000.00');
    await expect(rows.locator('.jrow').filter({ hasText: 'Everyday' })).toContainText('S$2,000.00');
  });
}

async function toReview(page: Page, digits: string) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill('0123456789');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, digits);
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^Send S\$/ }).click();
}

async function stepUpScreens(page: Page) {
  await toReview(page, '2000');
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  await snap(page, '30-stepup-code');
  await page.getByLabel('Code').fill('111111');
  await page.getByRole('button', { name: 'Confirm' }).click();
  await expect(page.getByRole('alert')).toBeVisible();
  await snap(page, '31-stepup-error');
  await page.getByRole('button', { name: 'Cancel' }).click();
}

/** Pay by account and PayNow: amount, review, sending and sent share the transfer's frame. */
async function payJourneys(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill('0123456789');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '120');
  await snap(page, '40-acct-amount');
  await page.getByRole('button', { name: 'Review' }).click();
  await snap(page, '41-acct-review');
  await page.route('**/v1/payments/stream', (r) => r.abort());
  await page.route(/\/v1\/payments\/pmt_\w+$/, (r) => r.fulfill({ json: { paymentId: r.request().url().split('/').pop(), status: 'PENDING', type: 'SG_FAST_ACCOUNT' } }));
  await page.getByRole('button', { name: /^Send S\$/ }).click();
  await page.getByText('Moving S$120.00').waitFor();
  await snap(page, '42-acct-sending');
  await page.unroute(/\/v1\/payments\/pmt_\w+$/);
  await page.getByLabel('Code').fill('246810');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await page.getByRole('button', { name: 'Done' }).waitFor({ timeout: 15_000 });
  await snap(page, '43-acct-sent');
  await page.unroute('**/v1/payments/stream');
  await page.getByRole('button', { name: 'Done' }).click();

  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /^PayNow/ }).click();
  await page.getByLabel('Mobile', { exact: true }).fill('87654321');
  await page.getByRole('button', { name: 'Check the name' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '45.5');
  await snap(page, '44-pn-amount');
  await page.getByRole('button', { name: 'Review' }).click();
  await snap(page, '45-pn-review');
  await page.getByRole('button', { name: /^Send S\$/ }).click();
  await page.getByLabel('Code').fill('246810');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await page.getByRole('button', { name: 'Done' }).waitFor({ timeout: 15_000 });
  await snap(page, '46-pn-sent');
  await page.getByRole('button', { name: 'Done' }).click();
}

/** Pay a bill: the sending screen and the paid screen are the same frame as the account payment's. */
async function billJourney(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /^Pay a bill/ }).click();
  await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
  await page.getByLabel('Account number').fill('4821 0093 17');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '85');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.route('**/v1/payments/stream', (r) => r.abort());
  await page.route(/\/v1\/payments\/pmt_\w+$/, (r) => r.fulfill({ json: { paymentId: r.request().url().split('/').pop(), status: 'PENDING', type: 'BILL_PAYMENT' } }));
  await page.getByRole('button', { name: 'Pay S$85.00' }).click();
  await page.getByText('Paying S$85.00').waitFor();
  await snap(page, '47-bill-sending');
  await page.unroute(/\/v1\/payments\/pmt_\w+$/);
  await page.getByRole('button', { name: 'Done' }).waitFor({ timeout: 15_000 });
  await snap(page, '48-bill-paid');
  await page.unroute('**/v1/payments/stream');
  await page.getByRole('button', { name: 'Done' }).click();
}

async function signingScreen(page: Page) {
  await page.getByRole('button', { name: 'Home', exact: true }).click().catch(() => undefined);
  await toReview(page, '3000');
  await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 15_000 });
  await snap(page, '32-stepup-approve');
}

for (const [hour, name, set, shots] of [
  [8, 'morning', ALL, null],
  [21, 'night', SOME, null],
  [13, 'day', ONE, new Set(['02-pay', '07-amount-typed', '14-receipt'])],
  [18, 'dusk', ONE, new Set(['02-pay', '07-amount-typed', '14-receipt'])],
] as const) {
  test(`harbour payment journey, ${name} sky`, async ({ page }) => {
    sizes = set;
    sky = name;
    only = shots;
    // The list of ways to pay is held back at first, so the loading state can be shown.
    await page.route('**/v1/payments/methods', async (r) => {
      await new Promise((res) => setTimeout(res, 4500));
      await r.continue();
    });
    await signIn(page, hour);
    await payScreens(page);
    await transferScreens(page);
    if (!shots) await refusalScreens(page);
  });

  if (!shots) test(`harbour step-up, ${name} sky`, async ({ page }) => {
    sizes = set;
    sky = name;
    only = null;
    await signIn(page, hour);
    await stepUpScreens(page);
    await signingScreen(page);
  });

  if (!shots) test(`harbour pay by account and PayNow, ${name} sky`, async ({ page }) => {
    sizes = set;
    sky = name;
    only = null;
    await signIn(page, hour);
    await payJourneys(page);
  });
}

for (const [hour, name] of [[8, 'morning'], [21, 'night']] as const) {
  test(`harbour pay a bill, ${name} sky`, async ({ page }) => {
    sizes = [[390, 844], [1440, 900]];
    sky = name;
    only = null;
    await signIn(page, hour);
    await billJourney(page);
  });
}
