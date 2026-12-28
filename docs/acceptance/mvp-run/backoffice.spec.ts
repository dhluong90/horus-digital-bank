import { expect, test, type Browser, type Page } from '@playwright/test';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';

const out = resolve(process.env['SHOTS_DIR'] ?? '../../docs/acceptance/mvp-screens');
const run = process.env['RUN'] ?? 'R1';
const base = process.env['E2E_BASE_URL'] ?? 'http://localhost:8083';
const WITH = new Set((process.env['ACCEPT_WITH'] ?? '').split(/[\s,]+/).filter(Boolean));
const has = (...prs: number[]) => prs.every((n) => WITH.has(String(n)));
test.use({ deviceScaleFactor: 1, viewport: { width: 1440, height: 900 } });

test.setTimeout(120_000);
test.afterEach(async ({ browser }, info) => { if (info.status !== info.expectedStatus) await failurePhotos(browser, info.title, info.errors.map((e) => e.message ?? '')); });

async function failurePhotos(browser: Browser, title: string, errors: string[]) {
  const slug = `${run}-${title}`.toLowerCase().replace(/[^a-z0-9]+/g, '-').slice(0, 70);
  mkdirSync(out, { recursive: true });
  writeFileSync(resolve(out, `FAIL-${slug}.txt`), errors.map((e) => e.replace(/\u001b\[[0-9;]*m/g, '').split('\n').slice(0, 6).join('\n')).join('\n---\n') + '\n');
  for (const [i, p] of browser.contexts().flatMap((c) => c.pages()).entries()) {
    console.log(`FAILED ${title}, page ${i + 1}, headings: ${(await p.locator('h1, h2').allInnerTexts().catch(() => ['not readable'])).join(' | ')}`);
    await photo(p, `FAIL-${slug}-${i + 1}`).catch((e) => console.log(`FAILED ${title}, no picture of page ${i + 1}: ${String(e).split('\n')[0]}`));
  }
}

async function anotherMakerCannot(browser: Browser, title: string | RegExp) {
  const aisha = await as(browser, 'aisha', '/approvals');
  await aisha.getByTestId('approval-row').filter({ hasText: title }).click();
  await expect(aisha.getByTestId('diff')).toBeVisible({ timeout: 15_000 });
  console.log('FOUR EYES another maker reads: ' + (await aisha.locator('.pane').last().innerText()).replace(/\s+/g, ' ').slice(0, 300));
  await expect(aisha.getByTestId('approve')).toHaveCount(0);
  await snap(aisha, 'four-eyes-another-maker');
}

async function screenIs(page: Page, name: string, wanted?: RegExp) {
  await expect(page.locator('[aria-label="Loading"]'), `${name}: nothing is loading`).toHaveCount(0, { timeout: 15_000 });
  await expect(page.getByTestId('signin'), `${name}: signed in`).toHaveCount(0);
  await expect(page.getByTestId('who-name'), `${name}: signed in`).toBeVisible();
  const errors = (await page.locator('[role=alert], [data-testid$="problem"]').filter({ visible: true }).allInnerTexts()).map((x) => x.replace(/\s+/g, ' ').trim());
  errors.push(...(await page.locator('body').innerText()).split('\n').filter((x) => /something went wrong|we could not/i.test(x)));
  const is = (words: RegExp | undefined, x: string) => words !== undefined && new RegExp(words.source, 'i').test(x); // a style may show the words in capitals
  expect(errors.filter((x) => !is(wanted, x)), `${name}: no other error is on the screen`).toEqual([]);
  if (wanted) expect(errors.length, `${name}: the screen says ${wanted}`).toBeGreaterThan(0);
  return (await page.locator('h1, h2').allInnerTexts()).map((x) => x.replace(/\s+/g, ' ').trim());
}
async function snap(page: Page, name: string, wanted?: RegExp) {
  const before = await screenIs(page, name, wanted);
  await photo(page, name);
  await page.waitForTimeout(500);
  expect(await screenIs(page, name, wanted), `${name}: the same screen after the picture`).toEqual(before);
}
interface KeptPayment { id: string; minor: number; reference: string }
const kept = (key: string) => JSON.parse(readFileSync(resolve(out, `kept-${key}.json`), 'utf8')) as KeptPayment;
const sgd = (minor: number) => 'S$' + (minor / 100).toLocaleString('en-SG', { minimumFractionDigits: 2 });
const said = async (l: ReturnType<Page['locator']>) => (await l.innerText()).replace(/\s+/g, ' ').trim();
async function findPayment(page: Page, k: KeptPayment, status: string) {
  await page.locator('#s-ref').fill(k.id);
  await page.getByTestId('search-go').click();
  const hit = page.getByTestId('hit');
  await expect(hit.filter({ hasText: k.reference })).toHaveCount(1, { timeout: 15_000 });
  await expect(hit).toHaveCount(1);
  await expect(hit.locator('td').nth(2)).toHaveText(sgd(k.minor));
  await expect(hit.locator('td').nth(3)).toContainText(status);
  return hit;
}
interface TraceStep { at: string; kind: string; title: string }
interface TraceRead { paymentId: string; amountMinor: number; hubReference?: string; steps: TraceStep[] }
async function openTrace(page: Page, k: KeptPayment) {
  const read = page.waitForResponse((r) => r.request().method() === 'GET' && new URL(r.url()).pathname.endsWith(`/ops/payments/${k.id}/trace`) && r.ok(), { timeout: 20_000 });
  await page.getByTestId('open-trace').click();
  const trace = (await (await read).json()) as TraceRead;
  await expect(page).toHaveURL(new RegExp(`/trace/${k.id}$`));
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(k.reference);
  await expect(page.getByTestId('trace-amount')).toHaveText(sgd(k.minor));
  expect(trace).toMatchObject({ paymentId: k.id, amountMinor: k.minor, hubReference: k.reference });
  await expect(page.getByTestId('step')).toHaveCount(trace.steps.length);
  expect(await page.getByTestId('step').evaluateAll((all) => all.map((x) => [x.getAttribute('data-kind'), x.querySelector('b')?.textContent]))).toEqual(trace.steps.map((x) => [x.kind, x.title]));
  const kinds = new Set(trace.steps.map((x) => x.kind));
  for (const kind of ['PROCESS', 'RULE', 'HUB']) expect(kinds, `the trace has a ${kind} step`).toContain(kind);
  const times = trace.steps.map((x) => Date.parse(x.at));
  expect(times, 'in the order of time').toEqual([...times].sort((a, b) => a - b));
  console.log(`TRACE ${k.id}: ` + trace.steps.map((x) => `${x.at} ${x.kind} ${x.title}`).join(' | '));
}
const capRows = async (page: Page) => {
  await expect(page.locator('#limit-type').or(page.getByTestId('cap-row')).first()).toBeVisible({ timeout: 15_000 });
  await page.waitForTimeout(1500);
  await screenIs(page, 'limits');
  return page.getByTestId('cap-group').evaluateAll((groups) =>
    groups.flatMap((g) => {
      const words = (el: Element | null | undefined) => (el?.textContent ?? '').replace(/\s+/g, ' ').trim();
      return [...g.querySelectorAll('[data-testid=cap-row]')].map((row) => [words(g.querySelector('th')), ...[...row.querySelectorAll('td')].slice(0, 3).map(words)]);
    }),
  );
};
const diffRows = (page: Page) =>
  page.getByTestId('diff').locator('.dr').evaluateAll((all) =>
    all.map((x) => ['.k', '.o', '.n'].map((c) => (x.querySelector(c)?.textContent ?? '').replace(/\s+/g, ' ').trim())),
  );
async function photo(page: Page, name: string) {
  mkdirSync(out, { recursive: true });
  for (const [w, h] of [[1440, 900], [1440, 1200]] as const) {
    await page.setViewportSize({ width: w, height: h });
    await page.waitForTimeout(300);
    await page.screenshot({ path: resolve(out, `${w}x${h}-${name}.png`) });
  }
  await page.setViewportSize({ width: 1440, height: 900 });
  writeFileSync(resolve(out, `${name}.page`), await page.locator('body').innerText());
}
const PASSWORD = { 'op-maker': 'Maker-demo-1', 'op-checker': 'Checker-demo-1', mei: 'Mei-demo-1', aisha: 'Aisha-demo-1', daniel: 'Daniel-demo-1' } as const;
async function as(browser: Browser, user: keyof typeof PASSWORD, path = '/') {
  const ctx = await browser.newContext({ baseURL: base, viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
  const page = await ctx.newPage();
  await page.goto('/');
  await page.getByTestId('signin').click();
  await page.locator('#username').fill(user);
  await page.locator('#password').fill(PASSWORD[user]);
  await page.locator('#kc-login').click();
  await expect(page.getByTestId('who-name')).toBeVisible({ timeout: 20_000 });
  const entry = MENU.find(([, at]) => at === path);
  if (path !== '/') await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: new RegExp(`^${entry![0]}`) }).click();
  return page;
}

test.describe('R1', () => {
  test.skip(run !== 'R1');
  test('AT-19 repair with four eyes', async ({ browser }) => {
    const checker = await as(browser, 'op-checker', '/repair');
    const row = checker.getByTestId('repair-row').filter({ hasText: 'SEED01' });
    await expect(row).toHaveCount(1, { timeout: 15_000 });
    await expect(row).toContainText('S$250.00');
    await snap(checker, 'at19-1-repair-queue-checker');
    await row.click();
    await expect(checker.getByTestId('case-amount')).toHaveText('S$250.00');
    await checker.waitForTimeout(1500);
    await expect(checker.getByTestId('claim')).toHaveCount(0);
    await snap(checker, 'at19-2-checker-no-claim');

    const maker = await as(browser, 'op-maker', '/repair');
    await maker.getByTestId('repair-row').filter({ hasText: 'SEED01' }).click();
    const claim = maker.getByTestId('claim');
    if (await claim.isVisible({ timeout: 3000 }).catch(() => false)) await claim.click();
    const send = maker.getByTestId('send-approval');
    const reason = maker.getByLabel('Reason', { exact: true });
    await maker.getByTestId('action-RESOLVE_FAILED').click();
    await expect(send).toBeDisabled();
    await reason.selectOption({ index: 1 });
    await send.click();
    await expect(maker.getByTestId('repair-problem')).toBeVisible({ timeout: 15_000 });
    console.log('AT-19 before the hub check: ' + (await maker.getByTestId('repair-problem').innerText()).replace(/\n+/g, ' | '));
    await snap(maker, 'at19-3-failed-refused-before-check', /\S/);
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
    await maker.getByTestId('approval-row').filter({ hasText: 'SEED01' }).click();
    await expect(maker.getByTestId('own-note')).toBeVisible({ timeout: 15_000 });
    await expect(maker.getByTestId('approve')).toHaveCount(0);
    await snap(maker, 'at19-6-maker-cannot-approve');

    await checker.goto('/approvals');
    await checker.getByTestId('approval-row').filter({ hasText: 'SEED01' }).click();
    await expect(checker.getByTestId('diff')).toBeVisible();
    await expect(checker.getByRole('heading', { level: 1 })).toContainText('SEED01');
    console.log('AT-19 checker reads: ' + (await checker.getByTestId('diff').innerText()).replace(/\n+/g, ' | '));
    await expect(checker.getByText(/Released by operations/).first()).toBeVisible();
    await snap(checker, 'at19-7-checker-diff');
    await checker.getByTestId('approve').click();
    await expect(checker.getByTestId('decided')).toContainText('Approved');
    await snap(checker, 'at19-8-approved');
  });

  test('AT-20 search, trace, evidence', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/search');
    const k = kept('at02');
    const hit = await findPayment(maker, k, 'Settled');
    await snap(maker, 'at20-1-search');
    await hit.click();
    await openTrace(maker, k);
    await snap(maker, 'at20-2-trace');
    await maker.getByTestId('export-evidence').click();
    await expect(maker.getByRole('heading', { name: k.reference })).toBeVisible({ timeout: 15_000 });
    const print = maker.getByTestId('fingerprint');
    expect((await said(print)).replace(/ /g, '')).not.toMatch(/^[0-9a-f]{64}$/); // none before the export
    const reason = maker.getByLabel('Reason');
    await reason.selectOption({ index: 1 });
    const chosen = await reason.inputValue();
    const saved = maker.waitForEvent('download', { timeout: 20_000 });
    await maker.getByTestId('download').click();
    const file = JSON.parse(readFileSync((await (await saved).path())!, 'utf8')) as { paymentId: string; reason: string; unmasked: boolean; fingerprint: string; trace: TraceRead };
    await expect(maker.getByTestId('logged')).toBeVisible({ timeout: 15_000 });
    console.log(`AT-20 evidence: ${file.paymentId}, ${file.reason}, ${file.trace.steps.length} steps, ${file.fingerprint}; ${await said(maker.getByTestId('logged'))}`);
    expect(file).toMatchObject({ paymentId: k.id, reason: chosen, unmasked: false });
    expect(file.trace).toMatchObject({ amountMinor: k.minor, hubReference: k.reference });
    expect(file.trace.steps.length).toBeGreaterThan(0);
    expect(JSON.stringify(file)).not.toContain('Lim Mei Ling');
    expect(file.fingerprint).toMatch(/^[0-9a-f]{64}$/);
    expect((await said(print)).replace(/ /g, '')).toBe(file.fingerprint);
    await snap(maker, 'at20-3-evidence');
  });

  (has(748) ? test : test.skip)('AT-20 who reads the notes in a trace', async ({ browser }) => {
    const k = kept('at02');
    const at = async (user: 'mei' | 'op-maker' | 'op-checker') => {
      const page = await as(browser, user, '/search');
      await (await findPayment(page, k, 'Settled')).click();
      await openTrace(page, k);
      return page;
    };
    const openNote = async (page: Page) => {
      await page.getByTestId('filter-AUDIT').click();
      await page.getByTestId('step').filter({ hasText: /export/i }).first().click();
      await expect(page.getByTestId('step-title')).toHaveText(/export/i);
    };
    const exported = async (page: Page, unmasked: boolean) => {
      await page.getByTestId('export-evidence').click();
      const reason = page.getByLabel('Reason');
      await reason.selectOption({ index: 2 });
      const box = page.getByRole('checkbox', { name: 'Include full names and notes' });
      if (unmasked) await box.check();
      const saved = page.waitForEvent('download', { timeout: 20_000 });
      await page.getByTestId('download').click();
      const file = JSON.parse(readFileSync((await (await saved).path())!, 'utf8')) as { unmasked: boolean; trace: TraceRead };
      expect(file.unmasked).toBe(unmasked);
      return JSON.stringify(file.trace);
    };
    const maker = await at('op-maker');
    const viewer = await at('mei');
    const checker = await at('op-checker');
    await maker.getByTestId('export-evidence').click();
    const note = (await maker.getByLabel('Reason').locator('option').nth(1).getAttribute('value'))!;
    expect(note).toBeTruthy();
    await maker.goBack();
    for (const page of [maker, checker]) {
      await openNote(page);
      await expect(page.getByText(note, { exact: true })).toBeVisible({ timeout: 15_000 });
      await expect(page.getByText('note recorded')).toHaveCount(0);
    }
    await openNote(viewer);
    await expect(viewer.getByText('note recorded', { exact: true })).toBeVisible({ timeout: 15_000 });
    await expect(viewer.getByText(note)).toHaveCount(0);
    await snap(viewer, 'at20-4-viewer-note-recorded');
    const masked = await exported(viewer, false);
    expect(masked).toContain('note recorded');
    expect(masked).not.toContain(note);
    expect(masked).toContain('Satish K***');
    expect(masked).not.toContain('Satish Kumar');
    expect(masked).not.toContain('Lim Mei Ling');
    await expect(viewer.getByRole('checkbox')).toHaveCount(0);
    const full = await exported(checker, true);
    expect(full).toContain(note);
    expect(full).toContain('Satish Kumar');
    expect(full).not.toContain('Lim Mei Ling');
    expect(full).not.toContain('note recorded');
  });
});

test.describe('R3', () => {
  test.skip(run !== 'R3');
  test('AT-07 limits and approvals screens', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/limits');
    const rows = await capRows(maker);
    console.log('AT-07 caps: ' + JSON.stringify(rows));
    expect(rows.map((x) => x.slice(1)).sort()).toEqual([['All channels', 'S$1,000,000.00', 'S$500,000.00'], ['Mobile', 'S$1,000,000.00', 'S$500,000.00'], ['Web', 'S$1,000,000.00', 'S$500,000.00']]);
    expect(new Set(rows.map((x) => x[0]))).toEqual(new Set(['Pay Anyone (any kind)']));
    await snap(maker, 'at07-1-limits');
    const checker = await as(browser, 'op-checker', '/approvals');
    await expect(checker.getByRole('heading', { name: 'Approvals' }).first()).toBeVisible({ timeout: 15_000 });
    await checker.waitForTimeout(2500);
    await expect(checker.getByTestId('approval-row').filter({ hasText: /Pay Anyone \(any kind\) limit/ })).toHaveCount(0);
    await snap(checker, 'at07-2-approvals');
  });
});

test.describe('R2b', () => {
  test.skip(run !== 'R2b');
  test('AT-07 lower a cap by hand', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/limits');
    await expect(maker.locator('#limit-type')).toBeVisible({ timeout: 15_000 });
    const before = await capRows(maker);
    console.log('AT-07 before: ' + JSON.stringify(before));
    console.log('AT-07 types: ' + (await maker.locator('#limit-type option').allInnerTexts()).join(' | '));
    console.log('AT-07 form labels: ' + (await maker.locator('form label').allInnerTexts()).join(' | '));
    await maker.locator('#limit-type').selectOption(process.env['CAP_WORD'] ? { label: process.env['CAP_WORD'] } : (process.env['CAP_TYPE'] ?? 'SG_FAST'));
    const word = (await maker.locator('#limit-type option:checked').innerText()).trim();
    const [daily, per] = [Number(process.env['CAP_DAILY'] ?? '5000'), Number(process.env['CAP_PER'] ?? '200')];
    const title = `${word} limit, All channels`;
    const old = before.find((x) => x[0] === word && x[1] === 'All channels');
    const wanted = [word, 'All channels', sgd(daily * 100), sgd(per * 100)];
    expect(old, 'the limit is really changed').not.toEqual(wanted);
    await maker.locator('#limit-daily').fill(String(daily));
    await maker.locator('#limit-per').fill(String(per));
    await maker.locator('#limit-reason').fill('Demo: lower the cap');
    await snap(maker, 'at07-3-propose-cap');
    await maker.getByTestId('send-limit').click();
    await expect(maker.getByTestId('sent')).toBeVisible({ timeout: 15_000 });
    await snap(maker, 'at07-4-sent');
    await maker.goto('/approvals');
    await maker.getByTestId('approval-row').filter({ hasText: title }).click();
    await expect(maker.getByTestId('own-note')).toBeVisible({ timeout: 15_000 });
    await expect(maker.getByTestId('approve')).toHaveCount(0);
    await snap(maker, 'at07-5-maker-cannot-approve');
    await anotherMakerCannot(browser, title);
    const checker = await as(browser, 'op-checker', '/approvals');
    await checker.getByTestId('approval-row').filter({ hasText: title }).click();
    await expect(checker.getByTestId('diff')).toBeVisible();
    await expect(checker.getByRole('heading', { level: 1 })).toHaveText(title);
    const diff = await diffRows(checker);
    console.log('AT-07 diff: ' + JSON.stringify(diff));
    expect(diff.find((x) => x[0] === 'Daily limit')).toEqual(['Daily limit', old?.[2] ?? 'No bank cap', wanted[2]]);
    expect(diff.find((x) => x[0] === 'Limit for one payment')).toEqual(['Limit for one payment', old?.[3] ?? 'No bank cap', wanted[3]]);
    expect(diff.find((x) => x[0] === 'Applies to')?.[2]).toBe(`${word}, All channels`);
    await snap(checker, 'at07-6-checker-diff');
    await checker.getByTestId('approve').click();
    await expect(checker.getByTestId('decided')).toContainText('Approved');
    await maker.goto('/limits');
    const after = await capRows(maker);
    console.log('AT-07 after: ' + JSON.stringify(after));
    expect(after.filter((x) => x[0] === word && x[1] === 'All channels')).toEqual([wanted]);
    const others = (rows: string[][]) => rows.filter((x) => !(x[0] === word && x[1] === 'All channels'));
    expect(others(after), 'no other limit moved').toEqual(others(before));
    await snap(maker, 'at07-7-in-force');
  });
});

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

const cutControls = (page: Page) =>
  page.locator('.pane').evaluateAll((panes) =>
    panes.flatMap((pane) =>
      [...pane.querySelectorAll('button, a, input, select, textarea')].flatMap((c) => (c.getBoundingClientRect().right > pane.getBoundingClientRect().right + 0.5 ? [c.textContent || c.id] : [])),
    ),
  );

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

async function readable(page: Page, name: string, money: boolean) {
  mkdirSync(out, { recursive: true });
  const before = await screenIs(page, name);
  for (const width of [1440, 1280]) {
    await page.setViewportSize({ width, height: 900 });
    await page.waitForTimeout(400);
    await page.screenshot({ path: resolve(out, `${width}x900-${name}.png`) });
    const wide = await page.evaluate(() => document.documentElement.scrollWidth);
    const seen = { cells: await cutCells(page), text: await cutText(page), controls: await cutControls(page), columns: await offColumns(page) };
    console.log(`TABLE ${name} at ${width}: rows ${await page.locator('table.t tbody tr').count()}, page width ${wide}, ${JSON.stringify(seen)}; heads ${(await page.locator('table.t thead th').allInnerTexts()).join(' / ')}`);
    expect(wide).toBeLessThanOrEqual(width);
    expect(seen).toEqual({ cells: [], text: [], controls: [], columns: [] });
    if (money) await amountsLineUp(page);
    expect(await screenIs(page, name), `${name}: the same screen after the picture`).toEqual(before);
  }
  await page.setViewportSize({ width: 1440, height: 900 });
}
test.describe('tables', () => {
  test.skip(run !== 'tables');
  test('search', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/search');
    await maker.locator('#s-party').fill('C-1001');
    await maker.getByTestId('search-go').click();
    const hits = maker.getByTestId('hit');
    await expect(hits.first()).toBeVisible({ timeout: 15_000 });
    const k = kept('under-cap');
    const sent = hits.filter({ hasText: k.reference });
    await expect(sent).toHaveCount(1);
    await expect(sent).toContainText('S$15.00');
    await expect(sent).toContainText('Settled');
    await expect(hits.filter({ has: maker.getByText('S$9.00', { exact: true }) }).filter({ hasText: 'Settled' })).toHaveCount(1);
    for (const amount of ['S$250.00', 'S$20.00']) await expect(hits.filter({ has: maker.getByText(amount, { exact: true }) }).filter({ hasText: 'Rejected' }), `the refused ${amount}`).toHaveCount(1);
    await readable(maker, 'table-search', true);
    await findPayment(maker, k, 'Settled');
  });
  test('limits', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/limits');
    const rows = await capRows(maker);
    for (const [word, per] of [['Pay Anyone (any kind)', 'S$200.00'], ['Bill payment', 'S$10.00']]) expect(rows).toContainEqual([word, 'All channels', 'S$5,000.00', per]);
    await readable(maker, 'table-limits', false);
  });
  test('repair', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/repair');
    const row = maker.getByTestId('repair-row').filter({ hasText: 'SEED01' }); // the case the demo data opens
    await expect(row).toHaveCount(1, { timeout: 15_000 });
    await expect(row).toContainText('S$250.00');
    await readable(maker, 'table-repair', false);
  });
  test('approvals', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/limits');
    await maker.locator('#limit-type').selectOption({ label: 'PayNow' });
    await maker.locator('#limit-daily').fill('125000');
    await maker.locator('#limit-per').fill('25000');
    await maker.locator('#limit-reason').fill('Demo: a request to read');
    await maker.getByTestId('send-limit').click();
    await expect(maker.getByTestId('sent')).toBeVisible({ timeout: 15_000 });
    const checker = await as(browser, 'op-checker', '/approvals');
    await checker.getByTestId('approval-row').filter({ hasText: 'PayNow limit, All channels' }).click();
    await expect(checker.getByTestId('diff')).toBeVisible();
    const diff = await diffRows(checker);
    expect(diff.find((x) => x[0] === 'Daily limit')).toEqual(['Daily limit', 'No bank cap', 'S$125,000.00']);
    expect(diff.find((x) => x[0] === 'Limit for one payment')).toEqual(['Limit for one payment', 'No bank cap', 'S$25,000.00']);
    await readable(checker, 'table-approval', false);
  });
});
async function everyLine(page: Page) {
  await expect(page.getByTestId('toggle-lines')).toHaveText(/every line|all lines/i, { timeout: 20_000 });
  await page.getByTestId('toggle-lines').click();
  await expect(page.getByTestId('match-row').first()).toBeVisible({ timeout: 20_000 });
}
test.describe('table of the match', () => {
  test.skip(run !== 'tables-match');
  test('AT-20 match', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/search');
    await maker.locator('#s-party').fill('C-1001');
    await maker.locator('#s-amount').fill('10.00');
    await maker.getByTestId('search-go').click();
    const paid = maker.getByTestId('hit').filter({ has: maker.getByText('S$10.00', { exact: true }) }).filter({ hasText: 'Settled' });
    await expect(paid).toHaveCount(1, { timeout: 15_000 });
    const reference = await said(paid.locator('td').first().locator('button'));
    await maker.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: /^Match with the hub/ }).click();
    await everyLine(maker);
    const rows = maker.getByTestId('match-row');
    const lineOf = (text: string) => rows.filter({ hasText: text });
    await expect(lineOf(reference)).toHaveCount(1);
    for (const x of ['Matches', 'Settled', 'S$10.00']) await expect(lineOf(reference)).toContainText(x);
    const hubOnly = rows.filter({ has: maker.getByText('S$77.00', { exact: true }) });
    await expect(hubOnly).toHaveCount(1);
    for (const x of ['Missing on our side', 'No order']) await expect(hubOnly).toContainText(x);
    const differs = rows.filter({ has: maker.getByText('S$250.00', { exact: true }) }).filter({ hasText: 'Differs' });
    await expect(differs).toHaveCount(1);
    await hubOnly.click();
    await expect(maker.getByTestId('item-amount')).toHaveText('S$77.00');
    await snap(maker, 'at20-5-match-item');
    await readable(maker, 'table-match', true);
  });
});

const SWITCHED = 'Pay Anyone to an account';
test.describe('switch', () => {
  test.skip(run !== 'switch');
  const resume = process.env['SWITCH_TO'] === 'resume';
  test(`AT-11 ${resume ? 'resume' : 'stop'} a payment type on the screens`, async ({ browser }) => {
    const shot = resume ? 'switch-4-resume' : 'switch-1-propose';
    const maker = await as(browser, 'op-maker', '/limits');
    await maker.getByTestId('form-switch').click();
    console.log('SWITCH types: ' + (await maker.locator('#switch-type option').allInnerTexts()).join(' | '));
    await maker.locator('#switch-type').selectOption({ label: SWITCHED });
    await expect(maker.getByTestId('switch-now')).toContainText(resume ? 'Stopped' : 'Running');
    if (resume) await maker.getByRole('radio', { name: 'Resume this payment type' }).click();
    await maker.locator('#switch-reason').fill(resume ? 'Demo: back on' : 'Demo: stop this payment type');
    await snap(maker, shot);
    await maker.getByTestId('send-switch').click();
    await expect(maker.getByTestId('sent')).toBeVisible({ timeout: 15_000 });
    const title = `${resume ? 'Resume' : 'Stop'}: ${SWITCHED}`;
    await maker.goto('/approvals');
    await maker.getByTestId('approval-row').filter({ hasText: title }).click();
    await expect(maker.getByTestId('own-note')).toBeVisible();
    await expect(maker.getByTestId('approve')).toHaveCount(0);
    await anotherMakerCannot(browser, title);
    const checker = await as(browser, 'op-checker', '/approvals');
    await checker.getByTestId('approval-row').filter({ hasText: title }).click();
    await expect(checker.getByTestId('diff')).toBeVisible();
    console.log('SWITCH diff: ' + (await checker.getByTestId('diff').innerText()).replace(/\s+/g, ' '));
    await snap(checker, `${shot}-checker`);
    await checker.getByTestId('approve').click();
    await expect(checker.getByTestId('decided')).toContainText('Approved');
    await expect(checker.getByTestId('decided-result')).toHaveText(`${SWITCHED} is ${resume ? 'running again' : 'stopped'}.`);
    await maker.goto('/limits');
    const row = maker.locator('table.t tr').filter({ hasText: SWITCHED }).last();
    if (!resume) await expect(row).toContainText('Stopped', { timeout: 15_000 });
    await maker.waitForTimeout(1500);
    if (resume) await expect(maker.locator('table.t tr').filter({ hasText: SWITCHED }).filter({ hasText: 'Stopped' })).toHaveCount(0);
    await screenIs(maker, 'switches in force');
    console.log('SWITCH in force: ' + (await maker.locator('.pane').last().innerText()).replace(/\s+/g, ' ').slice(0, 900));
    await snap(maker, resume ? 'switch-5-running' : 'switch-2-in-force');
  });
});

const MENU = [
  ['Home', '/', /Your queues/],
  ['Repair queue', '/repair', /Repair queue/],
  ['Approvals', '/approvals', /Approvals/],
  ['Limits and switches', '/limits', /Limits/],
  ['Payment blocks', '/blocks', /Payment blocks/],
  ['Search and trace', '/search', /Find a payment/],
  ['Match with the hub', '/match', /Hub status report/],
] as const;
const READS = ['Home', 'Search and trace', 'Match with the hub'];
test.describe('menu', () => {
  test.skip(run !== 'menu');
  for (const [user, role] of [['mei', 'Viewer'], ['op-maker', 'Maker'], ['op-checker', 'Checker']] as const) {
    test(`MENU ${role} opens every entry`, async ({ browser }) => {
      const page = await as(browser, user);
      await expect(page.getByTestId('who-role')).toHaveText(role);
      const nav = page.getByRole('navigation', { name: 'Main' });
      const wanted = MENU.filter(([name]) => role !== 'Viewer' || READS.includes(name));
      await expect.soft(nav.getByRole('link')).toHaveCount(wanted.length);
      console.log(`MENU ${role}: ` + (await nav.getByRole('link').allInnerTexts()).map((x) => x.replace(/\s+/g, ' ')).join(' | '));
      for (const [name, , heading] of wanted) {
        await nav.getByRole('link', { name: new RegExp(`^${name}`) }).click();
        await expect.soft(page.getByRole('heading', { name: heading }).first(), `${role}: ${name} opens`).toBeVisible({ timeout: 15_000 });
        await page.waitForTimeout(1500);
        await expect.soft(page.locator('[role=alert]'), `${role}: ${name} shows no error`).toHaveCount(0);
        await snap(page, `menu-${role.toLowerCase()}-${name.split(' ')[0]!.toLowerCase()}`);
      }
      await page.goto('/search');
      const k = kept('fast');
      await (await findPayment(page, k, 'Settled')).click();
      await openTrace(page, k);
      if (role === 'Viewer') {
        for (const path of ['/approvals', '/limits', '/repair', '/blocks']) {
          await page.goto(path);
          await page.waitForTimeout(2500);
          console.log(`MENU Viewer at ${path}: ` + (await page.locator('h1, h2').allInnerTexts()).join(' | '));
          for (const id of ['approval-row', 'approve', 'send-limit', 'send-switch', 'repair-row', 'claim', 'block-now', 'block-row']) await expect.soft(page.getByTestId(id), `Viewer at ${path} has no ${id}`).toHaveCount(0);
          if (path === '/repair' && has(748)) {
            await expect.soft(page.getByTestId('blocked')).toContainText('No access');
            await expect.soft(page.getByText(/needs? a person/)).toHaveCount(0);
          }
        }
        await page.goto('/match');
        await expect.soft(page.getByTestId('run-match')).toHaveCount(0);
      } else {
        await page.goto('/repair');
        await page.getByTestId('repair-row').filter({ hasText: 'SEED01' }).click();
        await expect.soft(page.getByTestId('case-amount')).toHaveText('S$250.00', { timeout: 15_000 });
        await page.goto('/limits');
        await page.waitForTimeout(1500);
        await expect.soft(page.getByTestId('send-limit')).toHaveCount(role === 'Maker' ? 1 : 0);
        if (role === 'Maker') { // AT-20: the match of today, started on the screen
          await page.goto('/match');
          await page.locator('#match-day').fill(new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Singapore' }).format(new Date()));
          await page.getByTestId('run-match').click();
          await expect.soft(page.getByTestId('run-row').first()).toBeVisible({ timeout: 20_000 });
          await expect.soft(page.getByTestId('settled-line')).toBeVisible({ timeout: 20_000 });
          await everyLine(page);
          const mine = page.getByTestId('match-row').filter({ hasText: k.reference });
          await expect(mine).toHaveCount(1, { timeout: 20_000 });
          for (const x of ['Matches', 'Settled', 'S$13.00']) await expect(mine).toContainText(x);
          console.log('MENU match: ' + (await line(mine)));
          await snap(page, 'menu-maker-match-run');
        }
      }
    });
  }
});

test.describe('approve-block', () => {
  test.skip(run !== 'approve-block');
  test('AT-11 approve a customer block on the screen', async ({ browser }) => {
    const title = /^Block payments from/;
    await anotherMakerCannot(browser, title);
    const checker = await as(browser, 'op-checker', '/approvals');
    await checker.getByTestId('approval-row').filter({ hasText: title }).click();
    await expect(checker.getByTestId('diff')).toBeVisible({ timeout: 15_000 });
    console.log('BLOCK checker reads: ' + (await checker.getByTestId('diff').innerText()).replace(/\s+/g, ' '));
    await snap(checker, 'block-2-checker');
    await checker.getByTestId('approve').click();
    await expect(checker.getByTestId('decided')).toContainText('Approved');
    await snap(checker, 'block-3-approved');
  });
});

const line = async (l: ReturnType<Page['locator']>) => (await l.innerText()).replace(/\s+/g, ' ');
const blockRow = (page: Page) => page.getByTestId('block-row').filter({ hasText: 'Satish K***' });
test.describe('block-ask', () => {
  test.skip(run !== 'block-ask');
  test('AT-11 a maker blocks a customer, and it starts at once', async ({ browser }) => {
    const maker = await as(browser, 'op-maker', '/blocks');
    const now = maker.getByTestId('block-now');
    await expect(now).toBeDisabled({ timeout: 15_000 });
    console.log('BLOCK types: ' + (await maker.locator('#block-type option').allInnerTexts()).join(' | '));
    await expect(maker.locator('#block-type option').first()).toHaveText('All payment types');
    await maker.getByLabel('Customer number').fill('C-9999');
    await maker.getByTestId('find').click();
    await expect(maker.getByTestId('unknown-number')).toHaveText('No customer has this number. Check it again.', { timeout: 15_000 });
    await expect(now).toBeDisabled();
    await maker.getByLabel('Customer number').fill('C-1001');
    await maker.getByTestId('find').click();
    await expect(maker.getByTestId('found')).toContainText('Satish K***', { timeout: 15_000 });
    await expect(now).toBeDisabled(); // no reason yet
    await maker.getByLabel('Reason', { exact: true }).fill('Demo: customer block');
    await snap(maker, 'block-0-ask');
    await now.click();
    await expect(maker.getByTestId('started')).toHaveText('Satish K*** is blocked', { timeout: 15_000 });
    await expect(blockRow(maker)).toContainText('Not yet approved');
    await expect(blockRow(maker)).toContainText('Demo: customer block');
    await expect(maker.getByRole('button', { name: /^Lift the block/ })).toHaveCount(0);
    console.log('BLOCK list: ' + (await line(blockRow(maker))));
    await snap(maker, 'block-1-started');
    await maker.getByTestId('block-another').click();
    await maker.getByLabel('Customer number').fill('C-1001');
    await maker.getByTestId('find').click();
    await expect(maker.getByTestId('found')).toBeVisible({ timeout: 15_000 });
    await maker.getByLabel('Reason', { exact: true }).fill('Demo: a second block');
    await now.click();
    await expect(maker.getByTestId('already-blocked')).toHaveText('This customer is already blocked for this.', { timeout: 15_000 });
    await maker.goto('/approvals');
    await maker.getByTestId('approval-row').filter({ hasText: 'Block payments from Satish K***' }).click();
    await expect(maker.getByTestId('own-note')).toBeVisible();
    await expect(maker.getByTestId('approve')).toHaveCount(0);
  });
});
test.describe('block-lift', () => {
  test.skip(run !== 'block-lift');
  test('AT-11 the list of blocks, and a checker lifts one', async ({ browser }) => {
    const maker = await as(browser, 'aisha', '/blocks');
    await expect(blockRow(maker)).toBeVisible({ timeout: 15_000 });
    await expect(blockRow(maker)).not.toContainText('Not yet approved');
    console.log('BLOCK in force: ' + (await line(blockRow(maker))));
    await expect(maker.getByRole('button', { name: /^Lift the block/ })).toHaveCount(0);
    await snap(maker, 'block-4-in-force');
    const checker = await as(browser, 'daniel', '/blocks');
    await checker.getByRole('button', { name: 'Lift the block on Satish K***' }).click();
    await expect(checker.getByTestId('lift-send')).toBeDisabled();
    await checker.getByLabel('Reason for lifting the block').fill('Demo: customer came to the branch');
    await snap(checker, 'block-5-lift');
    await checker.getByTestId('lift-send').click();
    await expect(checker.getByTestId('lifted-line')).toHaveText('The block on Satish K*** is lifted.', { timeout: 15_000 });
    await checker.goto('/blocks');
    await expect(checker.getByRole('heading', { name: 'Payment blocks' }).first()).toBeVisible({ timeout: 15_000 });
    await checker.waitForTimeout(2500);
    await expect(blockRow(checker)).toHaveCount(0);
    await snap(checker, 'block-6-lifted');
  });
});

test.describe('money-back', () => {
  test.skip(run !== 'money-back');
  test('AT-17 approve one request and turn one down', async ({ browser }) => {
    const row = (page: Page, amount: string) => page.getByTestId('approval-row').filter({ hasText: `${amount} back from` });
    const second = await as(browser, 'daniel', '/approvals'); // opened before the answer, so that it is out of date afterwards
    await row(second, 'S$13.00').click();
    await expect(second.getByTestId('approve')).toBeVisible({ timeout: 15_000 });
    const first = await as(browser, 'op-checker', '/approvals');
    for (const amount of ['S$13.00', 'S$14.00']) await expect(row(first, amount)).toContainText('Money back', { timeout: 15_000 });
    await row(first, 'S$13.00').click();
    const asks = first.getByTestId('recall-asks');
    await expect(asks).toContainText('I sent it by mistake');
    await expect(asks).toContainText('S$13.00 to');
    console.log('MONEY BACK checker reads: ' + (await line(asks)));
    await snap(first, 'at17-3-request');
    await first.getByTestId('approve').click();
    await expect(first.getByTestId('decided')).toContainText('Approved.', { timeout: 20_000 });
    console.log('MONEY BACK approved: ' + (await line(first.getByTestId('decided'))));
    await snap(first, 'at17-4-approved');
    if (await second.getByTestId('approve').isVisible()) await second.getByTestId('approve').click();
    await expect(second.getByText('A colleague approved')).toBeVisible({ timeout: 20_000 });
    await expect(second.getByTestId('decision-problem')).toHaveCount(0);
    await expect(second.getByTestId('approve')).toHaveCount(0);
    await snap(second, 'at17-5-answered');
    await first.goto('/approvals');
    await row(first, 'S$14.00').click();
    await first.getByTestId('reject').click();
    await expect(first.getByTestId('customer-reads')).toContainText('We turned down your request');
    await expect(first.getByTestId('reject-send')).toBeDisabled();
    await first.getByLabel('Reason for turning it down').fill('Demo: the payee is the right person');
    await snap(first, 'at17-6-turn-down');
    await first.getByTestId('reject-send').click();
    await expect(first.getByTestId('decided')).toHaveText('Turned down. The customer can see it.', { timeout: 20_000 });
    const viewer = await as(browser, 'mei');
    await viewer.goto('/approvals');
    await viewer.waitForTimeout(2500);
    await expect(viewer.getByTestId('approval-row')).toHaveCount(0);
  });
});
