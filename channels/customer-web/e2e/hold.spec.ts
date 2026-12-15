import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// The call-back hold (#308, M2 screens 25 and 28). SHOTS=1 also writes each screen at 1440x900, 1440x1200 and 390x844 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m2-screens');
test.use({ deviceScaleFactor: 1 });

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[1440, 900], [1440, 1200], [390, 844]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(200);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  if (keep) await page.setViewportSize(keep);
}

async function payTo(page: Page, account: string) {
  if (!process.env['E2E_BASE_URL']) await page.request.post('http://127.0.0.1:8099/__reset');
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill(account);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of '50') await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$50.00' }).click();
}

test('a held payment says when we will call, gives no reason, and offers Done only', async ({ page }) => {
  await payTo(page, '6666666666');
  await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText(/^We will call you by (tomorrow )?\d{1,2}:\d{2} [ap]m\.$/)).toBeVisible();
  await expect(page.getByText(/scam|fraud|risk|suspicious/i)).toHaveCount(0);
  await expect(page.getByRole('button')).toHaveCount(1);
  await snap(page, '25-p-hold');
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('navigation', { name: 'Main' })).toBeVisible();
});

test('a cancelled hold says nothing was sent and offers Pay again', async ({ page }) => {
  await payTo(page, '5555555555');
  await expect(page.getByRole('heading', { name: 'We could not reach you' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Nothing was sent. Your money is available again.')).toBeVisible();
  await expect(page.getByRole('button')).toHaveCount(1);
  await snap(page, '28-p-hold-cancelled');
  await page.getByRole('button', { name: 'Pay again' }).click();
});
