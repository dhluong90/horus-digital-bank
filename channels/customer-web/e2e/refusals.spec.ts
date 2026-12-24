import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// One refusal screen on every payment route (#57): the same Harbour frame and the same mapping from the BFF reasonCode.
// The sentence is our wording for every mapped reason, never the bank's; only the limit for one payment keeps the bank's sentence.
// Paused offers home only; locked money shows the locked rows; a limit names itself; every refusal says nothing was sent.
// The refusal is produced by answering the payment read; the locked rows come from a real lock on the stand-in edge.
// SHOTS57=1 also writes each refusal at 390x844, 1440x900 and 1440x1200 (morning) into design/57-shots/morning.
test.use({ deviceScaleFactor: 1 });
test.setTimeout(120_000);

const out = resolve(process.env['SHOTS_DIR'] ?? 'design/57-shots', 'morning');

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS57']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[390, 844], [1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(250);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.jpg`), type: 'jpeg', quality: 82 });
  }
  if (keep) await page.setViewportSize(keep);
}

async function signIn(page: Page) {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__reset`);
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

const type = async (page: Page, digits: string) => {
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
};
const openPay = async (page: Page, row: RegExp) => {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: row }).click();
};

type Route = 'transfer' | 'account' | 'paynow' | 'qr' | 'bill';

/** Each route up to the button that sends the payment, which is returned. */
const toSend: Record<Route, (page: Page) => Promise<string | RegExp>> = {
  transfer: async (page) => {
    await page.getByRole('button', { name: 'Transfer' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '300');
    await page.getByRole('button', { name: 'Review' }).click();
    return /^Move S\$/;
  },
  account: async (page) => {
    await openPay(page, /To an account number/);
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '300');
    await page.getByRole('button', { name: 'Review' }).click();
    return /^Send S\$/;
  },
  paynow: async (page) => {
    await openPay(page, /^PayNow/);
    await page.getByLabel('Mobile', { exact: true }).fill('87654321');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '300');
    await page.getByRole('button', { name: 'Review' }).click();
    return /^Send S\$/;
  },
  qr: async (page) => {
    await openPay(page, /Scan or paste a QR/);
    await page.getByLabel('QR code text').fill('QR-OPEN');
    await page.getByRole('button', { name: 'Read the code' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '300');
    await page.getByRole('button', { name: 'Review' }).click();
    return /^Send S\$/;
  },
  bill: async (page) => {
    await openPay(page, /^Pay a bill/);
    await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
    await page.getByLabel('Account number').fill('4821 0093 17');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '300');
    await page.getByRole('button', { name: 'Review' }).click();
    return /^Pay S\$/;
  },
};

/** Send on the route, with every read of the payment answered as refused for this reason. */
async function refuse(page: Page, route: Route, reasonCode: string, reasonMessage: string, limit?: object) {
  const send = await toSend[route](page);
  await page.route('**/v1/payments/stream', (r) => r.abort());
  await page.route(/\/v1\/payments\/pmt_\w+$/, (r) => r.fulfill({ json: { paymentId: r.request().url().split('/').pop(), status: 'REJECTED', type: 'OWN_TRANSFER', reasonCode, reasonMessage, ...(limit ? { limit } : {}) } }));
  await page.getByRole('button', { name: send }).click();
}

async function release(page: Page) {
  await page.unroute(/\/v1\/payments\/pmt_\w+$/);
  await page.unroute('**/v1/payments/stream');
}

const opts = (page: Page) => page.locator('.result .opts').getByRole('button');
const nothingSent = (page: Page) => expect(page.getByRole('alert').getByText('Nothing was sent', { exact: true })).toBeVisible();
// The payments BFF's own sentences for these codes: the screen must not show them.
const BANK_BLOCKED = 'This payment cannot be made right now. Nothing was sent. Contact us if you need help.';
const BANK_LOCKED = 'This payment needs money you have locked. No money moved. Lower the amount or unlock the money first.';
const ROUTES: Route[] = ['transfer', 'account', 'paynow', 'qr', 'bill'];
const ORDER: Record<Route, number> = { transfer: 60, account: 63, paynow: 66, qr: 69, bill: 72 };

for (const route of ROUTES) {
  test(`${route}: paused, locked and per-payment refusals share the Harbour screen`, async ({ page }) => {
    await signIn(page);
    const n = ORDER[route];

    await refuse(page, route, 'PAYMENT_BLOCKED', BANK_BLOCKED);
    await expect(page.getByRole('heading', { level: 1, name: 'This payment is paused' })).toBeVisible({ timeout: 15_000 });
    await nothingSent(page);
    await expect(page.getByRole('alert')).toContainText('Payments are paused on your account.');
    await expect(page.getByText(BANK_BLOCKED)).toHaveCount(0);
    await expect(opts(page)).toHaveText(['Back to home']);
    await expect(page.getByRole('button', { name: /Try again|Start again|Change amount/ })).toHaveCount(0);
    await snap(page, `${n}-refusal-${route}-paused`);
    await release(page);
    await opts(page).click();
    await page.getByRole('navigation', { name: 'Main' }).waitFor();

    await refuse(page, route, 'PER_PAYMENT_LIMIT_EXCEEDED', 'Send S$200 or less in one payment.');
    await expect(page.getByRole('heading', { level: 1, name: 'S$300 is above your limit for one payment' })).toBeVisible({ timeout: 15_000 });
    await nothingSent(page);
    await expect(page.getByRole('alert')).toContainText('Send S$200 or less in one payment.');
    await expect(opts(page)).toHaveText(['Change amount', 'Back to home']);
    await snap(page, `${n + 2}-refusal-${route}-per-payment`);
    await release(page);
    await page.getByRole('button', { name: 'Back to home' }).click();
    await page.getByRole('navigation', { name: 'Main' }).waitFor();

    // A real lock of S$1,000.00 on Everyday, so the rows are the customer's own figures.
    const lock = await page.request.post('/v1/payments/money-locks', { data: { accountId: '100-200001-1', amount: { currency: 'SGD', amountMinor: 100000 } }, headers: { 'Idempotency-Key': crypto.randomUUID() } });
    expect(lock.status(), await lock.text()).toBe(201);
    await refuse(page, route, 'FUNDS_LOCKED', BANK_LOCKED);
    await expect(page.getByRole('heading', { level: 1, name: 'Some of your money is locked' })).toBeVisible({ timeout: 15_000 });
    await nothingSent(page);
    await expect(page.getByRole('alert')).toContainText('Locked money cannot be sent.');
    await expect(page.getByText(BANK_LOCKED)).toHaveCount(0);
    const rows = page.locator('.jrows.plain');
    await expect(rows.locator('.jrow').filter({ hasText: 'Locked' })).toContainText('S$1,000.00');
    await expect(rows.locator('.jrow').filter({ hasText: 'Available' })).toContainText('S$');
    await expect(rows.locator('.jrow').filter({ hasText: 'Everyday' })).toContainText('S$');
    await expect(opts(page)).toHaveText(['Change amount', 'Open Money Lock']);
    await snap(page, `${n + 1}-refusal-${route}-locked`);
    await release(page);
    await page.getByRole('button', { name: 'Open Money Lock' }).click();
    await expect(page.getByRole('heading', { name: 'Money Lock is on' })).toBeVisible();
  });
}

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
/** The next midnight in Singapore, as the BFF sends it. */
const resetsAt = () => new Date((Math.floor((Date.now() + 8 * 3_600_000) / 86_400_000) + 1) * 86_400_000 - 8 * 3_600_000).toISOString();

// #628: the figures are the limits that refused, never the payment type's own.
test('a bank cap names what can really be sent', async ({ page }) => {
  await signIn(page);
  const sheet = page.locator('.lsheet');
  const again = async () => {
    await release(page);
    await page.getByRole('button', { name: 'Back to home' }).click();
    await page.getByRole('navigation', { name: 'Main' }).waitFor();
  };

  await refuse(page, 'account', 'PER_PAYMENT_LIMIT_EXCEEDED', 'x', { daily: sgd(500000), usedToday: sgd(0), remaining: sgd(500000), resetsAt: resetsAt(), perPayment: sgd(20000), sendable: sgd(20000) });
  await expect(page.getByRole('heading', { level: 1, name: 'S$300 is above your limit for one payment' })).toBeVisible({ timeout: 15_000 });
  await expect(sheet).toContainText('You can send up to S$200 in one payment.');
  await expect(sheet).not.toContainText(/today|midnight/i);
  await expect(opts(page)).toHaveText(['Send S$200 now', 'Change amount', 'Back to home']);
  await snap(page, '80-refusal-cap-one-payment');
  await again();

  await refuse(page, 'account', 'PER_PAYMENT_LIMIT_EXCEEDED', 'x', { daily: sgd(500000), usedToday: sgd(0), remaining: sgd(500000), resetsAt: resetsAt(), perPayment: sgd(0), sendable: sgd(0) });
  await expect(page.getByRole('heading', { level: 1, name: 'You cannot make this kind of payment now' })).toBeFocused({ timeout: 15_000 });
  await expect(sheet).toContainText('Your limit for one payment is S$0. Contact us for help.');
  await expect(sheet).not.toContainText(/above|today|midnight/i);
  await expect(opts(page)).toHaveText(['Back to home']);
  await snap(page, '81-refusal-cap-one-payment-zero');
  await again();

  await refuse(page, 'account', 'LIMIT_EXCEEDED', 'x', { daily: sgd(20000), usedToday: sgd(19000), remaining: sgd(1000), resetsAt: resetsAt(), perPayment: sgd(20000), sendable: sgd(1000) });
  await expect(sheet).toContainText('You can still send S$10 to', { timeout: 15_000 });
  await expect(opts(page)).toHaveText(['Send S$10 now', 'Change amount', 'Back to home']);
  await snap(page, '82-refusal-cap-daily');
  await again();

  await refuse(page, 'account', 'LIMIT_EXCEEDED', 'x', { daily: sgd(20000), usedToday: sgd(20000), remaining: sgd(0), resetsAt: resetsAt(), perPayment: sgd(20000), sendable: sgd(0) });
  await expect(sheet).toContainText('You have used all of today’s limit.', { timeout: 15_000 });
  await expect(opts(page)).toHaveText(['Back to home']);
  await snap(page, '83-refusal-cap-daily-zero');
  await again();

  // The payment type's own limit: no lower cap, S$50 of the day left.
  await refuse(page, 'account', 'LIMIT_EXCEEDED', 'x', { daily: sgd(200000), usedToday: sgd(195000), remaining: sgd(5000), resetsAt: resetsAt(), sendable: sgd(5000) });
  await expect(sheet).toContainText('You can still send S$50 to', { timeout: 15_000 });
  await expect(opts(page)).toHaveText(['Send S$50 now', 'Change amount', 'Back to home']);
  await snap(page, '84-refusal-type-daily');
  await again();

  // The customer's own limit: the same figures, and the one limit they can change.
  await refuse(page, 'account', 'LIMIT_EXCEEDED', 'x', { daily: sgd(3000), usedToday: sgd(1000), remaining: sgd(2000), resetsAt: resetsAt(), sendable: sgd(2000), ownLimit: true });
  await expect(sheet).toContainText('You can still send S$20 to', { timeout: 15_000 });
  await expect(opts(page)).toHaveText(['Send S$20 now', 'Change amount', 'Change my limit', 'Back to home']);
  await snap(page, '85-refusal-own-limit');
  await release(page);
  await page.getByRole('button', { name: 'Change my limit' }).click();
  await expect(page.getByRole('heading', { name: 'Limits', exact: true })).toBeVisible();
});
