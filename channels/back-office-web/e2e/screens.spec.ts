import { test, expect, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { reset, signInAs, signOut } from './support';

// SHOTS=1 npx playwright test e2e/screens.spec.ts: every screen at 1440x900 (above the fold) and 1440x1200.
const out = resolve(import.meta.dirname, '../../../design/back-office-build');
test.skip(!process.env['SHOTS'], 'screenshots are taken on request');
test.beforeEach(reset);

let n = 0;
async function shoot(page: Page, name: string): Promise<void> {
  n += 1;
  mkdirSync(out, { recursive: true });
  const id = `${String(n).padStart(2, '0')}-${name}`;
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(150);
    await page.screenshot({ path: `${out}/${w}x${h}-${id}.png` });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
}

test('every screen', async ({ page }) => {
  test.setTimeout(180_000);
  await page.goto('/');
  await shoot(page, 'signin');

  // Maker
  await signInAs(page, 'aisha');
  await expect(page.getByTestId('count-repair')).toHaveText('4');
  await shoot(page, 'home-maker');
  await page.goto('/repair');
  await page.getByTestId('repair-row').filter({ hasText: 'pay_01JH0042' }).click();
  await expect(page.getByTestId('claim')).toBeVisible();
  await shoot(page, 'repair-case');
  await page.getByTestId('claim').click();
  await page.getByTestId('check-hub').click();
  await page.getByTestId('action-RESOLVE_SETTLED').click();
  await page.getByLabel('Note for the checker').fill('Hub confirmed settled. Our status was lost.');
  await shoot(page, 'repair-prepare');
  await page.getByTestId('send-approval').click();
  await expect(page.getByTestId('case-waiting')).toBeVisible();
  await shoot(page, 'repair-sent');
  await page.goto('/repair/rc_0050');
  await page.getByTestId('claim').click();
  await page.getByTestId('check-hub').click();
  await page.getByTestId('action-RELEASE').click();
  await page.getByLabel('Reason', { exact: true }).selectOption('NOT_RECEIVED_BY_HUB');
  await page.getByLabel('Note for the checker').fill('Hub has no record after the receipt deadline.');
  await shoot(page, 'repair-release');
  await page.goto('/repair/rc_3000');
  await expect(page.getByTestId('held')).toBeVisible();
  await shoot(page, 'repair-held');
  await page.goto('/approvals/repair/rc_0042');
  await expect(page.getByTestId('own-note')).toBeVisible();
  await shoot(page, 'approve-own-waiting');
  await page.goto('/limits');
  await page.getByTestId('form-switch').click();
  await page.getByLabel('Payment type').selectOption({ label: 'Pay Anyone to an account' });
  await page.locator('#switch-reason').fill('Hub maintenance window.');
  await page.getByTestId('send-switch').click();
  await expect(page.getByTestId('sent')).toBeVisible();
  await page.getByTestId('form-limit').click();
  await page.getByLabel('Payment type').selectOption('SG_FAST');
  await page.locator('#limit-daily').fill('1234567.5');
  await page.locator('#limit-per').fill('250000');
  await shoot(page, 'limits');
  await page.goto('/match');
  await expect(page.getByTestId('match-row').first()).toBeVisible();
  await shoot(page, 'match-differences');
  await signOut(page);

  // Checker
  await signInAs(page, 'daniel');
  await shoot(page, 'home-checker');
  await page.goto('/approvals/repair/rc_0042');
  await expect(page.getByTestId('diff')).toBeVisible();
  await shoot(page, 'approve-repair');
  await page.getByTestId('reject').click();
  await page.getByLabel('Reason for sending it back').fill('The hub answer is older than the case. Check again.');
  await shoot(page, 'approve-reject-reason');
  await page.goto('/approvals/limit/lc_1');
  await expect(page.getByTestId('diff')).toContainText('S$3,000.00');
  await shoot(page, 'approve-limit');
  await page.goto('/approvals');
  await page.getByTestId('approval-row').filter({ hasText: 'Stop: Pay Anyone to an account' }).click();
  await expect(page.getByTestId('diff')).toContainText('Stopped');
  await shoot(page, 'approve-switch');
  await page.goto('/approvals/block/pb_1');
  await expect(page.getByTestId('diff')).toContainText('Stays active');
  await shoot(page, 'approve-block');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toBeVisible();
  await shoot(page, 'approve-done');
  await page.goto('/limits');
  await expect(page.getByRole('rowheader', { name: 'PayNow' }).first()).toBeVisible();
  await shoot(page, 'limits-checker');
  await signOut(page);

  // Viewer
  await signInAs(page, 'mei');
  await shoot(page, 'home-viewer');
  await page.goto('/search');
  await page.getByLabel('Reference').fill('HB 1215');
  await page.getByTestId('search-go').click();
  await expect(page.getByTestId('hit').first()).toBeVisible();
  await shoot(page, 'search');
  await page.getByTestId('open-trace').click();
  await page.getByTestId('step').filter({ hasText: 'Limits check' }).click();
  await shoot(page, 'trace-rule');
  await page.getByTestId('export-evidence').click();
  await shoot(page, 'evidence');
  await page.getByTestId('download').click();
  await expect(page.getByTestId('logged')).toBeVisible();
  await shoot(page, 'evidence-exported');
  await page.goto('/search');
  await page.getByLabel('Reference').fill('nothing');
  await page.getByTestId('search-go').click();
  await expect(page.getByText('No payment found')).toBeVisible();
  await shoot(page, 'search-empty');
  await page.goto('/match');
  await page.getByTestId('match-row').first().click();
  await shoot(page, 'match-viewer');
  await page.getByTestId('run-row').filter({ hasText: 'Mon 14 Dec' }).click();
  await expect(page.getByText('Everything matches')).toBeVisible();
  await shoot(page, 'match-clean');
  await page.goto('/limits');
  await expect(page.getByTestId('blocked')).toHaveCount(1);
  await expect(page.getByTestId('send-limit')).toHaveCount(0);
  await shoot(page, 'blocked');
});
