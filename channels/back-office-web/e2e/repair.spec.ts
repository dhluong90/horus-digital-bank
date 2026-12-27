import { expect, test } from '@playwright/test';
import { reset, signInAs, signOut } from './support';

test.beforeEach(reset);

test('repair with four eyes: the maker prepares, the checker sees the diff and approves', async ({ page }) => {
  await signInAs(page, 'aisha', '/repair');
  await page.getByTestId('repair-row').filter({ hasText: 'pay_01JH0042' }).click();
  await expect(page.getByTestId('case-amount')).toHaveText('S$250.00');
  await page.getByTestId('claim').click();
  await expect(page.getByTestId('action-RESOLVE_SETTLED')).toBeVisible();
  await page.getByTestId('check-hub').click();
  await expect(page.getByTestId('hub-latest')).toContainText('HUB-7731-A');
  await page.getByTestId('action-RESOLVE_SETTLED').click();
  await page.getByLabel('Note for the checker').fill('Hub confirmed settled. Our status was lost.');
  await page.getByTestId('send-approval').click();
  await expect(page.getByTestId('case-waiting')).toBeVisible();

  // The maker opens Approvals: the request is hers, she sees one plain line and no Approve button.
  await page.getByRole('link', { name: 'Go to approvals' }).click();
  await page.getByTestId('approval-row').filter({ hasText: 'pay_01JH0042' }).click();
  await expect(page.getByTestId('own-note')).toHaveText('You asked for this, so another person must approve it.');
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByText(/usr_|FORBIDDEN/)).toHaveCount(0);
  await signOut(page);

  await signInAs(page, 'daniel', '/approvals');
  await page.getByTestId('approval-row').filter({ hasText: 'pay_01JH0042' }).click();
  const diff = page.getByTestId('diff');
  await expect(diff).toContainText('Payment status');
  await expect(diff).toContainText('Unknown');
  await expect(diff).toContainText('Settled');
  await expect(diff).toContainText('HUB-7731-A, Settled');
  await expect(page.getByTestId('hub-evidence')).toContainText('HUB-7731-A');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toContainText('Approved. Two people agreed.');

  await page.goto('/repair');
  await page.getByTestId('tab-waiting').click();
  await expect(page.getByTestId('repair-row')).toHaveCount(0);
});

test('a checker sends a repair back with a reason; it returns to the queue unclaimed', async ({ page }) => {
  await signInAs(page, 'aisha', '/repair/rc_0048');
  await page.getByTestId('claim').click();
  await page.getByTestId('action-RESOLVE_FAILED').click();
  await page.getByLabel('Reason', { exact: true }).selectOption('REJECTED_BY_HUB');
  await page.getByTestId('send-approval').click();
  await expect(page.getByTestId('case-waiting')).toBeVisible();
  await signOut(page);
  await signInAs(page, 'daniel', '/approvals');
  await page.getByTestId('approval-row').filter({ hasText: 'pay_01JH0048' }).click();
  await page.getByTestId('reject').click();
  await expect(page.getByTestId('reject-send')).toBeDisabled();
  await page.getByLabel('Reason for sending it back').fill('The hub answer is older than the case. Check again.');
  await page.getByTestId('reject-send').click();
  await expect(page.getByTestId('decided')).toContainText('Sent back with your reason.');
  await page.goto('/repair/rc_0048');
  await expect(page.locator('.kv .v', { hasText: 'The hub answer is older than the case. Check again.' })).toBeVisible();
});

test('AT-19: the maker releases the money with a reason; a refusal reads in words; the checker sees the reason and approves', async ({ page }) => {
  await signInAs(page, 'aisha', '/repair/rc_0050');
  await page.getByTestId('claim').click();
  await page.getByTestId('check-hub').click();
  await expect(page.getByTestId('hub-latest')).toContainText('The hub has no record of this payment, checked today');

  // The hub has no such order, so "settled" is refused: the screen says so plainly, never the server's text.
  await page.getByTestId('action-RESOLVE_SETTLED').click();
  await expect(page.getByTestId('reason-code')).toHaveCount(0);
  await page.getByTestId('send-approval').click();
  const problem = page.getByTestId('repair-problem');
  await expect(problem).toContainText('Not accepted');
  await expect(problem).toContainText('The hub answer does not support this choice.');
  await expect(problem).not.toContainText(/NOT_FOUND|stored answer|Hub evidence required/);
  // The refusal sits right under the button the maker pressed, inside the 1440x900 fold.
  await expect(problem).toBeInViewport();
  const sendBox = await page.getByTestId('send-approval').boundingBox();
  const problemBox = await problem.boundingBox();
  expect(problemBox && sendBox && problemBox.y > sendBox.y && problemBox.y - (sendBox.y + sendBox.height) < 40).toBe(true);
  await expect(page.locator('.tl')).not.toContainText(/[A-Z]{3,}_[A-Z_]+|lease until|hub says/);

  // Release asks for a reason from the bank's list, in words, before it can be sent.
  await page.getByTestId('action-RELEASE').click();
  await expect(page.getByTestId('send-approval')).toBeDisabled();
  const reason = page.getByLabel('Reason', { exact: true });
  await expect(reason.locator('option')).toHaveText(['Choose a reason', 'The hub never received it', 'The hub refused it', 'The customer cancelled it', 'Released by operations']);
  await reason.selectOption({ label: 'The hub never received it' });
  await page.getByLabel('Note for the checker').fill('Hub has no record after the receipt deadline.');
  await page.getByTestId('send-approval').click();
  await expect(page.getByTestId('case-waiting')).toContainText('Release the money, prepared by Aisha Tan.');
  await expect(page.getByText(/reasonCode|VALIDATION_FAILED|must be one of/)).toHaveCount(0);
  await signOut(page);

  await signInAs(page, 'daniel', '/approvals');
  await page.getByTestId('approval-row').filter({ hasText: 'pay_01JH0050' }).click();
  await expect(page.locator('.kv', { hasText: 'The hub never received it. Hub has no record after the receipt deadline.' })).toBeVisible();
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toContainText('Approved. Two people agreed.');
});

test('AT-07: bank caps of one payment type name their channel, all channels first', async ({ page }) => {
  await signInAs(page, 'aisha', '/limits');
  const group = page.getByTestId('cap-group').filter({ hasText: 'Pay Anyone (any kind)' });
  await expect(group.getByText('Pay Anyone (any kind)')).toHaveCount(1);
  const fast = group.getByTestId('cap-row');
  await expect(fast).toHaveCount(3);
  await expect(fast.nth(0)).toContainText('All channels');
  await expect(fast.nth(0)).toContainText('S$500.00');
  await expect(fast.nth(1)).toContainText('Mobile');
  await expect(fast.nth(1)).toContainText('S$100.00');
  await expect(fast.nth(2)).toContainText('Web');
  await expect(fast.nth(2)).toContainText('S$200.00');
});

test('a case held by another maker shows who and for how long, and offers no claim', async ({ page }) => {
  await signInAs(page, 'aisha', '/repair/rc_3000');
  await expect(page.getByTestId('held')).toContainText('Held by Rina Lau');
  await expect(page.getByTestId('claim')).toHaveCount(0);
});

test('M2: a checker approves a limit change and sees the cap before and after; the maker cannot approve her own', async ({ page }) => {
  await signInAs(page, 'aisha', '/approvals/limit/lc_1');
  await expect(page.getByTestId('diff')).toContainText('S$5,000.00');
  await expect(page.getByTestId('diff')).toContainText('S$3,000.00');
  await expect(page.getByTestId('own-note')).toHaveText('You asked for this, so another person must approve it.');
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await signOut(page);

  await signInAs(page, 'daniel', '/approvals/limit/lc_1');
  await expect(page.getByTestId('diff')).toContainText('S$5,000.00');
  await expect(page.getByTestId('diff')).toContainText('S$3,000.00');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toContainText('Approved');
  await page.goto('/limits');
  await expect(page.getByRole('cell', { name: 'S$3,000.00' }).first()).toBeVisible();
});

test('a second operator approves a block another person asked for', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/block/pb_1');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toContainText('Approved');
});

test('a second operator lifts a block that waits for approval, with a reason', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/block/pb_1');
  await page.getByTestId('reject').click();
  // The block ends: nothing on the way may say that the request goes back to the person who asked.
  await expect(page.getByText('The customer can pay again at once.')).toBeVisible();
  await expect(page.getByTestId('reject-send')).toHaveText('Lift the block');
  await expect(page.getByRole('main')).not.toContainText(/sen[dt](ing)? it back|send back/i);
  await page.getByLabel('Reason for lifting the block').fill('The customer has the phone back');
  await page.getByTestId('reject-send').click();
  await expect(page.getByTestId('decided')).toHaveText('The block is lifted.');
  await expect(page.getByText('Daniel Koh lifted the block')).toBeVisible();
  await expect(page.getByText(/sent (it )?back/i)).toHaveCount(0);
});

test('the person who asked for a block cannot approve it, and a viewer sees no request to approve', async ({ page }) => {
  await page.route('**/api/v1/payment-blocks', async (route) => {
    const response = await route.fetch();
    const body = await response.text();
    await route.fulfill({ response, body: body.replaceAll('usr_rina.lau', 'usr_aisha.tan') });
  });
  await signInAs(page, 'aisha', '/approvals/block/pb_1');
  await expect(page.getByTestId('own-note')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByTestId('reject')).toHaveCount(0);
  await signOut(page);

  await signInAs(page, 'mei', '/approvals/block/pb_1');
  await expect(page.getByTestId('blocked')).toBeVisible();
  await expect(page.getByTestId('approval-row')).toHaveCount(0);
  await expect(page.getByTestId('approve')).toHaveCount(0);
});

test('M2: a maker raises a kill switch request with thousand separators in the limit form', async ({ page }) => {
  await signInAs(page, 'aisha', '/limits');
  await page.getByTestId('form-switch').click();
  await page.getByLabel('Payment type').selectOption({ label: 'Pay Anyone to an account' });
  await page.locator('#switch-reason').fill('Hub maintenance window.');
  await page.getByTestId('send-switch').click();
  await expect(page.getByTestId('sent')).toBeVisible();
  await page.getByTestId('form-limit').click();
  await page.locator('#limit-daily').fill('1234567.5');
  await expect(page.locator('#limit-daily')).toHaveValue('1,234,567.5');
  await page.locator('#limit-per').focus();
  await expect(page.locator('#limit-daily')).toHaveValue('1,234,567.50');
});

test('M2: a type stopped twice shows both reasons, and a resume asked before the second stop cannot be approved', async ({ page }) => {
  const ask = async (choice: 'Stop this payment type' | 'Resume this payment type', reason: string) => {
    await signInAs(page, 'aisha', '/limits');
    await page.getByTestId('form-switch').click();
    await expect(page.getByLabel('Payment type').locator('option')).toHaveText(['Choose', 'Bill payment', 'Family allowance', 'Overseas by bank transfer', 'Overseas by PayNow', 'Pay Anyone to an account', 'PayNow', 'Transfer between own accounts']);
    await page.getByLabel('Payment type').selectOption({ label: 'PayNow' });
    await page.getByRole('radio', { name: choice }).click();
    await page.locator('#switch-reason').fill(reason);
    await page.getByTestId('send-switch').click();
    await expect(page.getByTestId('sent')).toBeVisible();
    await signOut(page);
  };
  const open = async (title: string, reason: string) => {
    await signInAs(page, 'daniel', '/approvals');
    await page.getByTestId('approval-row').filter({ hasText: title }).last().click();
    await expect(page.locator('.kv', { hasText: reason }).first()).toBeVisible();
  };

  await ask('Stop this payment type', 'Core maintenance');
  await open('Stop: PayNow', 'Core maintenance');
  await expect(page.getByTestId('stop-leaves')).toHaveText('Payments already scheduled, waiting for a signature or review, and direct debits, are not stopped.');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided-result')).toHaveText('PayNow is stopped.');
  await signOut(page);

  await ask('Resume this payment type', 'Maintenance is over');
  await ask('Stop this payment type', 'Fraud case 77');
  await open('Stop: PayNow', 'Fraud case 77');
  await expect(page.getByTestId('stop-in-force')).toContainText('Core maintenance');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided-result')).toHaveText('PayNow is stopped.');
  await signOut(page);

  await open('Resume: PayNow', 'Maintenance is over');
  await expect(page.getByTestId('stop-in-force')).toHaveCount(2);
  await expect(page.getByTestId('stops-changed')).toHaveText('The switch changed after this request. Send it back and ask again.');
  await expect(page.getByTestId('approve')).toBeDisabled();
  await page.getByTestId('reject').click();
  await page.getByLabel('Reason for sending it back').fill('A second stop came in.');
  await page.getByTestId('reject-send').click();
  await expect(page.getByTestId('decided')).toBeVisible();
  await signOut(page);

  await ask('Resume this payment type', 'Both are over');
  await open('Resume: PayNow', 'Both are over');
  await expect(page.getByTestId('stop-in-force')).toHaveText([/Fraud case 77/, /Core maintenance/]);
  await expect(page.getByTestId('stop-leaves')).toHaveCount(0);
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided-result')).toHaveText('PayNow is running again.');
});

test('a switch request cannot be approved while the stops in force could not be read', async ({ page }) => {
  await signInAs(page, 'aisha', '/limits');
  await page.getByTestId('form-switch').click();
  await page.getByLabel('Payment type').selectOption({ label: 'PayNow' });
  await page.locator('#switch-reason').fill('Fraud case 77');
  await page.getByTestId('send-switch').click();
  await expect(page.getByTestId('sent')).toBeVisible();
  await signOut(page);

  const switches = '**/api/v1/kill-switches';
  await page.route(switches, (route) => route.fulfill({ status: 503, contentType: 'application/problem+json', body: JSON.stringify({ title: 'Unavailable', status: 503, code: 'PAYMENT_CONTROLS_UNAVAILABLE' }) }));
  await signInAs(page, 'daniel', '/approvals');
  const request = page.getByTestId('approval-row').filter({ hasText: 'Stop: PayNow' });
  await request.click();
  await expect(page.getByRole('main').getByRole('alert')).toBeVisible();
  await expect(page.getByTestId('diff')).toHaveCount(0);
  await expect(page.getByTestId('approve')).toBeDisabled();
  await expect(page.getByTestId('reject')).toBeEnabled();

  await page.unroute(switches);
  await page.getByTestId('approval-row').first().click();
  await request.click();
  await expect(page.getByTestId('diff')).toBeVisible();
  await expect(page.getByTestId('approve')).toBeEnabled();
});
