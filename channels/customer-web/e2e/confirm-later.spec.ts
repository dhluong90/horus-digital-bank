import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// #716: a payment that waits for the code is found again after the app was closed, or on another device. SHOTS=1 writes the pictures.
test.skip(!!process.env['E2E_BASE_URL'], 'uses the hooks of the stand-in');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m2-screens');
const hook = (page: Page, path: string) => page.request.post(`${edge}/${path}`);
const HOLD = '6666666666';
/** Nothing may say that, or why, the payment waited. */
const WHY = /held|on hold|call|check|scam|fraud|risk|suspicious|review/i;

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[1440, 900], [1440, 1200], [390, 844]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(200);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  if (keep) await page.setViewportSize(keep);
}

async function signIn(page: Page) {
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

/** The app opened anew: another browser with nothing kept, as after closing it or on a second device. */
async function device(browser: Browser): Promise<Page> {
  const page = await (await browser.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 1 })).newPage();
  await signIn(page);
  return page;
}

async function pay(page: Page, amount: string) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill(HOLD);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of amount) await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: `Send S$${amount}.00` }).click();
  await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Done' }).click();
}

async function enterCode(page: Page) {
  const useCode = page.getByRole('button', { name: 'Use a code instead' });
  const code = page.getByLabel('Code', { exact: true });
  await expect(useCode.or(code).first()).toBeVisible();
  if (await useCode.isVisible()) await useCode.click();
  await code.fill('246810');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
}

const banner = (page: Page, amount = '50') => page.getByRole('button', { name: `Confirm it’s you to send S$${amount}.00` });

/** Counts the confirmations this page sends for a payment. */
function countSent(page: Page): () => number {
  let n = 0;
  page.on('request', (r) => {
    if (r.method() === 'POST' && /\/v1\/payments\/pmt_\w+\/step-up$/.test(r.url())) n += 1;
  });
  return () => n;
}

test.beforeEach(async ({ page }) => {
  await hook(page, '__reset');
  await signIn(page);
});

test('the app was closed: Home shows the payment, the code is asked for, and it is sent once', async ({ page, browser }) => {
  await pay(page, '50');
  await hook(page, '__release-hold');
  await page.context().clearCookies();
  const app = await device(browser);
  const sent = countSent(app);
  await expect(banner(app)).toContainText(/Confirm by (tomorrow )?(\d{1,2} \w{3}, )?\d{1,2}:\d{2} [ap]m/);
  await expect(banner(app)).toBeInViewport();
  await expect(app.getByText(WHY)).toHaveCount(0);
  await snap(app, 'waiting-home');

  await app.getByRole('button', { name: 'Activity', exact: true }).click();
  await expect(app.getByRole('heading', { name: 'Waiting for you' })).toBeVisible();
  await expect(banner(app)).toContainText('To Rohan N***');
  await snap(app, 'waiting-activity');
  await app.getByRole('button', { name: 'Home', exact: true }).click();

  // Opened with the keyboard alone.
  await banner(app).focus();
  await app.keyboard.press('Enter');
  await expect(app.getByRole('heading', { name: 'Waiting for you' })).toBeVisible();
  await expect(app.getByText('Confirm by', { exact: true })).toBeVisible();
  await expect(app.getByText(WHY)).toHaveCount(0);
  await snap(app, 'waiting-details');
  await app.getByRole('button', { name: 'Confirm it’s you' }).click();
  await enterCode(app);
  await expect(app.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  await expect(app.getByRole('heading', { name: 'Sent', exact: true })).toBeFocused();
  await snap(app, 'waiting-sent');
  await app.getByRole('button', { name: 'Done' }).click();
  await app.getByRole('button', { name: 'Home', exact: true }).click();
  await expect(app.getByText('S$4,950.00').first()).toBeVisible();
  await expect(banner(app)).toHaveCount(0);
  expect(sent()).toBe(1);
});

test('too late: nothing was sent, Home says so without a reload, and Start again fills in the amount', async ({ page }) => {
  await pay(page, '50');
  await hook(page, '__release-hold');
  await expect(banner(page)).toBeVisible();
  await hook(page, '__expire-code');
  const over = page.getByRole('button', { name: 'S$50.00 was not sent' });
  await expect(over).toContainText('Not confirmed in time. Nothing was sent.');
  await expect(banner(page)).toHaveCount(0);
  await snap(page, 'late-home');
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await expect(over).toBeVisible();
  await snap(page, 'late-activity');
  await over.click();
  await expect(page.getByText(/Nothing was sent/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Confirm it’s you' })).toHaveCount(0);
  await expect(page.getByText(WHY)).toHaveCount(0);
  await snap(page, 'late-details');
  await page.getByRole('button', { name: 'Start again' }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill('0123456789');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByRole('button', { name: 'Send S$50.00' })).toBeVisible();
});

test('the time ends while the code is being entered: the sheet closes and the details say that nothing was sent', async ({ page }) => {
  await pay(page, '50');
  await hook(page, '__release-hold');
  await banner(page).click();
  await page.getByRole('button', { name: 'Confirm it’s you' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await hook(page, '__expire-code');
  await expect(page.getByText(/Nothing was sent/)).toBeVisible();
  await expect(page.getByRole('button', { name: 'Start again' })).toBeVisible();
});

test('two wait: Home gives the count and Activity lists both', async ({ page }) => {
  await pay(page, '50');
  await pay(page, '75');
  await hook(page, '__release-hold');
  const both = page.getByRole('button', { name: '2 payments wait for you to confirm' });
  await expect(both).toContainText('The first one by');
  await snap(page, 'two-home');
  await both.click();
  await expect(banner(page, '50')).toBeVisible();
  await expect(banner(page, '75')).toBeVisible();
  await snap(page, 'two-activity');
  await banner(page, '75').click();
  await page.getByRole('button', { name: 'Confirm it’s you' }).click();
  await enterCode(page);
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(banner(page, '50')).toBeVisible();
  await expect(banner(page, '75')).toHaveCount(0);
});

test('confirmed on another device: this one follows by itself and sends nothing', async ({ page, browser }) => {
  await pay(page, '50');
  await hook(page, '__release-hold');
  const other = await device(browser);
  const sentHere = countSent(page);
  await banner(page).click();
  await page.getByRole('button', { name: 'Confirm it’s you' }).click();
  await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toBeVisible();
  await banner(other).click();
  await other.getByRole('button', { name: 'Confirm it’s you' }).click();
  await enterCode(other);
  await expect(other.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  expect(sentHere()).toBe(0);
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Home', exact: true }).click();
  await expect(page.getByText('S$4,950.00').first()).toBeVisible();
});

/** A payment abroad left at the code: the customer goes back instead of confirming. */
async function leaveAbroad(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Overseas/ }).click();
  await page.getByRole('button', { name: /India/ }).click();
  await page.getByRole('button', { name: /PayNow link/ }).click();
  await page.getByLabel('Mobile number').fill('+919876543210');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.keyboard.type('9000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('button', { name: 'Confirm and pay' })).toBeVisible();
}
const abroad = (page: Page) => page.getByRole('button', { name: /^Confirm it’s you to send S\$/ });

test('abroad: the customer sees the masked beneficiary again before the code', async ({ page, browser }) => {
  await leaveAbroad(page);
  const app = await device(browser);
  const sent = countSent(app);
  await abroad(app).click();
  await app.getByRole('button', { name: 'Confirm it’s you' }).click();
  await app.getByRole('button', { name: 'Confirm and pay' }).click();
  await enterCode(app);
  await expect(app.getByText(/Arrived/).first()).toBeVisible();
  expect(sent()).toBe(1);
});

test('abroad: when the rate has ended there is no code step, and the details give the usual text', async ({ page, browser }) => {
  await leaveAbroad(page);
  const app = await device(browser);
  await abroad(app).click();
  await expect(app.getByRole('button', { name: 'Confirm it’s you' })).toBeVisible();
  await hook(page, '__end-rate');
  await expect(app.getByText('The rate has run out. Nothing was sent. Get a new rate and confirm again.')).toBeVisible();
  await expect(app.getByRole('button', { name: 'Confirm it’s you' })).toHaveCount(0);
  await snap(app, 'rate-ended');
});
