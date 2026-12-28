import { expect, test, type Page } from '@playwright/test';

// #792: to read the code the customer leaves the app and comes back. The code page, what was typed and the one request for a code stay.
test.skip(!!process.env['E2E_BASE_URL'], 'uses the hooks of the stand-in');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';
const CALL = '6666666666';
const hook = (page: Page, path: string) => page.request.post(`${edge}/${path}`);
const banner = (page: Page, amount = '50') => page.getByRole('button', { name: new RegExp(`^Confirm (it’s you to send )?S\\$${amount}\\.00`) });

async function signIn(page: Page) {
  await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

async function payNowToIndia(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Overseas/ }).click();
  await page.getByRole('button', { name: /India/ }).click();
  await page.getByRole('button', { name: /PayNow link/ }).click();
  await page.getByLabel('Mobile number').fill('+919876543210');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('Rahul S***');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.keyboard.type('5000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible();
  await page.getByRole('button', { name: 'Continue' }).click();
}

/** Pays an account that the bank holds for a call; it is let go later and then waits for the code. */
async function payHeld(page: Page, amount: string) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /To an account number/ }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill(CALL);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill('Rohan Nair');
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of amount) await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  await page.getByRole('button', { name: `Send S$${amount}.00` }).click();
  await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Done' }).click();
}

/** Every start of a confirmation, and every read of a payment, this page makes. */
function watch(page: Page) {
  const seen = { starts: 0, reads: 0 };
  page.on('request', (r) => {
    if (r.method() === 'POST' && /\/v1\/payments\/step-ups$/.test(r.url())) seen.starts += 1;
    if (r.method() === 'GET' && /\/v1\/payments\/pmt_\w+$/.test(r.url())) seen.reads += 1;
  });
  return seen;
}

/** The reads are slow, so the page is seen while it reads. */
async function slowReads(page: Page) {
  await page.route(/\/v1\/payments\/pmt_\w+$/, async (route) => {
    if (route.request().method() !== 'GET') return route.fallback();
    await new Promise((r) => setTimeout(r, 1500));
    return route.fallback();
  });
}

/** The app goes to the background and comes back. */
async function leaveAndReturn(page: Page) {
  for (const state of ['hidden', 'visible'] as const) {
    await page.evaluate((s) => {
      Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => s });
      document.dispatchEvent(new Event('visibilitychange', { bubbles: true }));
      window.dispatchEvent(new Event(s === 'visible' ? 'focus' : 'blur'));
    }, state);
  }
}

async function typeHalf(page: Page) {
  const field = page.getByLabel('Code', { exact: true });
  const useCode = page.getByRole('button', { name: 'Use a code instead' });
  await expect(useCode.or(field).first()).toBeVisible();
  if (await useCode.isVisible()) await useCode.click();
  await field.fill(code.slice(0, 3));
  return field;
}

async function keptOver(page: Page, seen: { starts: number; reads: number }, field: ReturnType<Page['getByLabel']>) {
  await slowReads(page);
  const before = seen.reads;
  await leaveAndReturn(page);
  await expect.poll(() => seen.reads, { timeout: 5000 }).toBeGreaterThan(before);
  // While it reads, and after: the same page, the same digits, no new request for a code.
  await expect(page.getByRole('heading', { name: 'Getting your payment ready' })).toHaveCount(0);
  await expect(field).toHaveValue(code.slice(0, 3));
  await page.waitForTimeout(2000);
  await expect(field).toHaveValue(code.slice(0, 3));
  expect(seen.starts).toBe(1);
  await field.fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
}

test('abroad: leaving for the message with the code and coming back keeps the code page and one request for a code', async ({ page }) => {
  await signIn(page);
  await payNowToIndia(page);
  const seen = watch(page);
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  const field = await typeHalf(page);
  expect(seen.starts).toBe(1);
  await keptOver(page, seen, field);
  await expect(page.getByRole('heading', { name: 'Sending', exact: true }).or(page.getByText(/Arrived|reached|on its way|on the way/i).first()).first()).toBeVisible({ timeout: 15_000 });
  expect(seen.starts).toBe(1);
});

test('at home: a payment found again on Home keeps the code page over leaving and coming back, with one request for a code', async ({ page }) => {
  await signIn(page);
  await payHeld(page, '50');
  await hook(page, '__release-hold');
  await expect(banner(page)).toBeVisible({ timeout: 40_000 });
  const seen = watch(page);
  await banner(page).click();
  await page.getByRole('button', { name: 'Confirm it’s you' }).click();
  const field = await typeHalf(page);
  expect(seen.starts).toBe(1);
  await keptOver(page, seen, field);
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible({ timeout: 15_000 });
  expect(seen.starts).toBe(1);
});
