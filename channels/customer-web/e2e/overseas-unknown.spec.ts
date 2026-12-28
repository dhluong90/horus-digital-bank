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
  const keys = await orders(page, loseAnswer, neverArrives);
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await snap(page, '01-checking');
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 15_000 });
  await approve(page);
  await page.getByRole('button', { name: 'Track this payment' }).click();
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  expect(keys.length).toBeGreaterThan(1);
  expect(new Set(keys).size).toBe(1);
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
  const keys = await orders(page, loseAnswer, tooMany);
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 15_000 });
  expect(new Set(keys).size).toBe(1);
  expect((await bank(page)).made).toBe(1);
});

test('closed and opened again after the order went out: the app finds it in the list and shows that it is sent', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/no-approval`);
  await toQuote(page);
  const keys = await orders(page, loseAnswer, neverArrives, neverArrives, neverArrives);
  // The list cannot be read yet either, so the app is closed while it still does not know.
  const list = /\/v1\/payments\/accounts\/[^/]+\/activity/;
  await page.route(list, (route) => route.abort('connectionreset'));
  await page.getByRole('button', { name: 'Continue' }).click();
  await onlyChecking(page);
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await openOverseas(page);
  await onlyChecking(page);
  await page.unroute(list);
  await expect(page.getByText('It should arrive in 1 to 3 working days')).toBeVisible({ timeout: 15_000 });
  await snap(page, '02-found-after-reopening');
  await page.getByRole('button', { name: 'Track this payment' }).click();
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  expect(new Set(keys).size).toBe(1);
  expect(await bank(page)).toEqual({ made: 1, sent: 1 });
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
  await snap(page, '03-certain-not-sent');
  expect(await bank(page)).toEqual({ made: 0, sent: 0 });
  await page.getByRole('button', { name: 'Get a new rate' }).click();
  await expect(page.getByRole('heading', { name: 'Where is it going?' })).toBeVisible();
  // Known by now, so it is not asked about again.
  await page.reload();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await openOverseas(page);
  await expect(page.getByRole('heading', { name: 'Where is it going?' })).toBeVisible();
});
