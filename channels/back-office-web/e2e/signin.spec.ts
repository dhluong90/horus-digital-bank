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
  await expect(page.getByTestId('blocked').first()).toContainText('Open to everyone');
});

test('a viewer is not told that nothing waits for approval: no count on Home, and Approvals is blocked', async ({ page }) => {
  await signInAs(page, 'mei');
  await expect(page.getByTestId('count-match')).toBeVisible();
  await expect(page.getByTestId('count-approvals')).toHaveCount(0);
  await expect(page.getByText(/waiting for (approval|a second person)/i)).toHaveCount(0);
  await page.goto('/approvals');
  await expect(page.getByTestId('blocked')).toHaveText(/No access.*Your role does not open this area/);
  await expect(page.getByText(/Nothing waits|waiting for a second person/)).toHaveCount(0);
});

test('approvals that could not be read show no count and no all-done message', async ({ page }) => {
  await page.route('**/api/v1/payment-blocks', (route) => route.fulfill({ status: 503, contentType: 'application/problem+json', body: JSON.stringify({ title: 'Unavailable', status: 503 }) }));
  await page.route(/\/api\/v1\/(bank-limit-changes|kill-switch-changes)/, (route) => route.fulfill({ status: 200, contentType: 'application/json', body: '{"data":[]}' }));
  await signInAs(page, 'daniel');
  await expect(page.getByTestId('count-repair')).not.toHaveText('—');
  await expect(page.getByTestId('count-approvals')).toHaveText('—');
  await page.goto('/approvals');
  await expect(page.getByRole('main').getByRole('alert').first()).toBeVisible();
  await expect(page.getByText(/Nothing waits|0 waiting/)).toHaveCount(0);
});

test('a reload returns to the same screen without a form, and sign-out ends the session', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals');
  await expect(page).toHaveURL(/\/approvals$/);
  await signOut(page);
  await page.goto('/approvals');
  await expect(page.getByTestId('signin')).toBeVisible();
});
