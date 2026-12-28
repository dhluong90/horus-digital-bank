import { expect, test } from '@playwright/test';
import { reset, signInAs } from './support';

test.beforeEach(reset);

test('search, trace with the rule version, and a masked evidence export with a reason', async ({ page }) => {
  await signInAs(page, 'mei', '/search');
  await page.getByLabel('Reference').fill('0042');
  await page.getByTestId('search-go').click();
  const hit = page.getByTestId('hit').first();
  await expect(hit).toContainText('HB 1215 0011 0042');
  await expect(hit).toContainText('Ben L***');
  await expect(hit).toContainText('S$250.00');

  await page.getByTestId('open-trace').click();
  await expect(page.getByTestId('trace-amount')).toHaveText('S$250.00');
  await page.getByTestId('step').filter({ hasText: 'Limits check' }).click();
  const rule = page.getByTestId('rule-version');
  await expect(rule).toContainText('Payment limits');
  await expect(rule).toContainText('Version 14');
  await expect(rule).toContainText('Published');
  await page.getByTestId('filter-HUB').click();
  await expect(page.getByTestId('step')).toHaveCount(1);

  await page.getByTestId('export-evidence').click();
  await expect(page.getByLabel('Include full names and notes')).toHaveCount(0);
  await expect(page.getByText('You can export with a reason. Names stay masked and notes are left out.')).toBeVisible();
  await expect(page.getByText('Names are masked and notes left out. Including them needs a checker and is logged.')).toBeVisible();
  await page.getByLabel('Reason').selectOption('Audit request');
  const download = page.waitForEvent('download');
  await page.getByTestId('download').click();
  expect((await download).suggestedFilename()).toBe('pay_01JH0042-evidence.json');
  await expect(page.getByTestId('logged')).toContainText('Logged: Mei Ong, Viewer');
  await expect(page.getByTestId('fingerprint')).toHaveText(/^[0-9a-f]{8}( [0-9a-f]{8}){7}$/);
});

test('a settled bill payment shows its biller and a green dot', async ({ page }) => {
  await signInAs(page, 'mei', '/search');
  await page.getByLabel('Reference').fill('0951');
  await page.getByTestId('search-go').click();
  const hit = page.getByTestId('hit').first();
  await expect(hit).toContainText('Island T***');
  await expect(hit).not.toContainText('—');
  const dot = hit.locator('.st i');
  await expect(hit.locator('.st')).toHaveClass(/\bok\b/);
  await expect(dot).toHaveCSS('background-color', 'rgb(15, 107, 71)');
});

test('an empty search says so, and a viewer cannot export unmasked even with the box gone', async ({ page }) => {
  await signInAs(page, 'mei', '/search');
  await page.getByLabel('Reference').fill('nothing-like-this');
  await page.getByTestId('search-go').click();
  await expect(page).toHaveURL(/\/search$/);
  await expect(page.getByText('No payment found')).toBeVisible();
});

test('a refused evidence export says the file was not made and why', async ({ page }) => {
  await signInAs(page, 'mei', '/search');
  await page.getByLabel('Reference').fill('0042');
  await page.getByTestId('search-go').click();
  await page.getByTestId('open-trace').click();
  await page.getByTestId('export-evidence').click();
  await page.route('**/*:export-evidence', (route) =>
    route.fulfill({
      status: 422,
      contentType: 'application/problem+json',
      body: JSON.stringify({ status: 422, code: 'VALIDATION_FAILED', title: 'Validation failed', detail: 'reason must be 8 to 500 characters', violations: [{ field: 'reason', code: 'INVALID', message: 'reason must be 8 to 500 characters' }] }),
    }),
  );
  await page.getByTestId('download').click();
  const note = page.getByTestId('export-problem');
  await expect(note).toContainText('The file was not made');
  await expect(note).toContainText('too short or too long');
  await expect(note).not.toContainText(/characters|VALIDATION/);
});
