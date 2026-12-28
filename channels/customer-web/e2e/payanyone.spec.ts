import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Pay by account, payees and "Confirm it's you" (#297, part 1). The demo step-up code of the stand-in edge is 246810.
// SHOTS=1 also writes each screen at 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../design/pwa-build/payments-297a');
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(200);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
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

async function openPayByAccount(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
}

async function chooseBank(page: Page, bank: string) {
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: bank }).click();
}

test('journey: sign in, home, Pay hub', async ({ page }) => {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__reset`);
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await snap(page, 'journey-01-sign-in');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await snap(page, 'journey-02-home');
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /^PayNow/ })).toBeEnabled();
  await expect(page.getByRole('button', { name: /^Pay a bill/ })).toBeEnabled();
  await expect(page.getByText('Coming soon')).toHaveCount(0);
  await expect(page.locator('.chip')).toHaveCount(0);
  await snap(page, 'pay-00-hub');
});

test('Pay hub lists the ways to pay the bank sends, and mutes one it has off', async ({ page }) => {
  const asked: string[] = [];
  await page.route('**/v1/payments/methods', async (route) => {
    asked.push(route.request().url());
    await route.fulfill({
      json: { data: [{ type: 'PAYNOW_PROXY', available: true }, { type: 'SG_FAST_ACCOUNT', available: true }, { type: 'SGQR', available: false }] },
      headers: { 'Cache-Control': 'no-store' },
    });
  });
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /^PayNow/ })).toBeEnabled();
  const qr = page.getByRole('button', { name: /Scan or paste a QR/ });
  await expect(qr).toBeDisabled();
  await expect(qr).toContainText('Not available at your bank');
  await expect(page.getByRole('button', { name: /Between my accounts/ })).toHaveCount(0);
  expect(asked.length).toBeGreaterThan(0);
  await snap(page, 'pay-00-hub-methods');
});

test('pay an account at another bank: the name is typed, the result is pushed', async ({ page }) => {
  await signIn(page);
  await openPayByAccount(page);
  await chooseBank(page, 'OCBC Bank');
  await expect(page.getByPlaceholder('10 to 12 digits')).toBeVisible();
  await snap(page, 'acct-01-bank-and-account');
  await page.getByLabel('Account number').fill('12345');
  await page.getByLabel('Account number').blur();
  await expect(page.getByText('Check the account number. This bank uses 10 to 12 digits.')).toBeVisible();
  await page.getByLabel('Account number').fill('1234567890');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByText('We cannot check this name. Confirm it with them.')).toBeVisible();
  await snap(page, 'acct-02-name-other-bank');
  await expect(page.getByPlaceholder('As it appears on their account')).toBeVisible();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '1250.5');
  await expect(page.getByRole('status', { name: 'Amount 1250.5' })).toContainText('1,250.50');
  await snap(page, 'acct-03-amount');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('S$1,250.50').first()).toBeVisible();
  await expect(page.getByText('••• 7890')).toBeVisible();
  await expect(page.getByText('1234567890')).toHaveCount(0);
  await snap(page, 'acct-04-review');
  await page.getByRole('button', { name: /Pay from: Everyday/ }).click();
  await snap(page, 'acct-04b-source-picker');
  await page.getByRole('button', { name: /Savings/ }).click();
  await expect(page.getByRole('button', { name: /Pay from: Savings/ })).toBeVisible();
  // S$1,250.50 is large: the stand-in asks for confirmation, as a server rule would.
  await page.getByRole('button', { name: 'Send S$1,250.50' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Lim Mei Ling').first()).toBeVisible();
  await expect(page.getByText(/^Sent at /)).toBeVisible();
  await snap(page, 'acct-05-sent');
  await page.getByRole('button', { name: 'Save Lim Mei Ling as a payee' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Saved to payees')).toBeVisible();
  await snap(page, 'acct-05b-payee-saved');
});

test('an account that is not saved asks for the code each time, also for a small amount', async ({ page }) => {
  await signIn(page);
  for (const amount of ['1', '2']) {
    await openPayByAccount(page);
    await chooseBank(page, 'DBS Bank Ltd');
    // The saved payee Landlord has this number; typed in, it is a new payee all the same.
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, amount);
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toBeVisible();
    await page.getByRole('button', { name: `Send S$${amount}.00` }).click();
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
    // A small payment shows what the code is for: amount, payee and account, and why it is asked.
    const rows = page.locator('dl.jrows');
    await expect(rows).toContainText(`S$${amount}.00`);
    await expect(rows).toContainText('Lim Mei Ling');
    await expect(rows).toContainText('6789');
    await expect(page.getByText('New payee.', { exact: true })).toBeVisible();
    await page.getByLabel('Code').fill(code);
    await page.getByRole('button', { name: 'Confirm', exact: true }).click();
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Done' }).click();
  }
});

test('the payment cannot be read: no code is asked for until it can, then amount and payee show with the code field', async ({ page }) => {
  await signIn(page);
  let unreadable = true;
  let steps = 0;
  await page.route(/\/v1\/payments\/pmt_[^/]+$/, (route) => (unreadable && route.request().method() === 'GET' ? route.fulfill({ status: 503, contentType: 'application/problem+json', body: JSON.stringify({ status: 503, code: 'SERVICE_UNAVAILABLE', title: 'Busy' }) }) : route.fallback()));
  page.on('request', (r) => {
    if (r.method() === 'POST' && /\/v1\/payments\/step-ups$/.test(r.url())) steps += 1;
  });
  // A saved payee that was never paid: the code is asked for on the payment itself, which has to be read first.
  await page.route('**/v1/payments/payees', async (route) => {
    const res = await route.fetch();
    const body = await res.json();
    await route.fulfill({ response: res, json: { ...body, data: body.data.map((p: object) => ({ ...p, newPayee: true })) } });
  });
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
  await page.getByRole('button', { name: /Landlord/ }).click();
  await page.locator('.dock').getByRole('button', { name: 'Pay', exact: true }).click();
  await type(page, '3');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$3.00' }).click();
  await expect(page.getByRole('alert')).toContainText('We could not read this payment', { timeout: 15_000 });
  await expect(page.getByLabel('Code')).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Confirm', exact: true })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Cancel' })).toBeVisible();
  expect(steps).toBe(0);
  await snap(page, 'acct-detail-unreadable');
  unreadable = false;
  await page.getByRole('button', { name: 'Try again' }).click();
  const rows = page.locator('dl.jrows');
  await expect(rows).toContainText('S$3.00');
  await expect(rows).toContainText('Landlord');
  await expect(page.getByLabel('Code')).toBeVisible();
  await expect(page.getByText('New payee.', { exact: true })).toBeVisible();
  expect(steps).toBe(1);
});

test('a saved payee that was already paid needs no code, until the amount is large', async ({ page }) => {
  await signIn(page);
  const pay = async (amount: string, button: string) => {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByRole('button', { name: /Landlord/ }).click();
    await page.locator('.dock').getByRole('button', { name: 'Pay', exact: true }).click();
    await type(page, amount);
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toHaveCount(0);
    await page.getByRole('button', { name: button }).click();
  };
  await pay('120', 'Send S$120.00');
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Done' }).click();
  await pay('1000', 'Send S$1,000.00');
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
});

async function payDbs(page: Page, account: string, amount: string) {
  await signIn(page);
  await openPayByAccount(page);
  await chooseBank(page, 'DBS Bank Ltd');
  await page.getByLabel('Account number').fill(account);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, amount);
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^Send S\$/ }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
}

test('the other bank says the name does not match', async ({ page }) => {
  await payDbs(page, '8888888888', '40');
  await expect(page.getByRole('heading', { name: 'The name does not match' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
  // Our sentence, not the bank's.
  await expect(page.getByRole('alert')).toContainText('Check with the person you are paying.');
  await expect(page.getByText('Name does not match.')).toHaveCount(0);
  await expect(page.getByText('You entered Lim Mei Ling.')).toBeVisible();
  await snap(page, 'acct-09-name-mismatch');
  await page.getByRole('button', { name: 'Start again' }).click();
  await expect(page.getByLabel('Account number')).toBeVisible();
});

test('the receiving bank declines the payment', async ({ page }) => {
  await payDbs(page, '9999999999', '40');
  await expect(page.getByRole('heading', { name: 'The receiving bank did not accept it' })).toBeVisible({ timeout: 15_000 });
  await snap(page, 'acct-10-payment-declined');
});

test('pay a Harbour Bank account: the name comes from the bank', async ({ page }) => {
  await signIn(page);
  await openPayByAccount(page);
  await chooseBank(page, 'Horus Digital Bank');
  await page.getByLabel('Account number').fill('1003000015');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByTestId('holder-name')).toHaveText('Rohan N***');
  await expect(page.getByText('Name from Horus Digital Bank')).toBeVisible();
  await snap(page, 'acct-06-name-own-bank');
  await page.getByRole('button', { name: 'This is the right person' }).click();
  await type(page, '75');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$75.00' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Rohan N***').first()).toBeVisible();
});

test('name check states: not found, timed out, unavailable, too many', async ({ page }) => {
  await signIn(page);
  await openPayByAccount(page);
  await chooseBank(page, 'Horus Digital Bank');
  const check = async (n: string) => {
    await page.getByLabel('Account number').fill(n);
    await page.getByRole('button', { name: 'Continue' }).click();
  };
  await check('1003999999');
  await expect(page.getByRole('heading', { name: 'We could not find that account' })).toBeVisible();
  await snap(page, 'acct-07-name-not-found');
  await page.getByRole('button', { name: 'Change the number' }).click();
  await check('1003000024');
  await expect(page.getByRole('heading', { name: 'We could not check the name' })).toBeVisible();
  await expect(page.getByText('Try again in a moment.')).toBeVisible();
  await snap(page, 'acct-08-name-check-timeout');
  await page.getByRole('button', { name: 'Back' }).click();
  await check('1003000033');
  await expect(page.getByRole('heading', { name: 'We could not check the name' })).toBeVisible();
  await page.getByRole('button', { name: 'Back' }).click();
  await check('1003000042');
  await expect(page.getByRole('heading', { name: 'Too many tries' })).toBeVisible();
  await expect(page.getByText('Wait 30 seconds, then try again.')).toBeVisible();
});

test('Confirm it’s you: wrong code, too many tries, then the right code', async ({ page }) => {
  await signIn(page);
  await openPayByAccount(page);
  await chooseBank(page, 'DBS Bank Ltd');
  await page.getByLabel('Account number').fill('0123456789');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '2000');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$2,000.00' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Confirm it’s you to continue.')).toBeVisible();
  await snap(page, 'stepup-01-confirm');
  await expect(page.getByText('Enter the code we sent to your phone.')).toBeVisible();
  await page.getByLabel('Code').fill('111111');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('That did not match')).toBeVisible();
  await snap(page, 'stepup-02-wrong-code');
  await page.getByLabel('Code').fill('429429');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Too many tries')).toBeVisible();
  await expect(page.getByLabel('Code')).toHaveValue('');
  await expect(page.getByText(/Wait \d\sseconds, then try again\./)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Confirm', exact: true })).toBeDisabled();
  await snap(page, 'stepup-03-rate-limited');
  await page.getByLabel('Code').fill(code);
  await expect(page.getByRole('button', { name: 'Confirm', exact: true })).toBeEnabled({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
});

// SHOTS642=<folder> writes the code sheet when the code was accepted and the answer to the payment was lost.
test('pictures of an accepted code whose payment had no answer', async ({ page }) => {
  const folder = process.env['SHOTS642'];
  test.skip(!folder, 'pictures are taken on request');
  await signIn(page);
  await openPayByAccount(page);
  await chooseBank(page, 'DBS Bank Ltd');
  await page.getByLabel('Account number').fill('0123456789');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Lim Mei Ling');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '2000');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.route(/\/v1\/payments\/[^/]+\/step-up$/, (route) => route.abort('connectionreset'));
  await page.getByRole('button', { name: 'Send S$2,000.00' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Try again' })).toBeEnabled();
  await expect(page.getByRole('button', { name: 'Close' })).toBeVisible();
  for (const [w, h] of [[1440, 900], [390, 844]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(250);
    await page.screenshot({ path: `${folder}/${w}x${h}-code-sheet-no-answer.jpg`, type: 'jpeg', quality: 82, scale: 'css' });
  }
});

test('payees: add with step-up, rename, pay a new payee, delete', async ({ page }) => {
  await signIn(page);
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
  await expect(page.getByText('Landlord')).toBeVisible();
  await expect(page.getByText('New payee', { exact: true })).toBeVisible();
  // The region a screen reader listens to is on the page, empty, before anything is said.
  await expect(page.locator('.sr-only[role="status"]')).toHaveText('');
  await snap(page, 'payees-01-list');

  await page.getByRole('button', { name: 'Add a payee' }).click();
  await page.getByLabel('Name', { exact: true }).fill('Rohan at DBS');
  await chooseBank(page, 'DBS Bank Ltd');
  await page.getByLabel('Account number').fill('5550001112');
  await snap(page, 'payees-02-add');
  await page.getByRole('button', { name: 'Save payee' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await expect(page.getByText('Confirm it’s you to continue.')).toBeVisible();
  await snap(page, 'payees-03-add-confirm');
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Rohan at DBS')).toBeVisible();
  await expect(page.getByRole('status').filter({ hasText: 'Payee saved' })).toHaveCount(1);
  await expect(page.locator('.sline').filter({ hasText: 'Payee saved' })).toBeVisible();

  await page.getByRole('button', { name: /Rohan at DBS/ }).click();
  await snap(page, 'payees-04-detail');
  await page.getByRole('button', { name: 'Rename' }).click();
  await page.getByLabel('Name', { exact: true }).fill('Rohan Nair');
  await snap(page, 'payees-05-rename');
  await page.getByRole('button', { name: 'Save name' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Rohan Nair' })).toBeVisible();
  await expect(page.getByRole('status').filter({ hasText: 'Name saved' })).toHaveCount(1);
  await expect(page.locator('.sline').filter({ hasText: 'Name saved' })).toBeVisible();

  await page.getByRole('button', { name: 'Back' }).click();
  await page.getByRole('button', { name: /Siti Rahman/ }).click();
  await page.locator('.dock').getByRole('button', { name: 'Pay', exact: true }).click();
  await type(page, '30');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toBeVisible();
  await page.getByRole('button', { name: 'Send S$30.00' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Done' }).click();

  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
  await page.getByRole('button', { name: /Rohan Nair/ }).click();
  await page.getByRole('button', { name: 'Delete payee' }).click();
  await snap(page, 'payees-06-delete');
  await page.getByRole('button', { name: 'Delete', exact: true }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Landlord')).toBeVisible();
  await expect(page.getByRole('status').filter({ hasText: 'Payee deleted' })).toHaveCount(1);
  await expect(page.locator('.sline').filter({ hasText: 'Payee deleted' })).toBeVisible();
  await expect(page.getByText('Rohan Nair')).toHaveCount(0);
});
