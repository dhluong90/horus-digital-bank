import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Money Lock (#308, M2 screens 29 to 36): lock, ask to unlock with step-up, keep it locked. The demo step-up code of the stand-in edge is 246810.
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
const openMoneyLock = async (page: Page) => {
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: /^Money Lock/ }).click();
};
const locksOf = async (page: Page) => ((await (await page.request.get('/v1/payments/money-locks')).json()) as { locks: Array<{ status: string }> }).locks;

test('lock an amount, ask to unlock with step-up, then keep it locked', async ({ page }) => {
  await signIn(page);
  await openMoneyLock(page);
  await expect(page.getByRole('heading', { name: 'Keep some money out of reach' })).toBeVisible();
  await expect(page.getByText('Unlocking needs an extra check and takes 48 hours.')).toBeVisible();
  await snap(page, '29-ml-intro');

  await page.getByRole('button', { name: 'Lock money' }).click();
  await type(page, '3000');
  await expect(page.getByText('S$5,000.00 available in Everyday')).toBeVisible();
  await expect(page.locator('.dock .btn.primary')).not.toHaveText(/\$\s*\$/);
  await snap(page, '30-ml-amount');
  await page.getByRole('button', { name: 'Lock S$3,000.00' }).click();
  await expect(page.getByRole('heading', { name: 'This money is locked' })).toBeVisible();
  await expect(page.getByText('Everyday ••• 0001')).toBeVisible();
  await snap(page, '31-ml-locked');

  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('heading', { name: 'Money Lock is on' })).toBeVisible();
  await expect(page.getByText('S$3,000.00 is locked.')).toBeVisible();
  await expect(page.getByText('Unlocking takes 48 hours.')).toBeVisible();
  await snap(page, '32-ml-manage');

  // Cancelling the step-up sheet asks nothing of the bank: the lock stays as it was.
  await page.getByRole('button', { name: 'Unlock money' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await snap(page, '33-ml-unlock-ask');
  await page.getByRole('button', { name: 'Cancel' }).click();
  await expect(page.getByRole('heading', { name: 'Money Lock is on' })).toBeVisible();
  expect((await locksOf(page))[0]?.status).toBe('LOCKED');

  await page.getByRole('button', { name: 'Unlock money' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Unlock requested')).toBeVisible();
  await expect(page.getByRole('heading', { name: /^It unlocks on \d{1,2} \w{3}, \d{1,2}:\d{2} [ap]m$/ })).toBeVisible();
  await expect(page.getByText('Until then it stays locked.')).toBeVisible();
  expect((await locksOf(page))[0]?.status).toBe('UNLOCKING');
  await snap(page, '34-ml-waiting');

  // Keeping it locked needs no Face ID or code.
  await page.getByRole('button', { name: 'Keep it locked' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
  await expect(page.getByRole('heading', { name: 'Money Lock is on' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Unlock money' })).toBeVisible();
  expect((await locksOf(page))[0]?.status).toBe('LOCKED');
});

test('a payment over the available amount shows the locked-money refusal, and the unlock ends on screen', async ({ page }) => {
  await signIn(page);
  await openMoneyLock(page);
  await page.getByRole('button', { name: 'Lock money' }).click();
  await type(page, '3000');
  await page.getByRole('button', { name: 'Lock S$3,000.00' }).click();
  await expect(page.getByRole('heading', { name: 'This money is locked' })).toBeVisible();
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Back' }).click();

  await page.getByRole('button', { name: 'Home' }).click();
  await page.getByRole('button', { name: 'Transfer' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '2500');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await expect(page.getByRole('heading', { name: 'Some of your money is locked' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('This payment needs money you have locked. No money moved. Lower the amount or unlock the money first.')).toBeVisible();
  await expect(page.locator('.jrows.plain .jrow').filter({ hasText: 'Available' })).toContainText('S$2,000.00');
  await snap(page, '36-pay-err-locked');

  await page.getByRole('button', { name: 'Open Money Lock' }).click();
  await page.getByRole('button', { name: 'Unlock money' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Unlock requested')).toBeVisible();
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByText(/^It unlocks on /)).toBeVisible();

  // The wait ends; when the customer comes back to the app, the lock is gone.
  await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__release-locks`);
  await page.evaluate(() => window.dispatchEvent(new Event('visibilitychange')));
  await expect(page.getByRole('heading', { name: 'Your money is available again' })).toBeVisible();
  await expect(page.getByText('The lock has ended.')).toBeVisible();
  await snap(page, '35-ml-unlocked');
});

test('asking for more than is available shows the bank wording under the amount', async ({ page }) => {
  await signIn(page);
  await openMoneyLock(page);
  await page.getByRole('button', { name: 'Lock money' }).click();
  await type(page, '9000');
  await page.getByRole('button', { name: 'Lock S$9,000.00' }).click();
  await expect(page.getByRole('alert').filter({ hasText: 'That is more than you have available. Nothing was locked. Choose a smaller amount.' })).toBeVisible();
  expect(await locksOf(page)).toHaveLength(0);
});
