import { expect, test, type Page, type Route } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// A payment abroad whose answer is lost: until the app knows what became of it, it offers no new rate and sends nothing under another
// key, so the customer cannot pay twice. OVERSEAS_SHOTS=<folder> also writes each state at 390x844, 1440x900 and 1440x1200.
const out = process.env['OVERSEAS_SHOTS'];
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';
const CHECKING = 'We are checking your payment';

async function snap(page: Page, name: string) {
  if (!out) return;
  mkdirSync(out, { recursive: true });
  const keep = page.viewportSize();
  for (const [width, height] of [[390, 844], [1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width, height });
    await page.waitForTimeout(150);
    await page.screenshot({ path: resolve(out, `${width}x${height}-${name}.png`) });
  }
  if (keep) await page.setViewportSize(keep);
}

async function signIn(page: Page) {
  await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}
async function openOverseas(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Overseas/ }).click();
}
async function toQuote(page: Page) {
  await openOverseas(page);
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
  await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible();
}
/** The order reaches the bank and its answer is lost on the way back. */
const loseAnswer = async (route: Route) => {
  await route.fetch();
  await route.abort('connectionreset');
};
const neverArrives = (route: Route) => route.abort('connectionreset');
/** Handles try n of the order with the n-th step, and lets the rest through. Answers the keys of every try. */
async function orders(page: Page, ...steps: ((route: Route) => Promise<void>)[]): Promise<string[]> {
  const keys: string[] = [];
  await page.route(/\/v1\/payments$/, async (route) => {
    if (route.request().method() !== 'POST') return route.continue();
    keys.push(route.request().headers()['idempotency-key'] ?? '');
    return (steps[keys.length - 1] ?? ((r: Route) => r.continue()))(route);
  });
  return keys;
}
const bank = async (page: Page) => (await (await page.request.get(`${edge}/__m6/orders`)).json()) as { made: number; sent: number };
/** Nothing on the screen can start a second payment. */
async function onlyChecking(page: Page) {
  await expect(page.getByRole('heading', { name: CHECKING })).toBeVisible();
  await expect(page.getByRole('button')).toHaveText(['Back to home']);
  await expect(page.getByText(/Nothing was sent|not sent/i)).toHaveCount(0);
}
async function approve(page: Page) {
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('It should arrive in 1 to 3 working days')).toBeVisible();
}

test('the order went through and its answer is lost: the app finds it under the same key, and it is paid once', async ({ page }) => {
  await signIn(page);
  await toQuote(page);
  const keys = await orders(page, loseAnswer);
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await snap(page, '01-checking');
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 15_000 });
  await approve(page);
  await page.getByRole('button', { name: 'Track this payment' }).click();
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  // The bank said that it has the order, so it was not sent again.
  expect(keys).toHaveLength(1);
  expect(await bank(page)).toEqual({ made: 1, sent: 1 });
});

test('the order never arrives: the app asks again under the same key, and it is paid once', async ({ page }) => {
  await signIn(page);
  await toQuote(page);
  const keys = await orders(page, neverArrives, neverArrives);
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 15_000 });
  await approve(page);
  expect(new Set(keys).size).toBe(1);
  expect(await bank(page)).toEqual({ made: 1, sent: 1 });
});

test('too many tries while it is checking: it waits and asks again under the same key', async ({ page }) => {
  await signIn(page);
  await toQuote(page);
  const tooMany = (route: Route) => route.fulfill({ status: 429, contentType: 'application/problem+json', headers: { 'Retry-After': '1' }, body: JSON.stringify({ status: 429, code: 'RATE_LIMITED', title: 'Too many requests' }) });
  const keys = await orders(page, neverArrives, tooMany);
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 15_000 });
  expect(new Set(keys).size).toBe(1);
  expect((await bank(page)).made).toBe(1);
});

const READ = /\/v1\/payments\/requests\/[^/]+$/;
const reopen = async (page: Page) => {
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await openOverseas(page);
};
const minutesAgo = (n: number) => new Date(Date.now() - n * 60_000).toISOString();
/** As if the order had been sent that long ago. */
const age = (page: Page, minutes: number) =>
  page.evaluate(([startedAt, overAt]) => {
    const key = Object.keys(localStorage).find((k) => k.startsWith('open-order:'))!;
    localStorage.setItem(key, JSON.stringify({ ...JSON.parse(localStorage.getItem(key)!), startedAt, overAt }));
  }, [minutesAgo(minutes), minutesAgo(minutes - 2)] as const);
const answer = (status: number, body: object) => (route: Route) => route.fulfill({ status, contentType: 'application/json', headers: { Date: new Date().toUTCString() }, body: JSON.stringify(body) });

test('closed and opened again: an order that waits for the customer is found, and says that nothing was sent yet', async ({ page }) => {
  await signIn(page);
  await toQuote(page);
  await orders(page, loseAnswer);
  await page.route(READ, (route) => route.abort('connectionreset'));
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByText('We cannot reach the bank right now, so we do not know yet if it was sent. We keep trying while this is open.')).toBeVisible({ timeout: 10_000 });
  await onlyChecking(page);
  await snap(page, '02-unreached');
  // What is kept on the device names neither the payee nor the amount.
  const stored = await page.evaluate(() => JSON.stringify({ ...localStorage }));
  expect(stored).toContain('open-order:');
  expect(stored).not.toMatch(/Maria|Miami|7890|BOFA|amountMinor|100-200001-1/);
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await expect(page.getByRole('button', { name: /Overseas/ })).toContainText(CHECKING);
  await snap(page, '03-pay-row');
  await page.unroute(READ);
  await page.getByRole('button', { name: /Overseas/ }).click();
  await expect(page.getByText('We found your payment. Nothing has been sent yet. Check who gets it, then confirm to send it once.')).toBeVisible({ timeout: 10_000 });
  await snap(page, '04-found-waiting');
  await approve(page);
  expect(await bank(page)).toEqual({ made: 1, sent: 1 });
});

test('closed and opened again: an order that was sent is found without the list of payments', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/no-approval`);
  await toQuote(page);
  await orders(page, loseAnswer);
  await page.route(READ, (route) => route.abort('connectionreset'));
  await page.route(/\/activity/, answer(200, { data: [], page: { hasMore: false } }));
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  // The note outlives the session: the same customer gets the check back after the next sign-in.
  await page.getByRole('button', { name: 'Back to home' }).click();
  await page.getByRole('button', { name: 'Profile', exact: true }).click();
  await page.getByRole('button', { name: 'Log out' }).click();
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await page.unroute(READ);
  await openOverseas(page);
  await expect(page.getByText('Your payment was sent', { exact: true })).toBeVisible({ timeout: 15_000 });
  await snap(page, '05-found-sent');
  expect(await bank(page)).toEqual({ made: 1, sent: 1 });
});

for (const [what, status, body] of [
  ['still being taken in', 200, { state: 'IN_PROGRESS' }],
  ['not readable (503)', 503, { status: 503, code: 'SERVICE_UNAVAILABLE' }],
  ['not allowed (403)', 403, { status: 403, code: 'FORBIDDEN' }],
] as const) {
  test(`long after the rate ran out, an order that is ${what} is never called not sent`, async ({ page }) => {
    await signIn(page);
    await toQuote(page);
    await orders(page, neverArrives);
    await page.route(READ, answer(status, body));
    await page.getByRole('button', { name: 'Continue' }).click();
    await onlyChecking(page);
    await age(page, 10);
    await reopen(page);
    await expect(page.getByText('Started', { exact: true })).toBeVisible({ timeout: 10_000 });
    await onlyChecking(page);
    if (status === 503) {
      await expect(page.getByText('We keep trying while this is open. If you need to know today, contact us.', { exact: false })).toBeVisible();
      await snap(page, '09-unreached-long');
    }
    if (status === 200) {
      await expect(page.getByText('We still do not know if it was sent.', { exact: false })).toBeVisible();
      await snap(page, '06-long');
    }
  });
}

test('when the note cannot be written safely, the order does not go out', async ({ page }) => {
  await signIn(page);
  await toQuote(page);
  await page.evaluate(() => { crypto.subtle.digest = () => Promise.reject(new Error('no hash here')); });
  const keys = await orders(page);
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByText('The payment was not sent and no money moved.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Get a new rate' })).toBeVisible();
  expect(keys).toHaveLength(0);
  expect(await bank(page)).toEqual({ made: 0, sent: 0 });
});

test("another customer's open order is not asked about, and does not stand in the way", async ({ page }) => {
  await signIn(page);
  let asked = 0;
  await page.route(READ, (route) => { asked++; return route.continue(); });
  await page.evaluate(() => {
    const at = new Date().toISOString();
    localStorage.setItem('open-order:k9', JSON.stringify({ requestKey: 'k9', form: 'overseas', route: 'SWIFT', startedAt: at, overAt: at, owner: 'a'.repeat(64) }));
  });
  await toQuote(page);
  await page.getByRole('button', { name: 'Continue' }).click();
  await approve(page);
  expect(asked).toBe(0);
  expect(await page.evaluate(() => localStorage.getItem('open-order:k9'))).not.toBeNull();
});

test('still not known after seven days: the app says so once, and Overseas opens as usual after that', async ({ page }) => {
  await signIn(page);
  await toQuote(page);
  await orders(page, neverArrives);
  await page.route(READ, answer(200, { state: 'IN_PROGRESS' }));
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await age(page, 7 * 24 * 60 + 1);
  await reopen(page);
  const title = page.getByRole('heading', { name: 'We could not find out what happened' });
  await expect(title).toBeVisible({ timeout: 10_000 });
  await expect(page.getByText('Started', { exact: true })).toBeVisible();
  await snap(page, '07-gave-up');
  // Closing the app does not skip it.
  await reopen(page);
  await expect(title).toBeVisible({ timeout: 10_000 });
  await page.getByRole('button', { name: 'Open Activity' }).click();
  await expect(page.getByRole('heading', { name: 'Activity' })).toBeVisible();
  await openOverseas(page);
  await expect(page.getByRole('heading', { name: 'Where is it going?' })).toBeVisible();
});

test('closed and opened again after an order that never arrived: a new rate only once the old one has run out', async ({ page }) => {
  test.setTimeout(90_000);
  await signIn(page);
  await page.request.post(`${edge}/__m6/hold?seconds=8`);
  await toQuote(page);
  await orders(page, ...Array.from({ length: 20 }, () => neverArrives));
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await openOverseas(page);
  await onlyChecking(page);
  await expect(page.getByRole('heading', { name: 'It was not sent' })).toBeVisible({ timeout: 45_000 });
  await snap(page, '08-not-sent');
  expect(await bank(page)).toEqual({ made: 0, sent: 0 });
  await page.getByRole('button', { name: 'Start again' }).click();
  await expect(page.getByRole('heading', { name: 'Where is it going?' })).toBeVisible();
  // Known by now, so it is not asked about again.
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await openOverseas(page);
  await expect(page.getByRole('heading', { name: 'Where is it going?' })).toBeVisible();
});
