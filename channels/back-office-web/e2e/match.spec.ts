import { expect, test } from '@playwright/test';
import { MOCK, reset, signInAs } from './support';
import { shoot } from './shots';

test.beforeEach(reset);

test('match: a mismatch opens in repair, and settledAgrees never claims more than it checked', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Tue 15 Dec');
  const line = page.getByTestId('settled-line');
  await expect(line).toContainText('Settled totals differ from the hub report');
  await expect(line).toContainText('only');
  const text = (await page.locator('main').innerText()).toLowerCase();
  expect(text).not.toContain('reconciled to settlement');
  expect(text).not.toContain('nostro');

  await page.getByTestId('match-row').first().click();
  await expect(page.getByTestId('item-amount')).toHaveText('S$250.00');
  await page.getByTestId('open-in-repair').click();
  await expect(page).toHaveURL(/\/repair\/rc_0042$/);
  await expect(page.getByTestId('case-amount')).toHaveText('S$250.00');
  await expect(page.getByRole('heading', { name: 'Repair case' })).toBeVisible();
});

test('match: a clean day reads "Settled totals agree" and a hub-only line opens a money case', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await page.getByTestId('match-row').filter({ hasText: 'HUB-88120' }).click();
  await page.getByTestId('open-money-case').click();
  await expect(page.getByText('A money case is open')).toBeVisible();
  await page.getByTestId('run-row').filter({ hasText: 'Mon 14 Dec' }).click();
  await expect(page.getByTestId('settled-line')).toContainText('Settled totals agree with the hub report');
  await expect(page.getByText('Everything matches')).toBeVisible();
});

test('a viewer reads the match and has no way to open a case', async ({ page }) => {
  await signInAs(page, 'mei', '/match');
  await page.getByTestId('match-row').first().click();
  await expect(page.getByTestId('open-in-repair')).toHaveCount(0);
  await expect(page.getByText('Nothing changes by itself. A person decides.')).toBeVisible();
});

test('match: a day the daily match did not run is shown on the page, and nothing shows when every day ran', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await expect(page.getByTestId('run-row').first()).toBeVisible();
  await expect(page.getByTestId('missed-day')).toHaveCount(0);
  await shoot(page, 'match-all-days-ran');

  await fetch(`${MOCK}/__missed-day?date=2026-12-27`);
  await page.reload();
  await expect(page.getByTestId('missed-day')).toHaveText(/The match for Sun 27 Dec did not run/);
  await expect(page.getByTestId('missed-day')).toContainText('Match the day by hand.');
  await shoot(page, 'match-day-did-not-run');
});
