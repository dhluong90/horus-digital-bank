import { expect, test } from '@playwright/test';
import { MOCK, reset, signInAs } from './support';
import { shoot } from './shots';

test.beforeEach(reset);

test('match: a mismatch opens in repair, and settledAgrees never claims more than it checked', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Tue 15 Dec');
  const line = page.getByTestId('settled-line');
  await expect(line).toContainText('Settled totals differ from the hub report');
  await expect(line).toContainText('only');
  const text = (await page.locator('main').innerText()).toLowerCase();
  expect(text).not.toContain('reconciled to settlement');
  expect(text).not.toContain('nostro');

  await page.getByTestId('match-row').first().click();
  await expect(page.getByTestId('item-amount')).toHaveText('S$250.00');
  await page.getByTestId('open-in-repair').click();
  await expect(page).toHaveURL(/\/repair\/rc_0042$/);
  await expect(page.getByTestId('case-amount')).toHaveText('S$250.00');
  await expect(page.getByRole('heading', { name: 'Repair case' })).toBeVisible();
});

test('match: a clean day reads "Settled totals agree" and a hub-only line opens a money case', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await page.getByTestId('match-row').filter({ hasText: 'HUB-88120' }).click();
  await page.getByTestId('open-money-case').click();
  await expect(page.getByText('A money case is open')).toBeVisible();
  await page.getByTestId('run-row').filter({ hasText: 'Mon 14 Dec' }).click();
  await expect(page.getByTestId('settled-line')).toContainText('Settled totals agree with the hub report');
  await expect(page.getByText('Everything matches')).toBeVisible();
});

test('a viewer reads the match and has no way to open a case', async ({ page }) => {
  await signInAs(page, 'mei', '/match');
  await page.getByTestId('match-row').first().click();
  await expect(page.getByTestId('open-in-repair')).toHaveCount(0);
  await expect(page.getByText('Nothing changes by itself. A person decides.')).toBeVisible();
});

const miss = (date: string) => fetch(`${MOCK}/__missed-day?date=${date}`);

test('match: every day ran, so no day is listed as did not run', async ({ page }) => {
  await signInAs(page, 'aisha', '/match');
  await expect(page.getByTestId('run-row').first()).toBeVisible();
  await expect(page.getByTestId('missed-day')).toHaveCount(0);
  await expect(page.getByTestId('missed-failed')).toHaveCount(0);
  await shoot(page, 'match-all-days-ran');
});

test('match: a maker sees a missed day like the other days, with a red dot, and matches it with one action', async ({ page }) => {
  await miss('2026-12-27');
  await signInAs(page, 'aisha', '/match');
  const day = page.getByTestId('missed-day');
  await expect(day).toHaveCount(1);
  await expect(day).toContainText('Sun 27 Dec');
  await expect(day.locator('.st.bad')).toHaveText('Did not run');
  await expect(day.getByTestId('match-this-day')).toHaveText('Match this day');
  await shoot(page, 'match-one-day-did-not-run-maker');

  await day.getByTestId('match-this-day').click();
  await expect(page).toHaveURL(/\/match\/mr_/);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Sun 27 Dec');
  await expect(page.getByTestId('missed-day')).toHaveCount(0);
});

test('match: three missed days read as three rows of the same kind', async ({ page }) => {
  await miss('2026-12-27');
  await miss('2026-12-26');
  await miss('2026-12-25');
  await signInAs(page, 'aisha', '/match');
  const days = page.getByTestId('missed-day');
  await expect(days).toHaveCount(3);
  await expect(days.locator('.st.bad')).toHaveCount(3);
  await expect(days.getByTestId('match-this-day')).toHaveCount(3);
  await shoot(page, 'match-three-days-did-not-run-maker');
});

test('match: a viewer is told who can match the day and has no button', async ({ page }) => {
  await miss('2026-12-27');
  await miss('2026-12-26');
  await miss('2026-12-25');
  await signInAs(page, 'mei', '/match');
  const days = page.getByTestId('missed-day');
  await expect(days).toHaveCount(3);
  await expect(days.first().locator('.st.bad')).toHaveText('Did not run');
  await expect(days.first()).toContainText('A maker or checker can match this day.');
  await expect(page.getByTestId('match-this-day')).toHaveCount(0);
  await shoot(page, 'match-three-days-did-not-run-viewer');
});

test('match: a failed read of the missed days says so and never looks like every day ran', async ({ page }) => {
  await fetch(`${MOCK}/__missed-fail`);
  await signInAs(page, 'aisha', '/match');
  await expect(page.getByTestId('run-row').first()).toBeVisible();
  await expect(page.getByTestId('missed-failed')).toHaveText('We could not check for days that did not run. Reload the page.');
  await expect(page.getByTestId('missed-day')).toHaveCount(0);
  await shoot(page, 'match-missed-days-could-not-be-read');
});

test('match: the request key belongs to the day, so a lost answer for one day never blocks another', async ({ page }) => {
  await miss('2026-12-27');
  await miss('2026-12-26');
  await signInAs(page, 'aisha', '/match');
  const keys: Record<string, string> = {};
  let first = true;
  await page.route('**/api/v1/ops/match-runs', async (route) => {
    const req = route.request();
    if (req.method() !== 'POST') return route.fallback();
    const day = (req.postDataJSON() as { businessDate: string }).businessDate;
    keys[`${day}#${Object.keys(keys).length}`] = req.headers()['idempotency-key'] ?? '';
    if (first) { first = false; return route.abort(); } // the answer for the first day is lost
    return route.fallback();
  });
  const days = page.getByTestId('missed-day');
  await days.filter({ hasText: 'Sun 27 Dec' }).getByTestId('match-this-day').click();
  await expect.poll(() => Object.keys(keys).length).toBe(1);
  await days.filter({ hasText: 'Sat 26 Dec' }).getByTestId('match-this-day').click();
  await expect(page).toHaveURL(/\/match\/mr_/); // not refused: the other day has a key of its own
  const [k27, k26] = Object.values(keys);
  expect(k27).toBeTruthy();
  expect(k26).not.toEqual(k27);
});
