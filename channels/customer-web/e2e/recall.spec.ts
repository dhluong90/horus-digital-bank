import { expect, test, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';

// Money back (#683): the optional note, and a request our team turned down. The recall answers are set here with page.route,
// so the stand-in edge stays as it is. SHOTS=1 writes the phone screens into SHOTS_DIR.
const edge = `http://127.0.0.1:${process.env['MOCK_PORT'] ?? 8099}`;
const out = process.env['SHOTS_DIR'] ?? 'shots';
test.use({ deviceScaleFactor: 1 });

async function snap(page: Page, name: string) {
  if (!process.env['SHOTS']) return;
  mkdirSync(out, { recursive: true });
  await page.waitForTimeout(250);
  await page.screenshot({ path: `${out}/390x844-${name}.png` });
}

async function openAsk(page: Page) {
  if (!process.env['E2E_BASE_URL']) await page.request.post(`${edge}/__reset`);
  await page.goto('/?hour=12');
  await page.getByLabel('Username').fill('satish');
  await page.getByLabel('Password').fill('Satish-demo-1');
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.getByRole('navigation', { name: 'Main' }).waitFor();
  await page.getByRole('button', { name: 'Activity', exact: true }).click();
  await page.getByRole('button', { name: /Ben L\*\*\*/ }).click();
  await page.getByRole('button', { name: 'Ask for it back' }).click();
}

test('the customer adds a short note, it goes with the request, and a retry keeps its key', async ({ page }) => {
  const sent: { key: string | undefined; body: unknown }[] = [];
  await page.route('**/v1/payments/*/recall', async (route) => {
    if (route.request().method() !== 'POST') return route.fallback();
    sent.push({ key: route.request().headers()['idempotency-key'], body: route.request().postDataJSON() });
    if (sent.length === 1) return route.fulfill({ status: 503, contentType: 'application/problem+json', body: JSON.stringify({ status: 503, code: 'UNAVAILABLE' }) });
    return route.fulfill({ status: 201, contentType: 'application/json', body: JSON.stringify({ recallId: 'rcl_9', status: 'REQUESTED' }) });
  });
  await openAsk(page);
  await expect(page.getByText('Their bank may read this.')).toBeVisible();
  await page.getByLabel('Tell us more (optional)').fill('I picked the wrong Ben from my list.');
  await snap(page, 'customer-adds-a-note');
  await page.getByRole('button', { name: 'Send request' }).click();
  await expect(page.getByRole('alert')).toBeVisible();
  await page.getByRole('button', { name: 'Send request' }).click();
  await expect(page.getByRole('heading', { name: 'Request sent' })).toBeVisible();
  await expect(page.getByText('We check it first, then ask their bank.')).toBeVisible();
  expect(sent).toHaveLength(2);
  expect(sent[0]?.body).toEqual({ reason: 'MISTAKE', evidence: 'I picked the wrong Ben from my list.' });
  expect(sent[1]?.key).toBe(sent[0]?.key);
});

test('a request our team turned down says so, and shows two steps', async ({ page }) => {
  await page.route('**/v1/payments/*/recall', async (route) => {
    if (route.request().method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ recallId: 'rcl_9', status: 'REJECTED', requestedAt: new Date(Date.now() - 3 * 3_600_000).toISOString(), decidedAt: new Date(Date.now() - 3_600_000).toISOString() }) });
    }
    return route.fulfill({ status: 201, contentType: 'application/json', body: JSON.stringify({ recallId: 'rcl_9', status: 'REQUESTED' }) });
  });
  await openAsk(page);
  await page.getByRole('button', { name: 'Send request' }).click();
  await page.getByRole('button', { name: 'See your request' }).click();
  await expect(page.getByRole('heading', { name: 'We turned down your request' })).toBeVisible();
  await expect(page.getByText('Nothing was returned. Contact us if you need help.')).toBeVisible();
  await expect(page.getByRole('list', { name: 'Your request' }).getByRole('listitem')).toHaveCount(2);
  await expect(page.getByText('We ask their bank')).toHaveCount(0);
  await snap(page, 'customer-turned-down');
});
