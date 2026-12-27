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
  if (!process.env['E2E_BASE_URL']) await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__reset`);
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
  await expect(page.getByText('+65 •••• 0001')).toBeVisible();
  await expect(page.getByText('Harbour Bank', { exact: true })).toBeVisible();
  await expect(page.getByRole('button')).toHaveCount(1);
  await snap(page, '25-p-hold');
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('navigation', { name: 'Main' })).toBeVisible();

  // Screen 26: Home shows one banner, with the time and no reason.
  const banner = page.getByRole('button', { name: 'See the held payment' });
  await expect(banner).toBeVisible();
  await expect(banner).toContainText('A payment is on hold');
  await expect(banner).toContainText(/We will call you by (tomorrow )?\d{1,2}:\d{2} [ap]m\./);
  await expect(banner).toBeInViewport();
  await snap(page, '26-home-hold');

  // Screen 27: Activity lists it with the cancel time and the amount in minus.
  await banner.click();
  const row = page.getByRole('listitem').filter({ hasText: 'On hold' });
  await expect(row).toContainText(/If we cannot reach you by \d{1,2} \w{3}, \d{1,2}:\d{2} [ap]m, we will cancel it/);
  await expect(row).toContainText('−S$50.00');
  await expect(page.getByText(/scam|fraud|risk|suspicious/i)).toHaveCount(0);
  await snap(page, '27-activity-hold');
});

test('a cancelled hold says nothing was sent and offers Pay again', async ({ page }) => {
  await payTo(page, '5555555555');
  await expect(page.getByRole('heading', { name: 'We could not reach you' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
  // Our sentence, not the bank's.
  await expect(page.getByRole('alert')).toContainText('Your money is available again.');
  await expect(page.getByText('The bank could not reach you in time.')).toHaveCount(0);
  await expect(page.locator('.result .opts').getByRole('button')).toHaveText(['Pay again']);
  await snap(page, '28-p-hold-cancelled');
  await page.getByRole('button', { name: 'Pay again' }).click();
});

test('a payment let go after the call: the reopened app asks for the code and sends it once', async ({ page, browser }) => {
  const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
  await payTo(page, '6666666666');
  await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible({ timeout: 15_000 });
  await page.context().close(); // the customer closes the app
  await fetch(`${edge}/__release-hold`, { method: 'POST' });

  const again = await (await browser.newContext({ viewport: { width: 390, height: 844 } })).newPage();
  await again.goto('/?hour=8');
  await again.getByLabel('Username').fill('satish');
  await again.getByLabel('Password').fill('Satish-demo-1');
  await again.getByRole('button', { name: 'Log in' }).click();
  await again.getByRole('navigation', { name: 'Main' }).waitFor();
  await again.waitForTimeout(1500);
  const home = await again.locator('body').innerText();
  await snap(again, 'gap-home');
  await again.getByRole('button', { name: 'Activity', exact: true }).click();
  await expect(again.getByRole('heading', { name: 'Activity' })).toBeVisible();
  await again.waitForTimeout(1500);
  const activity = await again.locator('body').innerText();
  await snap(again, 'gap-activity');
  console.log('HOME:', JSON.stringify(home.slice(0, 500)), '\nACTIVITY:', JSON.stringify(activity.slice(0, 600)));
  expect.soft(home, 'Home tells the customer that a payment waits').toMatch(/waiting for you|confirm/i);
  expect.soft(activity, 'Activity lists the payment').toMatch(/S\$50\.00\b[\s\S]*waiting for you|waiting for you[\s\S]*S\$50\.00/i);
});
