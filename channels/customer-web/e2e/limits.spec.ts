import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Own limits, signing and the cooling-off refusal (#308, M2 screens 04 to 10, 12b, 17). The demo step-up code of the stand-in edge is 246810.
// SHOTS=1 also writes each screen at 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m2-screens');
test.use({ deviceScaleFactor: 1 });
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
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForTimeout(200);
  await page.screenshot({ path: resolve(out, `390x844-${name}.png`) });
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
const openLimits = async (page: Page) => {
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: /^Limits/ }).click();
};
const limitsOf = async (page: Page) => ((await (await page.request.get('/v1/payments/limits')).json()) as { limits: Array<{ limitType: string; limit: { amountMinor: number }; pendingLimit?: { amountMinor: number } }> }).limits;

test('lower a limit at once; a number above the bank maximum is refused with the bank wording', async ({ page }) => {
  await signIn(page);
  await openLimits(page);
  await expect(page.getByRole('heading', { name: 'Daily limits' })).toBeVisible();
  await expect(page.getByRole('button', { name: /PayNow/ })).toContainText('S$2,000.00');
  await expect(page.getByRole('button', { name: /PayNow/ })).toContainText('S$250.00 used today');
  await expect(page.locator('.chip')).toHaveCount(0);
  await snap(page, '04-lim-list');

  await page.getByRole('button', { name: /PayNow/ }).click();
  await expect(page.getByRole('button', { name: 'Save limit' })).toBeDisabled();
  await type(page, '150');
  await expect(page.getByText('A lower limit starts straight away.')).toBeVisible();
  await snap(page, '05-lim-edit');

  // Above the bank maximum: the server refuses, its sentence shows in red, and Save stays off until the number changes.
  for (let i = 0; i < 3; i++) await page.locator('.keypad').getByRole('button', { name: 'Back' }).click();
  await type(page, '9999');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByRole('alert').filter({ hasText: 'Choose S$5,000.00 or less.' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Save limit' })).toBeDisabled();
  expect((await limitsOf(page))[0]?.limit.amountMinor).toBe(200000);
  await snap(page, '07-lim-edit-over');

  for (let i = 0; i < 4; i++) await page.locator('.keypad').getByRole('button', { name: 'Back' }).click();
  await type(page, '150');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByText('Your new limit is set')).toBeVisible();
  await expect(page.getByText('Your PayNow limit applies now.')).toBeVisible();
  expect((await limitsOf(page))[0]?.limit.amountMinor).toBe(15000);
  await snap(page, '06-lim-lowered');
  await page.getByRole('button', { name: 'See my limits' }).click();
  await expect(page.getByRole('button', { name: /PayNow/ })).toContainText('S$150.00');
});

test('raise a limit: step-up, then the waiting period; keep the lower limit with no check', async ({ page }) => {
  await signIn(page);
  await openLimits(page);
  await page.getByRole('button', { name: /PayNow/ }).click();
  await type(page, '3000');
  await page.getByRole('button', { name: 'Save limit' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await expect(page.getByText('Confirm it’s you to continue.')).toBeVisible();
  await snap(page, '08-lim-stepup');

  // Cancelling the sheet changes nothing.
  await page.getByRole('button', { name: 'Cancel' }).click();
  expect((await limitsOf(page))[0]?.pendingLimit).toBeUndefined();
  await page.getByRole('button', { name: 'Save limit' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Waiting period')).toBeVisible();
  await expect(page.getByRole('heading', { name: /^Your limit goes up on \d{1,2} \w{3}$/ })).toBeVisible();
  await expect(page.getByText('Until then it stays S$2,000.00.')).toBeVisible();
  await expect(page.locator('.kv').filter({ hasText: 'New limit' })).toContainText('S$3,000.00');
  expect((await limitsOf(page))[0]?.limit.amountMinor).toBe(200000);
  expect((await limitsOf(page))[0]?.pendingLimit?.amountMinor).toBe(300000);
  await snap(page, '09-lim-waiting');

  await page.getByRole('button', { name: 'See my limits' }).click();
  await expect(page.locator('body')).not.toContainText(/\$\s*\$/);
  await expect(page.getByRole('button', { name: /PayNow/ })).toContainText(/Goes up to S\$3,000\.00.* on \d{1,2} \w{3}, \d{1,2}:\d{2} [ap]m/);
  await snap(page, '10-lim-list-waiting');

  // Keeping the lower limit needs no Face ID or code.
  await page.getByRole('button', { name: /PayNow/ }).click();
  await page.getByRole('button', { name: 'Keep my current limit' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
  await expect(page.getByRole('heading', { name: 'Daily limits' })).toBeVisible();
  expect((await limitsOf(page))[0]?.pendingLimit).toBeUndefined();
});

test('a large payment is signed: the sheet shows the amount and payee and never says why', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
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
  const card = page.locator('.stepsheet .jrows');
  await expect(card.locator('.jrow').filter({ hasText: 'Amount' })).toContainText('S$3,000.00');
  await expect(card.locator('.jrow').filter({ hasText: 'To' })).toContainText('Lim Mei Ling');
  await expect(page.getByRole('button', { name: 'Approve with Face ID' }).or(page.getByLabel('Code'))).toBeVisible();
  await expect(page.locator('main, body')).not.toContainText(/scam|fraud|risk|suspicious/i);
  await snap(page, '17-p-sign');
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
});

test('while a new device cools off, the refusal says nothing was sent and when payments open again', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill('7777777777');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '50');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$50.00' }).click();
  await expect(page.getByRole('heading', { name: 'We could not send this yet' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
  await expect(page.getByText(/^Payments open again on \d{1,2} \w{3}, \d{1,2}:\d{2} [ap]m\.$/)).toBeVisible();
  // Done only: no smaller amount, no reason, no limit.
  await expect(page.locator('.opts').getByRole('button')).toHaveText(['Done']);
  await snap(page, '12b-pay-err-newdevice');
  await page.getByRole('button', { name: 'Done' }).click();
});
