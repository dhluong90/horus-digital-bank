import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

// MVP acceptance run (#344), back office against the real stack and real Keycloak:
//   E2E_BASE_URL=http://localhost:8083 RUN=R1 npx playwright test e2e/backoffice.spec.ts   (AT-19 repair four eyes, AT-20 search/trace)
//   RUN=R2b (AT-07 cap by hand), RUN=R3 (AT-07 limits and approvals), RUN=R4 (AT-20 match)
const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/mvp-screens');
const run = process.env['RUN'] ?? 'R1';
const base = process.env['E2E_BASE_URL'] ?? 'http://localhost:8083';
test.use({ deviceScaleFactor: 1, viewport: { width: 1440, height: 900 } });

test.setTimeout(120_000);

async function snap(page: Page, name: string) {
  mkdirSync(out, { recursive: true });
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(300);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
}
async function as(browser: Browser, user: 'op-maker' | 'op-checker', path = '/') {
  const ctx = await browser.newContext({ baseURL: base, viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
  const page = await ctx.newPage();
  await page.goto('/');
  await page.getByTestId('signin').click();
  await page.locator('#username').fill(user);
  await page.locator('#password').fill(user === 'op-maker' ? 'Maker-demo-1' : 'Checker-demo-1');
  await page.locator('#kc-login').click();
  await expect(page.getByTestId('who-name')).toBeVisible({ timeout: 20_000 });
  if (path !== '/') await page.goto(path);
  return page;
}

test.describe('R1', () => {
  test.skip(run !== 'R1');
  test('AT-19 repair with four eyes', async ({ browser }) => {
    const checker = await as(browser, 'op-checker', '/repair');
    const row = checker.getByTestId('repair-row').filter({ hasText: /SEED01|250\.00/ }).first();
    await expect(row).toBeVisible({ timeout: 15_000 });
    await snap(checker, 'at19-1-repair-queue-checker');
    await row.click();
    await expect(checker.getByTestId('case-amount')).toHaveText('S$250.00');
    await checker.waitForTimeout(1500);
    await expect(checker.getByTestId('claim')).toHaveCount(0);
    await snap(checker, 'at19-2-checker-no-claim');

    const maker = await as(browser, 'op-maker', '/repair');
    await maker.getByTestId('repair-row').filter({ hasText: /SEED01|250\.00/ }).first().click();
    const claim = maker.getByTestId('claim');
    if (await claim.isVisible({ timeout: 3000 }).catch(() => false)) await claim.click();
    // A reason has to be picked before anything can be sent, and an answer the hub did not give is refused in words.
    const send = maker.getByTestId('send-approval');
    const reason = maker.getByLabel('Reason', { exact: true });
    await maker.getByTestId('action-RESOLVE_FAILED').click();
    await expect(send).toBeDisabled();
    await reason.selectOption({ index: 1 });
    await send.click();
    await expect(maker.getByTestId('repair-problem')).toBeVisible({ timeout: 15_000 });
    console.log('AT-19 before the hub check: ' + (await maker.getByTestId('repair-problem').innerText()).replace(/\n+/g, ' | '));
    await snap(maker, 'at19-3-failed-refused-before-check');
    await maker.getByTestId('check-hub').click();
    await expect(maker.getByTestId('hub-latest')).toBeVisible({ timeout: 15_000 });
    console.log('AT-19 hub: ' + (await maker.getByTestId('hub-latest').innerText()));
    await maker.goto(maker.url());
    await maker.getByRole('radio', { name: /Release the money/ }).click();
    await expect(send).toBeDisabled();
    const options = await reason.locator('option').allInnerTexts();
    console.log('AT-19 reasons: ' + options.join(' | '));
    expect(options[0]).toBe('Choose a reason');
    expect(options).toContain('Released by operations');
    expect(options.join(' ')).not.toMatch(/[A-Z]+_[A-Z]+/);
    await expect(reason).toHaveValue('');
    await snap(maker, 'at19-4-reason-list');
    await reason.selectOption({ label: 'Released by operations' });
    await expect(send).toBeEnabled();
    await maker.getByLabel('Note for the checker').fill('Hub has no record of it.');
    await snap(maker, 'at19-5-maker-prepared');
    await send.click();
    await expect(maker.getByTestId('case-waiting')).toBeVisible({ timeout: 15_000 });
    await maker.goto('/approvals');
    await maker.getByTestId('approval-row').first().click();
    await expect(maker.getByTestId('approve')).toHaveCount(0);
    await snap(maker, 'at19-6-maker-cannot-approve');

    await checker.goto('/approvals');
    await checker.getByTestId('approval-row').first().click();
    await expect(checker.getByTestId('diff')).toBeVisible();
    console.log('AT-19 checker reads: ' + (await checker.getByTestId('diff').innerText()).replace(/\n+/g, ' | '));
    await expect(checker.getByText(/Released by operations/).first()).toBeVisible();
    await snap(checker, 'at19-7-checker-diff');
    await checker.getByTestId('approve').click();
    await expect(checker.getByTestId('decided')).toContainText('Approved');
    await snap(checker, 'at19-8-approved');
  });

  test('AT-20 search, trace, evidence', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/search');
    await maker.getByLabel('Reference').fill('pmt_01JD0000000000000000SEED01');
    await maker.getByTestId('search-go').click();
    await expect(maker.getByTestId('hit').first()).toBeVisible({ timeout: 15_000 });
    await snap(maker, 'at20-1-search');
    await maker.getByTestId('hit').first().click();
    await maker.getByTestId('open-trace').click();
    await expect(maker.getByTestId('step').first()).toBeVisible({ timeout: 15_000 });
    await snap(maker, 'at20-2-trace');
    await maker.getByTestId('export-evidence').click();
    await maker.getByLabel('Reason').selectOption({ index: 1 });
    await maker.getByTestId('download').click();
    await expect(maker.getByTestId('fingerprint')).toBeVisible({ timeout: 15_000 });
    await snap(maker, 'at20-3-evidence');
  });
});

test.describe('R3', () => {
  test.skip(run !== 'R3');
  test('AT-07 limits and approvals screens', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/limits');
    await expect(maker.getByRole('columnheader', { name: 'Channel' })).toBeVisible({ timeout: 15_000 });
    console.log('AT-07 caps: ' + (await maker.getByTestId('cap-row').allInnerTexts()).map((x) => x.replace(/\s+/g, ' ')).join(' | '));
    for (const name of ['All channels', 'Web', 'Mobile']) await expect(maker.getByRole('cell', { name, exact: true }).first()).toBeVisible();
    await snap(maker, 'at07-1-limits');
    const checker = await as(browser, 'op-checker', '/approvals');
    await checker.waitForTimeout(2500);
    await snap(checker, 'at07-2-approvals');
  });
});

test.describe('R4', () => {
  test.skip(run !== 'R4');
  test('AT-20 match', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/match');
    await expect(maker.getByTestId('match-row').first()).toBeVisible({ timeout: 20_000 });
    await snap(maker, 'at20-4-match');
    await maker.getByTestId('match-row').first().click();
    await maker.waitForTimeout(1500);
    await snap(maker, 'at20-5-match-item');
  });
});

// A cap lowered by hand: the maker raises it on Limits, cannot approve it, the checker reads before and after and approves.
test.describe('R2b', () => {
  test.skip(run !== 'R2b');
  test('AT-07 lower a cap by hand', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/limits');
    await expect(maker.locator('#limit-type')).toBeVisible({ timeout: 15_000 });
    await maker.waitForTimeout(1500);
    const before = await maker.getByTestId('cap-row').allInnerTexts();
    console.log('AT-07 before: ' + before.map((x) => x.replace(/\s+/g, ' ')).join(' | '));
    console.log('AT-07 types: ' + (await maker.locator('#limit-type option').allInnerTexts()).join(' | '));
    console.log('AT-07 form labels: ' + (await maker.locator('form label').allInnerTexts()).join(' | '));
    await maker.locator('#limit-type').selectOption(process.env['CAP_TYPE'] ?? 'SG_FAST');
    await maker.locator('#limit-daily').fill(process.env['CAP_DAILY'] ?? '5000');
    await maker.locator('#limit-per').fill(process.env['CAP_PER'] ?? '200');
    await maker.locator('#limit-reason').fill('Demo: lower the cap');
    await snap(maker, 'at07-3-propose-cap');
    await maker.getByTestId('send-limit').click();
    await expect(maker.getByTestId('sent')).toBeVisible({ timeout: 15_000 });
    await snap(maker, 'at07-4-sent');
    await maker.goto('/approvals');
    await maker.getByTestId('approval-row').first().click();
    await expect(maker.getByTestId('approve')).toHaveCount(0);
    await expect(maker.getByTestId('own-note')).toBeVisible();
    await snap(maker, 'at07-5-maker-cannot-approve');
    const checker = await as(browser, 'op-checker', '/approvals');
    await checker.getByTestId('approval-row').first().click();
    await expect(checker.getByTestId('diff')).toBeVisible();
    console.log('AT-07 diff: ' + (await checker.getByTestId('diff').innerText()).replace(/\s+/g, ' '));
    await snap(checker, 'at07-6-checker-diff');
    await checker.getByTestId('approve').click();
    await expect(checker.getByTestId('decided')).toContainText('Approved');
    await maker.goto('/limits');
    await expect(maker.getByTestId('cap-row').first()).toBeVisible({ timeout: 15_000 });
    console.log('AT-07 after: ' + (await maker.getByTestId('cap-row').allInnerTexts()).map((x) => x.replace(/\s+/g, ' ')).join(' | '));
    await snap(maker, 'at07-7-in-force');
  });
});
