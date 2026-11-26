import { expect, test, type Page } from '@playwright/test';

const user = process.env['E2E_USER'] ?? 'alice';
const pass = process.env['E2E_PASSWORD'] ?? 'Alice-demo-1';

async function signIn(page: Page, password = pass) {
  await page.goto('/');
  await page.getByLabel('Username').fill(user);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
}

async function transfer(page: Page, digits: string) {
  await page.getByRole('button', { name: 'Transfer' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
}

test('a wrong password shows an error and no session', async ({ page }) => {
  await signIn(page, 'not-the-password');
  await expect(page.getByRole('alert')).toContainText('not right');
  await expect(page.getByRole('navigation', { name: 'Main' })).toHaveCount(0);
});

test('sign in, move SGD 100, see the pushed result and refreshed balances', async ({ page }) => {
  await signIn(page);
  await expect(page.getByText('Alice Tan').first()).toBeVisible();
  const before = await page.getByLabel('Your accounts').first().innerText();
  expect(before).toMatch(/S\$[\d,]+\.\d{2}/);

  await transfer(page, '100');
  await page.getByRole('button', { name: 'Move S$100.00' }).click();
  await expect(page.getByText('Moving S$100.00')).toBeVisible();
  await expect(page.getByText('Updating live')).toBeVisible();
  await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText(/Everyday now/)).toBeVisible();
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('button', { name: 'Transfer' })).toBeVisible();
});

test('over the daily limit: the rule message in plain words, money not moved', async ({ page }) => {
  await signIn(page);
  await transfer(page, '60000');
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await expect(page.getByText('Over your daily limit')).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Your money was not moved.')).toBeVisible();
});

test('the shell is installable: manifest and service worker, and API data is never cached', async ({ page }) => {
  await page.goto('/');
  const manifest = await page.request.get('/manifest.webmanifest');
  expect((await manifest.json()).display).toBe('standalone');
  const sw = await page.request.get('/sw.js');
  expect(await sw.text()).toContain("pathname.startsWith('/v1/')");
});
