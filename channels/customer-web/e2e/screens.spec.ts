import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// On demand: npm run shots. Writes the images used to compare the build with the approved prototype.
// The hour is pinned (?hour=, Singapore time) so the painted sky is the same on every run.
test.skip(!process.env['SHOTS'], 'set SHOTS=1 to capture screenshots');
const out = resolve(process.env['SHOTS_DIR'] ?? '../../design/pwa-build');
const sizes = [
  { name: '390x844', width: 390, height: 844 },
  { name: '1440x900', width: 1440, height: 900 },
];

async function shot(page: Page, size: string, name: string) {
  mkdirSync(out, { recursive: true });
  await page.waitForTimeout(250);
  await page.screenshot({ path: resolve(out, `${size}-${name}.png`) });
}

for (const s of sizes) {
  test(`capture ${s.name}`, async ({ page }) => {
    // Each size starts from the seeded demo data, so both sets show the same numbers.
    if (!process.env['E2E_BASE_URL']) await page.request.post('http://127.0.0.1:8099/__reset');
    await page.setViewportSize({ width: s.width, height: s.height });
    await page.goto('/?hour=18');
    await page.getByLabel('Username').waitFor();
    await shot(page, s.name, '01c-sign-in-dusk');
    await page.goto('/?hour=8');
    await page.getByLabel('Username').waitFor();
    await shot(page, s.name, '01-sign-in');
    await page.getByLabel('Username').fill('satish');
    await page.getByLabel('Password').fill('wrong');
    await page.getByRole('button', { name: 'Log in' }).click();
    await page.getByRole('alert').waitFor();
    await shot(page, s.name, '01b-sign-in-error');
    await page.getByLabel('Password').fill('Satish-demo-1');
    await page.getByRole('button', { name: 'Log in' }).click();
    await page.getByRole('button', { name: 'Transfer' }).waitFor();
    await shot(page, s.name, '04-home');
    await page.getByRole('button', { name: 'Transfer' }).click();
    await shot(page, s.name, '06-accounts');
    await page.getByRole('button', { name: 'Continue' }).click();
    for (const d of '200') await page.getByRole('button', { name: d, exact: true }).click();
    await shot(page, s.name, '08-amount');
    await page.getByRole('button', { name: 'Review' }).click();
    await shot(page, s.name, '09-review');
    await page.getByRole('button', { name: 'Move S$200.00' }).click();
    await page.getByText('Moving S$200.00').waitFor();
    await shot(page, s.name, '10-sending');
    await page.getByText('Moved', { exact: true }).waitFor({ timeout: 15_000 });
    await page.getByText(/Savings now/).waitFor();
    await shot(page, s.name, '11-receipt');
    await page.getByRole('button', { name: 'Done' }).click();
    await page.getByRole('button', { name: 'Transfer' }).waitFor();
    await shot(page, s.name, '04b-home-after');
    // limit rejection
    await page.getByRole('button', { name: 'Transfer' }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    for (const d of '6000') await page.getByRole('button', { name: d, exact: true }).click();
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: /^Move S\$/ }).click();
    await expect(page.getByRole('heading', { name: /is more than today allows/ })).toBeVisible({ timeout: 15_000 });
    await shot(page, s.name, '13-over-limit');
    await page.getByRole('button', { name: /Raise my daily limit/ }).click();
    await shot(page, s.name, '13b-raise-limit-coming-soon');
    await page.getByRole('button', { name: 'Back' }).click();
    await page.getByRole('button', { name: 'Back to home' }).click();
    await page.getByRole('button', { name: 'Pay', exact: true }).click();
    await shot(page, s.name, '05-pay');
    await page.getByRole('button', { name: 'Activity' }).click();
    await shot(page, s.name, '43-activity-coming-soon');
    await page.goto('/?hour=21');
    await page.getByRole('button', { name: 'Transfer' }).waitFor();
    await shot(page, s.name, '04c-home-night');
  });
}
