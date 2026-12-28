import { expect, test } from '@playwright/test';
import { readFile } from 'node:fs/promises';
import { otherCheckerDecides, otherMakerPreparesRepair, reset, signInAs, signOut } from './support';

test.beforeEach(reset);

// D-158: a viewer reads Home, Search and Match, not the repair queue.
for (const path of ['/repair', '/repair/rc_0042']) {
  test(`a viewer who opens ${path} by address reads No access and nothing of the queue`, async ({ page }) => {
    await signInAs(page, 'mei', path);
    await expect(page.getByTestId('blocked')).toContainText('No access');
    await expect(page.getByTestId('repair-row')).toHaveCount(0);
    await expect(page.getByTestId('case-amount')).toHaveCount(0);
    await expect(page.getByText(/need(s)? a person/)).toHaveCount(0);
  });
}

for (const who of ['aisha', 'daniel'] as const) {
  test(`${who} opens a repair case by address`, async ({ page }) => {
    await signInAs(page, who, '/repair/rc_0042');
    await expect(page.getByTestId('case-amount')).toHaveText('S$250.00');
    await expect(page.getByTestId('repair-row').first()).toBeVisible();
    await expect(page.getByTestId('blocked')).toHaveCount(0);
  });
}

test('match: an open repair case is a link for a maker and a checker, and plain text for a viewer', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await page.getByTestId('match-row').first().click();
  await page.getByTestId('open-in-repair').click();
  await expect(page).toHaveURL(/\/repair\/rc_0042$/);
  for (const who of ['aisha', 'daniel'] as const) {
    await signOut(page);
    await signInAs(page, who, '/match');
    await page.getByTestId('match-row').first().click();
    await expect(page.getByTestId('to-repair')).toHaveAttribute('href', '/repair/rc_0042');
  }
  await signOut(page);
  await signInAs(page, 'mei', '/match');
  await page.getByTestId('match-row').first().click();
  await expect(page.getByText('A repair case is open', { exact: true })).toBeVisible();
  await expect(page.getByTestId('to-repair')).toHaveCount(0);
  await expect(page.locator('a[href^="/repair"]')).toHaveCount(0);
});

test('trace: a maker and a checker read a colleague\'s note, a viewer and a masked file read "note recorded"', async ({ page }) => {
  await otherMakerPreparesRepair('rc_0042');
  await otherCheckerDecides('repair-cases/rc_0042:reject', 'Ask the hub again');
  const readNote = async () => {
    await page.getByTestId('filter-AUDIT').click();
    await page.getByTestId('step').filter({ hasText: 'Rejected' }).click();
  };
  for (const who of ['aisha', 'daniel'] as const) {
    await signInAs(page, who, '/trace/pay_01JH0042');
    await readNote();
    await expect(page.getByText('Ask the hub again', { exact: true })).toBeVisible();
    await page.getByTestId('filter-RULE').click();
    await expect(page.getByTestId('step').filter({ hasText: 'SCREENING: passed' })).toHaveCount(1);
    await signOut(page);
  }
  await signInAs(page, 'mei', '/trace/pay_01JH0042');
  await readNote();
  await expect(page.getByText('note recorded', { exact: true })).toBeVisible();
  await expect(page.getByText('Ask the hub again')).toHaveCount(0);
  await page.getByTestId('filter-RULE').click();
  await page.getByTestId('step').filter({ hasText: 'SCREENING' }).click();
  await expect(page.getByText('SCREENING: passed')).toHaveCount(0);
  await expect(page.getByText('Outcome', { exact: true })).toHaveCount(0);
  await expect(page.getByText(/version 9/i).first()).toBeVisible();
  await signOut(page);

  // The file decides, not the person: the same checker gets the note only in the unmasked file.
  await signInAs(page, 'daniel', '/evidence/pay_01JH0042');
  const file = async () => {
    const download = page.waitForEvent('download');
    await page.getByTestId('download').click();
    return readFile(await (await download).path(), 'utf8');
  };
  const masked = await file();
  expect(masked).toContain('Internal to the bank. Do not give to the customer.');
  expect(masked).toContain('note recorded');
  expect(masked).not.toContain('Ask the hub again');
  await page.getByLabel('Include full names and notes').check();
  const full = await file();
  expect(full).toContain('Internal to the bank. Do not give to the customer.');
  expect(full).toContain('Ask the hub again');
  expect(full).not.toContain('Risk is low');
});
