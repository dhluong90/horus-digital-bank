import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// On demand: npm run shots. Writes the images used to compare the build with the approved prototype.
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
    await page.setViewportSize({ width: s.width, height: s.height });
    await page.goto('/');
    await page.getByLabel('Username').waitFor();
    await shot(page, s.name, '01-sign-in');
    await page.getByLabel('Username').fill('alice');
    await page.getByLabel('Password').fill('wrong');
    await page.getByRole('button', { name: 'Log in' }).click();
    await page.getByRole('alert').waitFor();
    await shot(page, s.name, '01b-sign-in-error');
    await page.getByLabel('Password').fill('Alice-demo-1');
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
    await expect(page.getByText('Over your daily limit')).toBeVisible({ timeout: 15_000 });
    await shot(page, s.name, '13-over-limit');
    await page.getByRole('button', { name: 'Back to home' }).click();
    await page.getByRole('button', { name: 'Pay', exact: true }).click();
    await shot(page, s.name, '05-pay');
    await page.getByRole('button', { name: 'Activity' }).click();
    await shot(page, s.name, '43-activity-coming-soon');
  });
}
