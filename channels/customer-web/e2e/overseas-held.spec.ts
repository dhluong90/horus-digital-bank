import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// A payment abroad that the bank holds for a check shows the page of a held payment at home, by PayNow and by bank transfer, and follows
// the bank's decision (#783). SHOTS=1 writes the screens at 390x844 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/m6-screens');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const code = process.env['E2E_STEP_UP_CODE'] ?? '246810';
test.use({ deviceScaleFactor: 1 });

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  await page.waitForTimeout(250);
  await page.screenshot({ path: resolve(out, `390x844-${name}.png`) });
}

async function signIn(page: Page) {
  await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await page.getByRole('button', { name: /Overseas/ }).click();
}

async function payNowToIndia(page: Page) {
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

async function transferToUs(page: Page) {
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
  await page.getByRole('button', { name: 'Continue' }).click();
}

async function signAndConfirm(page: Page) {
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
}

const WHY = /scam|fraud|risk|suspicious|screen|sanction|compliance|review/i;

async function expectHeld(page: Page) {
  await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText(/^We will call you by (tomorrow )?\d{1,2}:\d{2} [ap]m\.$/)).toBeVisible();
  await expect(page.getByText('No money has left your account.')).toBeVisible();
  await expect(page.getByText(WHY)).toHaveCount(0);
  await expect(page.getByRole('heading', { name: 'Sending', exact: true })).toHaveCount(0);
}

test('PayNow abroad held for a check: the held page, then it follows the bank to arrived', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/call-back`);
  await payNowToIndia(page);
  await signAndConfirm(page);
  await expectHeld(page);
  await snap(page, '783-paynow-held');
  await page.getByRole('button', { name: 'Done' }).click();

  // Found in Activity; opening it says the same.
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Activity' }).click();
  await page.getByRole('button', { name: /On hold/ }).click();
  await expectHeld(page);
  await snap(page, '783-paynow-held-from-activity');

  // The bank lets it go: the page, still open, follows.
  await page.request.post(`${edge}/__m6/call-back-release`);
  await expect(page.getByRole('heading', { name: 'We will call you before sending this' })).toHaveCount(0, { timeout: 15_000 });
  await expect(page.getByText(/Arrived|reached/).first()).toBeVisible({ timeout: 15_000 });
  await snap(page, '783-paynow-arrived');
});

test('bank transfer abroad held for a check, then not sent', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/call-back`);
  await transferToUs(page);
  await signAndConfirm(page);
  await expectHeld(page);
  await snap(page, '783-transfer-held');
  // Still on the page when the bank decides: it follows without leaving.
  await page.request.post(`${edge}/__m6/call-back-cancel`);
  await expect(page.getByRole('heading', { name: 'It was not sent' })).toBeVisible({ timeout: 15_000 });
  await snap(page, '783-transfer-not-sent');
});

test('a payment that stays pending for another reason can be left', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/stall`);
  await payNowToIndia(page);
  await signAndConfirm(page);
  await expect(page.getByRole('heading', { name: 'Sending', exact: true })).toBeVisible();
  await expect(page.getByText(/taking longer than usual/)).toBeVisible({ timeout: 20_000 });
  await snap(page, '783-slow');
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('navigation', { name: 'Main' })).toBeVisible();
});

test('opened from Activity and let go at once: the page follows within seconds', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/call-back`);
  await payNowToIndia(page);
  await signAndConfirm(page);
  await expectHeld(page);
  await page.getByRole('button', { name: 'Done' }).click();
  await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Activity' }).click();
  await page.getByRole('button', { name: /On hold/ }).click();
  // No wait: the release reaches the bank's stand-in while the page reads the payment for the first time.
  await page.request.post(`${edge}/__m6/call-back-release`);
  await expect(page.getByText(/Arrived|reached/).first()).toBeVisible({ timeout: 5000 });
  await expect(page.getByRole('heading', { name: 'Checking your payment' })).toHaveCount(0);
});

test('PayNow abroad that repeats an earlier payment: the question, one answer, then the code', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/repeat`);
  await payNowToIndia(page);
  await expect(page.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByRole('heading', { name: 'Sending', exact: true })).toHaveCount(0);
  await expect(page.getByText(WHY)).toHaveCount(0);
  await snap(page, '783-paynow-repeat');
  await page.getByRole('button', { name: 'Send it again', exact: true }).click();
  await snap(page, '783-paynow-repeat-sure');
  await page.getByRole('button', { name: 'Yes, send it again' }).click();
  // Then the same code and the same result as any payment abroad.
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await expect(page.getByText(/Arrived|reached/).first()).toBeVisible({ timeout: 15_000 });
  const seen = await (await page.request.get(`${edge}/__m6/answers`)).json();
  expect(seen.answers).toEqual([true]);
  expect(seen.signed).toEqual([1]);
});

test('bank transfer abroad that repeats an earlier payment: "do not send it again" ends it', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/repeat`);
  await transferToUs(page);
  await expect(page.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeVisible({ timeout: 15_000 });
  await snap(page, '783-transfer-repeat');
  await page.getByRole('button', { name: "Don't send it again" }).click();
  await expect(page.getByRole('heading', { name: 'It was not sent' })).toBeVisible({ timeout: 15_000 });
  const seen = await (await page.request.get(`${edge}/__m6/answers`)).json();
  expect(seen.answers).toEqual([false]);
  expect(seen.signed).toEqual([0]);
});

test('the bank asks for a code again after one was given: asked again, once more, and signed twice only by the customer', async ({ page }) => {
  await signIn(page);
  await page.request.post(`${edge}/__m6/ask-again`);
  await payNowToIndia(page);
  await signAndConfirm(page);
  // The question comes back, as a new one: it is not the old one that was still being read.
  await expect(page.getByRole('button', { name: 'Confirm and pay' })).toBeVisible({ timeout: 20_000 });
  await snap(page, '783-paynow-asked-again');
  expect((await (await page.request.get(`${edge}/__m6/answers`)).json()).signed).toEqual([1]);
  await signAndConfirm(page);
  await expect(page.getByText(/Arrived|reached/).first()).toBeVisible({ timeout: 15_000 });
  expect((await (await page.request.get(`${edge}/__m6/answers`)).json()).signed).toEqual([2]);
  expect((await (await page.request.get(`${edge}/__m6/orders`)).json()).sent).toBe(1);
});
