import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// MVP acceptance run (#344): the customer screens of AT-01 to AT-06, AT-09 (run R1), AT-12 (run R2) and AT-17/18/26 (run R4)
// against the real stack: E2E_BASE_URL=http://localhost:8080 RUN=R1 npx playwright test e2e/zz-mvp-accept.spec.ts
// Every screen is written at 1440x900 and 1440x1200 into SHOTS_DIR.
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/mvp-screens');
const code = '246810';
const run = process.env['RUN'] ?? 'R1';
test.setTimeout(240_000);
test.beforeEach(async ({ page }) => { if (process.env['SPACE']) await page.waitForTimeout(Number(process.env['SPACE'])); });
test.use({ deviceScaleFactor: 1, viewport: { width: 1440, height: 900 } });
test.afterEach(async ({ page }, info) => { if (info.status !== info.expectedStatus) await snap(page, 'FAIL-' + info.title.split(' ')[0].toLowerCase()).catch(() => {}); });

async function snap(page: Page, name: string) {
  mkdirSync(out, { recursive: true });
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(300);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
}

async function signIn(page: Page, user = 'satish', password = 'Satish-demo-1') {
  await page.goto('/');
  await page.getByLabel('Username').fill(user);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor({ timeout: 20_000 });
}
const type = async (page: Page, digits: string) => {
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
};
const home = async (page: Page) => { await page.goto('/'); await page.getByRole('navigation', { name: 'Main' }).waitFor(); };
const pay = (page: Page) => page.getByRole('button', { name: 'Pay', exact: true }).click();
const stepUp = async (page: Page) => {
  await expect(page.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ })).toBeVisible({ timeout: 15_000 });
  const alt = page.getByRole('button', { name: 'Use a code instead' });
  await alt.or(page.getByLabel('Code')).first().waitFor({ timeout: 15_000 });
  if (await alt.isVisible().catch(() => false)) await alt.click();
  await page.getByLabel('Code').fill(code);
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
};
async function second(browser: Browser) { const ctx = await browser.newContext({ baseURL: process.env['E2E_BASE_URL'] ?? 'http://localhost:8080', viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 }); return ctx.newPage(); }

test.describe('R1 customer app', () => {
  test.skip(run !== 'R1');

  test('AT-01 own transfer', async ({ page }) => {
    await signIn(page);
    await expect(page.getByText('S$5,000.00').first()).toBeVisible();
    await expect(page.getByText('S$10,000.00').first()).toBeVisible();
    await snap(page, 'at01-1-home');
    await pay(page);
    await page.getByRole('button', { name: /Between my accounts/ }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '100');
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText('You are moving')).toBeVisible();
    await snap(page, 'at01-2-review');
    await page.getByRole('button', { name: 'Move S$100.00' }).click();
    await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText(/Everyday now S\$4,900\.00/)).toBeVisible();
    await expect(page.getByText(/Savings now S\$10,100\.00/)).toBeVisible();
    await snap(page, 'at01-3-receipt');
  });

  test('AT-02 pay another bank', async ({ page }) => {
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /To an account number/ }).click();
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '120');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Send S$120.00' }).click();
    if (await page.getByRole('heading', { name: 'Confirm it’s you' }).isVisible({ timeout: 4000 }).catch(() => false)) { await snap(page, 'at02-1-stepup'); await stepUp(page); }
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('button', { name: 'Save Lim Mei Ling as a payee' })).toBeVisible();
    await snap(page, 'at02-2-sent');
    await expect(page.getByText(/HUB-\d{8}-\d+/)).toBeVisible();
  });

  test('AT-03 PayNow name check and unknown mobile', async ({ page }) => {
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /^PayNow/ }).click();
    await page.getByRole('textbox').first().fill('91112222');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await expect(page.getByText('T** W** M***')).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at03-1-name');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '25');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Send S$25.00' }).click();
    if (await page.getByRole('heading', { name: 'Confirm it’s you' }).isVisible({ timeout: 4000 }).catch(() => false)) await stepUp(page);
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await snap(page, 'at03-2-sent');
    await home(page);
    await pay(page);
    await page.getByRole('button', { name: /^PayNow/ }).click();
    await page.getByRole('textbox').first().fill('80000000');
    await page.getByRole('button', { name: 'Check the name' }).click();
    await page.waitForTimeout(3000);
    await expect(page.getByRole('button', { name: 'Continue' })).toHaveCount(0);
    await snap(page, 'at03-3-unknown');
  });

  test('AT-04 SGQR', async ({ page }) => {
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /Scan or paste a QR/ }).click();
    await page.getByLabel('QR code text').fill('00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40');
    await page.getByRole('button', { name: 'Read the code' }).click();
    await expect(page.getByText(/Kopi Corner/i).first()).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('The code sets this amount.')).toBeVisible();
    await snap(page, 'at04-1-merchant');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByRole('button', { name: 'Send S$12.50' }).click();
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('button', { name: /as a payee/ })).toHaveCount(0);
    await snap(page, 'at04-2-sent');
  });

  test('AT-05 new payee asks step-up once', async ({ page }) => {
    await signIn(page);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByRole('button', { name: /Add a payee/ }).click();
    await page.getByLabel(/Name/).first().fill('Rohan at DBS');
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('5550001112');
    await page.getByRole('button', { name: /Save payee/ }).click();
    await stepUp(page);
    await page.waitForTimeout(2000);
    await snap(page, 'at05-1-saved');
    await page.getByText('Rohan at DBS').first().click();
    const payBtn = page.getByRole('button', { name: /^Pay/ }).first();
    if (await payBtn.isVisible().catch(() => false)) await payBtn.click();
    await type(page, '30');
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText(/New payee/)).toBeVisible();
    await snap(page, 'at05-2-newpayee-review');
    await page.getByRole('button', { name: 'Send S$30.00' }).click();
    await stepUp(page);
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await home(page);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByText('Rohan at DBS').first().click();
    if (await payBtn.isVisible().catch(() => false)) await payBtn.click();
    await type(page, '31');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Send S$31.00' }).click();
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
    await snap(page, 'at05-3-second-sent');
  });

  test('AT-05b second payment to the saved payee asks no step-up', async ({ page }) => {
    await signIn(page);
    await page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Payees' }).click();
    await page.getByText('Rohan at DBS').first().click();
    const payBtn = page.getByRole('button', { name: /^Pay/ }).first();
    if (await payBtn.isVisible().catch(() => false)) await payBtn.click();
    await type(page, '31');
    await page.getByRole('button', { name: 'Review' }).click();
    await expect(page.getByText(/New payee/)).toHaveCount(0);
    await page.getByRole('button', { name: 'Send S$31.00' }).click();
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByRole('heading', { name: 'Confirm it’s you' })).toHaveCount(0);
    await snap(page, 'at05-3-second-sent');
  });

  test('AT-06 PayNow registration', async ({ page, browser }) => {
    await signIn(page);
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /Receive with PayNow/ }).click();
    await expect(page.getByText('Nothing linked yet.')).toBeVisible();
    await page.getByLabel('Your mobile number or NRIC').fill('91234567');
    await page.getByRole('button', { name: 'Link it' }).click();
    await stepUp(page);
    await expect(page.getByText('PayNow is linked')).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at06-1-linked');
    await page.getByRole('button', { name: 'Done' }).click();
    await expect(page.getByText('Mobile ****4567')).toBeVisible();
    const r = await second(browser);
    await signIn(r, 'rohan', 'Rohan-demo-1');
    await pay(r);
    await r.getByRole('button', { name: /^PayNow/ }).click();
    await r.getByRole('textbox').first().fill('91234567');
    await r.getByRole('button', { name: 'Check the name' }).click();
    await expect(r.getByRole('button', { name: 'Continue' })).toBeVisible({ timeout: 15_000 });
    await snap(r, 'at06-2-rohan-sees-name');
    await page.getByRole('button', { name: 'Remove link' }).click();
    const confirm = page.getByRole('button', { name: /Remove/ }).last();
    if (await confirm.isVisible({ timeout: 2000 }).catch(() => false)) await confirm.click();
    await stepUp(page);
    await expect(page.getByText('Nothing linked yet.')).toBeVisible({ timeout: 15_000 });
    await snap(page, 'at06-3-removed');
    await home(r);
    await pay(r);
    await r.getByRole('button', { name: /^PayNow/ }).click();
    await r.getByRole('textbox').first().fill('91234567');
    await r.getByRole('button', { name: 'Check the name' }).click();
    await r.waitForTimeout(3000);
    await expect(r.getByRole('button', { name: 'Continue' })).toHaveCount(0);
    await snap(r, 'at06-4-rohan-not-found');
  });

  test('AT-09 large payment approval sheet', async ({ page }) => {
    await signIn(page);
    await pay(page);
    await page.getByRole('button', { name: /To an account number/ }).click();
    await page.getByRole('button', { name: /Choose a bank/ }).click();
    await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
    await page.getByLabel('Account number').fill('0123456789');
    await page.getByRole('button', { name: 'Continue' }).click();
    await page.getByLabel('Name on the account').fill('Lim Mei Ling');
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '3000');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Send S$3,000.00' }).click();
    await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 15_000 });
    await expect(page.getByText('Your approval covers these details.')).toBeVisible();
    await expect(page.getByText(/scam|risk/i)).toHaveCount(0);
    await snap(page, 'at09-1-approve-sheet');
    await stepUp(page);
    await expect(page.getByText('Sent', { exact: true })).toBeVisible({ timeout: 20_000 });
    await snap(page, 'at09-2-sent');
  });
});

test.describe('R2 Money Lock', () => {
  test.skip(run !== 'R2');
  test('AT-12 locked money refuses an own transfer', async ({ page }) => {
    await signIn(page);
    await expect(page.getByText('S$4,990.00').first()).toBeVisible();
    await snap(page, 'at12-1-home');
    await page.getByRole('button', { name: 'Profile', exact: true }).click();
    await page.getByRole('button', { name: /^Money Lock/ }).click();
    await expect(page.getByText(/It unlocks on .* Until then it stays locked\./)).toBeVisible();
    await snap(page, 'at12-2-moneylock-unlocking');
    await home(page);
    await pay(page);
    await page.getByRole('button', { name: /Between my accounts/ }).click();
    await page.getByRole('button', { name: 'Continue' }).click();
    await type(page, '2500');
    await page.getByRole('button', { name: 'Review' }).click();
    await page.getByRole('button', { name: 'Move S$2,500.00' }).click();
    await expect(page.getByRole('heading', { name: 'Some of your money is locked' })).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('Nothing was sent', { exact: true })).toBeVisible();
    await expect(page.getByText('S$3,000.00').first()).toBeVisible();
    await expect(page.getByText('S$1,990.00').first()).toBeVisible();
    await expect(page.getByRole('button', { name: 'Change amount' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Open Money Lock' })).toBeVisible();
    await snap(page, 'at12-3-refusal-money-locked');
  });
});

test.describe('R4 alerts, activity, returned receipt', () => {
  test.skip(run !== 'R4');
  test('AT-17 AT-18 AT-26 customer screens', async ({ page }) => {
    await signIn(page);
    await snap(page, 'r4-1-home');
    const alerts = page.getByRole('button', { name: /Alerts|Notifications/ }).first();
    if (await alerts.isVisible().catch(() => false)) { await alerts.click(); await page.waitForTimeout(1500); await snap(page, 'at18-1-alerts'); await home(page); }
    await page.getByRole('button', { name: 'Activity', exact: true }).click();
    await page.waitForTimeout(2000);
    await snap(page, 'at18-2-activity');
    const back = page.getByText(/came back|Returned/i).first();
    if (await back.isVisible().catch(() => false)) { await back.click(); await page.waitForTimeout(1500); await snap(page, 'at17-26-returned-receipt'); }
  });
});
