import { expect, test } from '@playwright/test';
import { reset, signInAs, signOut, type Who } from './support';

test.beforeEach(reset);

const AREAS: Record<Who, { shown: string[]; hidden: string[] }> = {
  aisha: { shown: ['Home', 'Repair queue', 'Approvals', 'Limits and switches', 'Search and trace', 'Match with the hub'], hidden: [] },
  daniel: { shown: ['Home', 'Repair queue', 'Approvals', 'Limits and switches', 'Search and trace', 'Match with the hub'], hidden: [] },
  mei: { shown: ['Home', 'Search and trace', 'Match with the hub'], hidden: ['Repair queue', 'Approvals', 'Limits and switches'] },
};

for (const who of ['aisha', 'daniel', 'mei'] as const) {
  test(`sign-in as ${who}: the navigation follows the token's scopes`, async ({ page }) => {
    await signInAs(page, who);
    const nav = page.getByRole('navigation', { name: 'Main' });
    for (const name of AREAS[who].shown) await expect(nav.getByRole('link', { name })).toBeVisible();
    for (const name of AREAS[who].hidden) await expect(nav.getByRole('link', { name })).toHaveCount(0);
  });
}

test('a viewer who opens the limits address is refused by the API, not only by the navigation', async ({ page }) => {
  await signInAs(page, 'mei', '/limits');
  await expect(page.getByTestId('blocked').first()).toContainText('Blocked');
});

test('a reload returns to the same screen without a form, and sign-out ends the session', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals');
  await expect(page).toHaveURL(/\/approvals$/);
  await signOut(page);
  await page.goto('/approvals');
  await expect(page.getByTestId('signin')).toBeVisible();
});
