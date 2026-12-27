import { expect, test } from '@playwright/test';
import { MOCK, otherCheckerDecides, reset, signInAs, signOut } from './support';
import { shoot } from './shots';

test.beforeEach(reset);

test('a maker finds a customer, blocks all payments, and the new block shows at once', async ({ page }) => {
  const keys: (string | null)[] = [];
  const urls: string[] = [];
  page.on('request', (r) => {
    if (r.method() === 'POST' && r.url().includes('/payment-blocks')) {
      keys.push(r.headers()['idempotency-key'] ?? null);
      urls.push(new URL(r.url()).pathname);
    }
  });
  await signInAs(page, 'aisha', '/blocks');
  await expect(page.getByRole('link', { name: 'Payment blocks' })).toHaveAttribute('aria-current', 'page');
  await expect(page.getByTestId('block-row')).toHaveCount(3);
  await expect(page.getByTestId('block-now')).toBeDisabled();
  await expect(page.getByTestId('before-now')).toHaveText('Starts at once. Ends by itself unless a checker approves.');
  await expect(page.getByTestId('press-find')).toBeVisible();
  await page.getByLabel('Customer number').fill('C-2093');
  await page.getByLabel('Customer number').press('Enter');
  await expect(page.getByTestId('found')).toContainText('Mohan R***');
  await expect(page.getByTestId('found')).toContainText('Check the name with the customer.');
  await page.getByLabel('Reason', { exact: true }).fill('Customer called. A caller asked for the one-time code.');
  await shoot(page, 'blocks-maker-customer-found');
  await page.getByTestId('block-now').click();
  await expect(page.getByTestId('started')).toHaveText('Mohan R*** is blocked');
  await expect(page.getByTestId('started')).toBeFocused();
  await expect(page.getByText('Aisha Tan asked')).toBeVisible();
  await expect(page.getByText('A checker approves', { exact: true })).toBeVisible();
  await expect(page.getByTestId('block-row').first()).toContainText('Mohan R***');
  await expect(page.getByTestId('block-row').first()).toContainText('Not yet approved');
  await expect(page.getByTestId('block-row')).toHaveCount(4);
  await shoot(page, 'blocks-started');
  expect(urls).toEqual(['/api/v1/payment-blocks/customers/C-2093:block']);
  expect(keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  await page.getByTestId('block-another').click();
  await expect(page.getByLabel('Customer number')).toHaveValue('');
});

test('an unknown number is refused in words, and nothing is sent without a customer', async ({ page }) => {
  let posted = 0;
  page.on('request', (r) => {
    if (r.method() === 'POST' && r.url().includes('/payment-blocks')) posted += 1;
  });
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Reason', { exact: true }).fill('A reason');
  await expect(page.getByTestId('block-now')).toBeDisabled();
  await page.getByLabel('Customer number').fill('C-0000');
  await page.getByTestId('find').click();
  await expect(page.getByTestId('unknown-number')).toHaveText('No customer has this number. Check it again.');
  await expect(page.getByLabel('Customer number')).toBeFocused();
  await expect(page.getByLabel('Customer number')).toHaveAttribute('aria-invalid', 'true');
  await expect(page.getByTestId('block-now')).toBeDisabled();
  await shoot(page, 'blocks-unknown-number');
  await page.getByLabel('Customer number').fill('C-0001');
  await expect(page.getByTestId('unknown-number')).toHaveCount(0);
  expect(posted).toBe(0);
});

test('when the name cannot be checked the block still starts, without a name', async ({ page }) => {
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Customer number').fill('C-1003');
  await page.getByTestId('find').click();
  await expect(page.getByTestId('lookup-down')).toContainText('We could not check the name.');
  await expect(page.getByTestId('lookup-down')).toContainText('You can still block. Check the number twice.');
  await page.getByLabel('Payment type').selectOption({ label: 'PayNow' });
  await page.getByLabel('Reason', { exact: true }).fill('Customer called about a payment they did not make.');
  await shoot(page, 'blocks-name-not-checked');
  await page.getByTestId('block-now').click();
  await expect(page.getByTestId('started')).toHaveText('Customer ••••1003 is blocked');
  const row = page.getByTestId('block-row').first();
  await expect(row).toContainText('Name not checked');
  await expect(row).toContainText('PayNow');
  await signOut(page);
  await signInAs(page, 'daniel', '/approvals');
  await page.getByTestId('approval-row').filter({ hasText: '1003' }).click();
  await expect(page.getByTestId('block-customer')).toContainText('Name not checked');
  await shoot(page, 'approve-block-name-not-checked');
});

test('a customer already blocked for this is told so, and a retry keeps its Idempotency-Key', async ({ page }) => {
  const keys: string[] = [];
  let failed = false;
  await page.route('**/payment-blocks/customers/C-1001:block', async (route) => {
    keys.push(route.request().headers()['idempotency-key'] ?? '');
    if (!failed) {
      failed = true;
      return route.fulfill({ status: 503, contentType: 'application/problem+json', body: JSON.stringify({ status: 503, code: 'UNAVAILABLE' }) });
    }
    return route.continue();
  });
  await signInAs(page, 'aisha', '/blocks');
  await page.getByLabel('Customer number').fill('C-1001');
  await page.getByTestId('find').click();
  await expect(page.getByTestId('found')).toBeVisible();
  await page.getByLabel('Payment type').selectOption({ label: 'PayNow' });
  await page.getByLabel('Reason', { exact: true }).fill('Second try.');
  await page.getByTestId('block-now').click();
  await expect(page.getByTestId('block-problem')).toBeVisible();
  await page.getByTestId('block-now').click();
  await expect(page.getByTestId('already-blocked')).toHaveText('This customer is already blocked for this.');
  expect(keys).toHaveLength(2);
  expect(keys[0]).toBe(keys[1]);
  // A changed request is a new attempt.
  await page.getByLabel('Reason', { exact: true }).fill('Second try, changed.');
  await page.getByTestId('block-now').click();
  await expect(page.getByTestId('already-blocked')).toBeVisible();
  expect(keys[2]).not.toBe(keys[0]);
});

test('a checker lifts an approved block with a reason, and the row goes', async ({ page }) => {
  await signInAs(page, 'daniel', '/blocks');
  await expect(page.getByTestId('block-form')).toHaveCount(0);
  await expect(page.getByLabel('Customer number')).toHaveCount(0);
  await expect(page.getByRole('link', { name: 'See the request to block Siti B** R***' })).toBeVisible();
  await shoot(page, 'blocks-checker');
  const open = page.getByRole('button', { name: 'Lift the block on Satish K***' });
  await open.click();
  await expect(page.getByRole('heading', { name: 'Lift the block' })).toBeFocused();
  await expect(page.getByTestId('lift-send')).toBeDisabled();
  await page.getByLabel('Reason for lifting the block').fill('Customer came to the branch and showed ID.');
  await shoot(page, 'blocks-checker-lifts');
  // Escape closes the pane and returns to the button that opened it.
  await page.getByLabel('Reason for lifting the block').press('Escape');
  await expect(open).toBeFocused();
  await open.click();
  await page.getByLabel('Reason for lifting the block').fill('Customer came to the branch and showed ID.');
  await page.getByTestId('lift-send').click();
  await expect(page.getByTestId('lifted-line')).toHaveText('The block on Satish K*** is lifted.');
  await expect(page.getByRole('heading', { name: 'Payment blocks', level: 1 })).toBeFocused();
  await expect(page.getByTestId('block-row')).toHaveCount(2);
  await expect(page.getByRole('button', { name: 'Lift the block on Satish K***' })).toHaveCount(0);
});

test('a block someone else lifted first is read again, and the typed reason stays', async ({ page }) => {
  await signInAs(page, 'daniel', '/blocks');
  await expect(page.getByText('Payment blocks').first()).toBeVisible();
  await page.getByRole('button', { name: 'Lift the block on Satish K***' }).click();
  await page.getByLabel('Reason for lifting the block').fill('My reason.');
  await fetch(`${MOCK}/__set-block?id=pb_2&status=LIFTED`);
  await page.getByTestId('lift-send').click();
  await expect(page.getByTestId('block-changed')).toHaveText('Daniel Koh already lifted this block.');
  await expect(page.getByTestId('lift-send')).toHaveCount(0);
  await shoot(page, 'blocks-changed-by-someone');
  await expect(page.getByLabel('Your reason (not sent)')).toHaveValue('My reason.');
});

test('a viewer has no menu item and a direct link reads No access', async ({ page }) => {
  await signInAs(page, 'mei', '/blocks');
  await expect(page.getByRole('link', { name: 'Payment blocks' })).toHaveCount(0);
  await expect(page.getByTestId('blocked')).toContainText('No access');
  await shoot(page, 'blocks-viewer');
});

test('a block in Approvals names the customer and the maker, and a checker approves it', async ({ page }) => {
  await signInAs(page, 'aisha', '/approvals/block/pb_1');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Block payments from Siti B** R***');
  await expect(page.getByText('Rina Lau').first()).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
  // Siti is Aisha's own account (her token links it): read only, with the reason.
  await expect(page.getByTestId('own-note')).toHaveText('This is your own account. Another person must decide.');
  await shoot(page, 'approve-block-own-account');
  await signOut(page);
  await signInAs(page, 'daniel', '/approvals/block/pb_1');
  await shoot(page, 'approve-a-block');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toContainText('Approved. Two people agreed.');
});

for (const [verb, reason, ended] of [
  ['approve', undefined, 'Omar Lee approved'],
  ['lift', 'Customer called', 'Omar Lee lifted the block'],
] as const) {
  test(`See request on a block another checker just decided (${verb}) shows that block and offers no other request`, async ({ page }) => {
    await signInAs(page, 'daniel', '/blocks');
    const see = page.getByRole('link', { name: 'See the request to block Siti B** R***' });
    await expect(see).toBeVisible();
    await otherCheckerDecides('payment-blocks/pb_1:' + verb, reason);
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    await page.route(/\/api\/v1\/payment-blocks(\?|$)/, async (route) => {
      await held;
      await route.continue();
    });
    await see.click();
    // The list the screen still has says the block waits. Until it is read again, nobody can decide from it.
    await expect(page.getByTestId('decision-heading')).toHaveText('Your decision');
    await expect(page.getByTestId('approve')).toBeDisabled();
    await expect(page.getByTestId('reject')).toBeDisabled();
    release();
    await expect(page.getByTestId('decision-heading')).toHaveText('Already decided');
    await expect(page).toHaveURL(/\/approvals\/block\/pb_1$/);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Block payments from Siti B** R***');
    await expect(page.getByText(ended)).toBeVisible();
    // Others still wait in the list, and none of them opens by itself.
    await expect(page.getByTestId('approval-row')).not.toHaveCount(0);
    await expect(page.locator('[data-testid="approval-row"].on')).toHaveCount(0);
    await expect(page.getByTestId('approve')).toHaveCount(0);
    await expect(page.getByTestId('reject')).toHaveCount(0);
  });
}

test('an old block without a customer number reads "Every customer", and its asker with the checker role may lift it while it waits', async ({ page }) => {
  await signInAs(page, 'daniel', '/blocks');
  await page.request.get(`${MOCK}/__add-old-block`);
  await page.goto('/blocks');
  const row = page.getByTestId('block-row').filter({ hasText: 'Fraud ring at one merchant.' });
  await expect(row).toContainText('Every customer');
  await expect(row).not.toContainText('—');
  // Waiting and asked by the signed-in checker: lift is offered. An approved block asked by the same person would only show the note.
  await row.getByRole('button', { name: 'Lift the block on Every customer' }).click();
  await expect(page.getByRole('heading', { name: 'Lift the block' })).toBeFocused();
  await expect(page.getByTestId('lift-send')).toBeVisible();
  // Blocks on single customers are in force too, so the hint does not promise that everyone can pay again.
  await expect(page.getByText('Another block still stops payments.')).toBeVisible();
  // The approval screen reads the same.
  await page.goto('/approvals/block/pb_old');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Block payments from every customer');
  await expect(page.getByText(/asked by .*, (today|yesterday), /)).toBeVisible();
  await expect(page.getByTestId('block-customer')).toContainText('Every customer');
  await expect(page.getByText('Fraud ring at one merchant.').first()).toBeVisible();
});

test('a block approved while its asker is about to lift it: the note says a colleague lifts it, and the button goes', async ({ page }) => {
  await page.request.get(`${MOCK}/__add-old-block`);
  await signInAs(page, 'daniel', '/blocks');
  await page.getByRole('button', { name: 'Lift the block on Every customer' }).click();
  await page.getByLabel('Reason for lifting the block').fill('My reason.');
  await otherCheckerDecides('payment-blocks/pb_old:approve');
  await page.getByTestId('lift-send').click();
  await expect(page.getByTestId('block-changed')).toHaveText('Omar Lee approved this block. You asked for it. A colleague lifts it.');
  await expect(page.getByTestId('lift-send')).toHaveCount(0);
  await expect(page.getByLabel('Your reason (not sent)')).toHaveValue('My reason.');
});

test('the block list cannot be read again: nobody decides from the old one, and Try again reads it', async ({ page }) => {
  await signInAs(page, 'daniel', '/blocks');
  const see = page.getByRole('link', { name: 'See the request to block Siti B** R***' });
  await expect(see).toBeVisible();
  const list = /\/api\/v1\/payment-blocks(\?|$)/;
  await page.route(list, (route) => route.fulfill({ status: 503, contentType: 'application/problem+json', body: '{"status":503,"code":"PAYMENT_CONTROLS_UNAVAILABLE"}' }));
  await see.click();
  await expect(page.getByTestId('blocks-unread')).toContainText('We could not check if this block still waits.');
  await expect(page.getByTestId('approve')).toBeDisabled();
  await expect(page.getByTestId('reject')).toBeDisabled();
  await page.unroute(list);
  await page.getByTestId('try-again').click();
  await expect(page.getByTestId('approve')).toBeEnabled();
  await expect(page.getByTestId('blocks-unread')).toHaveCount(0);
});
