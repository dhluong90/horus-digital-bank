import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Pay by PayNow ID, pay by QR and PayNow registration (#297, part 2). The demo step-up code of the stand-in edge is 246810.
// SHOTS=1 also writes each screen at 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../design/pwa-build/payments-297b');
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
const confirm = async (page: Page) => {
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
};

async function openHubRow(page: Page, name: RegExp) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name }).click();
}

async function checkMobile(page: Page, digits: string) {
  await page.getByLabel('Mobile', { exact: true }).fill(digits);
  await page.getByRole('button', { name: 'Check the name' }).click();
}

test('pay a PayNow mobile number, with step-up, then save the payee', async ({ page }) => {
  await signIn(page);
  await openHubRow(page, /^PayNow/);
  await expect(page.getByPlaceholder('8 digits')).toBeVisible();
  await snap(page, 'pn-01-enter-proxy');
  // A short mobile number is said so when the field is left, and the words go at 8 digits.
  await page.getByPlaceholder('8 digits').fill('876543');
  await page.getByPlaceholder('8 digits').blur();
  await expect(page.getByText('A Singapore mobile number has 8 digits.')).toBeVisible();
  await expect(page.getByPlaceholder('8 digits')).toHaveAttribute('aria-invalid', 'true');
  await page.getByPlaceholder('8 digits').fill('87654321');
  await expect(page.getByText('A Singapore mobile number has 8 digits.')).toHaveCount(0);
  await checkMobile(page, '87654321');
  await expect(page.getByTestId('lookup-name')).toHaveText('LIM S** H**');
  await snap(page, 'pn-02-name');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '1250.5');
  await expect(page.getByRole('status', { name: 'Amount 1250.5' })).toContainText('1,250.50');
  await snap(page, 'pn-03-amount');
  // This kind of payment cannot wait for a later day.
  await expect(page.getByText('Sent straight away')).toHaveCount(0);
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('+65 ****4321')).toBeVisible();
  await snap(page, 'pn-04-review');
  await page.getByRole('button', { name: 'Send S$1,250.50' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  await confirm(page);
  await expect(page.getByRole('button', { name: 'Done' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('LIM S** H**').first()).toBeVisible();
  await snap(page, 'pn-05-sent');
  await page.getByRole('button', { name: 'Save LIM S** H** as a payee' }).click();
  await confirm(page);
  await expect(page.getByText('Saved to payees')).toBeVisible();
});

test('pay a PayNow NRIC that is not saved: the code is asked for a small amount too; a UEN gives its name', async ({ page }) => {
  await signIn(page);
  await openHubRow(page, /^PayNow/);
  await page.getByRole('button', { name: 'NRIC/FIN' }).click();
  await page.getByLabel('NRIC/FIN', { exact: true }).fill('s1234567d');
  await page.getByRole('button', { name: 'Check the name' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('BEN L*M');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '20');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toBeVisible();
  await page.getByRole('button', { name: 'Send S$20.00' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  // A small payment shows what the code is for: amount and payee, and why it is asked.
  await expect(page.locator('dl.jrows')).toContainText('S$20.00');
  await expect(page.locator('dl.jrows')).toContainText('BEN L*M');
  await expect(page.getByText('First payment to this person.')).toBeVisible();
  await confirm(page);
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Done' }).click();
  await openHubRow(page, /^PayNow/);
  await page.getByRole('button', { name: 'UEN' }).click();
  await page.getByLabel('UEN', { exact: true }).fill('201912345K');
  await page.getByRole('button', { name: 'Check the name' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('MERLION CAFE PTE LTD');
});

test('PayNow name check states: not registered, timed out, too many, name no longer matches', async ({ page }) => {
  await signIn(page);
  await openHubRow(page, /^PayNow/);
  await checkMobile(page, '90000000');
  await expect(page.getByRole('heading', { name: 'That number is not on PayNow' })).toBeVisible();
  await expect(page.getByText('No one has linked it for PayNow. Check it with them, or pay their account number.')).toBeVisible();
  await snap(page, 'pn-06-not-registered');
  await page.getByRole('button', { name: 'Change the number' }).click();
  await checkMobile(page, '90000001');
  await expect(page.getByRole('heading', { name: 'We could not check the name' })).toBeVisible();
  await snap(page, 'pn-07-name-check-timeout');
  await page.getByRole('button', { name: 'Back to home' }).click();
  await openHubRow(page, /^PayNow/);
  await checkMobile(page, '90000002');
  await expect(page.getByRole('heading', { name: 'Too many tries' })).toBeVisible();
  await expect(page.getByText('Wait 30 seconds, then try again.')).toBeVisible();
  await page.getByRole('button', { name: 'Back to home' }).click();
  await openHubRow(page, /^PayNow/);
  await checkMobile(page, '91111111');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '15');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$15.00' }).click();
  await confirm(page);
  await expect(page.getByRole('heading', { name: 'The name no longer matches' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('TAN')).toHaveCount(0);
  await snap(page, 'pn-08-name-no-longer-matches');
  await page.getByRole('button', { name: 'Check the name again' }).click();
  await expect(page.getByPlaceholder('8 digits')).toBeVisible();
});

test('pay a saved PayNow payee: the name check runs at once', async ({ page }) => {
  await signIn(page);
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
  await page.getByRole('button', { name: /Ben Lim/ }).click();
  await page.locator('.dock').getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('LIM S** H**');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '5');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toHaveCount(0);
  const sent = page.waitForRequest((q) => q.method() === 'POST' && new URL(q.url()).pathname === '/v1/payments');
  await page.getByRole('button', { name: 'Send S$5.00' }).click();
  expect((await sent).postDataJSON()).toMatchObject({ type: 'PAYNOW_PROXY', payeeId: 'pye_03' });
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: /as a payee/ })).toHaveCount(0);
});

test('pay by QR: a shop code fixes the amount', async ({ page }) => {
  await signIn(page);
  await openHubRow(page, /Scan or paste a QR/);
  await expect(page.getByPlaceholder('Paste the text of the code')).toBeVisible();
  await snap(page, 'qr-01-scan-paste');
  await page.getByLabel('QR code text').fill('QR-SHOP');
  await page.getByRole('button', { name: 'Read the code' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('Kopi Corner');
  await expect(page.getByText('The code sets this amount.')).toBeVisible();
  await snap(page, 'qr-02-shop');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByText('S$4.50').first()).toBeVisible();
  await expect(page.getByText('INV-1001')).toBeVisible();
  await snap(page, 'qr-03-review');
  await page.getByRole('button', { name: 'Send S$4.50' }).click();
  await confirm(page);
  await expect(page.getByRole('button', { name: 'Done' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByRole('button', { name: /Save .* as a payee/ })).toHaveCount(0);
  await snap(page, 'qr-04-sent');
});

test('pay by QR: an open code takes any amount, and asks for the code each time', async ({ page }) => {
  await signIn(page);
  for (const amount of ['12', '13']) {
    await openHubRow(page, /Scan or paste a QR/);
    await page.getByLabel('QR code text').fill('QR-OPEN');
    await page.getByRole('button', { name: 'Read the code' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, amount);
    // This kind of payment cannot wait for a later day.
    await expect(page.getByText('Sent straight away')).toHaveCount(0);
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toBeVisible();
    await page.getByRole('button', { name: `Send S$${amount}.00` }).click();
    await confirm(page);
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: 'Done' }).click();
  }
});

test('QR states: cannot be read, not supported, expired', async ({ page }) => {
  await signIn(page);
  await openHubRow(page, /Scan or paste a QR/);
  const read = async (text: string) => {
    await page.getByLabel('QR code text').fill(text);
    await page.getByRole('button', { name: 'Read the code' }).click();
  };
  await read('hello');
  await expect(page.getByRole('heading', { name: 'We cannot read this QR' })).toBeVisible();
  await snap(page, 'qr-05-cannot-read');
  await page.getByRole('button', { name: 'Scan again' }).click();
  await read('QR-TYPE');
  await expect(page.getByRole('heading', { name: 'This QR cannot be paid here' })).toBeVisible();
  await snap(page, 'qr-06-not-supported');
  await page.getByRole('button', { name: 'Scan again' }).click();
  await read('QR-OLD');
  await expect(page.getByRole('heading', { name: 'This QR has expired' })).toBeVisible();
});

test('receive with PayNow: link a mobile, then remove it', async ({ page }) => {
  await signIn(page);
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Profile' }).click();
  await page.getByRole('button', { name: /Receive with PayNow/ }).click();
  await expect(page.getByText('Nothing linked yet.')).toBeVisible();
  await snap(page, 'rg-01-start');
  await page.getByLabel('Your mobile number or NRIC').fill('8111');
  await page.getByLabel('Your mobile number or NRIC').blur();
  await expect(page.getByText('A Singapore mobile number has 8 digits.')).toBeVisible();
  await page.getByLabel('Your mobile number or NRIC').fill('81110001');
  await page.getByRole('button', { name: 'Link it' }).click();
  await expect(page.getByText('Confirm it’s you to continue.')).toBeVisible();
  await snap(page, 'rg-02-stepup');
  await confirm(page);
  await expect(page.getByRole('heading', { name: 'PayNow is linked' })).toBeVisible();
  await expect(page.getByText('People checking this will see S***** K****.')).toBeVisible();
  await snap(page, 'rg-03-linked');
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByText('Mobile ****0001')).toBeVisible();
  await snap(page, 'rg-04-manage');
  await page.getByRole('button', { name: 'Remove link' }).click();
  await expect(page.getByRole('heading', { name: 'Remove this link?' })).toBeVisible();
  await snap(page, 'rg-05-remove');
  await page.locator('.dock').getByRole('button', { name: 'Remove link' }).click();
  await expect(page.getByText('Nothing linked yet.')).toBeVisible();
});

test('receive with PayNow: a number linked at another bank', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Receive with PayNow/ }).click();
  await page.getByLabel('Your mobile number or NRIC').fill('90000009');
  await page.getByRole('button', { name: 'Link it' }).click();
  await confirm(page);
  await expect(page.getByRole('heading', { name: 'Linked at another bank' })).toBeVisible();
  await expect(page.getByText('Ask that bank to remove it, then try again.', { exact: false })).toBeVisible();
  await snap(page, 'rg-06-linked-elsewhere');
});
