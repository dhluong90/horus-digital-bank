import { expect, test, type Browser, type Page } from '@playwright/test';

// #788: with Home open and nothing waiting, a payment the bank lets go later shows without a reload.
test.skip(!!process.env['E2E_BASE_URL'], 'uses the hooks of the stand-in');
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const hook = (page: Page, path: string) => page.request.post(`${edge}/${path}`);
const reads = async (page: Page): Promise<number> => ((await (await page.request.get(`${edge}/__held-reads`)).json()) as { reads: number }).reads;
const banner = (page: Page) => page.getByRole('button', { name: /^Confirm (it’s you to send )?S\$50\.00/ });

async function signIn(page: Page) {
  await page.goto('/?hour=8');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
}

/** Another device pays S$50.00 to an account the bank holds a payment for, and the bank lets it go afterwards. */
async function startOnAnotherDevice(browser: Browser) {
  const other = await (await browser.newContext({ viewport: { width: 390, height: 844 } })).newPage();
  await signIn(other);
  await other.getByRole('button', { name: 'Pay', exact: true }).click();
  await other.getByRole('button', { name: /To an account number/ }).click();
  await other.getByRole('button', { name: /Choose a bank/ }).click();
  await other.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await other.getByLabel('Account number').fill('6666666666');
  await other.getByRole('button', { name: 'Continue' }).click();
  await other.getByLabel('Name on the account').fill('Rohan Nair');
  await other.getByRole('button', { name: 'Continue' }).click();
  for (const d of '50') await other.getByRole('button', { name: d, exact: true }).click();
  await other.getByRole('button', { name: 'Review' }).click();
  await other.getByRole('button', { name: 'Send S$50.00' }).click();
  await expect(other.getByRole('heading', { name: 'We will call you before sending this' })).toBeVisible({ timeout: 15_000 });
  await other.context().close();
}

test.beforeEach(async ({ page }) => {
  await hook(page, '__reset');
  await signIn(page);
});

test('Home is open and empty: a payment let go later shows within a minute, without a reload', async ({ page, browser }) => {
  await expect(page.getByRole('heading', { name: 'Home' }).or(page.getByText('Everyday').first()).first()).toBeVisible();
  await expect(banner(page)).toHaveCount(0);
  await startOnAnotherDevice(browser);
  await hook(page, '__release-hold');
  const before = await reads(page);
  // The page is left as it is: nothing but its own timer can read the list. 30 s for the timer, and some for the answer.
  await expect(banner(page)).toBeVisible({ timeout: 40_000 });
  // Two reads and the stream's own, no more: well under the 60 a minute the edge allows.
  expect(await reads(page)).toBeLessThanOrEqual(before + 4);
});

test('Home to another page and back shows it', async ({ page, browser }) => {
  await expect(banner(page)).toHaveCount(0);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  await startOnAnotherDevice(browser);
  await hook(page, '__release-hold');
  // Away for longer than the list stays fresh, and back well before the timer: only coming back can read it.
  await page.waitForTimeout(3500);
  await page.getByRole('button', { name: 'Home', exact: true }).click();
  await expect(banner(page)).toBeVisible();
});
