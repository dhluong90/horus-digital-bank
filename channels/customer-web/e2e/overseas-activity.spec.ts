import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// #658: a payment abroad takes days, so the customer opens its tracking again from Activity, also after signing in again.
// SHOTS=1 also writes each screen at 390x844, 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m6-screens');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';
const SIZES = [{ width: 390, height: 844 }, { width: 1440, height: 900 }] as const;
test.use({ deviceScaleFactor: 1 });

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [w, h] of [[390, 844], [1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(250);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  if (keep) await page.setViewportSize(keep);
}

async function logIn(page: Page) {
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

async function confirmAndPay(page: Page) {
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
}

async function startOverseas(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Overseas/ }).click();
}

async function payByBank(page: Page, settles = true) {
  await startOverseas(page);
  await page.getByRole('button', { name: /United States/ }).click();
  await page.getByLabel('Full name, as on their account').fill('Maria Gonzalez');
  await page.getByLabel('Town or city').fill('Miami');
  await page.getByLabel('Account number').fill('0012 3456 7890');
  await page.getByLabel('Bank code (SWIFT)').fill('BOFAUS3N');
  await page.getByLabel('Routing number').fill('026009593');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('radio', { name: 'Family support' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.keyboard.type('1000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await confirmAndPay(page);
  await expect(page.getByText(settles ? 'It should arrive in 1 to 3 working days' : 'Sending')).toBeVisible();
}

async function payByPayNow(page: Page, settles = true) {
  await startOverseas(page);
  await page.getByRole('button', { name: /India/ }).click();
  await page.getByRole('button', { name: /PayNow link/ }).click();
  await page.getByLabel('Mobile number').fill('+919876543210');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.keyboard.type('9000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await confirmAndPay(page);
  await expect(page.getByText(settles ? 'Arrived' : 'Sending')).toBeVisible();
}

/** Another browser with nothing kept from the first: what it shows can only come from the API. */
async function signInAgain(browser: Browser, size: { width: number; height: number }): Promise<Page> {
  const context = await browser.newContext({ viewport: size, deviceScaleFactor: 1 });
  const page = await context.newPage();
  await logIn(page);
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  return page;
}

/** A payment shows in Activity once the network has it, a moment after the code. */
async function openInFlight(page: Page, row: RegExp) {
  await expect(async () => {
    await page.getByRole('button', { name: 'Home', exact: true }).click();
    await page.getByRole('button', { name: 'Activity', exact: true }).click();
    await expect(page.getByRole('button', { name: row })).toBeVisible({ timeout: 1000 });
  }).toPass();
  await page.getByRole('button', { name: row }).click();
}

for (const size of SIZES) {
  const at = `${size.width}x${size.height}`;

  test(`bank transfer abroad: Activity, details, tracking and back, after signing in again (${at})`, async ({ page, browser }) => {
    await page.setViewportSize(size);
    await page.request.post(`${edge}/__reset`);
    await logIn(page);
    await payByBank(page);

    const again = await signInAgain(browser, size);
    const row = again.getByRole('button', { name: /Overseas bank transfer/ });
    await expect(row).toContainText('−S$1,356.20');
    await snap(again, '30-activity-bank');
    await row.click();
    await expect(again.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
    await expect(again.getByText('M*** G***')).toBeVisible();
    await expect(again.getByText('US$1,000.00')).toBeVisible();
    await expect(again.getByText(/reached|arrived|credited/i)).toHaveCount(0);
    const track = again.getByRole('button', { name: 'Track this payment' });
    await expect(track).toBeInViewport({ ratio: 1 });
    await snap(again, '31-details-bank');
    await track.click();
    await expect(again.getByRole('list', { name: 'Where it is' }).getByRole('listitem')).toHaveCount(1);
    await expect(again.getByText('M*** G***')).toBeVisible();
    await expect(again.getByText('Overseas bank transfer', { exact: true })).toBeVisible();
    await expect(again.getByText('US$1,000.00').first()).toBeVisible();
    await expect(again.getByText('S$1,356.20')).toBeVisible();
    await snap(again, '32-tracking-bank');
    await again.getByRole('button', { name: 'Back', exact: true }).click();
    await expect(track).toBeVisible();

    await page.request.post(`${edge}/__m6/advance`);
    await page.request.post(`${edge}/__m6/advance`);
    await again.getByRole('button', { name: 'Back', exact: true }).click();
    await row.click();
    await expect(again.getByRole('heading', { name: 'Credited' })).toBeVisible();
    await snap(again, '33-details-credited');
    await again.context().close();
  });

  test(`PayNow abroad: Activity, details, tracking and back, after signing in again (${at})`, async ({ page, browser }) => {
    await page.setViewportSize(size);
    await page.request.post(`${edge}/__reset`);
    await logIn(page);
    await payByPayNow(page);

    const again = await signInAgain(browser, size);
    await again.getByRole('button', { name: /Overseas PayNow/ }).click();
    await expect(again.getByRole('heading', { name: 'Arrived' })).toBeVisible();
    await expect(again.getByText('Rahul S***', { exact: true })).toBeVisible();
    await snap(again, '34-details-paynow');
    await again.getByRole('button', { name: 'Track this payment' }).click();
    await expect(again.getByRole('heading', { name: 'Arrived' })).toBeVisible();
    await expect(again.getByText('Overseas PayNow link', { exact: true })).toBeVisible();
    await expect(again.getByText('You paid')).toBeVisible();
    await snap(again, '35-tracking-paynow');
    await again.getByRole('button', { name: 'Back', exact: true }).click();
    await expect(again.getByRole('button', { name: 'Track this payment' })).toBeVisible();
    await again.context().close();
  });
}

test('a late payment abroad says we are looking into it, and nothing about why', async ({ page, browser }) => {
  await page.request.post(`${edge}/__reset`);
  await logIn(page);
  await payByBank(page);
  await page.request.post(`${edge}/__m6/late`);
  const again = await signInAgain(browser, SIZES[0]);
  await again.getByRole('button', { name: /Overseas bank transfer/ }).click();
  await expect(again.getByRole('heading', { name: 'We are looking into it' })).toBeVisible();
  await expect(again.getByText('Do not pay again. We will tell you.')).toBeVisible();
  await expect(again.getByText(/repair|unknown|hold|screen/i)).toHaveCount(0);
  await snap(again, '36-details-late');
  await again.context().close();
});

for (const [name, pay, row, shot] of [
  ['bank transfer', payByBank, /Overseas bank transfer/, 'bank'],
  ['PayNow', payByPayNow, /Overseas PayNow/, 'paynow'],
] as const) {
  test(`${name} refused by the network while its tracking is open: the page says it was not sent`, async ({ page, browser }) => {
    await page.request.post(`${edge}/__reset`);
    await page.request.post(`${edge}/__m6/slow`);
    await logIn(page);
    await pay(page, false);
    const again = await signInAgain(browser, SIZES[0]);
    await openInFlight(again, row);
    await again.getByRole('button', { name: 'Track this payment' }).click();
    await expect(again.getByRole('heading', { name: name === 'PayNow' ? 'On its way' : 'Sent', exact: true })).toBeVisible();
    await expect(again.getByText('You paid')).toBeVisible();

    await page.request.post(`${edge}/__m6/refuse`);
    await expect(again.getByRole('heading', { name: 'It was not sent' })).toBeVisible();
    await expect(again.getByText('The receiving bank could not take this payment. No money moved.')).toBeVisible();
    await expect(again.getByText(/^Sent$|On its way|You paid|Where it is|−/)).toHaveCount(0);
    await snap(again, `37-tracking-refused-${shot}`);
    await again.getByRole('button', { name: 'Back', exact: true }).click();
    await expect(again.getByRole('heading', { name: 'It was not sent' })).toBeVisible();
    await expect(again.getByRole('button', { name: 'Track this payment' })).toHaveCount(0);
    await snap(again, `38-details-refused-${shot}`);
    await again.context().close();
  });
}

test('a PayNow payment abroad that settles while its details are open has arrived', async ({ page, browser }) => {
  await page.request.post(`${edge}/__reset`);
  await page.request.post(`${edge}/__m6/slow`);
  await logIn(page);
  await payByPayNow(page, false);
  const again = await signInAgain(browser, SIZES[0]);
  await openInFlight(again, /Overseas PayNow/);
  await expect(again.getByRole('heading', { name: 'On its way' })).toBeVisible();
  await page.request.post(`${edge}/__m6/settle`);
  await expect(again.getByRole('heading', { name: 'Arrived' })).toBeVisible();
  await again.context().close();
});

test('a bank transfer abroad that came back says so when the customer comes back to the app', async ({ page, browser }) => {
  await page.request.post(`${edge}/__reset`);
  await logIn(page);
  await payByBank(page);
  const again = await signInAgain(browser, SIZES[0]);
  await again.getByRole('button', { name: /Overseas bank transfer/ }).click();
  await again.getByRole('button', { name: 'Track this payment' }).click();
  await expect(again.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  await page.request.post(`${edge}/__m6/return`);
  // A return is not pushed: the page learns of it when the customer comes back to the app.
  await expect(async () => {
    await again.evaluate(() => window.dispatchEvent(new Event('visibilitychange')));
    await expect(again.getByRole('heading', { name: 'It came back' })).toBeVisible({ timeout: 1000 });
  }).toPass();
  await expect(again.locator('.tline .now')).toHaveCount(0);
  await snap(again, '39-tracking-returned');
  await again.getByRole('button', { name: 'Back', exact: true }).click();
  await expect(again.getByRole('heading', { name: 'It came back' })).toBeVisible();
  await snap(again, '40-details-returned');
  await again.context().close();
});

for (const [name, pay, gets, title, shot] of [
  ['bank transfer', payByBank, 'US$1,000.00', 'It should arrive in 1 to 3 working days', 'bank'],
  ['PayNow', payByPayNow, '₹9,000.00', 'Arrived', 'paynow'],
] as const) {
  test(`${name}: Back from the tracking shows what they get, and no longer once it came back`, async ({ page }) => {
    await page.request.post(`${edge}/__reset`);
    await logIn(page);
    await pay(page);
    await page.getByRole('button', { name: 'Track this payment' }).click();
    await expect(page.getByText('You paid')).toBeVisible();
    await page.getByRole('button', { name: 'Back', exact: true }).click();
    await expect(page.getByText(title)).toBeVisible();
    await expect(page.getByText(gets).first()).toBeVisible();
    await expect(page.getByText(/^S\$/)).toHaveCount(0);
    await snap(page, `41-result-back-${shot}`);

    await page.request.post(`${edge}/__m6/return`);
    await expect(async () => {
      await page.evaluate(() => window.dispatchEvent(new Event('visibilitychange')));
      await expect(page.getByText('It came back')).toBeVisible({ timeout: 1000 });
    }).toPass();
    await expect(page.getByText(/^S\$\d/).first()).toBeVisible();
    await expect(page.getByText(/Arrived|reached|working days/)).toHaveCount(0);
    await snap(page, `42-result-returned-${shot}`);
  });
}

test('a late payment abroad keeps its time on one line, and its result says not to pay again', async ({ page, browser }) => {
  await page.request.post(`${edge}/__reset`);
  await logIn(page);
  await payByBank(page);
  await page.request.post(`${edge}/__m6/late`);
  await page.getByRole('button', { name: 'Track this payment' }).click();
  await expect(page.getByRole('heading', { name: 'We are looking into it' })).toBeVisible();
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await expect(page.getByText('We are looking into it')).toBeVisible();
  await expect(page.getByText('Do not pay again. We will tell you.')).toBeVisible();
  await expect(page.getByText(/working days/)).toHaveCount(0);
  await snap(page, '43-result-late');
  const again = await signInAgain(browser, SIZES[0]);
  await expect(again.getByRole('button', { name: /Overseas bank transfer/ })).toBeVisible();
  await snap(again, '44-activity-late');
  await again.context().close();
});

/** What the customer's address asks of the bank, by path. The edge allows 60 in a minute, the stream included. */
function countReads(page: Page) {
  const at: Array<{ t: number; path: string }> = [];
  page.on('request', (r) => {
    const path = new URL(r.url()).pathname;
    if (r.method() === 'GET' && path.startsWith('/v1/')) at.push({ t: Date.now(), path: path.replace(/pmt_\w+/, '{id}') });
  });
  const between = (from: number, to = Infinity) => at.filter((x) => x.t >= from && x.t < to);
  return {
    since: (from: number) => between(from).length,
    /** The most in any 60 seconds. */
    worst: () => Math.max(0, ...at.map((x) => between(x.t, x.t + 60_000).length)),
    byPath: (from = 0) => JSON.stringify(between(from).reduce<Record<string, number>>((n, x) => ({ ...n, [x.path]: (n[x.path] ?? 0) + 1 }), {})),
  };
}

test('following one payment abroad stays far below what the bank allows in a minute (#721)', async ({ page }) => {
  test.setTimeout(240_000);
  await page.request.post(`${edge}/__reset`);
  const reads = countReads(page);
  await logIn(page);
  await payByBank(page);
  const track = page.getByRole('button', { name: /^Track/ });
  await track.click();
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await page.getByRole('button', { name: /Overseas bank transfer/ }).click();
  await track.click();
  await page.request.post(`${edge}/__m6/advance`);
  await expect(page.getByRole('list', { name: 'Where it is' }).getByRole('listitem')).toHaveCount(2);
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await track.click();
  await page.request.post(`${edge}/__m6/advance`);
  await expect(page.getByRole('list', { name: 'Where it is' }).getByRole('listitem')).toHaveCount(3);
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Credited' })).toBeVisible();
  console.log(`READS journey ${reads.worst()} ${reads.byPath()}`);
  const journey = reads.worst();

  // One minute on the open page, with nothing new.
  const quiet = Date.now();
  await page.waitForTimeout(60_000);
  console.log(`READS open page ${reads.since(quiet)} ${reads.byPath(quiet)}`);
  const open = reads.since(quiet);

  // The same minute without the stream.
  await page.route('**/v1/payments/stream', (r) => r.fulfill({ status: 503, body: '' }));
  await page.reload();
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await page.getByRole('button', { name: /Overseas bank transfer/ }).click();
  await track.click();
  const down = Date.now();
  await page.waitForTimeout(60_000);
  console.log(`READS no stream ${reads.since(down)} ${reads.byPath(down)}`);
  const none = reads.since(down);

  expect(journey).toBeLessThan(45);
  expect(open).toBeLessThan(10);
  expect(none).toBeLessThan(30);
});

test('too many reads: the open payment stays on screen, and recovers by itself (#721)', async ({ page }) => {
  await page.request.post(`${edge}/__reset`);
  await logIn(page);
  await payByBank(page);
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await page.getByRole('button', { name: /Overseas bank transfer/ }).click();
  await expect(page.getByRole('button', { name: 'Track this payment' })).toBeVisible();
  const busy = /\/v1\/payments\/pmt_/;
  await page.route(busy, (r) => r.fulfill({ status: 429, headers: { 'Retry-After': '3', 'Content-Type': 'application/problem+json' }, body: JSON.stringify({ type: 'about:blank', title: 'Too Many Requests', status: 429, code: 'RATE_LIMITED' }) }));
  await page.request.post(`${edge}/__m6/advance`);
  const note = page.getByText('We could not refresh this. What you see may be a little old.');
  await expect(note).toBeVisible();
  await expect(page.getByText('US$1,000.00')).toBeVisible();
  await expect(page.getByText('We could not open this payment')).toHaveCount(0);
  await snap(page, '40-details-not-refreshed');
  await page.unroute(busy);
  await expect(page.getByRole('heading', { name: 'With another bank' })).toBeVisible({ timeout: 15_000 });
  await expect(note).toHaveCount(0);
});
