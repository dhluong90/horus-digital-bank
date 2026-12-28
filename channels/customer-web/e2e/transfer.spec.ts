import { expect, test, type Page } from '@playwright/test';

const user = process.env['E2E_USER'] ?? 'satish';
const pass = process.env['E2E_PASSWORD'] ?? 'Satish-demo-1';

async function signIn(page: Page, password = pass) {
  await page.goto('/');
  await page.getByLabel('Username').fill(user);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Log in' }).click();
}

async function transfer(page: Page, digits: string) {
  await page.getByRole('button', { name: 'Transfer' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
  for (const d of digits) await page.getByRole('button', { name: d === '.' ? 'Decimal point' : d, exact: true }).click();
  // This kind of payment cannot wait for a later day.
  await expect(page.getByText('Sent straight away')).toHaveCount(0);
  await page.getByRole('button', { name: 'Review' }).click();
}

test('a wrong password shows an error and no session', async ({ page }) => {
  await signIn(page, 'not-the-password');
  await expect(page.getByRole('alert')).toContainText('not right');
  await expect(page.getByRole('navigation', { name: 'Main' })).toHaveCount(0);
});

test('sign in, move SGD 100, see the pushed result and refreshed balances', async ({ page }) => {
  await signIn(page);
  await expect(page.getByRole('heading', { name: /, Satish$/ })).toBeVisible();
  const before = await page.getByLabel('Your accounts').first().innerText();
  expect(before).toMatch(/S\$[\d,]+\.\d{2}/);

  await transfer(page, '100');
  await page.getByRole('button', { name: 'Move S$100.00' }).click();
  await expect(page.getByText('Moving S$100.00')).toBeVisible();
  await expect(page.getByText('Updating live')).toBeVisible();
  await expect(page.getByText('Moved', { exact: true })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText(/Everyday now/)).toBeVisible();
  await page.getByRole('button', { name: 'Done' }).click();
  await expect(page.getByRole('button', { name: 'Transfer' })).toBeVisible();
});

test('over the daily limit: what is left, when it refills, and send the rest in one tap', async ({ page }) => {
  await signIn(page);
  await transfer(page, '3500');
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  await expect(page.getByRole('heading', { name: 'S$3,500 is more than today allows' })).toBeVisible({ timeout: 15_000 });
  await expect(page.getByText('Nothing was sent')).toBeVisible();
  // The pushed update has no limit; the screen reads it from the payment.
  await expect(page.getByText('You can still send')).toContainText(/S\$[\d,]+/);
  await expect(page.getByText(/^Your limit refills at midnight, in \d+ h( \d+ min)?\.$|^Your limit refills at midnight, in \d+ min\.$/)).toBeVisible();
  await expect(page.getByText(/Split/)).toHaveCount(0);
  const sendRest = page.getByRole('button', { name: /^Send S\$[\d,]+(\.\d{2})? now$/ });
  await expect(sendRest).toBeInViewport();
  const label = (await sendRest.innerText()).replace(/^Send (S\$[\d,]+(?:\.\d{2})?) now$/, '$1');
  await sendRest.click();
  await page.getByRole('button', { name: 'Review' }).click();
  await expect(page.getByRole('button', { name: new RegExp(`^Move ${label.replace('$', '\\$')}(\\.00)?$`) })).toBeVisible();
});

test('the shell is installable: manifest and service worker, and API data is never cached', async ({ page }) => {
  await page.goto('/');
  const manifest = await page.request.get('/manifest.webmanifest');
  expect((await manifest.json()).display).toBe('standalone');
  const sw = await page.request.get('/sw.js');
  expect(await sw.text()).toContain("pathname.startsWith('/v1/')");
});

// SHOTS642=<folder> writes a transfer with no answer, then the wait after it, then the wait when it is over.
test('pictures of a transfer with no answer, then too many tries', async ({ page }) => {
  const folder = process.env['SHOTS642'];
  test.skip(!folder, 'pictures are taken on request');
  await signIn(page);
  await transfer(page, '20');
  let sends = 0;
  await page.route(/\/v1\/payments$/, (route) =>
    route.request().method() !== 'POST'
      ? route.continue()
      : ++sends === 1
        ? route.abort('connectionreset')
        : route.fulfill({ status: 429, contentType: 'application/problem+json', headers: { 'Retry-After': '6' }, body: JSON.stringify({ status: 429, code: 'RATE_LIMITED', title: 'Too many requests' }) }),
  );
  const shoot = async (name: string) => {
    for (const [w, h] of [[1440, 900], [390, 844]] as const) {
      await page.setViewportSize({ width: w, height: h });
      await page.waitForTimeout(250);
      await page.screenshot({ path: `${folder}/${w}x${h}-${name}.jpg`, type: 'jpeg', quality: 82, scale: 'css' });
    }
  };
  await page.getByRole('button', { name: /^Move S\$/ }).click();
  const again = page.getByRole('button', { name: 'Try again' });
  await expect(page.getByRole('alert')).toContainText('We do not know yet if this was sent.');
  await shoot('transfer-no-answer');
  await again.click();
  await expect(page.getByRole('alert')).toContainText('Too many tries');
  await shoot('transfer-wait');
  await expect(again).toBeEnabled({ timeout: 10_000 });
  await shoot('transfer-wait-over');
});
