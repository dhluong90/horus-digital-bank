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
  await expect(page.getByTestId('own-note')).toHaveText('Waiting for a checker.');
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

test('a case held by another maker shows who and for how long, and offers no claim', async ({ page }) => {
  await signInAs(page, 'aisha', '/repair/rc_3000');
  await expect(page.getByTestId('held')).toContainText('Held by Rina Lau');
  await expect(page.getByTestId('claim')).toHaveCount(0);
});

test('M2: a checker approves a limit change and sees the cap before and after; the maker cannot approve her own', async ({ page }) => {
  await signInAs(page, 'aisha', '/approvals/limit/lc_1');
  await expect(page.getByTestId('diff')).toContainText('S$5,000.00');
  await expect(page.getByTestId('diff')).toContainText('S$3,000.00');
  await expect(page.getByTestId('own-note')).toHaveText('Waiting for a checker.');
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

test('M2: a maker raises a kill switch request with thousand separators in the limit form', async ({ page }) => {
  await signInAs(page, 'aisha', '/limits');
  await page.getByTestId('form-switch').click();
  await page.getByLabel('Payment type').selectOption('SG_FAST');
  await page.locator('#switch-reason').fill('Hub maintenance window.');
  await page.getByTestId('send-switch').click();
  await expect(page.getByTestId('sent')).toBeVisible();
  await page.getByTestId('form-limit').click();
  await page.locator('#limit-daily').fill('1234567.5');
  await expect(page.locator('#limit-daily')).toHaveValue('1,234,567.5');
  await page.locator('#limit-per').focus();
  await expect(page.locator('#limit-daily')).toHaveValue('1,234,567.50');
});
