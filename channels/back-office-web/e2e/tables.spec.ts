import { expect, test, type Page } from '@playwright/test';
import { resolve } from 'node:path';
import { reset, signInAs } from './support';

// Every column of every table is readable on a laptop without sideways scrolling (#643). The ids are as long as the real ones.
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const hit = (over: object) => ({ paymentType: 'SG_FAST_ACCOUNT', partyId: 'party_1', currency: 'SGD', amountMinor: 25000, debtorName: 'Tan W*** M***', creditorName: 'Lim M*** L***', createdAt: '2026-12-24T06:01:00Z', ...over });
const HITS = [
  hit({ paymentId: 'pmt_01JD0000000000000000SEED', endToEndId: 'E2E01JD0000000000000000SEED', status: 'FAILED' }),
  hit({ paymentId: 'pmt_01MAKQGC0QNJGTSSE79K3N91XX', status: 'PENDING_AUTH', amountMinor: 125000000 }),
  hit({ paymentId: 'pmt_01MAKQJ6BMZ7E9N9BMR84EMD83', hubReference: 'HUB-20261224-000005', status: 'RESERVED', creditorName: 'Island Telco' }),
];
const line = (over: object) => ({ needsWork: true, classification: 'EXCEPTION', outcome: 'OURS_ONLY', ourStatus: 'UNKNOWN', amount: sgd(100160), ...over });
const LINES = [
  line({ itemId: 'mi_1', paymentId: 'pmt_01MAKQGC0QNJGTSSE79K3N91XX' }),
  line({ itemId: 'mi_2', endToEndId: 'E2E01JD0000000000000000SEE2', ourStatus: 'PENDING_AUTH', amount: sgd(125000000) }),
  line({ itemId: 'mi_3', outcome: 'HUB_ONLY', hubReference: 'HUB-20261224-000005', ourStatus: undefined, hubStatus: 'ACSC' }),
];

/** SHOTS_DIR=<folder> also writes each table as a picture. */
async function snap(page: Page, name: string): Promise<void> {
  const out = process.env['SHOTS_DIR'];
  if (out) await page.screenshot({ path: resolve(out, `${page.viewportSize()?.width}x${page.viewportSize()?.height}-${name}.png`) });
}

async function withLongIds(page: Page, hits = HITS): Promise<void> {
  await page.route(/\/api\/v1\/ops\/payments\?/, (r) => r.fulfill({ json: { data: hits } }));
  await page.route(/\/api\/v1\/ops\/match-runs\/[^/]+\/items/, (r) => r.fulfill({ json: { data: LINES } }));
}

/** The text of every cell that is cut: past the edge of its card, or wider than the cell itself. */
const cutCells = (page: Page) =>
  page.locator('table.t').evaluateAll((tables) =>
    tables.flatMap((table) => {
      const edge = (table.closest('.card') ?? table).getBoundingClientRect().right;
      return [...table.querySelectorAll('th, td')].flatMap((cell) => {
        const text = document.createRange();
        text.selectNodeContents(cell);
        const right = Math.max(cell.getBoundingClientRect().right, text.getBoundingClientRect().right);
        return right > edge + 0.5 || text.getBoundingClientRect().right > cell.getBoundingClientRect().right + 0.5 ? [cell.textContent ?? ''] : [];
      });
    }),
  );

/** Every text that runs past the edge of the list, card or comparison it sits in. */
const cutText = (page: Page) =>
  page.locator('.pane').evaluateAll((panes) =>
    panes.flatMap((pane) =>
      [...pane.querySelectorAll('*')].flatMap((el) =>
        [...el.childNodes].flatMap((node) => {
          if (node.nodeType !== Node.TEXT_NODE || !node.textContent?.trim()) return [];
          const text = document.createRange();
          text.selectNodeContents(node);
          const edge = (el.closest('.diff, .card') ?? pane).getBoundingClientRect().right;
          return text.getBoundingClientRect().right > edge + 0.5 ? [node.textContent] : [];
        }),
      ),
    ),
  );

/** Every button and field that runs past the edge of its pane. */
const cutControls = (page: Page) =>
  page.locator('.pane').evaluateAll((panes) =>
    panes.flatMap((pane) =>
      [...pane.querySelectorAll('button, a, input, select, textarea')].flatMap((c) => (c.getBoundingClientRect().right > pane.getBoundingClientRect().right + 0.5 ? [c.textContent || c.id] : [])),
    ),
  );

/** Each heading starts, or for money ends, where the cells under it do. Returns the columns that do not. */
const offColumns = (page: Page) =>
  page.locator('table.t').evaluateAll((tables) =>
    tables.flatMap((table) => {
      const side = (el: Element) => {
        const box = el.getBoundingClientRect();
        const css = getComputedStyle(el);
        return css.textAlign === 'right' ? box.right - parseFloat(css.paddingRight) : box.left + parseFloat(css.paddingLeft);
      };
      const heads = [...table.querySelectorAll('thead th')].map(side);
      const near = (x: number) => heads.some((h) => Math.abs(h - x) < 1);
      return [...table.querySelectorAll('tbody > tr > *')].flatMap((cell) => (near(side(cell)) ? [] : [cell.textContent ?? '']));
    }),
  );

/** Money stays on one line, ends at the same place in every row, and its heading sits above it. */
async function amountsLineUp(page: Page): Promise<void> {
  const amounts = await page.locator('table.t td.num').evaluateAll((cells) =>
    cells.map((c) => {
      const r = document.createRange();
      r.selectNodeContents(c);
      return { right: Math.round(r.getBoundingClientRect().right), lines: new Set([...r.getClientRects()].map((x) => Math.round(x.top))).size, align: getComputedStyle(c).textAlign };
    }),
  );
  expect(amounts.length).toBeGreaterThan(0);
  expect(new Set(amounts.map((a) => a.right)).size).toBe(1);
  expect(amounts.every((a) => a.lines === 1 && a.align === 'right')).toBe(true);
}

for (const width of [1440, 1280]) {
  test.describe(`${width} wide`, () => {
    test.use({ viewport: { width, height: 900 } });
    test.beforeEach(reset);

    test('search results show the payment, to, amount and status in full', async ({ page }) => {
      await withLongIds(page);
      await signInAs(page, 'aisha', '/search');
      await page.getByLabel('Reference').fill('pmt');
      await page.getByTestId('search-go').click();
      await expect(page.getByTestId('hit')).toHaveCount(3);
      await expect(page.getByText('3 payments found, newest first.')).toBeVisible();
      await snap(page, 'search');
      expect(await cutCells(page)).toEqual([]);
      expect(await cutControls(page)).toEqual([]);
      expect(await offColumns(page)).toEqual([]);
      await amountsLineUp(page);
    });

    test('match with the hub shows both sides and the amount in full', async ({ page }) => {
      await withLongIds(page);
      await signInAs(page, 'aisha', '/match');
      await expect(page.getByTestId('match-row')).toHaveCount(3);
      await snap(page, 'match');
      expect(await cutCells(page)).toEqual([]);
      expect(await cutControls(page)).toEqual([]);
      expect(await offColumns(page)).toEqual([]);
      await amountsLineUp(page);
    });

    test('limits and switches show every column in full', async ({ page }) => {
      await signInAs(page, 'aisha', '/limits');
      await expect(page.getByTestId('cap-row').first()).toBeVisible();
      await snap(page, 'limits');
      expect(await cutCells(page)).toEqual([]);
      expect(await cutControls(page)).toEqual([]);
      expect(await offColumns(page)).toEqual([]);
    });

    test('the repair list and the approval comparison show every word and amount in full', async ({ page }) => {
      await signInAs(page, 'aisha', '/repair');
      await expect(page.getByTestId('repair-row').first()).toBeVisible();
      await snap(page, 'repair');
      expect(await cutText(page)).toEqual([]);
      await page.goto('/approvals');
      await page.getByText('PayNow limit').first().click();
      await expect(page.locator('.diff')).toBeVisible();
      await snap(page, 'approval');
      expect(await cutText(page)).toEqual([]);
    });
  });
}

test('one payment is counted as one payment', async ({ page }) => {
  await reset();
  await withLongIds(page, HITS.slice(0, 1));
  await signInAs(page, 'aisha', '/search');
  await page.getByLabel('Reference').fill('pmt');
  await page.getByTestId('search-go').click();
  await expect(page.getByText('1 payment found', { exact: true })).toBeVisible();
  await snap(page, 'search-one');
});
