import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// M6 (#338): pay abroad. Country, who, purpose, amount, a firm quote with a countdown, the masked beneficiary, step-up, tracking.
// SHOTS=1 also writes each screen at 1440x900, 1440x1200 and 390x844 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m6-screens');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';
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
  await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

const key = (page: Page, digits: string) => page.keyboard.type(digits);

async function openOverseas(page: Page) {
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Overseas/ }).click();
  await expect(page.getByRole('heading', { name: 'Where is it going?' })).toBeVisible();
}

async function fillUs(page: Page) {
  await page.getByRole('button', { name: /United States/ }).click();
  await page.getByLabel('Full name, as on their account').fill('Maria Gonzalez');
  await page.getByLabel('Town or city').fill('Miami');
  await page.getByLabel('Account number').fill('0012 3456 7890');
  await page.getByLabel('Bank code (SWIFT)').fill('BOFAUS3N');
  await page.getByLabel('Routing number').fill('026009593');
  await snap(page, '14-sw-who');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('radio', { name: 'Family support' }).click();
  await snap(page, '15-sw-purpose');
  await page.getByRole('button', { name: 'Continue' }).click();
  await key(page, '1000');
  await snap(page, '16-sw-amount');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible();
}

test('bank transfer: quote, masked beneficiary, step-up, on its way, tracking', async ({ page }) => {
  await signIn(page);
  await openOverseas(page);
  await snap(page, '04-country');
  await fillUs(page);
  await expect(page.getByRole('timer')).toContainText(/(2:00|1:5\d)/);
  await expect(page.getByRole('radio', { name: /Share the fees/ })).toContainText('S$1,356.20');
  await expect(page.getByRole('radio', { name: /I pay all the fees/ })).toContainText('S$1,376.20');
  await expect(page.getByText('1 US$ = S$1.3412')).toBeVisible();
  await snap(page, '18-sw-quote');
  // This kind of payment cannot wait for a later day.
  await expect(page.getByText('Sent straight away')).toHaveCount(0);
  await page.getByRole('radio', { name: /I pay all the fees/ }).click();
  await page.getByRole('button', { name: 'Continue' }).click();

  // The customer sees the beneficiary masked, and nothing else of it.
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible();
  const view = page.locator('.maskedview');
  await expect(view).toContainText('M*** G***');
  await expect(view).toContainText('***7890');
  await expect(view).toContainText('BOFAUS3N');
  await expect(page.getByText('US$1,000.00').first()).toBeVisible();
  await expect(page.locator('body')).not.toContainText('Maria');
  await expect(page.locator('body')).not.toContainText('0012');
  await snap(page, '20a-masked');
  await page.getByRole('button', { name: 'Confirm and pay' }).click();

  await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible();
  await expect(page.getByText('M*** G***')).toBeVisible();
  await snap(page, '20-stepup');
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();

  await expect(page.getByText('It should arrive in 1 to 3 working days')).toBeVisible();
  await snap(page, '21-sw-sent');
  await page.getByRole('button', { name: 'Track this payment' }).click();
  await expect(page.getByRole('heading', { name: 'Sent', exact: true })).toBeVisible();
  await snap(page, '22-tr-sw1');
  // A new step is pushed (#659): the open page shows it by itself.
  await page.request.post(`${edge}/__m6/advance`);
  await expect(page.getByRole('heading', { name: 'With another bank' })).toBeVisible();
  await expect(page.getByText('M*** G***')).toBeVisible();
  await expect(page.getByText('US$1,000.00').first()).toBeVisible();
  await snap(page, '23-tr-sw2');
  // Lateness is not pushed: the customer sees it when the page is opened again.
  await page.request.post(`${edge}/__m6/late`);
  await page.getByRole('button', { name: 'Back', exact: true }).click();
  await page.getByRole('button', { name: 'Track this payment' }).click();
  await expect(page.getByRole('heading', { name: 'We are looking into it' })).toBeVisible();
  await expect(page.getByText(/repair|hub|stuck/i)).toHaveCount(0);
  await snap(page, '24-tr-late');
});

test('the quote runs out: grey, then a new rate that says it moved', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/hold?seconds=3`);
  await openOverseas(page);
  await fillUs(page);
  await expect(page.getByText('This rate has expired')).toBeVisible({ timeout: 8000 });
  await expect(page.getByRole('radio', { name: /Share the fees/ })).toBeDisabled();
  await snap(page, '19-sw-quote-expired');
  await page.request.post(`${edge}/__m6/hold`);
  await page.getByRole('button', { name: 'Get a new rate' }).click();
  await expect(page.getByText(/New rate\. You now pay S\$0\.50 more\./)).toBeVisible();
  await expect(page.getByRole('timer')).toContainText(/(2:00|1:5\d)/);
});

test('the beneficiary changed: CASE_CHANGED shows it again and asks again', async ({ page }) => {
  await signIn(page);
  await openOverseas(page);
  await fillUs(page);
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible();
  await page.request.post(`${edge}/__m6/change`);
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await expect(page.getByText('Some details changed. Please check them again.')).toBeVisible();
  await snap(page, '20b-case-changed');
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible();
});

test('India by PayNow link: name check, over the limit, then arrived', async ({ page }) => {
  await signIn(page);
  await openOverseas(page);
  await page.getByRole('button', { name: /India/ }).click();
  await expect(page.getByRole('heading', { name: 'How fast?' })).toBeVisible();
  await snap(page, '05-route');
  await page.getByRole('button', { name: /PayNow link/ }).click();
  await page.getByLabel('Mobile number').fill('+919876543210');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByTestId('lookup-name')).toHaveText('Rahul S***');
  await snap(page, '06-in-who');
  await page.getByRole('button', { name: 'Continue' }).click();
  await key(page, '90000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await expect(page.getByRole('heading', { name: 'That is over the limit' })).toBeVisible();
  await expect(page.getByText(/S\$1,000\.00/)).toBeVisible();
  await snap(page, '10-in-over');
  await page.getByRole('button', { name: 'Change the amount' }).click();
  await page.keyboard.press('Backspace');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible();
  await expect(page.getByRole('timer')).toContainText(/(1:00|0:5\d)/);
  await snap(page, '11-in-quote');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText('Arrived')).toBeVisible();
  await expect(page.getByText(/reached R\*\*\* S\*\*\*|reached M\*\*\*|reached/)).toBeVisible();
  await snap(page, '12-in-done');
});

test('a refusal shows the bank words as given, with no screening detail', async ({ page }) => {
  await signIn(page);
  await openOverseas(page);
  await page.getByRole('button', { name: /United States/ }).click();
  await page.getByLabel('Full name, as on their account').fill('Declined Person');
  await page.getByLabel('Town or city').fill('Miami');
  await page.getByLabel('Account number').fill('0012 3456 7890');
  await page.getByLabel('Bank code (SWIFT)').fill('BOFAUS3N');
  await page.getByLabel('Routing number').fill('026009593');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByRole('radio', { name: 'Family support' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await key(page, '1000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByText('This payment cannot be made right now. Nothing was sent. Contact us if you need help.')).toBeVisible();
  await expect(page.getByText(/screen|sanction|watchlist/i)).toHaveCount(0);
  await snap(page, '26-refused');
});

test('an order with no answer, then too many tries: neither message says nothing was sent, and the order keeps its key (#642, #645)', async ({ page }) => {
  await signIn(page);
  await openOverseas(page);
  await fillUs(page);
  const keys: string[] = [];
  await page.route(/\/v1\/payments$/, async (route) => {
    if (route.request().method() !== 'POST') return route.continue();
    keys.push(route.request().headers()['idempotency-key'] ?? '');
    if (keys.length === 1) return route.abort('connectionreset');
    if (keys.length === 2) return route.fulfill({ status: 429, contentType: 'application/problem+json', headers: { 'Retry-After': '1' }, body: JSON.stringify({ status: 429, code: 'RATE_LIMITED', title: 'Too many requests' }) });
    return route.continue();
  });
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'We did not get an answer' })).toBeVisible();
  await expect(page.getByText('We do not know yet if this was sent. Check Activity before you try again.')).toBeVisible();
  await expect(page.getByText(/Nothing was/)).toHaveCount(0);
  await page.getByRole('button', { name: 'Try again' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'Too many tries' })).toBeVisible();
  await expect(page.getByText(/This try did not go through\..*Check Activity/)).toBeVisible();
  await expect(page.getByText(/Nothing was/)).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Try again' })).toBeEnabled({ timeout: 5000 });
  await page.getByRole('button', { name: 'Try again' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible();
  expect(keys).toHaveLength(3);
  expect(new Set(keys).size).toBe(1);
  expect(keys[0]).toBeTruthy();
});
