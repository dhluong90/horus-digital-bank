import { expect, test } from '@playwright/test';
import { MOCK, reset, signInAs } from './support';
import { shoot } from './shots';

test.beforeEach(reset);

test('a checker reads a request for money back and approves it', async ({ page }) => {
  const keys: (string | null)[] = [];
  page.on('request', (r) => {
    if (r.method() === 'POST' && r.url().includes('/payment-recalls/')) keys.push(r.headers()['idempotency-key'] ?? null);
  });
  await signInAs(page, 'daniel', '/approvals');
  const row = page.getByTestId('approval-row').filter({ hasText: 'S$48.00 back from Ben L***' });
  await expect(row).toContainText('Money back');
  await row.click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('S$48.00 back from Ben L***');
  const asks = page.getByTestId('recall-asks');
  await expect(asks).toContainText('S$48.00 to Ben L***');
  await expect(asks).toContainText('I sent it by mistake');
  await expect(asks).toContainText('“I typed the wrong account”');
  await expect(asks).toContainText('Customer ••••tish');
  await expect(page.getByText("We ask Ben L***'s bank to return the money.")).toBeVisible();
  await expect(page.getByText('The customer asked', { exact: true })).toBeVisible();
  await shoot(page, 'money-back');
  await expect(page.getByTestId('approve')).toBeInViewport();
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toHaveText("Approved. We asked Ben L***'s bank.");
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
  expect(keys).toHaveLength(1);
  expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
});

test('two requests are told apart in the list, with and without a payee name', async ({ page }) => {
  // The second request comes without a name, as the API sends it for a payment that keeps none.
  await page.route('**/payment-recalls/queue*', async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as { data: { recallId: string; creditorNameMasked?: string }[] };
    for (const r of body.data) if (r.recallId === 'rcl_2') delete r.creditorNameMasked;
    await route.fulfill({ response, json: body });
  });
  await signInAs(page, 'daniel', '/approvals');
  const rows = page.getByTestId('approval-row').filter({ hasText: 'Money back' });
  await expect(rows).toHaveCount(2);
  await expect(rows.filter({ hasText: 'S$48.00 back from Ben L***' })).toHaveCount(1);
  await rows.filter({ hasText: 'S$1,250.00 back, no payee name' }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('S$1,250.00 back, no payee name');
  await expect(page.getByTestId('recall-asks')).toContainText('S$1,250.00, no payee name on record');
  await expect(page.getByText("We ask the payee's bank to return the money.")).toBeVisible();
  await expect(page.getByText(/\btheir\b(?! bank| words)/)).toHaveCount(0);
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toHaveText("Approved. We asked the payee's bank.");
});

test('turning a request down needs a reason and shows what the customer reads', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/recall/rcl_1');
  await page.getByTestId('reject').click();
  await expect(page.getByLabel('Reason for turning it down')).toBeFocused();
  await expect(page.getByTestId('customer-reads')).toContainText('We turned down your request');
  await expect(page.getByTestId('customer-reads')).toContainText('Nothing was returned. Contact us if you need help.');
  await expect(page.getByTestId('reject-send')).toBeDisabled();
  await page.getByLabel('Reason for turning it down').fill('The payee is the customer’s landlord.');
  await shoot(page, 'money-back-turn-down');
  await page.getByTestId('reject-send').click();
  await expect(page.getByTestId('decided')).toHaveText('Turned down. The customer can see it.');
  await expect(page.getByText('Daniel Koh turned it down')).toBeVisible();
  await expect(page.getByText('sent it back')).toHaveCount(0);
});

test('a request on the maker’s own payment is read only, under Your requests', async ({ page }) => {
  await signInAs(page, 'aisha', '/approvals/recall/rcl_2');
  await expect(page.getByTestId('own-note')).toHaveText('This is your own payment. Another person must answer.');
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByTestId('reject')).toHaveCount(0);
  await expect(page.getByText('Your requests')).toBeVisible();
  await shoot(page, 'money-back-own-payment');
});

test('a request answered first by someone else shows its state, not an error', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/recall/rcl_1');
  await expect(page.getByTestId('approve')).toBeEnabled(); // the request is on the screen before the other answer
  await fetch(`${MOCK}/__answer-recall?id=rcl_1&reason=${encodeURIComponent('Customer confirmed by phone that Ben is the right person.')}`);
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('lost-race')).toHaveText('Someone else answered first. Your answer was not used.');
  await expect(page.getByText('A colleague turned it down')).toBeVisible();
  await expect(page.getByText('Customer confirmed by phone that Ben is the right person.')).toBeVisible();
  await expect(page.getByTestId('recall-asks')).toBeVisible();
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
  await expect(page.getByTestId('decision-problem')).toHaveCount(0);
  await shoot(page, 'money-back-already-answered');
  await page.getByRole('button', { name: 'Back to approvals' }).click();
  await expect(page).toHaveURL(/\/approvals$/);
});

test('a token without the linked-customer claim is told to ask the administrator', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/recall/rcl_1');
  await page.route('**/payment-recalls/rcl_1:approve', (route) =>
    route.fulfill({ status: 403, contentType: 'application/problem+json', body: JSON.stringify({ status: 403, code: 'FOUR_EYES_IDENTITY_UNKNOWN' }) }),
  );
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decision-problem')).toHaveText('Your account is not set up for this. Ask your administrator.');
});

test('an old link to an answered request shows how it ended, and offers no other request', async ({ page }) => {
  await fetch(`${MOCK}/__answer-recall?id=rcl_1&reason=${encodeURIComponent('Ben is the right person.')}`);
  await signInAs(page, 'daniel', '/approvals/recall/rcl_1');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('S$48.00 back from Ben L***');
  await expect(page.getByTestId('decision-note')).toHaveText('Already decided');
  await expect(page.getByText('A colleague turned it down')).toBeVisible();
  await expect(page.getByText('Ben is the right person.')).toBeVisible();
  await expect(page.getByTestId('lost-race')).toHaveCount(0);
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByTestId('reject')).toHaveCount(0);
  await expect(page.locator('[data-testid="approval-row"].on')).toHaveCount(0);
});

test('a link to a request for money back that does not exist says so', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/recall/rcl_none');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('This request was not found.');
  await expect(page.getByTestId('approve')).toHaveCount(0);
});
