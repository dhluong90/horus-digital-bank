import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// The repeat-payment warning (#308, M2 screens 20 to 22). SHOTS=1 also writes each screen at 1440x900, 1440x1200 and 390x844 into SHOTS_DIR.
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

async function signIn(page: Page) {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__reset`);
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

async function payRepeat(page: Page) {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill('4444444444');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of '250') await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Send S$250.00' }).click();
  await expect(page.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeVisible({ timeout: 15_000 });
}

test('the warning shows only the masked payee, amount and time; the safe action comes first', async ({ page }) => {
  await payRepeat(page);
  await expect(page.getByText('4 minutes ago')).toBeVisible();
  await expect(page.getByText('Rohan N***')).toHaveCount(2);
  await expect(page.getByText('S$$')).toHaveCount(0);
  const buttons = page.getByRole('button');
  await expect(buttons.nth(0)).toHaveText("Don't send it again");
  await expect(buttons.nth(1)).toHaveText('Send it again');
  await snap(page, '20-p-dup');
});

test('Send it again asks once more, then the payment goes on', async ({ page }) => {
  await payRepeat(page);
  await page.getByRole('button', { name: 'Send it again', exact: true }).click();
  await expect(page.getByRole('dialog')).toContainText('This will be a second payment to Rohan N***.');
  await snap(page, '21-p-dup-confirm');
  await page.getByRole('button', { name: 'Cancel' }).click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.getByRole('button', { name: 'Send it again', exact: true }).click();
  await page.getByRole('button', { name: 'Yes, send it again' }).click();
  await page.getByLabel('Code').fill(process.env['E2E_STEP_UP_CODE'] ?? '246810');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Done' })).toBeVisible({ timeout: 15_000 });
});

async function repeatBill(page: Page, biller: RegExp) {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /^Pay a bill/ }).click();
  await page.getByRole('button', { name: biller }).click();
  await page.getByLabel('Account number').fill('4444444444');
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of '85') await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Pay S$85.00' }).click();
  await expect(page.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeVisible({ timeout: 15_000 });
}

test('a repeated bill names the biller in full in both rows and in the question', async ({ page }) => {
  await repeatBill(page, /Sunrise Utilities/);
  await expect(page.locator('.dupcard .t')).toHaveText(['Sunrise Utilities', 'Sunrise Utilities']);
  await page.getByRole('button', { name: 'Send it again', exact: true }).click();
  await expect(page.getByRole('dialog')).toContainText('This will be a second payment to Sunrise Utilities.');
});

test('a long biller name wraps in both rows of the warning and is never cut', async ({ page }) => {
  await repeatBill(page, /Northshore/);
  const names = page.locator('.dupcard .t');
  await expect(names).toHaveText(['Northshore Water, Gas and Electricity Services', 'Northshore Water, Gas and Electricity Services']);
  for (const name of await names.all()) {
    const box = await name.evaluate((el) => ({ cut: el.scrollWidth > el.clientWidth, lines: Math.round(el.clientHeight / parseFloat(getComputedStyle(el).lineHeight)) }));
    expect(box.cut).toBe(false);
    expect(box.lines).toBeGreaterThan(1);
  }
  await snap(page, '20-p-dup-long-name');
});

test("Don't send it again ends the payment with Done only", async ({ page }) => {
  await payRepeat(page);
  await page.getByRole('button', { name: "Don't send it again" }).click();
  await expect(page.getByRole('heading', { name: 'You chose not to send it again' })).toBeVisible({ timeout: 15_000 });
  // The refusal frame: nothing was sent, the bank's sentence, and Done as the only next step.
  await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
  await expect(page.locator('.result .opts').getByRole('button')).toHaveText(['Done']);
  await snap(page, '22-p-dup-declined');
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('navigation', { name: 'Main' })).toBeVisible();
});
