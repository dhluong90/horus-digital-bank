import { expect, test, type Page } from '@playwright/test';
import { otherCheckerDecides, otherMakerAsksForSwitch, otherMakerPreparesRepair, reset, signInAs } from './support';

test.beforeEach(reset);

/** The person came too late: the same request, how it ended, and no way to decide it again. */
async function staysOn(page: Page, title: string, ended: string, note = 'Nothing more for you to do.'): Promise<void> {
  await expect(page.getByTestId('decided-first')).toContainText('Your decision was not used.');
  await expect(page.getByTestId('decision-heading')).toHaveText('Already decided');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(title);
  await expect(page.getByText(ended)).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByTestId('reject')).toHaveCount(0);
  await expect(page.getByTestId('reject-send')).toHaveCount(0);
  await expect(page.getByTestId('decision-note')).toHaveText(note);
  await expect(page.getByTestId('hub-evidence')).toHaveCount(0);
  await expect(page.getByText('Two people are needed')).toHaveCount(0);
}

/** What the person typed: named as theirs and not sent, plain text, no box that looks as if it could still be sent. */
async function keepsMyReason(page: Page, words: string): Promise<void> {
  await expect(page.getByTestId('unsent-reason')).toContainText('Your reason (not sent)');
  await expect(page.getByTestId('unsent-reason')).toContainText(words);
  await expect(page.locator('textarea')).toHaveCount(0);
  await expect(page.getByText(/^Reason for (sending it back|lifting the block)$/)).toHaveCount(0);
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
  await keepsMyReason(page, 'The hub is back');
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
  await keepsMyReason(page, 'She has the phone back');
});

test('a repair approved by someone else first: the screen stays, names the checker and keeps the typed reason', async ({ page }) => {
  await otherMakerPreparesRepair('rc_0042');
  await signInAs(page, 'daniel', '/approvals/repair/rc_0042');
  const title = await page.getByRole('heading', { level: 1 }).innerText();
  expect(title).toContain('pay_01JH0042');
  await page.getByTestId('reject').click();
  await page.getByLabel('Reason for sending it back').fill('Ask the hub again');
  await otherCheckerDecides('repair-cases/rc_0042:approve');
  await page.getByTestId('reject-send').click();

  await staysOn(page, title, 'Omar Lee approved');
  await keepsMyReason(page, 'Ask the hub again');
});

/** The lists are read again when the window gets the focus, once they are five seconds old. */
async function backToWindow(page: Page): Promise<void> {
  await page.waitForTimeout(5_100);
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange', { bubbles: true })));
}

test('a repair prepared anew after a conflict: the ended one stays, and the new one opens on a click', async ({ page }) => {
  await otherMakerPreparesRepair('rc_0042', 'First proposal');
  await signInAs(page, 'daniel', '/approvals/repair/rc_0042');
  const title = await page.getByRole('heading', { level: 1 }).innerText();
  await otherCheckerDecides('repair-cases/rc_0042:reject', 'Ask the hub again');
  await page.getByTestId('approve').click();
  await staysOn(page, title, 'Omar Lee sent it back');
  await expect(page.getByTestId('newer')).toHaveCount(0);

  await otherMakerPreparesRepair('rc_0042', 'Second proposal');
  await backToWindow(page);
  await expect(page.getByTestId('newer')).toContainText('A new request was prepared');
  await staysOn(page, title, 'Omar Lee sent it back', 'This request is closed.');
  await expect(page.getByRole('main').getByText('First proposal')).toBeVisible();
  await expect(page.getByText('Second proposal')).toHaveCount(0);

  await page.getByRole('button', { name: 'Open the new request' }).click();
  await expect(page.getByText('Second proposal')).toBeVisible();
  await expect(page.getByTestId('decided-first')).toHaveCount(0);
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toBeVisible();
});

test('a repair prepared anew while the earlier one is open: approving the earlier one applies nothing', async ({ page }) => {
  await otherMakerPreparesRepair('rc_0042', 'First proposal');
  await signInAs(page, 'daniel', '/approvals/repair/rc_0042');
  await expect(page.getByTestId('approve')).toBeEnabled();
  await otherCheckerDecides('repair-cases/rc_0042:reject', 'Ask the hub again');
  await otherMakerPreparesRepair('rc_0042', 'Second proposal');
  await page.getByTestId('approve').click();

  await expect(page.getByTestId('decided-first')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await expect(page.getByText('First proposal')).toBeVisible();
  // The row in the list opens the new one too.
  await page.getByTestId('approval-row').filter({ hasText: 'pay_01JH0042' }).click();
  await expect(page.getByText('Second proposal')).toBeVisible();
  await expect(page.getByTestId('approve')).toBeEnabled();
});

test('a repair prepared anew before any decision here: the earlier one stays without Approve', async ({ page }) => {
  await otherMakerPreparesRepair('rc_0042', 'First proposal');
  await signInAs(page, 'daniel', '/approvals/repair/rc_0042');
  await expect(page.getByTestId('approve')).toBeEnabled();
  await otherCheckerDecides('repair-cases/rc_0042:reject', 'Ask the hub again');
  await otherMakerPreparesRepair('rc_0042', 'Second proposal');
  await backToWindow(page);
  await expect(page.getByTestId('newer')).toBeVisible();
  await expect(page.getByText('First proposal')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
});

test('the limits cannot be read: the address still opens its own request, or says it could not be read', async ({ page }) => {
  await signInAs(page, 'daniel');
  const broken = (route: import('@playwright/test').Route) => route.fulfill({ status: 503, contentType: 'application/problem+json', body: '{"status":503,"code":"PAYMENT_CONTROLS_UNAVAILABLE"}' });
  await page.route('**/api/v1/bank-limit-changes?*', broken);
  await page.goto('/approvals/limit/lc_1');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('PayNow limit, All channels');
  await expect(page.getByTestId('decision-heading')).toHaveText('Your decision');

  await page.route('**/api/v1/bank-limit-changes/lc_1', broken);
  await page.reload();
  await expect(page.getByTestId('approval-row')).toHaveCount(1);
  await expect(page.getByTestId('named-unread')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
});

test('an old link to a decided request shows that request and how it ended', async ({ page }) => {
  await otherCheckerDecides('bank-limit-changes/lc_1:reject', 'Keep the present limit');
  await signInAs(page, 'daniel', '/approvals/limit/lc_1');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('PayNow limit, All channels');
  await expect(page.getByTestId('decision-heading')).toHaveText('Already decided');
  await expect(page.getByText('A colleague sent it back')).toBeVisible();
  await expect(page.getByText('Keep the present limit')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
});

test('an old link to a repair that went back to the queue says so', async ({ page }) => {
  await otherMakerPreparesRepair('rc_0042');
  await otherCheckerDecides('repair-cases/rc_0042:reject', 'Ask the hub again');
  await signInAs(page, 'daniel', '/approvals/repair/rc_0042');
  await expect(page.getByText('This repair was sent back to the queue.')).toBeVisible();
  await expect(page.getByText('Omar Lee')).toBeVisible();
  await expect(page.getByText('Ask the hub again')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
  await page.getByRole('link', { name: 'Open the repair queue' }).click();
  await expect(page).toHaveURL(/\/repair$/);
});

for (const address of ['limit/lc_none', 'repair/rc_0048', 'other/lc_1']) {
  test(`an address that names no request says so: ${address}`, async ({ page }) => {
    await signInAs(page, 'daniel', `/approvals/${address}`);
    await expect(page.getByText('This request was not found.')).toBeVisible();
    await expect(page.getByTestId('approve')).toHaveCount(0);
    await expect(page.getByTestId('approval-row')).toHaveCount(2);
  });
}

test('a refresh after a decision shows the same request', async ({ page }) => {
  await signInAs(page, 'daniel', '/approvals/limit/lc_1');
  await page.getByTestId('approve').click();
  await expect(page.getByTestId('decided')).toBeVisible();
  await page.reload();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('PayNow limit, All channels');
  await expect(page.getByText('You approved')).toBeVisible();
  await expect(page.getByTestId('approve')).toHaveCount(0);
});

for (const address of ['/approvals', '/approvals/limit/lc_1']) {
  test(`while a list still loads there is nothing to approve, and then the request does not change: ${address}`, async ({ page }) => {
    await signInAs(page, 'daniel');
    let release = () => {};
    const held = new Promise<void>((r) => (release = r));
    await page.route('**/api/v1/bank-limit-changes?*', async (route) => {
      await held;
      await route.continue();
    });
    await page.goto(address);
    // The block has arrived; the limit, which is older and so the first in the list, has not.
    await expect(page.getByTestId('approval-row')).toHaveCount(1);
    await expect(page.getByTestId('approve')).toHaveCount(0);
    release();

    const approve = page.getByTestId('approve');
    await expect(approve).toBeEnabled();
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('PayNow limit, All channels');
    await approve.hover();
    // An older request arrives while the pointer rests on Approve: the open one stays.
    await otherMakerAsksForSwitch('SG_P2P', 'Scam wave');
    await page.route('**/api/v1/kill-switch-changes?*', async (route) => {
      const response = await route.fetch();
      const body = (await response.json()) as { data: { proposedAt: string }[] };
      await route.fulfill({ response, json: { data: body.data.map((c) => ({ ...c, proposedAt: '2026-01-01T00:00:00Z' })) } });
    });
    await page.waitForTimeout(5_100); // the lists are read again on focus once they are five seconds old
    await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange', { bubbles: true })));
    await expect(page.getByTestId('approval-row')).toHaveCount(3);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('PayNow limit, All channels');
  });
}
