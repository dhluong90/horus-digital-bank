import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// A payment type the bank added by configuration only (#682): Family allowance, paid like PayNow, S$500 a payment and S$2,000 a day.
// Its name and the way it is paid come from the payments-bff configuration the stand-in reads.
// SHOTS682=<folder> writes each screen at phone width for the design review.
async function phone(page: Page, name: string) {
  const folder = process.env['SHOTS682'];
  if (!folder) return;
  mkdirSync(folder, { recursive: true });
  await page.waitForTimeout(250);
  await page.screenshot({ path: resolve(folder, `390x844-${name}.png`) });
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

async function payFamilyAllowance(page: Page, amount: string) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /^Family allowance/ }).click();
  await expect(page.getByRole('heading', { name: 'Family allowance' })).toBeVisible();
  await page.getByLabel('Mobile', { exact: true }).fill('91112222');
  await page.getByRole('button', { name: 'Check the name' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('NUR A** S**');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, amount);
  await page.getByRole('button', { name: 'Review' }).click();
}

test('pay a mobile number from Family allowance, and track it to the end', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /^Family allowance/ })).toBeEnabled();
  await phone(page, 'pay-page');
  await page.getByRole('button', { name: /^Family allowance/ }).click();
  await expect(page.getByRole('heading', { name: 'Family allowance' })).toBeVisible();
  // Mobile numbers only, as the bank profile says.
  await expect(page.getByRole('button', { name: 'NRIC/FIN' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'UEN', exact: true })).toHaveCount(0);
  await phone(page, 'family-allowance-enter');
  await page.getByLabel('Mobile', { exact: true }).fill('91112222');
  await page.getByRole('button', { name: 'Check the name' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('NUR A** S**');
  await expect(page.getByRole('heading', { name: 'Family allowance' })).toBeVisible();
  await phone(page, 'family-allowance-name');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'Family allowance' })).toBeVisible();
  await type(page, '400');
  await phone(page, 'family-allowance-amount');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('Family allowance', { exact: true })).toBeVisible();
  await phone(page, 'family-allowance-review');
  const sent = page.waitForRequest((r) => r.method() === 'POST' && new URL(r.url()).pathname === '/v1/payments');
  await page.getByRole('button', { name: 'Send S$400.00' }).click();
  expect((await sent).postDataJSON()).toMatchObject({ type: 'FAMILY_ALLOWANCE', amount: { currency: 'SGD', amountMinor: 40000 } });
  // The number is not a saved payee, so it is a new one: the code is asked for, whatever the amount.
  await page.getByLabel('Code').fill(process.env['E2E_STEP_UP_CODE'] ?? '246810');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Done' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('NUR A** S**').first()).toBeVisible();
  await expect(page.getByText('Family allowance', { exact: true })).toBeVisible();
  await phone(page, 'family-allowance-sent');
});

test('Family allowance above its limit for one payment is refused, and nothing is sent', async ({ page }) => {
  await signIn(page);
  await payFamilyAllowance(page, '600');
  await page.getByRole('button', { name: 'Send S$600.00' }).click();
  await expect(page.getByRole('heading', { level: 1 })).toContainText('S$600 is above your Family allowance limit', { timeout: 15_000 });
  await expect(page.getByText(/Nothing was sent/)).toBeVisible();
  await phone(page, 'family-allowance-refused');
});

test('the limits screen names Family allowance with the bank\'s name', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: /^Limits/ }).click();
  await expect(page.getByRole('button', { name: /^Family allowance/ })).toContainText('S$2,000.00');
  await phone(page, 'limits');
});
