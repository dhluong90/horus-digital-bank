import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// Pay an account number on a later day, or every month, against the stand-in edge. The demo step-up code is 246810.
// LATER_SHOTS=<folder> also writes each screen at 390x844.
const out = process.env['LATER_SHOTS'];
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const SIZES = [[390, 844], [1440, 900], [1440, 1200]] as const;

async function snap(page: Page, name: string) {
  if (!out || page.viewportSize()?.width !== 390) return;
  mkdirSync(out, { recursive: true });
  await page.waitForTimeout(250);
  await page.screenshot({ path: resolve(out, `390x844-${name}.png`) });
}
async function signIn(page: Page) {
  await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}
const press = (page: Page, name: string | RegExp) => page.getByRole('button', { name, exact: typeof name === 'string' }).click();
const type = async (page: Page, digits: string) => {
  for (const d of digits) await press(page, d);
};
const confirm = async (page: Page) => {
  await page.getByLabel('Code').fill(code);
  await press(page, 'Confirm');
};
/** A saved payee: the amount screen is the first one. */
async function payPayee(page: Page, name: RegExp) {
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
  await page.getByRole('button', { name }).first().click();
  await page.getByRole('button', { name: /^(Pay|Send)/ }).last().click();
  await expect(page.getByText('Sent straight away')).toBeVisible();
}
/** Next month's calendar: the first day of the week asked for (0 is Monday), always a whole week away from day 1. */
async function pickDay(page: Page, weekday: number): Promise<string> {
  await press(page, /^Today/);
  await page.getByRole('radio', { name: /On a date/ }).click();
  await press(page, 'Later month');
  const label = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'][weekday];
  const day = page.locator('.cal button.d', { has: page.locator('span') }).and(page.locator(`[aria-label^="${label}"]`)).nth(1);
  const name = (await day.getAttribute('aria-label')) ?? '';
  await day.click();
  return name;
}

for (const [width, height] of SIZES) {
  test.describe(`at ${width}x${height}`, () => {
    test.use({ viewport: { width, height } });

    test('a saved payee is paid on a later day: moved off a weekend, seen under Upcoming, then cancelled', async ({ page }) => {
      await signIn(page);
      await payPayee(page, /Landlord/);
      await type(page, '50');
      await snap(page, '01-amount-today');
      const saturday = await pickDay(page, 5);
      await snap(page, '02-when');
      await press(page, 'Done');
      await snap(page, '03-amount-later');
      await press(page, 'Review');
      await expect(page.getByText('You are scheduling')).toBeVisible();
      await expect(page.getByText(saturday)).toBeVisible();
      await expect(page.getByText('in seconds')).toHaveCount(0);
      await snap(page, '04-review-later');
      await press(page, 'Schedule S$50.00');
      await expect(page.getByRole('heading', { name: /^Goes on Mon/ })).toBeVisible({ timeout: 15_000 });
      await expect(page.getByText(`${saturday} is not a working day.`)).toBeVisible();
      await expect(page.getByText(/\bSent\b/)).toHaveCount(0);
      await snap(page, '05-scheduled');
      // Signed in again, so nothing of this visit is left: the bank's own list shows it.
      await page.reload();
      await page.getByRole('navigation', { name: 'Main' }).waitFor();
      await press(page, 'Pay');
      await press(page, /^Upcoming payments/);
      await snap(page, '06-upcoming');
      await press(page, /Landlord/);
      await snap(page, '07-one-payment');
      await press(page, 'Cancel this payment');
      await press(page, 'Cancel payment');
      await expect(page.getByRole('heading', { name: 'This payment is cancelled' })).toBeVisible();
      await press(page, 'See upcoming payments');
      await expect(page.getByRole('button', { name: /Landlord/ })).toHaveCount(0);
    });

    test('a payee is paid every month: skip one, lower and raise the amount, then stop', async ({ page }) => {
      await signIn(page);
      await payPayee(page, /Landlord/);
      await type(page, '50');
      await pickDay(page, 2);
      await press(page, /^Repeat/);
      await page.getByRole('radio', { name: 'Every month' }).click();
      await snap(page, '08-repeat');
      await press(page, 'Done');
      await press(page, 'Done');
      await press(page, 'Review');
      await expect(page.getByText('Every month, 6 payments')).toBeVisible();
      await snap(page, '09-review-monthly');
      await press(page, 'Schedule S$50.00');
      await expect(page.getByRole('heading', { name: /^Goes on Wed/ })).toBeVisible({ timeout: 15_000 });
      await snap(page, '10-scheduled-monthly');
      await press(page, 'See upcoming payments');
      await snap(page, '11-upcoming-plan');
      await expect(page.getByRole('button', { name: /^Landlord/ })).toBeVisible();
      await press(page, /S\$50\.00/);
      await snap(page, '12-plan');
      await press(page, /^Skip /);
      await press(page, 'Skip this payment');
      await expect(page.getByRole('status')).toContainText('Skipped. Next payment');
      // The bank's day, after its calendar: never a weekend.
      await expect(page.getByRole('button', { name: /^Skip (Mon|Tue|Wed|Thu|Fri), / })).toBeVisible();
      await press(page, /^Change the amount/);
      for (let i = 0; i < 8; i++) await page.keyboard.press('Backspace');
      await page.keyboard.type('40');
      await snap(page, '13-change-amount');
      await press(page, 'Save');
      await expect(page.getByText('Saved. Each payment is now S$40.00.')).toBeVisible();
      await press(page, /^Change the amount/);
      for (let i = 0; i < 8; i++) await page.keyboard.press('Backspace');
      await page.keyboard.type('60');
      await press(page, 'Save');
      await expect(page.getByText('Raise each payment to S$60.00')).toBeVisible();
      await snap(page, '18-raise-code');
      await confirm(page);
      await expect(page.getByText('Saved. Each payment is now S$60.00.')).toBeVisible({ timeout: 15_000 });
      await press(page, 'Stop this plan');
      await expect(page.getByRole('dialog')).toContainText('S$60.00 every month to Landlord. No more will be sent.');
      await snap(page, '17-stop-plan');
      await press(page, 'Stop payments');
      await expect(page.getByRole('heading', { name: 'Your payments have stopped' })).toBeVisible();
    });

    test('a new payee: the code is asked for when it is scheduled', async ({ page }) => {
      await signIn(page);
      await payPayee(page, /Siti Rahman/);
      await type(page, '20');
      await pickDay(page, 1);
      await press(page, 'Done');
      await press(page, 'Review');
      await expect(page.getByText('New payee. We will ask you to confirm it is you.')).toBeVisible();
      await press(page, 'Schedule S$20.00');
      await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible({ timeout: 15_000 });
      await expect(page.getByText('Scheduled', { exact: true })).toHaveCount(0);
      await snap(page, '14-code-now');
      await confirm(page);
      await expect(page.getByRole('heading', { name: /^Goes on Tue/ })).toBeVisible({ timeout: 15_000 });
      await press(page, 'See upcoming payments');
      await expect(page.getByRole('button', { name: /Siti R\*\*\*/ })).toBeVisible();
    });
  });
}

test('an account number typed by hand can wait too, and a payment for today is sent as before', async ({ page }) => {
  await signIn(page);
  await press(page, 'Pay');
  await press(page, /To an account number/);
  await press(page, /Choose a bank/);
  await press(page, /DBS/);
  await page.getByLabel('Account number').fill('0123456781');
  await press(page, 'Continue');
  await page.getByLabel('Name').fill('Lim Mei Ling');
  await press(page, 'Continue');
  await type(page, '20');
  await expect(page.getByRole('button', { name: /^Today/ })).toBeVisible();
  await press(page, 'Review');
  await press(page, 'Send S$20.00');
  await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 15_000 });
});

test('a payment refused on its day is shown as not sent', async ({ page }) => {
  await signIn(page);
  await payPayee(page, /Landlord/);
  await type(page, '50');
  await pickDay(page, 1);
  await press(page, 'Done');
  await press(page, 'Review');
  await press(page, 'Schedule S$50.00');
  await expect(page.getByRole('heading', { name: /^Goes on/ })).toBeVisible({ timeout: 15_000 });
  await page.request.post(`${edge}/__refuse-scheduled?reason=funds`);
  await press(page, 'See upcoming payments');
  await press(page, /Landlord/);
  await expect(page.getByText('Nothing was sent. Your account did not have enough money.')).toBeVisible();
  await snap(page, '15-not-sent');
});

test('the same payment scheduled twice: Review says so and does not stop it', async ({ page }) => {
  await signIn(page);
  const set = async () => {
    await payPayee(page, /Landlord/);
    await type(page, '50');
    await pickDay(page, 5);
    await press(page, 'Done');
    await press(page, 'Review');
  };
  await set();
  await expect(page.getByText(/^You already have/)).toHaveCount(0);
  await press(page, 'Schedule S$50.00');
  await expect(page.getByRole('heading', { name: /^Goes on Mon/ })).toBeVisible({ timeout: 15_000 });
  await press(page, 'Done');
  await set();
  await expect(page.getByText(/^You already have S\$50\.00 to Landlord on \w{3}, \d+ \w+( \d{4})?\.$/)).toBeVisible();
  await snap(page, '16-review-already');
  await press(page, 'Schedule S$50.00');
  await expect(page.getByRole('heading', { name: /^Goes on Mon/ })).toBeVisible({ timeout: 15_000 });
});

/** Books S$50.00 to Landlord every month from the second Wednesday of next month and opens the plan. Answers that day as YYYY-MM-DD. */
async function bookMonthly(page: Page): Promise<string> {
  await payPayee(page, /Landlord/);
  await type(page, '50');
  await pickDay(page, 2);
  await press(page, /^Repeat/);
  await page.getByRole('radio', { name: 'Every month' }).click();
  await press(page, 'Done');
  await press(page, 'Done');
  await press(page, 'Review');
  await press(page, 'Schedule S$50.00');
  await expect(page.getByRole('heading', { name: /^Goes on Wed/ })).toBeVisible({ timeout: 15_000 });
  await press(page, 'See upcoming payments');
  // The plan and its first payment are one line, not two.
  await expect(page.getByRole('button', { name: /S\$50\.00/ })).toHaveCount(1);
  const plans = (await (await page.request.get('/v1/payments/standing-instructions')).json()) as { data: { nextOccurrence: number; nextRun: string; amount: { amountMinor: number } }[] };
  const plan = plans.data.find((p) => p.amount.amountMinor === 5000);
  expect(plan?.nextOccurrence).toBe(1);
  await press(page, /S\$50\.00/);
  return plan?.nextRun ?? '';
}
const sentBy = async (page: Page, date: string) => ((await (await page.request.post(`${edge}/__run-day?date=${date}`)).json()) as { sent: { amount: { amountMinor: number } }[] }).sent.map((s) => s.amount.amountMinor);

test('a plan stopped before its first day sends nothing, on that day or later', async ({ page }) => {
  await signIn(page);
  const first = await bookMonthly(page);
  await press(page, 'Stop this plan');
  await press(page, 'Stop payments');
  await expect(page.getByRole('heading', { name: 'Your payments have stopped' })).toBeVisible();
  await expect(page.getByText('Not moved')).toBeVisible();
  expect(await sentBy(page, first)).toEqual([]);
  expect(await sentBy(page, `${Number(first.slice(0, 4)) + 1}-12-31`)).toEqual([]);
});

test('a plan left alone sends its first payment on its day, and only once', async ({ page }) => {
  await signIn(page);
  const first = await bookMonthly(page);
  expect(await sentBy(page, first)).toEqual([5000]);
  expect(await sentBy(page, first)).toEqual([]);
});

test('a first payment that is skipped does not go, and a new amount holds for a first payment that waits', async ({ page }) => {
  await signIn(page);
  const skipped = await bookMonthly(page);
  await press(page, /^Skip /);
  await press(page, 'Skip this payment');
  await expect(page.getByRole('status')).toContainText('Skipped. Next payment');
  expect(await sentBy(page, skipped)).toEqual([]);
  await signIn(page);
  const first = await bookMonthly(page);
  await press(page, /^Change the amount/);
  for (let i = 0; i < 8; i++) await page.keyboard.press('Backspace');
  await page.keyboard.type('40');
  await press(page, 'Save');
  await expect(page.getByText('Saved. Each payment is now S$40.00.')).toBeVisible();
  expect(await sentBy(page, first)).toEqual([4000]);
});

test('a first payment that starts while the customer looks at the plan is not skipped or lowered, and the app says so', async ({ page }) => {
  await signIn(page);
  await bookMonthly(page).then((first) => sentBy(page, first));
  await press(page, /^Skip /);
  await press(page, 'Skip this payment');
  await expect(page.getByRole('status')).toContainText(/The payment of .* had already started, so it was not skipped\. The next payment is now /);
  await snap(page, '25-skip-too-late');
  await signIn(page);
  const first = await bookMonthly(page);
  await press(page, /^Change the amount/);
  expect(await sentBy(page, first)).toEqual([5000]);
  for (let i = 0; i < 8; i++) await page.keyboard.press('Backspace');
  await page.keyboard.type('40');
  await press(page, 'Save');
  await expect(page.getByText(/Saved\. Payments from .* on are S\$40\.00\. The one before had already started\./)).toBeVisible();
  await snap(page, '26-amount-after-start');
});

test('a repeat that ends before its first payment cannot be reviewed, and the screen says why', async ({ page }) => {
  await signIn(page);
  await payPayee(page, /Landlord/);
  await type(page, '50');
  await press(page, /^Today/);
  await press(page, /^Repeat/);
  await page.getByRole('radio', { name: 'Every week' }).click();
  await page.getByRole('radio', { name: 'On a date' }).click();
  const words = 'The end date is before the first payment. Choose a later end date.';
  await page.getByLabel('End date').fill('2020-01-01');
  await expect(page.getByText(words)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Done' })).toBeDisabled();
  await snap(page, '22-ends-too-early');
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Singapore' }).format(new Date());
  await page.getByLabel('End date').fill(today);
  await expect(page.getByText(words)).toHaveCount(0);
  await press(page, 'Done');
  // Now the first day moves past the end.
  await page.getByRole('radio', { name: /On a date/ }).click();
  await expect(page.getByText(words)).toBeVisible();
  await snap(page, '23-first-day-after-end');
  await press(page, 'Done');
  await expect(page.getByText(words)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Review' })).toBeDisabled();
  await snap(page, '24-amount-ends-too-early');
});

test('a yearly plan: every day shows its year, and a skip moves it by one year', async ({ page }) => {
  await signIn(page);
  await payPayee(page, /Landlord/);
  await type(page, '50');
  const asked = await pickDay(page, 2);
  await press(page, /^Repeat/);
  await page.getByRole('radio', { name: 'Every year' }).click();
  await press(page, 'Done');
  await press(page, 'Done');
  await press(page, 'Review');
  await expect(page.getByText('Every year, 6 payments')).toBeVisible();
  const day = asked.match(/^\w+, (\d+ \w+)/)?.[1] ?? '';
  const first = page.getByText(new RegExp(`^Wed, ${day} \\d{4}$`));
  await expect(first).toBeVisible();
  const year = Number((await first.innerText()).slice(-4));
  await snap(page, '19-review-yearly');
  await press(page, 'Schedule S$50.00');
  await expect(page.getByRole('heading', { name: `Goes on Wed, ${day} ${year}` })).toBeVisible({ timeout: 15_000 });
  await press(page, 'See upcoming payments');
  await expect(page.locator('.arow', { hasText: 'Every year' }).locator('.dtile')).toContainText(String(year));
  await snap(page, '20-upcoming-yearly');
  await press(page, /Every year, 6 payments/);
  await press(page, `Skip Wed, ${day} ${year}`);
  await press(page, 'Skip this payment');
  await expect(page.getByRole('status')).toContainText(new RegExp(`Skipped\\. Next payment \\w+, \\d+ \\w+ ${year + 1}\\.`));
  await snap(page, '21-plan-yearly-skipped');
});

test('the code sheet of a 12 x S$3,000 monthly plan shows its first day and its repeat', async ({ page }) => {
  await signIn(page);
  await payPayee(page, /Landlord/);
  await type(page, '3000');
  const day = await pickDay(page, 2);
  await press(page, /^Repeat/);
  await page.getByRole('radio', { name: 'Every month' }).click();
  for (let i = 0; i < 6; i++) await page.getByRole('button', { name: 'More', exact: true }).click();
  await press(page, 'Done');
  await press(page, 'Done');
  await press(page, 'Review');
  await expect(page.getByText('Every month, 12 payments')).toBeVisible();
  await press(page, /^Schedule S\$3,000\.00/);
  await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 15_000 });
  const sheet = page.locator('.jrows');
  await expect(sheet).toContainText('S$3,000.00');
  await expect(sheet).toContainText('Repeats');
  await expect(sheet).toContainText('Every month, 12 payments');
  await expect(sheet).toContainText('First payment');
  // The calendar names the day as the sheet does.
  await expect(sheet).toContainText(day)
});
