import { expect, test } from '@playwright/test';
import { reset, signInAs, signOut } from './support';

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
