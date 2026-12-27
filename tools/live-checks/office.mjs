// Real back-office sign-ins of a maker, a checker and a viewer (#700, #698), with a customer beside them.
//   node office.mjs block   a maker blocks a customer and cannot approve it, a checker approves, the customer is refused, a checker lifts it
//   node office.mjs money-back   a customer asks for two payments back: one is approved, one is turned down
//   node office.mjs no-name      with the customer service stopped: the name could not be checked, and the block still starts
//   node office.mjs rows         the rows Family allowance and Direct debits of the Pay page (#697)
//   node office.mjs held    two payments on hold: one is let go and one is refused, each by two people
// The part "held" takes its payee from HELD_FOR_CHECK ("account|name"), makes no pictures and never logs what a page says.
import { open, signIn, snap, log, expect } from './common.mjs';
const part = process.argv[2], office = 'http://localhost:8083', api = 'http://127.0.0.1:8082';
const PASSWORD = { aisha: 'Aisha-demo-1', daniel: 'Daniel-demo-1', mei: 'Mei-demo-1' };
const { browser, page: customer } = await open();
const pages = [customer];
const quiet = part === 'held';
let code = 0;
const step = async (name, fn) => { try { await fn(); log(`STEP ${name}: PASS`); } catch (e) { log(`STEP ${name}: FAIL`); throw e; } };

/** Signs a person in on the real sign-in page. `call` uses the access token the screens themselves send. */
async function person(user) {
  const page = await (await browser.newContext({ baseURL: office, viewport: { width: 1440, height: 900 } })).newPage();
  pages.push(page);
  let bearer = '';
  page.on('request', (r) => { const h = r.headers().authorization; if (h?.startsWith('Bearer ')) bearer = h; });
  await page.goto('/');
  await page.getByTestId('signin').click();
  await page.locator('#username').fill(user);
  await page.locator('#password').fill(PASSWORD[user]);
  await page.locator('#kc-login').click();
  await expect(page.getByTestId('who-name')).toBeVisible({ timeout: 30000 });
  log(user, 'signed in as', await page.getByTestId('who-role').innerText());
  const menu = async (name) => { await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: new RegExp(`^${name}`) }).click(); };
  const call = async (method, path, body, etag) => {
    if (!bearer) throw new Error(`${user}: the screens sent no token yet`);
    const r = await fetch(api + path, { method, headers: { Authorization: bearer, 'Content-Type': 'application/json', 'Idempotency-Key': `live-${crypto.randomUUID()}`, ...(etag ? { 'If-Match': etag } : {}) }, ...(body ? { body: JSON.stringify(body) } : {}) });
    const text = await r.text(); let json = {};
    try { json = JSON.parse(text); } catch { /* an answer without a body */ }
    return { status: r.status, etag: r.headers.get('etag'), json };
  };
  return { page, menu, call };
}
const want = (what, got, ok) => { log(`${what}: ${got}`); if (!ok) throw new Error(`${what}: not the expected answer`); };
const refusedAs = (r) => r.status === 403 || r.status === 422;
const balance = () => customer.evaluate(async () => (await (await fetch('/v1/accounts')).json()).data.find((a) => a.name === 'Everyday').balance.amountMinor);
const digits = async (n) => { for (const d of n) await customer.getByRole('button', { name: d, exact: true }).click(); };
async function shot(page, name) { if (quiet) return; await snap(page, `office-${name}`); if (page !== customer) await page.setViewportSize({ width: 1440, height: 900 }); }

const GENERAL = 'The payment could not be completed. No money moved. Please contact us if you need help.';
/** Everyday's balance and available balance, and what each daily limit counts as used. */
const figures = () => customer.evaluate(async () => {
  const get = async (x) => { const r = await fetch(x); if (!r.ok) throw new Error(`${x} ${r.status}`); return r.json(); };
  const a = (await get('/v1/accounts')).data.find((x) => x.name === 'Everyday'), l = (await get('/v1/payments/limits')).limits;
  if (!l?.length) throw new Error('no limit was read');
  return { balance: a.balance.amountMinor, available: a.availableBalance.amountMinor, used: Object.fromEntries(l.map((x) => [x.limitType, x.used.amountMinor])) };
});

async function block() {
  const maker = await person('aisha'), checker = await person('daniel'), viewer = await person('mei');
  const row = (p) => p.getByTestId('blocks-table').locator('tbody tr').filter({ hasText: 'Satish K***' }).first();
  let id = '';
  maker.page.on('response', async (r) => { if (r.request().method() === 'POST' && /payment-blocks/.test(r.url()) && r.status() === 201) id = (await r.json().catch(() => ({}))).blockId ?? ''; });
  await step('1 the maker asks for a block, and it starts at once', async () => {
    const p = maker.page;
    await maker.menu('Payment blocks');
    await p.getByLabel('Customer number').fill('C-1001');
    await p.getByTestId('find').click();
    await expect(p.getByTestId('found')).toContainText('Satish K***', { timeout: 15000 });
    await expect(p.getByTestId('block-now')).toBeDisabled();
    await p.getByLabel('Reason', { exact: true }).fill('Demo: customer block');
    await p.getByTestId('block-now').click();
    await expect(p.getByTestId('started')).toHaveText('Satish K*** is blocked', { timeout: 15000 });
    await expect(row(p)).toContainText('Not yet approved');
    await shot(p, '01-maker-asked');
    await expect.poll(() => id).not.toBe('');
  });
  const path = () => `/api/v1/payment-blocks/${id}`;
  await step('2 the maker cannot approve the block, on the screen and by the interface', async () => {
    const p = maker.page;
    await maker.menu('Approvals');
    await p.getByTestId('approval-row').filter({ hasText: 'Block payments from Satish K***' }).first().click();
    await expect(p.getByTestId('own-note')).toBeVisible({ timeout: 15000 });
    await expect(p.getByTestId('approve')).toHaveCount(0);
    await shot(p, '02-maker-cannot-approve');
    const now = await maker.call('GET', path());
    const r = await maker.call('POST', `${path()}:approve`, undefined, now.etag);
    want('the maker approves', `${r.status} ${r.json.code}`, refusedAs(r));
  });
  await step('3 the viewer can only read', async () => {
    const p = viewer.page;
    await viewer.menu('Search and trace');
    await p.locator('#s-party').fill('C-1001');
    await p.getByTestId('search-go').click();
    await expect(p.getByTestId('hit').first()).toBeVisible({ timeout: 15000 });
    await shot(p, '03-viewer-search');
    for (const at of ['/approvals', '/blocks', '/limits', '/repair']) {
      await p.goto(at); await p.waitForTimeout(2500);
      for (const t of ['approve', 'reject', 'block-now', 'lift-open', 'send-limit', 'send-switch', 'claim']) await expect(p.getByTestId(t), `${at} ${t}`).toHaveCount(0);
      await shot(p, `04-viewer-at-${at.slice(1)}`);
    }
    await checker.menu('Approvals'); await checker.page.waitForTimeout(2000);
    const now = await checker.call('GET', path());
    for (const [what, r] of [
      ['the viewer approves', await viewer.call('POST', `${path()}:approve`, undefined, now.etag)],
      ['the viewer lifts', await viewer.call('POST', `${path()}:lift`, { reason: 'Demo: a viewer tries' }, now.etag)],
      ['the viewer blocks', await viewer.call('POST', '/api/v1/payment-blocks/customers/C-1002:block', { reason: 'Demo: a viewer tries' })],
    ]) want(what, `${r.status} ${r.json.code}`, r.status === 403);
  });
  await step('4 the checker approves the block', async () => {
    const p = checker.page;
    await p.getByTestId('approval-row').filter({ hasText: 'Block payments from Satish K***' }).first().click();
    await expect(p.getByTestId('approve')).toBeVisible({ timeout: 15000 });
    await shot(p, '05-checker-reads');
    await p.getByTestId('approve').click();
    await expect(p.getByTestId('decided')).toContainText('Approved', { timeout: 15000 });
    await shot(p, '06-checker-approved');
    const now = await checker.call('GET', path());
    want('the block is', now.json.status, now.json.status === 'APPROVED');
  });
  let before;
  await step('5 a payment of the blocked customer is refused with the general text, and no figure moves', async () => {
    await signIn(customer);
    before = await figures();
    log('before', JSON.stringify(before));
    await fillPayment('0123456789', 'Lim Mei Ling', '15');
    // Refused, sent or asked for the code: whatever comes first is what the customer got.
    const refused = customer.getByText('Nothing was sent', { exact: true });
    await refused.or(doneButton).or(customer.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ })).first().waitFor({ timeout: 60000 });
    await customer.waitForTimeout(5000);
    const after = await figures();
    log('after ', JSON.stringify(after));
    log('the customer reads:', JSON.stringify(await customer.locator('body').innerText()));
    await shot(customer, '07-customer-refused');
    await expect(refused).toBeVisible();
    await expect(customer.getByRole('heading', { name: 'We could not move it' })).toBeVisible();
    await expect(customer.getByText(GENERAL, { exact: true })).toBeVisible();
    await expect(customer.getByText(/paused|blocked/i)).toHaveCount(0);
    want('balance, available balance and every daily limit as before', JSON.stringify(after) === JSON.stringify(before), JSON.stringify(after) === JSON.stringify(before));
  });
  await step('6 the maker who asked cannot lift the approved block', async () => {
    const p = maker.page;
    await maker.menu('Payment blocks');
    await expect(row(p)).toBeVisible({ timeout: 15000 });
    await expect(row(p)).not.toContainText('Not yet approved', { timeout: 30000 });
    await expect(p.getByRole('button', { name: /^Lift the block/ })).toHaveCount(0);
    await shot(p, '08-in-force');
    const now = await maker.call('GET', path());
    const r = await maker.call('POST', `${path()}:lift`, { reason: 'Demo: the maker tries' }, now.etag);
    want('the maker lifts', `${r.status} ${r.json.code}`, refusedAs(r));
  });
  await step('7 a checker lifts the block with a reason', async () => {
    const p = checker.page;
    await checker.menu('Payment blocks');
    await p.getByRole('button', { name: 'Lift the block on Satish K***' }).click();
    await expect(p.getByTestId('lift-send')).toBeDisabled();
    await p.getByLabel('Reason for lifting the block').fill('Demo: customer came to the branch');
    await shot(p, '09-checker-lifts');
    await p.getByTestId('lift-send').click();
    await expect(p.getByTestId('lifted-line')).toHaveText('The block on Satish K*** is lifted.', { timeout: 15000 });
    await shot(p, '10-lifted');
    const now = await checker.call('GET', path());
    want('the block is', now.json.status, now.json.status === 'LIFTED');
  });
  await step('8 the same payment goes out after the lift, once', async () => {
    await customer.waitForTimeout(75000); // the edge allows 10 commands a minute
    await fillPayment('0123456789', 'Lim Mei Ling', '15');
    log('the app asked for the code:', await confirm(doneButton));
    await expect(doneButton).toBeVisible({ timeout: 60000 });
    await expect(customer.getByText('Sent', { exact: true })).toBeVisible();
    await shot(customer, '11-customer-paid');
    await customer.waitForTimeout(5000);
    const after = await figures();
    log('after ', JSON.stringify(after));
    const once = after.balance === before.balance - 1500 && after.available === before.available - 1500 && after.used.SG_FAST === before.used.SG_FAST + 1500;
    want('balance, available balance and the counter for bank transfers moved once by S$15.00', once, once);
  });
}

/** Confirms with the code when the app asks for it. */
async function confirm(next) {
  const sheet = customer.getByRole('heading', { name: /Confirm it’s you|Approve this payment/ });
  await sheet.or(next).first().waitFor({ timeout: 60000 });
  if (!(await sheet.isVisible())) return false;
  const other = customer.getByRole('button', { name: 'Use a code instead' }), field = customer.getByLabel('Code', { exact: true });
  await other.or(field).first().waitFor({ timeout: 20000 });
  if (await other.isVisible()) await other.click();
  await field.fill('246810');
  await customer.getByRole('button', { name: 'Confirm', exact: true }).click();
  return true;
}
/** Fills in a payment to an account at another bank and sends it. */
async function fillPayment(account, name, amount) {
  await customer.goto('http://localhost:8080/');
  await customer.getByRole('button', { name: 'Pay', exact: true }).click();
  await customer.locator('button.prow').filter({ hasText: 'To an account number' }).click();
  await customer.getByRole('button', { name: /Choose a bank/ }).click();
  await customer.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await customer.getByLabel('Account number').fill(account);
  await customer.getByRole('button', { name: 'Continue' }).click();
  await customer.getByLabel('Name on the account').fill(name);
  await customer.getByRole('button', { name: 'Continue' }).click();
  await digits(amount);
  await customer.getByRole('button', { name: 'Review' }).click();
  await customer.getByRole('button', { name: `Send S$${amount}.00` }).click();
}
/** Sends an amount to an account at another bank and returns the payment's id. */
async function sendTo(account, name, amount) {
  const created = customer.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments' && r.ok(), { timeout: 90000 });
  created.catch(() => {});
  await fillPayment(account, name, amount);
  return (await (await created).json()).paymentId;
}
const activity = () => customer.getByRole('navigation', { name: 'Main' }).getByRole('button', { name: 'Activity' }).click();
const doneButton = customer.getByRole('button', { name: 'Done', exact: true });

async function moneyBack() {
  const sent = customer.getByRole('heading', { name: 'Request sent' }), payee = 'Lim M*** L***';
  const ids = {};
  const money = async () => {
    const a = await customer.evaluate(async () => { const r = await fetch('/v1/accounts'); if (!r.ok) throw new Error(`accounts ${r.status}`); return (await r.json()).data.find((x) => x.name === 'Everyday'); });
    return { balance: a.balance.amountMinor, available: a.availableBalance.amountMinor };
  };
  const movedBy = async (what, from, delta, timeout = 1000) => {
    const right = JSON.stringify({ balance: from.balance + delta, available: from.available + delta });
    await expect.poll(async () => JSON.stringify(await money()), { timeout, intervals: [3000] }).toBe(right).catch(() => {});
    const now = JSON.stringify(await money());
    want(`${what}, moved by ${delta}`, now, now === right);
  };
  // The status of a payment ends at COMPLETED ("money moved") or REJECTED, PaymentState of the customer interface. The receipt carries the
  // state of the order, which becomes RETURNED (OrderStateV2 of payments), and the request with its own state.
  const states = async (amount, expected) => {
    const now = await customer.evaluate(async (id) => {
      const get = async (x) => { const r = await fetch(x); if (!r.ok) throw new Error(`${x.replace(id, '{id}')} ${r.status}`); return r.json(); };
      const receipt = await get(`/v1/payments/${id}/receipt`);
      return `payment ${(await get(`/v1/payments/${id}`)).status}, order ${receipt.payment?.status}, request ${receipt.recall?.status}`;
    }, ids[amount]);
    log(`S$${amount}.00 expected: ${expected}`);
    want(`S$${amount}.00 by the interface`, now, now === expected);
  };
  const debit = (amount) => customer.getByRole('button', { name: new RegExp(`[-\u2212\u2013]\\s*S\\$${amount}\\.00`) }).first();
  await signIn(customer, 'rohan', 'Rohan-demo-1');
  const start = await money();
  log('Everyday before the two payments:', JSON.stringify(start));
  let out = 0;
  for (const amount of ['13', '14']) {
    await step(`1 the customer sends S$${amount}.00 and asks for it back`, async () => {
      ids[amount] = await sendTo('0123456789', 'Lim Mei Ling', amount);
      await confirm(doneButton);
      await expect(doneButton).toBeVisible({ timeout: 60000 });
      await doneButton.click();
      out -= Number(amount) * 100;
      const row = debit(amount);
      await expect(async () => { await customer.getByRole('button', { name: 'Home', exact: true }).click(); await activity(); await expect(row).toBeVisible({ timeout: 3000 }); }).toPass({ timeout: 60000 });
      await row.click();
      await customer.getByRole('button', { name: 'Ask for it back' }).click();
      await customer.getByRole('radio', { name: 'I sent it by mistake' }).click();
      await customer.getByRole('button', { name: 'Send request' }).click();
      await confirm(sent);
      await expect(sent).toBeVisible({ timeout: 20000 });
      await shot(customer, `21-asked-${amount}`);
      await movedBy('Everyday after sending; asking for it back moves nothing', start, out);
    });
    await customer.waitForTimeout(65000); // the edge allows 10 commands a minute
  }
  const checker = await person('daniel'), viewer = await person('mei'), p = checker.page;
  const rows = p.getByTestId('approval-row'), row = (amount) => rows.filter({ hasText: `S$${amount}.00 back from ${payee}` });
  await step('2 the list shows the amount and the masked payee of both requests', async () => {
    await checker.menu('Approvals');
    await expect(rows.first()).toBeVisible({ timeout: 15000 });
    log('the list reads:', JSON.stringify((await rows.allInnerTexts()).map((x) => x.replace(/\s+/g, ' ').trim())));
    await shot(p, '22-list');
    await expect(row('13')).toHaveCount(1); await expect(row('14')).toHaveCount(1);
    await expect(p.getByText('Lim Mei Ling')).toHaveCount(0);
  });
  await step('3 a checker approves one request, and the money comes back once', async () => {
    await row('13').click();
    const asks = p.getByTestId('recall-asks');
    await expect(asks).toContainText('I sent it by mistake', { timeout: 15000 });
    log('the request reads:', (await asks.innerText()).replace(/\s+/g, ' '));
    await expect(asks).toContainText(`S$13.00 to ${payee}`);
    await shot(p, '23-request');
    await p.getByTestId('approve').click();
    await expect(p.getByTestId('decided')).toContainText('Approved', { timeout: 20000 });
    log('the checker reads:', await p.getByTestId('decided').innerText());
    await shot(p, '24-approved');
    await movedBy('Everyday after the approval', start, -1400, 90000);
    out = -1400;
    await customer.waitForTimeout(20000);
    await movedBy('Everyday 20 seconds later', start, out);
    await states('13', 'payment COMPLETED, order RETURNED, request ACCEPTED');
  });
  await step('4 the checker turns the other down, and nothing moves', async () => {
    await checker.menu('Approvals');
    await expect(row('13')).toHaveCount(0);
    await row('14').click();
    await expect(p.getByTestId('recall-asks')).toContainText(`S$14.00 to ${payee}`, { timeout: 15000 });
    await p.getByTestId('reject').click();
    await expect(p.getByTestId('customer-reads')).toContainText('We turned down your request', { timeout: 15000 });
    await expect(p.getByTestId('reject-send')).toBeDisabled();
    await p.getByLabel('Reason for turning it down').fill('Demo: the payee is the right person');
    await shot(p, '25-turn-down');
    await p.getByTestId('reject-send').click();
    await expect(p.getByTestId('decided')).toContainText('Turned down', { timeout: 20000 });
    log('the checker reads:', await p.getByTestId('decided').innerText());
    await shot(p, '26-turned-down');
    await customer.waitForTimeout(20000);
    await movedBy('Everyday 20 seconds after the refusal', start, out);
    await states('14', 'payment COMPLETED, order SETTLED, request REJECTED');
  });
  await step('5 the viewer has no request to decide', async () => {
    await viewer.page.goto('/approvals'); await viewer.page.waitForTimeout(2500);
    await expect(viewer.page.getByText('No access').first()).toBeVisible();
    await expect(viewer.page.getByTestId('approval-row')).toHaveCount(0);
  });
  await step('6 the customer reads both answers', async () => {
    for (const [amount, title, body] of [['13', 'Their bank agreed', 'Your money is on its way back.'], ['14', 'We turned down your request', 'Nothing was returned. Contact us if you need help.']]) {
      await customer.waitForTimeout(65000); // the edge allows 60 reads a minute
      await customer.goto('http://localhost:8080/');
      await activity();
      if (amount === '13') await shot(customer, '27-activity');
      await debit(amount).click();
      await customer.getByRole('button', { name: /^Your request/ }).click();
      await expect(customer.getByRole('heading', { name: title })).toBeVisible({ timeout: 90000 });
      await expect(customer.getByText(body)).toBeVisible();
      await shot(customer, `28-answer-${amount}`);
      log(`S$${amount}.00, the customer reads:`, JSON.stringify(await customer.locator('body').innerText()));
    }
    await movedBy('Everyday at the end', start, out);
  });
}

/** The customer service is stopped by run.sh before this part. */
async function noName() {
  const maker = await person('aisha'), checker = await person('daniel'), p = maker.page, q = checker.page;
  const row = (x) => x.getByTestId('block-row').filter({ hasText: 'Demo: block without a name' });
  let id = '';
  p.on('response', async (r) => { if (r.request().method() === 'POST' && /payment-blocks/.test(r.url()) && r.status() === 201) id = (await r.json().catch(() => ({}))).blockId ?? ''; });
  await step('1 the search says that the name could not be checked', async () => {
    await maker.menu('Payment blocks');
    await p.getByLabel('Customer number').fill('C-1002');
    await p.getByTestId('find').click();
    await expect(p.getByTestId('lookup-down')).toContainText('We could not check the name.', { timeout: 30000 });
    await expect(p.getByTestId('lookup-down')).toContainText('You can still block. Check the number twice.');
    await expect(p.getByTestId('found')).toHaveCount(0);
    await p.getByLabel('Reason', { exact: true }).fill('Demo: block without a name');
    await shot(p, '31-name-not-checked');
  });
  await step('2 the block still starts', async () => {
    await p.getByTestId('block-now').click();
    await expect(p.getByTestId('started')).toContainText('is blocked', { timeout: 30000 });
    await expect(row(p)).toHaveCount(1);
    for (const words of ['1002', 'Name not checked', 'Not yet approved']) await expect(row(p)).toContainText(words);
    log('the pane reads:', await p.getByTestId('started').innerText());
    log('the list reads:', (await row(p).innerText()).replace(/\s+/g, ' '));
    await shot(p, '32-block-started');
    await expect.poll(() => id).not.toBe('');
    const now = await maker.call('GET', `/api/v1/payment-blocks/${id}`);
    want('the block', `${now.status} ${now.json.status}`, now.status === 200 && now.json.status === 'PENDING_APPROVAL');
  });
  await step('3 the checker sees it in the list', async () => {
    await checker.menu('Payment blocks');
    await expect(row(q)).toContainText('Name not checked', { timeout: 20000 });
    await shot(q, '33-checker-list');
  });
}

async function held() {
  const [account, name] = (process.env.HELD_FOR_CHECK ?? '').split('|');
  if (!account || !name) throw new Error('the payee setting is missing');
  const read = (path) => customer.evaluate(async (x) => (await fetch(x)).json(), path);
  const payment = (id) => read(`/v1/payments/${id}`);
  /** Balance, available balance and what each daily limit counts as used. */
  const books = async () => {
    const a = (await read('/v1/accounts')).data.find((x) => x.name === 'Everyday'), l = (await read('/v1/payments/limits')).limits;
    if (!a?.availableBalance || !l?.length) throw new Error('balance or limits were not read');
    return { balance: a.balance.amountMinor, available: a.availableBalance.amountMinor, used: Object.fromEntries(l.map((x) => [x.limitType, x.used?.amountMinor ?? 0])) };
  };
  const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
  await signIn(customer);
  const maker = await person('aisha'), checker = await person('daniel'), viewer = await person('mei');
  await viewer.menu('Search and trace');
  await viewer.page.locator('#s-party').fill('C-1001');
  await viewer.page.getByTestId('search-go').click();
  for (const p of [maker, checker]) await p.menu('Approvals');
  await customer.waitForTimeout(3000);
  const list = '/api/v1/held-payment-decisions';
  const approve = async (p, id) => p.call('POST', `${list}/${id}:approve`, undefined, (await p.call('GET', `${list}/${id}`)).etag);
  async function propose(paymentId, outcome) {
    let r;
    for (let i = 0; i < 30; i++) { r = await maker.call('POST', list, { paymentId, outcome, reason: 'Demo: looked at it' }); if (r.status !== 409) break; await customer.waitForTimeout(2000); }
    want(`the maker proposes ${outcome}`, `${r.status} ${r.json.code ?? ''}`, r.status === 201 && !!r.json.decisionId);
    return r.json.decisionId;
  }
  const b0 = await books();
  log('before the first payment', JSON.stringify(b0));
  let first = '', d1 = '';
  await step('1 the first payment waits, and the balance is as before', async () => {
    first = await sendTo(account, name, '53');
    await customer.waitForTimeout(10000);
    const s = (await payment(first)).status, b = await books();
    want('status', s, s === 'PENDING'); want('balance', `${b0.balance} -> ${b.balance}`, b.balance === b0.balance);
  });
  await step('2 the viewer cannot propose', async () => { const r = await viewer.call('POST', list, { paymentId: first, outcome: 'RELEASE', reason: 'Demo: a viewer tries' }); want('the viewer proposes', `${r.status} ${r.json.code}`, r.status === 403); });
  await step('3 the maker proposes to let it go', async () => { d1 = await propose(first, 'RELEASE'); });
  await step('4 the maker\'s own approval is refused, and the payment still waits', async () => {
    const r = await approve(maker, d1); want('the maker approves', `${r.status} ${r.json.code}`, refusedAs(r));
    await customer.waitForTimeout(5000);
    const s = (await payment(first)).status; want('status', s, s === 'PENDING');
    const d = await maker.call('GET', `${list}/${d1}`); want('the decision is', d.json.status, d.json.status !== 'APPROVED');
  });
  await step('5 the checker approves', async () => { const r = await approve(checker, d1); want('the checker approves', `${r.status} ${r.json.status ?? r.json.code}`, r.status === 200 && r.json.status === 'APPROVED'); });
  await step('6 the payment reaches COMPLETED, and the balance goes down once by the amount', async () => {
    log('the app asked for the code:', await confirm(doneButton));
    await expect.poll(async () => (await payment(first)).status, { timeout: 90000 }).toBe('COMPLETED');
    await customer.waitForTimeout(10000);
    const b = await books();
    log('after the first payment', JSON.stringify(b));
    want('balance', `${b0.balance} -> ${b.balance}`, b.balance === b0.balance - 5300);
    want('available balance', `${b0.available} -> ${b.available}`, b.available === b0.available - 5300);
    want('the daily limits', 'moved by the amount', !same(b.used, b0.used) && Object.keys(b.used).every((k) => b.used[k] === b0.used[k] || b.used[k] === b0.used[k] + 5300));
  });
  await customer.waitForTimeout(65000); // the edge allows 10 commands a minute
  const b1 = await books();
  let second = '', d2 = '';
  await step('7 the second payment waits', async () => {
    second = await sendTo(account, name, '54');
    await customer.waitForTimeout(10000);
    const s = (await payment(second)).status; want('status', s, s === 'PENDING');
  });
  await step('8 the maker proposes a refusal, and the checker approves it', async () => {
    d2 = await propose(second, 'REFUSE');
    const r = await approve(checker, d2); want('the checker approves', `${r.status} ${r.json.status ?? r.json.code}`, r.status === 200 && r.json.status === 'APPROVED');
  });
  await step('9 the second payment ends REJECTED with the general text, and balance, available balance and limits are as before', async () => {
    await expect.poll(async () => (await payment(second)).status, { timeout: 90000 }).toBe('REJECTED');
    await expect(customer.getByText('Nothing was sent', { exact: true })).toBeVisible({ timeout: 30000 });
    const text = (await payment(second)).reasonMessage;
    want('the customer reads the general text', text === GENERAL, text === GENERAL);
    await customer.waitForTimeout(10000);
    const b = await books();
    log('before', JSON.stringify(b1)); log('after ', JSON.stringify(b));
    want('all figures as before', same(b, b1), same(b, b1));
  });
}

/** The Pay page with the shipped configuration (#697). */
async function rows() {
  await signIn(customer);
  const all = customer.locator('button.prow');
  await step('1 the Pay page has the rows Family allowance and Direct debits', async () => {
    await customer.getByRole('button', { name: 'Pay', exact: true }).click();
    await all.first().waitFor({ timeout: 30000 });
    for (const r of ['Family allowance', 'Direct debits']) await expect(all.filter({ hasText: r })).toHaveCount(1, { timeout: 20000 });
    log('rows:', JSON.stringify(await all.locator('b').allInnerTexts()));
    await shot(customer, '41-pay');
    await all.filter({ hasText: 'Direct debits' }).scrollIntoViewIfNeeded();
    await shot(customer, '42-pay-lower');
  });
  await step('2 a payment to a mobile number from the Family allowance row completes', async () => {
    const before = await balance();
    const created = customer.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments' && r.ok(), { timeout: 90000 });
    created.catch(() => {});
    await all.filter({ hasText: 'Family allowance' }).click();
    await customer.getByRole('textbox').first().fill('91112222');
    await customer.getByRole('button', { name: 'Check the name' }).click();
    await expect(customer.getByText('T** W** M***')).toBeVisible({ timeout: 15000 });
    await shot(customer, '43-name');
    await customer.getByRole('button', { name: 'Continue' }).click();
    await digits('55');
    await customer.getByRole('button', { name: 'Review' }).click();
    await shot(customer, '44-review');
    await customer.getByRole('button', { name: 'Send S$55.00' }).click();
    const { paymentId } = await (await created).json();
    await confirm(doneButton);
    await expect(doneButton).toBeVisible({ timeout: 60000 });
    await shot(customer, '45-sent');
    await expect.poll(async () => customer.evaluate(async (x) => (await (await fetch(x)).json()).status, `/v1/payments/${paymentId}`), { timeout: 60000 }).toBe('COMPLETED');
    await expect.poll(balance, { timeout: 30000 }).toBe(before - 5500);
    log('COMPLETED, Everyday in cents:', before, '->', await balance());
    await doneButton.click();
  });
  await step('3 Activity shows it under the name Family allowance', async () => {
    const row = customer.getByRole('button', { name: /55\.00/ }).first();
    await expect(async () => { await customer.getByRole('button', { name: 'Home', exact: true }).click(); await activity(); await expect(row).toBeVisible({ timeout: 3000 }); }).toPass({ timeout: 60000 });
    log('Activity row:', (await row.innerText()).replace(/\s+/g, ' '));
    await expect(row).toContainText('Family allowance');
    await shot(customer, '46-activity');
    await row.click();
    await expect(customer.getByText(/Family allowance/).first()).toBeVisible({ timeout: 20000 });
    await shot(customer, '47-details');
  });
  await step('4 the Direct debits row opens the list', async () => {
    await customer.goto('http://localhost:8080/');
    await customer.getByRole('button', { name: 'Pay', exact: true }).click();
    await all.filter({ hasText: 'Direct debits' }).click();
    await expect(customer.getByRole('heading', { name: 'No direct debits' })).toBeVisible({ timeout: 20000 });
    await shot(customer, '48-direct-debits');
  });
}

try {
  const run = { block, 'money-back': moneyBack, 'no-name': noName, rows, held }[part];
  if (!run) throw new Error('unknown part');
  await run();
  log(`OFFICE ${part}: PASS`);
} catch (e) {
  code = e.signIn ? 4 : 1;
  log(`OFFICE ${part}: FAIL`, e.message.split('\n')[0]);
  // What the pages say is kept, except for a payment on hold.
  if (!quiet) for (const [i, p] of pages.entries()) {
    log(`page ${i}:`, new URL(p.url()).pathname, JSON.stringify((await p.locator('body').innerText().catch(() => '')).slice(0, 500)));
    await p.screenshot({ path: `${process.env.SHOTS_DIR ?? 'shots'}/office-${part}-fail-${i}.png` }).catch(() => {});
  }
}
await browser.close(); process.exit(code);
