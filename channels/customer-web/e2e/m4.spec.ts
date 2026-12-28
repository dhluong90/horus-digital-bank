import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// M4 (#324): status, receipt, ask for it back, return, money received, alerts and activity per account.
// SHOTS=1 also writes each screen at 1440x900, 1440x1200 and 390x844 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m4-screens');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
test.use({ deviceScaleFactor: 1 });

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[1440, 900], [1440, 1200], [390, 844]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(250);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  if (keep) await page.setViewportSize(keep);
}

async function signIn(page: Page) {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

const openActivity = async (page: Page) => {
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Activity' })).toBeVisible();
};

test('a payment that was not sent stays in the list and opens (#752)', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  const row = page.getByRole('button', { name: /Mei L/ });
  await expect(row).toContainText('Not sent');
  await expect(row).toContainText('S$1,003.00');
  await expect(row).not.toContainText('−');
  await snap(page, '25-ac-not-sent');
  await row.click();
  await expect(page.getByRole('heading', { name: 'Not sent', exact: true })).toBeVisible();
});

test('activity lists one account, pages 20 at a time and switches account', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await expect(page.getByRole('heading', { name: 'In progress' })).toBeVisible();
  await expect(page.getByRole('button', { name: /Island Telco/ })).toContainText('Checking your payment');
  await expect(page.getByRole('heading', { name: 'Today' })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Yesterday' })).toBeVisible();
  await expect(page.getByText('+S$50.00')).toBeVisible();
  await expect(page.getByText('−S$250.00')).toBeVisible();
  await expect(page.getByText(/scam|fraud|risk/i)).toHaveCount(0);
  await snap(page, '25-ac-list');
  await page.getByRole('button', { name: 'Show earlier' }).click();
  await expect(page.getByText('Card purchase 19')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Show earlier' })).toHaveCount(0);
  await snap(page, '26-ac-more');
  await page.getByRole('button', { name: /Account: Everyday/ }).click();
  await expect(page.getByRole('dialog', { name: 'Show activity for' })).toBeVisible();
  await snap(page, '31-ac-account');
  await page.getByRole('radio', { name: /Savings/ }).click();
  await expect(page.getByText('Savings interest')).toBeVisible();
  await expect(page.getByText('Ben L***')).toHaveCount(0);
  await snap(page, '32-ac-savings');
});

test('a settled payment shows its status, its receipt and shares it as a file', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await expect(page.getByRole('heading', { name: 'Sent' })).toBeVisible();
  await expect(page.getByText('The money reached the receiving bank.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'See receipt' })).toBeInViewport();
  await snap(page, '13-d-arrived');
  await page.getByRole('button', { name: 'See receipt' }).click();
  await expect(page.getByRole('article', { name: 'Payment receipt' })).toContainText('S$250.00');
  await snap(page, '14-rc-receipt');
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Share receipt' }).click();
  expect((await download).suggestedFilename()).toMatch(/^receipt-pmt_/);
});

test('the receipt says To for a payee, and Type when the payment has none', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'See receipt' }).click();
  const first = page.getByRole('article', { name: 'Payment receipt' }).locator('dl .kv').first();
  await expect(first.locator('dt')).toHaveText('To');
  await expect(first.locator('dd')).toContainText('Ben L***');

  await page.route(/\/v1\/payments\/pmt_\w+\/receipt$/, async (route) => {
    const answer = await route.fetch();
    const receipt = await answer.json();
    delete receipt.payment.payeeName;
    await route.fulfill({ response: answer, json: receipt });
  });
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'See receipt' }).click();
  await expect(first.locator('dt')).toHaveText('Type');
  await expect(first.locator('dd')).not.toContainText('Ben');
  await snap(page, '14-rc-receipt-no-payee');
});

test('in progress payment says we are checking, with no way to ask it back', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Island Telco/ }).click();
  await expect(page.getByRole('heading', { name: 'Checking your payment' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Ask for it back' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'See receipt' })).toHaveCount(0);
  await snap(page, '09-d-checking');
});

test('asking for it back opens a case that the bank then agrees to', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'Ask for it back' }).click();
  await expect(page.getByRole('heading', { name: 'Ask for S$250.00 back?' })).toBeVisible();
  await snap(page, '15-r-ask');
  await page.getByRole('radio', { name: 'I paid the wrong amount' }).click();
  await page.getByRole('button', { name: 'Send request' }).click();
  await expect(page.getByRole('heading', { name: 'Request sent' })).toBeVisible();
  await snap(page, '17-r-sent');
  await page.getByRole('button', { name: 'See your request' }).click();
  await expect(page.getByRole('heading', { name: 'We are looking into it' })).toBeVisible();
  await snap(page, '18-r-case-wait');
  await page.request.post(`${edge}/__m4/recall-agreed`);
  await page.reload();
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'Your request' }).click();
  await expect(page.getByRole('heading', { name: 'Their bank agreed' })).toBeVisible();
  await snap(page, '19-r-case-accepted');
});

test('a recall the server will not take is refused in neutral words', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
  await page.getByRole('button', { name: 'Ask for it back' }).click();
  await page.getByRole('button', { name: 'Send request' }).click();
  const alert = page.getByRole('alert');
  await expect(alert).toContainText('We cannot ask for this one back');
  await expect(alert).toContainText('Nothing has changed. Your payment stays as paid.');
  await expect(page.getByText(/scam|fraud|risk|window|30 days/i)).toHaveCount(0);
  await snap(page, '20-r-ask-refused');
});

test('a recall the receiving bank refuses shows as a refused case', async ({ page }) => {
  await signIn(page);
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'Ask for it back' }).click();
  await page.getByRole('button', { name: 'Send request' }).click();
  await page.getByRole('button', { name: 'See your request' }).click();
  await page.request.post(`${edge}/__m4/recall-refused`);
  await page.reload();
  await openActivity(page);
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'Your request' }).click();
  await expect(page.getByRole('heading', { name: 'It could not be recalled' })).toBeVisible();
  await expect(page.getByText('Nothing was returned.')).toBeVisible();
  await snap(page, '20-r-case-refused');
});

test('alerts list money received and a return, and the note is only on the entry', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Alerts', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Alerts' })).toBeVisible();
  await expect(page.getByText('Tan W*** J*** sent you S$50.00.')).toBeVisible();
  await expect(page.getByText('Dinner')).toHaveCount(0);
  await snap(page, '12-alerts');
  await page.getByRole('button', { name: /It came back/ }).click();
  await expect(page.getByRole('heading', { name: 'It came back' })).toBeVisible();
  await expect(page.getByText('Money came back')).toBeVisible();
  await snap(page, '22-d-returned');
  await page.getByRole('button', { name: 'Back' }).click();
  await page.getByRole('button', { name: /Money received/ }).click();
  await expect(page.getByText('from Tan W*** J***')).toBeVisible();
  await snap(page, '23-in-alert');
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('navigation', { name: 'Main' })).toBeVisible();
  await openActivity(page);
  await page.getByRole('button', { name: /Tan W\*\*\* J\*\*\*/ }).click();
  await expect(page.getByText('Money received', { exact: true })).toBeVisible();
  await expect(page.getByText('Dinner')).toBeVisible();
  await snap(page, '24-in-detail');
});

test('an alert about a plan, a limit or a Money Lock opens the screen it is about', async ({ page }) => {
  await signIn(page);
  const openAlert = async (title: string) => {
    await page.getByRole('button', { name: 'Alerts', exact: true }).click();
    await page.getByRole('button', { name: new RegExp(title) }).click();
  };
  for (const [title, screen] of [
    ['We did not make a repeating payment', 'Upcoming'],
    ['Your higher limit has started', 'Limits'],
    ['Your locked money is available again', 'Money Lock'],
    ['A higher limit was requested', 'Limits'],
    ['An unlock of your money was requested', 'Money Lock'],
    ['New direct debit request', 'Direct debits'],
    ['A repeating payment was stopped', 'Upcoming'],
    ['A repeating payment was skipped', 'Upcoming'],
    ['A scheduled payment was cancelled', 'Upcoming'],
    ['A repeating payment was not set up', 'Upcoming'],
  ] as const) {
    await openAlert(title);
    await expect(page.getByRole('heading', { name: screen, exact: true })).toBeVisible();
    await page.getByRole('button', { name: 'Back' }).first().click();
    await expect(page.getByRole('navigation', { name: 'Main' })).toBeVisible();
  }
  await openAlert('We could not get this payment back');
  await expect(page.getByText('S$60.00').first()).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Not sent' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await openAlert('We could not send a repeating payment');
  await expect(page.getByRole('heading', { name: 'Not sent' })).toBeVisible();
  await expect(page.getByText('Ben L***').first()).toBeVisible();
  await expect(page.getByText('Money received', { exact: true })).toHaveCount(0);
});
