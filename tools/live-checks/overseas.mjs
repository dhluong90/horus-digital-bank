// #686 and #704 together, on the shipped configuration: a SWIFT payment to the US, started from the Overseas row of the Pay page, with
// the purpose "Family support", tracked to "Credited" without a reload. No fallback: any missing part fails. Exit 1 on any failure.
import { open, signIn, fail, snap, log, expect } from './common.mjs';
const hub = 'http://localhost:8092', kc = 'http://localhost:8180/realms/horus-bank/protocol/openid-connect/token';
const PURPOSE = 'Family support';
const EXPECTED = ['Family support', 'Education fees', 'Purchase of goods', 'Services', 'Rent', 'Supplier payment', 'Salary', 'Other'];
async function advance() {
  const tok = (await (await fetch(kc, { method: 'POST', body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'acl-demo', client_secret: process.env.ACL_DEMO_CLIENT_SECRET ?? 'horus-acl-demo' }) })).json()).access_token;
  const r = await fetch(`${hub}/hub/v1/simulator/clock:advance`, { method: 'POST', headers: { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ durationSeconds: 86400 }) });
  log('hub clock +1 day, http', r.status);
  if (!r.ok) throw new Error(await r.text());
}
const { browser, page } = await open(() => {
  window.__frames = [];
  const Real = window.EventSource;
  window.EventSource = class extends Real {
    constructor(...a) { super(...a);
      for (const n of ['payment.status', 'payment.tracking']) super.addEventListener(n, (e) => window.__frames.push({ n, data: e.data }));
      super.addEventListener('error', () => window.__frames.push({ n: 'error' })); }
  };
});
let code = 0;
try {
  const reads = []; let navs = 0;
  page.on('request', (r) => { if (/\/tracking$/.test(r.url())) reads.push(Date.now()); });
  await signIn(page);
  await page.getByRole('button', { name: 'Pay', exact: true }).click();
  const rows = page.locator('.prow');
  await rows.first().waitFor({ timeout: 60000 });
  const row = rows.filter({ hasText: 'Overseas' });
  await expect(row).toHaveCount(1, { timeout: 30000 });
  await expect(row).toBeEnabled();
  log('PAY ROWS:', JSON.stringify(await rows.locator('b').allInnerTexts()));
  await snap(page, 'overseas-1-pay');
  await row.click();
  await page.getByRole('button', { name: /United States/ }).click();
  await page.getByLabel('Full name, as on their account').fill('Maria Gonzalez');
  await page.getByLabel('Town or city').fill('Miami');
  await page.getByLabel('Account number').fill('0012 3456 7890');
  await page.getByLabel('Bank code (SWIFT)').fill('BOFAUS3N');
  await page.getByLabel('Routing number').fill('026009593');
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'What is it for?' })).toBeVisible({ timeout: 20000 });
  const offered = (await page.getByRole('radio').evaluateAll((e) => e.map((x) => x.getAttribute('aria-label') || x.closest('label')?.innerText || x.parentElement?.innerText || ''))).map((s) => s.trim());
  log('purposes offered:', JSON.stringify(offered));
  if (JSON.stringify(offered) !== JSON.stringify(EXPECTED)) throw new Error(`purposes for the US are not the promised list in its order: ${JSON.stringify(offered)}`);
  await page.getByRole('radio', { name: PURPOSE }).click();
  log('PURPOSE: PASS,', PURPOSE, 'chosen');
  await snap(page, 'overseas-2-purpose');
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.keyboard.type('1000');
  await page.getByRole('button', { name: 'Get my rate' }).click();
  await expect(page.getByRole('heading', { name: 'Your quote' })).toBeVisible({ timeout: 20000 });
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByRole('heading', { name: 'Check who gets it' })).toBeVisible({ timeout: 60000 });
  await snap(page, 'overseas-3-check');
  await page.getByRole('button', { name: 'Confirm and pay' }).click();
  await expect(page.getByRole('heading', { name: 'Approve this payment' })).toBeVisible({ timeout: 20000 });
  // The sheet is drawn before its challenge arrives: wait for the button, then for the field.
  await page.getByRole('button', { name: 'Use a code instead' }).click({ timeout: 30000 });
  const codeField = page.getByLabel('Code', { exact: true });
  await expect(codeField).toBeVisible({ timeout: 10000 });
  await codeField.fill('246810');
  await page.getByRole('button', { name: 'Confirm', exact: true }).click();
  await page.getByRole('button', { name: 'Track this payment' }).click({ timeout: 60000 });
  const head = page.locator('.sthead h2');
  await expect(head).toHaveText('Sent', { timeout: 60000 });
  log('tracking page open:', JSON.stringify(await head.innerText()));
  await snap(page, 'overseas-4-sent');
  page.on('framenavigated', (f) => { if (f === page.mainFrame()) navs++; });
  await page.evaluate(() => { window.__same = true; });
  await page.waitForTimeout(10000);
  for (const want of ['With another bank', 'Credited']) {
    const r0 = reads.length, f0 = await page.evaluate(() => window.__frames.length), before = await page.locator('.tline li').count();
    await page.waitForTimeout(3000);
    if (reads.length !== r0) throw new Error('the page reads tracking on its own: the check would prove nothing');
    await advance();
    await expect(head).toHaveText(want, { timeout: 60000 });
    if (want === 'Credited') await expect(page.locator('.sttile.moved')).toBeVisible({ timeout: 10000 });
    const frames = (await page.evaluate(() => window.__frames)).slice(f0);
    log('page shows:', JSON.stringify(await head.innerText()), 'steps', before, '->', await page.locator('.tline li').count(), 'reads', reads.length - r0, 'frames', JSON.stringify(frames.map(({ n, data }) => [n, data])));
    if (!frames.some((f) => f.n === 'payment.tracking') || frames.some((f) => f.n === 'error')) throw new Error('the step did not come from a clean tracking frame');
    await snap(page, want === 'Credited' ? 'overseas-6-credited' : 'overseas-5-another-bank');
  }
  if (!(await page.evaluate(() => window.__same === true)) || navs) throw new Error(`the page was loaded again (${navs})`);
  log('TRACKING STEPS: PASS, no reload (navigations 0, same document)'); log('OVERSEAS CHECK: PASS');
} catch (e) { code = e.signIn ? 4 : 1; await fail(page, 'OVERSEAS', e); }
await browser.close(); process.exit(code);
