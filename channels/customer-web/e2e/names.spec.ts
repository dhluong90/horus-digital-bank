import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Plain names on Limits and Activity (#663). The stand-in edge answers as before; the two reads that show the fix are answered here
// with what the real services send: a limit row with no figure, and an own transfer whose entry names no account.
// SHOTS=1 writes each screen at 1440x900 and phone width into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '/tmp/db663');
const tag = process.env['SHOTS_TAG'] ?? 'after';
test.use({ deviceScaleFactor: 1 });

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const progress = { headline: 'Done', detail: 'The money moved.' };

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.waitForTimeout(200);
  await page.screenshot({ path: resolve(out, `${tag}-${name}-1440.png`) });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForTimeout(200);
  await page.screenshot({ path: resolve(out, `${tag}-${name}-phone.png`) });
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

test('the family allowance row has its own name and says when no limit is set', async ({ page }) => {
  await page.route('**/v1/payments/limits', (route) =>
    route.fulfill({
      json: {
        limits: [
          { limitType: 'SG_P2P', currency: 'SGD', bankMaximum: sgd(500000), limit: sgd(200000), used: sgd(25000) },
          { limitType: 'SG_FAMILY_ALLOWANCE', displayName: 'Family allowance', currency: 'SGD', used: sgd(0) },
        ],
      },
    }),
  );
  await signIn(page);
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: /^Limits/ }).click();
  await page.locator('.limrow').nth(1).waitFor();
  await snap(page, 'limits');
  const row = page.getByRole('button', { name: /Family allowance/ });
  await expect(row).toContainText("The bank's own limits still apply.");
  await expect(page.getByText('Daily limit', { exact: true })).toHaveCount(0);
});

test('an own transfer names the other account', async ({ page }) => {
  await page.route('**/v1/payments/accounts/100-200001-1/activity', (route) =>
    route.fulfill({
      json: {
        data: [
          { entryId: 'e1', direction: 'DEBIT', amount: sgd(10000), postedAt: new Date().toISOString(), reference: 'R1', payment: { paymentId: 'pmt_own', paymentType: 'INTERNAL_TRANSFER', status: 'SETTLED', amount: sgd(10000), fromAccountId: '100-200001-1', toAccountId: '100-200002-9', progress } },
        ],
        inProgress: [],
        hasNext: false,
      },
    }),
  );
  await signIn(page);
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  const row = page.getByRole('button', { name: /−S\$100\.00/ });
  await row.waitFor();
  await snap(page, 'activity');
  await expect(row).toContainText('Savings');
  await expect(row).not.toContainText('Bank entry');
});
