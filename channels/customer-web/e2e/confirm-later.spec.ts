import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// #716: a payment that waits for the code is found again after the app was closed, or on another device. SHOTS=1 writes the pictures.
test.skip(!!process.env['E2E_BASE_URL'], 'uses the hooks of the stand-in');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m2-screens');
const hook = (page: Page, path: string) => page.request.post(`${edge}/${path}`);
const CALL = '6666666666';
const CHECK = '3333333333';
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

async function send(page: Page, amount: string, account: string) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill(account);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of amount) await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: `Send S$${amount}.00` }).click();
}

/** Pays, and the bank holds the payment for a call. */
async function pay(page: Page, amount: string) {
  await send(page, amount, CALL);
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

const banner = (page: Page, amount = '50') => page.getByRole('button', { name: new RegExp(`^Confirm (it’s you to send )?S\\$${amount}\\.00`) });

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
  await expect(over).toContainText('The time to confirm has passed.');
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

/** Everything the customer can read or hear on the screens of a waiting payment, from Home to the end, with the times left out. */
async function readAll(page: Page, browser: Browser, account: string, end: 'confirm' | 'late'): Promise<string[]> {
  await hook(page, '__reset');
  await signIn(page);
  await send(page, '50', account);
  // Held for a check nothing is said, so the customer closes the app on the sending screen.
  if (account === CALL) await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible();
  else await expect(page.getByText('Moving S$50.00')).toBeVisible();
  await page.waitForTimeout(800); // the stand-in decides after a moment
  await page.goto('about:blank');
  await hook(page, '__release-hold');
  const app = await device(browser);
  const seen: string[] = [];
  const read = async () => {
    await app.waitForTimeout(400);
    expect(await app.getByText(WHY).count(), 'nothing says that or why it waited').toBe(await app.getByText('Checking your payment').count());
    seen.push((await app.locator('body').ariaSnapshot()).replace(/\d{1,2}:\d{2} [ap]m/g, 'TIME').replace(/tomorrow TIME/g, 'TIME'));
  };
  await expect(banner(app)).toBeVisible();
  await read();
  await app.getByRole('button', { name: 'Activity', exact: true }).click();
  await expect(app.getByRole('heading', { name: 'Waiting for you' })).toBeVisible();
  await read();
  await banner(app).click();
  await expect(app.getByRole('button', { name: 'Confirm it’s you' })).toBeVisible();
  await read();
  if (end === 'late') {
    await hook(page, '__expire-code');
    await expect(app.getByRole('button', { name: 'Start again' })).toBeVisible();
    await read();
    await app.getByRole('button', { name: 'Done' }).click();
    await expect(app.getByText('The time to confirm has passed.')).toBeVisible();
    await read();
  } else {
    await app.getByRole('button', { name: 'Confirm it’s you' }).click();
    await expect(app.getByRole('button', { name: 'Use a code instead' }).or(app.getByLabel('Code', { exact: true })).first()).toBeVisible();
    await read();
    await enterCode(app);
    await expect(app.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
    await read();
  }
  await app.context().close();
  return seen;
}

for (const end of ['confirm', 'late'] as const) {
  test(`held for a check looks exactly like held for a call once it waits for the code (${end})`, async ({ page, browser }) => {
    const call = await readAll(page, browser, CALL, end);
    const check = await readAll(page, browser, CHECK, end);
    expect(call).toHaveLength(5);
    expect(check).toEqual(call);
  });
}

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
const abroad = (page: Page) => page.getByRole('button', { name: /^Confirm (it’s you to send )?S\$/ });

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
  await expect(app.getByText('The rate has run out. Nothing was sent. Start again to get a new rate.')).toBeVisible();
  await expect(app.getByRole('button', { name: 'Confirm it’s you' })).toHaveCount(0);
  await snap(app, 'rate-ended');
  // The form for a new one: the amount they were to get is filled in once the same country is chosen.
  await app.getByRole('button', { name: 'Start again' }).click();
  await app.getByRole('button', { name: /India/ }).click();
  await app.getByRole('button', { name: /PayNow link/ }).click();
  await app.getByLabel('Mobile number').fill('+919876543210');
  await app.getByRole('button', { name: 'Continue' }).click();
  await app.getByRole('button', { name: 'Continue' }).click();
  await expect(app.getByText(/9,000/).first()).toBeVisible();
  await app.getByRole('button', { name: 'Get my rate' }).click();
  await expect(app.getByRole('button', { name: 'Continue' })).toBeVisible();
});

/** Pays a saved payee and leaves at the code. */
async function leaveSaved(page: Page, payee: RegExp, amount: string) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Saved payees/ }).click();
  await page.getByRole('button', { name: payee }).first().click();
  await page.getByRole('button', { name: 'Pay', exact: true }).first().click();
  const next = page.getByRole('button', { name: 'Continue' });
  await expect(next.or(page.getByRole('button', { name: 'Review' })).first()).toBeVisible();
  if (await next.isVisible()) await next.click();
  for (const d of amount) await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: /^(Send|Pay) S\$/ }).click();
  await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible();
  await page.goto('about:blank');
}

test('Start again fills in a saved payee and the amount', async ({ page, browser }) => {
  await leaveSaved(page, /Landlord/, '3000');
  const app = await device(browser);
  await expect(app.getByRole('button', { name: /^Confirm/ })).toBeVisible();
  await hook(page, '__expire-code');
  await app.getByRole('button', { name: 'S$3,000.00 was not sent' }).click();
  await app.getByRole('button', { name: 'Start again' }).click();
  await expect(app.getByText('Landlord').first()).toBeVisible();
  const next = app.getByRole('button', { name: 'Continue' });
  await expect(next.or(app.getByRole('button', { name: 'Review' })).first()).toBeVisible();
  if (await next.isVisible()) await next.click();
  await expect(app.getByText(/3,000/).first()).toBeVisible();
  await expect(app.getByRole('button', { name: 'Review' })).toBeEnabled();
});

test('the news of a payment not sent leaves Home once its details were opened, and stays in Activity', async ({ page }) => {
  await pay(page, '50');
  await hook(page, '__release-hold');
  await expect(banner(page)).toBeVisible();
  await hook(page, '__expire-code');
  const over = page.getByRole('button', { name: 'S$50.00 was not sent' });
  await over.click();
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await expect(over).toBeVisible();
  await page.getByRole('button', { name: 'Home', exact: true }).click();
  await page.waitForTimeout(800);
  await expect(over).toHaveCount(0);
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await page.waitForTimeout(800);
  await expect(over).toHaveCount(0);
  const kept = () => page.evaluate(() => Object.entries(localStorage).map(([k, v]) => (k === 'session-started' ? `${k} ${/^\d+$/.test(v) ? 'time' : v}` : v)).sort().join(' '));
  expect(await kept()).toMatch(/^session-started time \{"pmt_\w+":\d+\}$/); // the time of the log-in, and which news was read
  // Read news does not come back at the next sign-in.
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: /^(Sign|Log) out$/ }).click();
  await signIn(page);
  await page.waitForTimeout(800);
  await expect(over).toHaveCount(0);
  // One that waits is never hidden this way.
  await pay(page, '75');
  await hook(page, '__release-hold');
  await expect(banner(page, '75')).toBeVisible();
});

test('too many wrong codes: the details do not say that the time has passed', async ({ page }) => {
  await pay(page, '50');
  await hook(page, '__release-hold');
  await banner(page).click();
  await expect(page.getByRole('button', { name: 'Confirm it’s you' })).toBeVisible();
  await hook(page, '__expire-code?codes=1');
  await expect(page.getByText('It was not confirmed. Nothing was sent.')).toBeVisible();
  await expect(page.getByText(/The time to confirm has passed/)).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Start again' })).toBeVisible();
});

test('a payment from another account is listed under that account', async ({ page }) => {
  await pay(page, '50');
  await pay(page, '75');
  await page.request.post(`${edge}/__release-hold?savings=75`);
  await page.getByRole('button', { name: '2 payments wait for you to confirm' }).click();
  await expect(banner(page, '50')).toBeVisible();
  await expect(banner(page, '75')).toHaveCount(0);
  await snap(page, 'two-accounts');
  await page.getByRole('button', { name: '1 payment waiting in Savings' }).click();
  await expect(banner(page, '75')).toBeVisible();
  await expect(banner(page, '50')).toHaveCount(0);
});

for (const [minutes, name] of [[240, 'after its time limit'], [10, 'before its time limit'], [0, 'at a time the bank does not tell']] as const) {
  test(`this phone was set up too recently and can confirm ${name}: it says so, and the payment keeps waiting`, async ({ page, browser }) => {
    await pay(page, '50');
    await hook(page, '__release-hold');
    const app = await device(browser);
    await hook(page, `__phone-new?minutes=${minutes}`);
    await banner(app).click();
    await app.getByRole('button', { name: 'Confirm it’s you' }).click();
    await enterCode(app);
    await expect(app.getByRole('heading', { name: 'You cannot confirm on this phone yet' })).toBeVisible();
    await expect(app.getByText(/This phone can confirm payments from .*\d{1,2}:\d{2} [ap]m\./)).toHaveCount(minutes ? 1 : 0);
    await expect(app.getByText(/To send this one, confirm by .* on the phone you started it from\./)).toHaveCount(minutes === 10 ? 0 : 1);
    await expect(app.getByText(/new phone|security|risk|wrong|attempt/i)).toHaveCount(0);
    await expect(app.getByRole('button', { name: 'Start again' })).toHaveCount(0);
    await snap(app, `phone-${minutes}`);
    await app.getByRole('button', { name: 'Done' }).click();
    await app.getByRole('button', { name: 'Home', exact: true }).click();
    await expect(banner(app)).toBeVisible();
    await app.context().close();
  });
}

test('a long name and a large amount stay whole on Home and in Activity (#716)', async ({ page }) => {
  const by = new Date(Date.now() + 3_600_000).toISOString();
  await page.route('**/v1/payments/held', (r) => r.fulfill({ json: { data: [], toConfirm: [{ paymentId: `pmt_${'1'.padStart(26, '0')}`, type: 'FAST_TRANSFER', fromAccountId: '100-200001-1', amount: { currency: 'SGD', amountMinor: 1234567800 }, createdAt: by, confirmBy: by, state: 'WAITING', payeeNameMasked: 'Wolfeschlegelsteinhausenbergerdorffwelche***' }] } }));
  await page.reload();
  const one = page.getByRole('button', { name: /12,345,678\.00/ });
  const whole = async () => {
    await expect(one).toBeVisible();
    // No text of it is wider than its box, and nothing leaves the row.
    expect(await one.evaluate((b) => [...b.querySelectorAll('*')].every((e) => !(e instanceof HTMLElement) || e.scrollWidth <= e.clientWidth + 1 || getComputedStyle(e).display === 'inline') && b.scrollWidth <= b.clientWidth + 1)).toBe(true);
  };
  await whole();
  await snap(page, 'long-name-home');
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await whole();
  await snap(page, 'long-name-activity');
});

test('the bank cannot log the customer out: nothing is shown, a reload goes on with it, then the log-in page (#716)', async ({ page }) => {
  let busy = true;
  await page.route('**/v1/sessions/current', (r) => (busy ? r.fulfill({ status: 503, contentType: 'application/problem+json', body: '{"status":503}' }) : r.continue()));
  let reads = 0;
  await page.getByRole('button', { name: 'Profile' }).or(page.getByRole('button', { name: 'Open your profile' })).first().click();
  await page.getByRole('button', { name: 'Log out' }).click();
  page.on('request', (r) => { if (r.url().includes('/v1/home')) reads += 1; });
  const notYet = page.getByRole('heading', { name: 'We could not log you out yet' });
  const clean = async () => {
    await expect(notYet).toBeVisible();
    await expect(page.getByText(/Satish|S\$/)).toHaveCount(0);
    await expect(page.getByRole('button', { name: 'Log in' })).toHaveCount(0);
    await expect(page.getByRole('navigation')).toHaveCount(0);
  };
  await clean();
  await snap(page, 'logout-not-yet');
  await page.reload();
  await clean();
  expect(reads).toBe(0);
  busy = false;
  await page.getByRole('button', { name: 'Try again' }).click();
  await expect(page.getByRole('button', { name: 'Log in' })).toBeVisible();
  await expect(page.getByText(/session has ended/i)).toHaveCount(0);
  await page.reload();
  await expect(page.getByRole('button', { name: 'Log in' })).toBeVisible();
});
