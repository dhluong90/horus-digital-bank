import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Bills, pay later, repeats and direct debits (#316) against the stand-in edge. The demo step-up code is 246810.
// SHOTS=1 also writes each screen at 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../design/pwa-build/payments-316');
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(200);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  if (keep) await page.setViewportSize(keep);
}

/** SHOTS681=<folder> writes the direct-debit and cancelled-payment screens at phone width for the design review. */
async function phone(page: Page, name: string) {
  const folder = process.env['SHOTS681'];
  if (!folder) return;
  mkdirSync(folder, { recursive: true });
  await page.waitForTimeout(250);
  await page.screenshot({ path: resolve(folder, `390x844-${name}.png`) });
}

async function signIn(page: Page) {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__reset`);
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

const type = async (page: Page, digits: string) => {
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
};
/** Clears the typed amount with the keyboard (the on-screen Back key shares its name with the bar's back button), then types the new one. */
const retype = async (page: Page, digits: string) => {
  for (let i = 0; i < 8; i++) await page.keyboard.press('Backspace');
  await page.keyboard.type(digits);
};
const confirm = async (page: Page) => {
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
};
const openPay = async (page: Page, name: RegExp) => {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name }).click();
};
async function startBill(page: Page, biller: RegExp, ref: string, label = 'Account number') {
  await openPay(page, /^Pay a bill/);
  await page.getByRole('button', { name: biller }).click();
  await page.getByLabel(label).fill(ref);
  await page.getByRole('button', { name: 'Continue' }).click();
}
/** Opens When, chooses a later day (the first one the calendar offers next month) and returns to the amount. */
async function pickLaterDay(page: Page) {
  await page.getByRole('button', { name: /^Today/ }).click();
  await page.getByRole('radio', { name: /On a date/ }).click();
  await page.getByRole('button', { name: 'Later month' }).click();
  await page.locator('.cal button.d').nth(2).click();
}

test('pay a bill today, with the reference masked after it is typed', async ({ page }) => {
  await signIn(page);
  await openPay(page, /^Pay a bill/);
  await expect(page.getByText('Your Harbour Bank')).toBeVisible();
  await snap(page, 'b-01-billers');
  await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
  await page.getByLabel('Account number').fill('4821 0093 17');
  await expect(page.getByText('Looks right')).toBeVisible();
  await snap(page, 'b-02-reference');
  await page.getByRole('button', { name: 'Continue' }).click();
  await type(page, '85');
  await expect(page.getByText('••• 9317')).toBeVisible();
  await expect(page.getByText('4821')).toHaveCount(0);
  await snap(page, 'b-03-amount');
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText('••• 9317')).toBeVisible();
  await snap(page, 'b-04-review');
  await page.getByRole('button', { name: 'Pay S$85.00' }).click();
  await expect(page.getByText('Paid', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('4821')).toHaveCount(0);
  await snap(page, 'b-05-paid');
});

test('a reference the biller does not know is refused in plain words', async ({ page }) => {
  await signIn(page);
  await startBill(page, /Sunrise Utilities/, '4821009300');
  await expect(page.getByText('We could not find this account. Check your bill.')).toBeVisible();
  await snap(page, 'b-06-not-found');
  await expect(page.getByText('BILLER_REFERENCE_INVALID')).toHaveCount(0);
});

test('pay your own card from the statement balance, with step-up', async ({ page }) => {
  await signIn(page);
  await startBill(page, /Harbour Platinum Card/, '4111111111111111', 'Card number');
  await expect(page.getByRole('radio', { name: /Statement balance/ })).toHaveAttribute('aria-checked', 'true');
  await expect(page.getByText('S$1,240.00')).toBeVisible();
  await expect(page.getByText('S$50.00')).toBeVisible();
  await snap(page, 'b-07-card');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('status', { name: 'Amount 1240' })).toContainText('1,240');
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Pay S$1,240.00' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
  await confirm(page);
  await expect(page.getByText('Paid', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('It will show on your card soon.')).toBeVisible();
});

test('schedule a bill for a later day, see it upcoming, then cancel it', async ({ page }) => {
  await signIn(page);
  await startBill(page, /Sunrise Utilities/, '4821009317');
  await type(page, '85');
  await pickLaterDay(page);
  await snap(page, 's-01-when');
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await snap(page, 's-02-review');
  await page.getByRole('button', { name: 'Schedule S$85.00' }).click();
  await expect(page.getByRole('heading', { name: /^Goes on/ })).toBeVisible({ timeout: 15_000 });
  await snap(page, 's-03-scheduled');
  await page.getByRole('button', { name: 'See upcoming payments' }).click();
  await expect(page.getByRole('heading', { name: 'Upcoming payments' })).toBeVisible();
  await snap(page, 's-04-upcoming');
  await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
  await page.getByRole('button', { name: 'Cancel this payment' }).click();
  await snap(page, 's-05-cancel');
  await page.getByRole('button', { name: 'Cancel payment' }).click();
  await expect(page.getByRole('heading', { name: 'This payment is cancelled' })).toBeVisible();
  await expect(page.getByText('Nothing was sent.')).toBeVisible();
  await snap(page, 's-06-cancelled');
  await phone(page, 'scheduled-payment-cancelled');
  await page.getByRole('button', { name: 'See upcoming payments' }).click();
  await expect(page.getByRole('button', { name: /Sunrise Utilities/ })).toHaveCount(0);
});

test('repeat a payment every month, then skip one and stop the plan', async ({ page }) => {
  await signIn(page);
  await startBill(page, /Island Telco/, 'AB12345678');
  await type(page, '30');
  await pickLaterDay(page);
  await page.getByRole('button', { name: /^Repeat/ }).click();
  await page.getByRole('radio', { name: 'Every month' }).click();
  await snap(page, 's-07-repeat');
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByText(/Every month, 6 payments/)).toBeVisible();
  await page.getByRole('button', { name: 'Schedule S$30.00' }).click();
  await expect(page.getByRole('heading', { name: /^Goes on/ })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'See upcoming payments' }).click();
  // The plan the server holds for the seeded customer: S$500 every month, 6 payments.
  await page.getByRole('button', { name: /••• 6789/ }).click();
  await expect(page.getByText('Every month, 6 payments').first()).toBeVisible();
  await snap(page, 's-08-plan');
  await page.getByRole('button', { name: /^Skip / }).click();
  await snap(page, 's-09-skip');
  await page.getByRole('button', { name: 'Skip this payment' }).click();
  await expect(page.getByRole('status')).toContainText('Skipped. Next payment');
  await expect(page.getByRole('status')).toContainText('18 Jan');
  await page.getByRole('button', { name: 'Stop this plan' }).click();
  await snap(page, 's-10-stop');
  await page.getByRole('button', { name: 'Stop payments' }).click();
  await expect(page.getByRole('heading', { name: 'Your payments have stopped' })).toBeVisible();
  await snap(page, 's-11-stopped');
  await phone(page, 'repeat-payment-stopped');
});

test('a scheduled payment refused on the day says nothing was sent', async ({ page }) => {
  await signIn(page);
  await startBill(page, /Sunrise Utilities/, '4821009317');
  await type(page, '85');
  await pickLaterDay(page);
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: 'Schedule S$85.00' }).click();
  await expect(page.getByRole('heading', { name: /^Goes on/ })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'See upcoming payments' }).click();
  await page.request.post(`http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}/__refuse-scheduled?reason=limit`);
  await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
  await expect(page.getByRole('heading', { name: 'We could not send your payment today' })).toBeVisible();
  await expect(page.getByText('Nothing was sent. Your limit is S$200.00 a day.')).toBeVisible();
  await expect(page.getByText(/scam|fraud|risk/i)).toHaveCount(0);
  await snap(page, 's-12-not-sent');
  await phone(page, 'scheduled-payment-not-sent');
});

test('an empty Upcoming says so and offers both payments that can wait', async ({ page }) => {
  await signIn(page);
  await openPay(page, /^Upcoming payments/);
  // The two seeded plans, one with a name and one without, are there after a reset; stopping both leaves the list empty.
  for (const plan of [/••• 6789/, /Ben L\*\*\*/]) {
    await page.getByRole('button', { name: plan }).click();
    await page.getByRole('button', { name: 'Stop this plan' }).click();
    await page.getByRole('button', { name: 'Stop payments' }).click();
    await page.getByRole('button', { name: 'See upcoming payments' }).click();
  }
  await expect(page.getByRole('heading', { name: 'Nothing scheduled' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Pay an account number' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Pay a bill' })).toBeVisible();
  await snap(page, 's-13-empty');
});

test('direct debits are not offered when the bank has them off (#681)', async ({ page }) => {
  // The same methods list, from a bank that does not offer direct debits.
  await page.route('**/v1/payments/methods', async (route) => {
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), directDebitsOffered: false } });
  });
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /^Upcoming payments/ })).toBeVisible();
  await expect(page.getByRole('button', { name: /^Direct debits/ })).toHaveCount(0);
});

test('a customer with no direct debits reads that requests show here (#681)', async ({ page }) => {
  await page.route('**/v1/payments/direct-debits', (route) => route.fulfill({ json: { directDebits: [] } }));
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /^Direct debits/ })).toContainText('Who can collect from you');
  await page.getByRole('button', { name: /^Direct debits/ }).click();
  await expect(page.getByRole('heading', { name: 'No direct debits' })).toBeVisible();
  await expect(page.getByText('Requests from organisations show here.')).toBeVisible();
  await phone(page, 'direct-debits-empty');
});

test('a direct debit limit above what the organisation asked for is refused', async ({ page }) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByText('1 waiting for you')).toBeVisible();
  await phone(page, 'pay-page');
  await page.getByRole('button', { name: /^Direct debits/ }).scrollIntoViewIfNeeded();
  await phone(page, 'pay-page-direct-debits');
  await page.getByRole('button', { name: /^Direct debits/ }).click();
  await expect(page.getByRole('heading', { name: 'Who can collect from you' })).toBeVisible();
  await snap(page, 'g-01-list');
  await phone(page, 'direct-debits-list');
  await page.getByRole('button', { name: /Greatline Insurance/ }).click();
  await expect(page.getByText('Until you cancel it')).toBeVisible();
  await snap(page, 'g-02-request');
  await phone(page, 'direct-debit-waiting');
  await page.getByRole('button', { name: 'Change the most each time' }).click();
  // Never above what the organisation asked for.
  await retype(page, '350');
  await expect(page.getByText('Choose S$300.00 or less.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Save' })).toBeDisabled();
  await snap(page, 'g-03-limit-over');
});

test('approve with step-up, see the debits, lower the limit without step-up, raise with step-up, cancel with step-up', async ({ page }) => {
  // The bank refuses a command without an Idempotency-Key: every one the app sends carries one.
  const commands: Array<{ url: string; key: string | undefined }> = [];
  page.on('request', (r) => {
    if (r.method() === 'POST' && /\/v1\/payments\/direct-debits\//.test(r.url())) commands.push({ url: r.url(), key: r.headers()['idempotency-key'] });
  });
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /^Direct debits/ }).click();
  await page.getByRole('button', { name: /Greatline Insurance/ }).click();
  await page.getByRole('button', { name: 'Approve' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await snap(page, 'g-04-stepup');
  await confirm(page);
  await expect(page.getByRole('heading', { name: 'Direct debit approved' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Greatline Insurance can collect up to S$300.00 each time.')).toBeVisible();
  await snap(page, 'g-05-approved');
  await phone(page, 'direct-debit-approved');
  await page.getByRole('button', { name: 'See my direct debits' }).click();
  // The region a screen reader listens to is on the page before anything is said in it.
  await expect(page.locator('.sr-only[role="status"]')).toHaveText('');
  await page.getByRole('button', { name: /Sunrise Utilities/ }).click();
  await expect(page.getByText('S$92.15').first()).toBeVisible();
  await snap(page, 'g-06-detail');
  // Lowering needs no Face ID or code.
  await page.getByRole('button', { name: 'Change the most each time' }).click();
  await retype(page, '250');
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
  await expect(page.getByText('S$250.00').first()).toBeVisible();
  // The change says so, calmly, and a screen reader hears it.
  await expect(page.getByRole('status').filter({ hasText: 'Saved. It applies from the next debit.' })).toBeVisible();
  await expect(page.locator('.sline').filter({ hasText: 'Saved. It applies from the next debit.' })).toBeVisible();
  // Raising it again asks for step-up.
  await page.getByRole('button', { name: 'Change the most each time' }).click();
  await retype(page, '300');
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await confirm(page);
  await expect(page.getByText('S$300.00').first()).toBeVisible({ timeout: 15_000 });
  await expect(page.getByRole('status').filter({ hasText: 'Saved. It applies from the next debit.' })).toBeVisible();
  await page.getByRole('button', { name: 'Cancel direct debit' }).click();
  await snap(page, 'g-07-cancel');
  await page.getByRole('button', { name: 'Cancel with Face ID' }).click();
  await confirm(page);
  await expect(page.getByRole('heading', { name: 'This direct debit is cancelled' })).toBeVisible({ timeout: 15_000 });
  await snap(page, 'g-08-cancelled');
  await phone(page, 'direct-debit-cancelled');
  expect(commands.map((c) => c.url.split(':').at(-1))).toEqual(['approve', 'set-limit', 'set-limit', 'cancel']);
  expect(commands.every((c) => typeof c.key === 'string' && c.key.length > 0)).toBe(true);
});

/** The edge's limiter refuses before anything reaches the bank: `times` approvals, each with the wait in the header. */
async function tooManyApprovals(page: Page, seconds: number, times: number) {
  let left = times;
  await page.route(/\/v1\/payments\/direct-debits\/[^/]+:approve$/, (route) =>
    left-- > 0
      ? route.fulfill({
          status: 429,
          contentType: 'application/problem+json',
          headers: { 'Retry-After': String(seconds) },
          body: JSON.stringify({ type: 'about:blank', title: 'Too many requests', status: 429, code: 'RATE_LIMITED', detail: `Retry after ${seconds} seconds` }),
        })
      : route.continue(),
  );
}
const openGreatline = async (page: Page) => {
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /^Direct debits/ }).click();
  await page.getByRole('button', { name: /Greatline Insurance/ }).click();
  await page.getByRole('button', { name: 'Approve' }).click();
};

test('too many tries on an approval: the wait is said, and the same approval goes through after it (#642)', async ({ page }) => {
  await tooManyApprovals(page, 3, 1);
  await openGreatline(page);
  await confirm(page);
  await expect(page.getByRole('heading', { name: 'Too many tries' })).toBeVisible();
  await expect(page.getByText('This try did not go through. Wait 3 seconds, then try again.')).toBeVisible();
  const again = page.getByRole('button', { name: /^Try again/ });
  await expect(again).toBeDisabled();
  await expect(page.getByText('This try did not go through. You can try again now.')).toBeVisible({ timeout: 6_000 });
  await expect(again).toBeEnabled();
  await again.click();
  // The same approval, with no second code.
  await expect(page.getByRole('heading', { name: 'Direct debit approved' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Greatline Insurance can collect up to S$300.00 each time.')).toBeVisible();
});

// SHOTS642=<folder> writes the refused approval, while the wait runs and when it is over.
test('pictures of the refused approval', async ({ page }) => {
  const folder = process.env['SHOTS642'];
  test.skip(!folder, 'pictures are taken on request');
  await tooManyApprovals(page, 12, 1);
  await openGreatline(page);
  await confirm(page);
  await page.waitForTimeout(1_200);
  const shoot = async (name: string) => {
    for (const [w, h] of [[390, 844], [1440, 900]] as const) {
      await page.setViewportSize({ width: w, height: h });
      await page.waitForTimeout(250);
      await page.screenshot({ path: resolve(folder!, `${w}x${h}-${name}.jpg`), type: 'jpeg', quality: 82, scale: 'css' });
    }
  };
  await shoot('direct-debit-wait');
  await page.waitForTimeout(12_000);
  await shoot('direct-debit-wait-over');
});
