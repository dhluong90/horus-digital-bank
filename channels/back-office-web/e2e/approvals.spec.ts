import { expect, test, type Page } from '@playwright/test';
import { otherCheckerDecides, otherMakerAsksForSwitch, reset, signInAs } from './support';

test.beforeEach(reset);

/** The person came too late: the same request, how it ended, and no way to decide it again. */
async function staysOn(page: Page, title: string, ended: string): Promise<void> {
  await expect(page.getByTestId('decided-first')).toContainText('Your decision was not used.');
  await expect(page.getByTestId('decision-heading')).toHaveText('Already decided');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(title);
  await expect(page.getByText(ended)).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByTestId('reject')).toHaveCount(0);
  await expect(page.getByTestId('reject-send')).toHaveCount(0);
}

test('a maker opens a request of another maker, sees no Approve and reads who decides', async ({ page }) => {
  await signInAs(page, 'aisha', '/approvals/block/pb_1');
  await expect(page.getByTestId('decision-heading')).toHaveText('A checker decides');
  await expect(page.getByTestId('decision-note')).toHaveText('Only a checker can approve this.');
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByTestId('reject')).toHaveCount(0);
  await expect(page.getByText('Waiting for a checker')).toBeVisible();
  await expect(page.getByText('Waiting for you')).toHaveCount(0);

  const id = await otherMakerAsksForSwitch('SG_P2P', 'Scam wave');
  await page.goto(`/approvals/killSwitch/${id}`);
  await expect(page.getByTestId('decision-note')).toHaveText('Only a checker can approve this.');
  await expect(page.getByTestId('approve')).toHaveCount(0);
});

test('a limit approved by someone else first: the screen stays, says who decided, and the next request opens on a click', async ({ page }) => {
  // Opened from the list without an address: the first request is on the screen, a second one waits below it.
  await signInAs(page, 'daniel', '/approvals');
  await expect(page.getByTestId('approval-row')).toHaveCount(2);
  const title = await page.getByRole('heading', { level: 1 }).innerText();
  expect(title).toContain('limit');
  await otherCheckerDecides('bank-limit-changes/lc_1:approve');
  await page.getByTestId('approve').click();

  await staysOn(page, title, 'A colleague approved');
  await expect(page.getByTestId('approval-row')).toHaveCount(1);

  await page.getByTestId('approval-row').click();
  await expect(page.getByRole('heading', { level: 1 })).toContainText('Block payments');
  await expect(page.getByTestId('decided-first')).toHaveCount(0);
  await expect(page.getByTestId('approve')).toBeEnabled();
});

test('a switch sent back by someone else first: the typed reason stays and theirs is shown', async ({ page }) => {
  const id = await otherMakerAsksForSwitch('SG_P2P', 'Scam wave');
  await signInAs(page, 'daniel', `/approvals/killSwitch/${id}`);
  const title = await page.getByRole('heading', { level: 1 }).innerText();
  await page.getByTestId('reject').click();
  await page.getByLabel('Reason for sending it back').fill('The hub is back');
  await otherCheckerDecides(`kill-switch-changes/${id}:reject`, 'Not needed any more');
  await page.getByTestId('reject-send').click();

  await staysOn(page, title, 'A colleague sent it back');
  await expect(page.getByText('Not needed any more')).toBeVisible();
  await expect(page.getByLabel('Reason for sending it back')).toHaveValue('The hub is back');
});

test('a block lifted by someone else first: the typed reason stays and the screen does not move on', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/block/pb_1');
  const title = await page.getByRole('heading', { level: 1 }).innerText();
  await page.getByTestId('reject').click();
  await page.getByLabel('Reason for lifting the block').fill('She has the phone back');
  await otherCheckerDecides('payment-blocks/pb_1:lift', 'Customer called');
  await page.getByTestId('reject-send').click();

  await staysOn(page, title, 'A colleague lifted the block');
  await expect(page.getByText('Customer called')).toBeVisible();
  await expect(page.getByLabel('Reason for lifting the block')).toHaveValue('She has the phone back');
});
