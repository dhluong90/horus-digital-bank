// A payment on hold that the bank lets go, confirmed later by the customer (#716, #701), on the full stack with the real sign-in service.
// The payees come from the settings of the run. No pictures, and never a word of what a page says: only step, expected, found.
import { execFileSync } from 'node:child_process';
import { chromium, edge, log, signIn } from './common.mjs';
const [account, payee] = (process.env.HELD_FOR_CHECK ?? '').split('|');
const [number, fullName, masked, bank] = (process.env.PAYNOW_CHECK_SAME ?? '').split('|');
if (!account || !payee || !number || !fullName || !masked || !bank) { log('a payee setting is missing'); process.exit(1); }
const office = 'http://localhost:8083', api = 'http://127.0.0.1:8082', kc = 'http://localhost:8180', hubUrl = 'http://localhost:8092';
const PASSWORD = { aisha: 'Aisha-demo-1', daniel: 'Daniel-demo-1' };
const GENERAL = 'The payment could not be completed. No money moved. Please contact us if you need help.';
const browser = await chromium.launch();
const failed = [];
let title = '';
/** One comparison, told as expected and found. A mismatch fails the step at its end, so one run shows them all. */
let wrong = [];
const same = (what, found, wanted) => {
  log(`  ${what}: expected ${wanted}, found ${found}`);
  if (found !== wanted) wrong.push(what);
};
/** With ONLY_STEP set, only that step runs. */
const only = process.env.ONLY_STEP ?? '';
const step = async (name, fn) => {
  if (only && name.split(' ')[0] !== only) return;
  title = name;
  wrong = [];
  log(`STEP ${name}`);
  try { await fn(); if (wrong.length) throw new Error(wrong.join(', ')); log(`STEP ${name}: PASS`); }
  // Only the first line: the rest of a browser message can quote the page.
  catch (e) { failed.push(name); log(`STEP ${name}: FAIL (${String(e.message).split('\n')[0].slice(0, 160)})`); }
};
const sleep = (s) => new Promise((r) => setTimeout(r, s * 1000));
/** A browser with nothing kept, as after closing the app or on another device. */
async function device() {
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, serviceWorkers: 'block' });
  const page = await ctx.newPage();
  page.setDefaultTimeout(45000);
  let sent = 0;
  page.on('request', (r) => { if (r.method() === 'POST' && /\/v1\/payments\/pmt_\w+\/step-up$/.test(r.url())) sent += 1; });
  await signIn(page);
  const get = async (path) => { const r = await ctx.request.get(edge + path); return { status: r.status(), json: await r.json().catch(() => ({})) }; };
  return { ctx, page, get, sent: () => sent };
}
const text = (n) => `S$${n.toLocaleString('en-US')}.00`;
const esc = (s) => s.replace(/[$.]/g, '\\$&');
const waiting = (page, n) => page.getByRole('button', { name: new RegExp(`^Confirm (it’s you to send )?${esc(text(n))}`) });
const heading = (page, name) => page.getByRole('heading', { name, exact: true });
const login = (page) => page.getByRole('button', { name: 'Log in' });
const nav = (page, name) => page.getByRole('navigation', { name: 'Main' }).getByRole('button', { name, exact: true });
const is = async (locator, ms = 60000) => locator.first().waitFor({ timeout: ms }).then(() => 'shown', () => 'not shown');
const status = async (d, id) => (await d.get(`/v1/payments/${id}`)).json.status;
async function until(read, wanted, seconds) {
  let v;
  for (let i = 0; i < seconds; i++) { v = await read(); if (v === wanted) break; await sleep(1); }
  return v;
}
const balance = async (d) => (await d.get('/v1/accounts')).json.data?.find((a) => a.name === 'Everyday')?.balance.amountMinor;

async function person(user) {
  const ctx = await browser.newContext({ baseURL: office, viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  let bearer = '';
  page.on('request', (r) => { const h = r.headers().authorization; if (h?.startsWith('Bearer ')) bearer = h; });
  await page.goto('/');
  await page.getByTestId('signin').click();
  await page.locator('#username').fill(user);
  await page.locator('#password').fill(PASSWORD[user]);
  await page.locator('#kc-login').click();
  await page.getByTestId('who-name').waitFor({ timeout: 30000 });
  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: /^Approvals/ }).click();
  for (let i = 0; i < 20 && !bearer; i++) await sleep(1);
  await ctx.close();
  return async (method, path, body, etag) => {
    const r = await fetch(api + path, { method, headers: { Authorization: bearer, 'Content-Type': 'application/json', 'Idempotency-Key': `live-${crypto.randomUUID()}`, ...(etag ? { 'If-Match': etag } : {}) }, ...(body ? { body: JSON.stringify(body) } : {}) });
    return { status: r.status, etag: r.headers.get('etag'), json: await r.json().catch(() => ({})) };
  };
}
const LIST = '/api/v1/held-payment-decisions';
/** One person proposes, another one approves. Each signs in anew, as a token is short-lived. */
async function decide(paymentId, outcome) {
  const maker = await person('aisha'), checker = await person('daniel');
  let r;
  for (let i = 0; i < 30; i++) { r = await maker('POST', LIST, { paymentId, outcome, reason: 'Demo: looked at it' }); if (r.status !== 409) break; await sleep(2); }
  same('the first person proposes', r.status, 201);
  const now = await checker('GET', `${LIST}/${r.json.decisionId}`);
  const a = await checker('POST', `${LIST}/${r.json.decisionId}:approve`, undefined, now.etag);
  same('a second person approves', `${a.status} ${a.json.status ?? a.json.code}`, '200 APPROVED');
}
/** The control API of the simulated payment network, as in the demo scenes. */
async function hub(method, path, body) {
  const t = await (await fetch(`${kc}/realms/horus-bank/protocol/openid-connect/token`, { method: 'POST', body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'acl-demo', client_secret: process.env.ACL_DEMO_CLIENT_SECRET ?? 'horus-acl-demo' }) })).json();
  const r = await fetch(hubUrl + path, { method, headers: { Authorization: `Bearer ${t.access_token}`, 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  return r.ok ? 'accepted' : `refused with ${r.status}`;
}
let saved = false; // whether the last payment named a saved payee
async function pay(page, n) {
  for (const d of String(n)) await page.getByRole('button', { name: d, exact: true }).click();
  await page.getByRole('button', { name: 'Review' }).click();
  const created = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments', { timeout: 45000 });
  created.catch(() => {});
  await page.getByRole('button', { name: `Send ${text(n)}` }).click();
  const r = await created;
  saved = Boolean(r.request().postDataJSON()?.payeeId);
  if (!r.ok()) throw new Error(`the payment was answered with ${r.status()}`);
  return (await r.json()).paymentId;
}
/** Sends an amount to an account and returns the payment's id. */
async function send({ page }, n) {
  await page.goto(edge);
  await nav(page, 'Pay').click();
  await page.locator('button.prow').filter({ hasText: 'To an account number' }).click();
  await page.getByRole('button', { name: /Choose a bank/ }).click();
  await page.getByRole('button', { name: 'DBS Bank Ltd' }).click();
  await page.getByLabel('Account number').fill(account);
  await page.getByRole('button', { name: 'Continue' }).click();
  await page.getByLabel('Name on the account').fill(payee);
  await page.getByRole('button', { name: 'Continue' }).click();
  return pay(page, n);
}
/** The same to a mobile number: returns also when its name check ends. */
async function sendPayNow({ page }, n) {
  await page.goto(edge);
  await nav(page, 'Pay').click();
  await page.locator('button.prow').filter({ hasText: /^PayNow/ }).first().click();
  await page.getByRole('textbox').first().fill(number);
  const looked = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === '/v1/payments/proxy-lookups', { timeout: 45000 });
  looked.catch(() => {});
  await page.getByRole('button', { name: 'Check the name' }).click();
  const r = await looked;
  same('the name check answers', r.ok(), true);
  const ends = Date.parse((await r.json()).expiresAt);
  await page.getByRole('button', { name: 'Continue' }).click();
  return { id: await pay(page, n), ends };
}
async function letGo(d, id) {
  await decide(id, 'RELEASE');
  same('status once it is let go', await until(() => status(d, id), 'PENDING_AUTH', 120), 'PENDING_AUTH');
}
async function onHold(d, id) {
  await sleep(10);
  same('status while the bank looks at it', await status(d, id), 'PENDING');
}
/** From Home, on another device: the banner, "Confirm it’s you", the code. */
async function confirmFromHome(d, n) {
  same('Home shows it', await is(waiting(d.page, n)), 'shown');
  await waiting(d.page, n).click();
  await d.page.getByRole('button', { name: 'Confirm it’s you' }).click();
  const other = d.page.getByRole('button', { name: 'Use a code instead' }), field = d.page.getByLabel('Code', { exact: true });
  await other.or(field).first().waitFor();
  if (await other.isVisible()) await other.click();
  await field.fill('246810');
  await d.page.getByRole('button', { name: 'Confirm', exact: true }).click();
}
async function sentOnce(d, id, n, before) {
  same('"Sent"', await is(heading(d.page, 'Sent'), 90000), 'shown');
  same('status', await until(() => status(d, id), 'COMPLETED', 60), 'COMPLETED');
  same('confirmations the app sent', d.sent(), 1);
  await sleep(10);
  same('Everyday in cents', await balance(d), before - n * 100);
}
/** The details of a payment that was not sent: they say so, and show no step and no debit. */
async function readsNotSent(page) {
  same('"Not sent"', await is(heading(page, 'Not sent'), 90000), 'shown');
  same('"Sent" on the page', await page.getByText(/^Sent/).count(), 0);
  same('steps', await page.locator('.tline').count(), 0);
  same('amount with a minus', /[−-]/.test(await page.locator('.amtbig').first().innerText()), false);
}
/** Rows of the record of renewed name checks for one payment. Only read. */
const read = (sql) => execFileSync('docker', ['compose', '-f', '../../deploy/compose.yml', 'exec', '-T', 'postgres', 'psql', '-U', 'postgres', '-d', 'payments', '-tAc', sql], { encoding: 'utf8' }).trim();
const the = (id) => `payment_id = '${id.replace(/\W/g, '')}'`;
const renewals = (id) => read(`SELECT coalesce(string_agg(outcome || CASE WHEN old_expires_at < at THEN ' after its end' ELSE ' before its end' END, ', '), 'none') FROM payments.pay_name_check_renewal WHERE ${the(id)}`);
/** The stored decision whether the customer has to confirm. Only read. */
const codeDecision = (id) => read(`SELECT coalesce(string_agg(rule_id || ' ' || outcome, ', '), 'none') FROM payments.pay_rule_decision WHERE rule_set = 'pay-step-up' AND ${the(id)}`);
const order = (id) => read(`SELECT payment_type || ' ' || currency || ' ' || amount_minor || CASE WHEN signed_at IS NULL THEN ' without a code' ELSE ' with a code' END FROM payments.pay_order WHERE ${the(id)}`);
async function realm(change) {
  const t = await (await fetch(`${kc}/realms/master/protocol/openid-connect/token`, { method: 'POST', body: new URLSearchParams({ grant_type: 'password', client_id: 'admin-cli', username: 'admin', password: process.env.KEYCLOAK_ADMIN_PASSWORD ?? 'admin-demo' }) })).json();
  return change((method, path, body) => fetch(`${kc}/admin/realms/horus-bank${path}`, { method, headers: { Authorization: `Bearer ${t.access_token}`, 'Content-Type': 'application/json' }, ...(body ? { body: JSON.stringify(body) } : {}) }));
}
/** The page makes no call for longer than a token lives, so nothing renews it. */
async function tokenRunsOut(d) {
  await d.page.route('**/v1/**', (r) => r.abort());
  await sleep(75);
  same('payments answers with the token over', (await d.get('/v1/payments/held')).status, 401);
  await d.page.unroute('**/v1/**');
}

try {
  let phone = await device();
  const start = await balance(phone);
  log('Everyday in cents:', start);

  await step('1 let go, confirmed on another device: sent once', async () => {
    const id = await send(phone, 1001);
    await onHold(phone, id);
    await letGo(phone, id);
    const other = await device();
    await confirmFromHome(other, 1001);
    await sentOnce(other, id, 1001, start);
    await other.ctx.close();
  });
  await sleep(65); // the edge allows 10 commands a minute

  await step('2 PayNow, let go after its name check has ended: checked again, sent once', async () => {
    const before = await balance(phone);
    same('the payment network knows the number', await hub('PUT', '/hub/v1/simulator/proxies', { proxyType: 'MOBILE', proxyValue: `+65${number}`, maskedName: masked, registeredName: fullName, bankCode: bank }), 'accepted');
    const { id, ends } = await sendPayNow(phone, 704);
    const left = (ends - Date.now()) / 1000;
    same('the name check ends within a minute', left <= 60, true);
    await onHold(phone, id);
    await sleep(Math.max(0, (ends - Date.now()) / 1000 + 5));
    same('the name check has ended', Date.now() > ends, true);
    same('renewed name checks before the customer confirms', renewals(id), 'none');
    await decide(id, 'RELEASE');
    // Below S$1,000.00 to a payee that is not saved, the rule set asks for no code: the payment goes as soon as it is let go.
    same('status once it is let go', await until(() => status(phone, id), 'COMPLETED', 120), 'COMPLETED');
    same('the order', order(id), 'SG_P2P SGD 70400 without a code');
    const asked = 'SU-DEFAULT-NOT-REQUIRED OK';
    same('the stored decision about the code', await until(async () => codeDecision(id), asked, 60), asked);
    same('confirmations the app sent', phone.sent(), 0);
    same('renewed name checks', renewals(id), 'RENEWED after its end');
    await sleep(10);
    same('Everyday in cents', await balance(phone), before - 70400);
    same('the payee was sent with a saved id', saved, false);
  });
  if (only) { log(failed.length ? `RESULT: FAIL: ${failed.join(' | ')}` : `RESULT: PASS (step ${only} only)`); await browser.close(); process.exit(failed.length ? 1 : 0); }
  await sleep(65);

  await step('3 the bank refuses it after the code: the details say "Not sent", no step, no debit', async () => {
    const before = await balance(phone);
    const id = await send(phone, 1005);
    await onHold(phone, id);
    await letGo(phone, id);
    // The payment's own id is its end-to-end id for a new payment.
    same('the payment network will refuse it', await hub('POST', '/hub/v1/simulator/scripts', { endToEndId: id, scenario: 'REJECT_AT_SUBMIT', isoReasonCode: 'AM04' }), 'accepted');
    const other = await device();
    await confirmFromHome(other, 1005);
    same('status', await until(() => status(other, id), 'REJECTED', 90), 'REJECTED');
    await readsNotSent(other.page);
    same('Everyday in cents', await balance(other), before);
    await other.ctx.close();
  });
  await sleep(65);

  const before = await balance(phone);
  let second = '';
  await step('4 the customer cancels the code step: it still waits, nothing is sent', async () => {
    second = await send(phone, 1002);
    await onHold(phone, second);
    await letGo(phone, second);
    await phone.ctx.close();
    phone = await device();
    await waiting(phone.page, 1002).click();
    await phone.page.getByRole('button', { name: 'Confirm it’s you' }).click();
    same('the code step', await is(heading(phone.page, 'Confirm it’s you')), 'shown');
    await phone.page.getByRole('button', { name: 'Cancel', exact: true }).click();
    same('"Waiting for you"', await is(heading(phone.page, 'Waiting for you')), 'shown');
    same('status', await status(phone, second), 'PENDING_AUTH');
    same('confirmations the app sent', phone.sent(), 0);
    same('Everyday in cents', await balance(phone), before);
  });
  await step('5 Back shows the same state', async () => {
    await phone.page.goto('about:blank');
    await phone.page.goBack();
    same('the waiting payment', await is(waiting(phone.page, 1002).or(heading(phone.page, 'Waiting for you'))), 'shown');
    same('log-in pages', await login(phone.page).count(), 0);
  });
  await sleep(65);

  await step('6 refused by the bank while on hold: the customer reads that nothing was sent', async () => {
    const id = await send(phone, 1003);
    await onHold(phone, id);
    await decide(id, 'REFUSE');
    same('status', await until(() => status(phone, id), 'REJECTED', 120), 'REJECTED');
    same('the general text', (await phone.get(`/v1/payments/${id}`)).json.reasonMessage === GENERAL, true);
    same('"Nothing was sent" on the open screen', await is(phone.page.getByText('Nothing was sent', { exact: true }), 30000), 'shown');
    same('Everyday in cents', await balance(phone), before);
  });
  await step('7 the payment refused while on hold is found in Activity, and its details say "Not sent"', async () => {
    await phone.page.goto(edge);
    await nav(phone.page, 'Activity').click();
    const row = phone.page.getByRole('button', { name: new RegExp(esc(text(1003))) });
    same('its row in Activity', await is(row, 30000), 'shown');
    same('rows for it', await row.count(), 1);
    same('the row reads "Not sent"', /Not sent/.test(await row.first().innerText()), true);
    same('the row has a minus', /[−-]\s*S\$/.test(await row.first().innerText()), false);
    await row.first().click();
    await readsNotSent(phone.page);
  });
  await phone.ctx.close();
  await sleep(65);

  await step('8 token life set to 60 seconds', async () => { same('answer', await realm(async (c) => (await c('PUT', '', { accessTokenLifespan: 60 })).status), 204); });
  const kept = await device();
  await step('9 the token runs out in the open app: the customer stays signed in', async () => {
    same('the waiting payment', await is(waiting(kept.page, 1002)), 'shown');
    await tokenRunsOut(kept);
    await nav(kept.page, 'Activity').click();
    await sleep(2);
    await nav(kept.page, 'Home').click();
    same('payments answers again', await until(async () => (await kept.get('/v1/payments/held')).status, 200, 90), 200);
    same('the waiting payment', await is(waiting(kept.page, 1002)), 'shown');
    same('log-in pages', await login(kept.page).count(), 0);
  });
  await step('10 the app is opened again with the token over: the customer stays signed in', async () => {
    await tokenRunsOut(kept);
    await kept.page.reload();
    same('the waiting payment', await is(waiting(kept.page, 1002)), 'shown');
    same('log-in pages', await login(kept.page).count(), 0);
  });
  await kept.ctx.close();
  await sleep(65);

  const last = await device();
  await step('11 the sign-in service ends the sign-in: the log-in page is shown, and nothing else', async () => {
    same('the waiting payment', await is(waiting(last.page, 1002)), 'shown');
    same('sign-in ended at the service', await realm(async (c) => {
      const [u] = await (await c('GET', '/users?username=satish&exact=true')).json();
      return (await c('POST', `/users/${u.id}/logout`)).status;
    }), 204);
    await tokenRunsOut(last);
    await last.page.reload();
    same('the log-in page', await is(login(last.page)), 'shown');
    same('waiting payments shown', await waiting(last.page, 1002).count(), 0);
    same('Home answers', (await last.get('/v1/home')).status, 401);
  });
  await step('12 after a new log-in the payment still waits, and nothing was sent', async () => {
    await signIn(last.page);
    same('the waiting payment', await is(waiting(last.page, 1002)), 'shown');
    same('status', await status(last, second), 'PENDING_AUTH');
    same('Everyday in cents', await balance(last), before);
  });
} catch (e) {
  failed.push(`stopped after "${title}"`);
  log('stopped:', String(e.message).split('\n')[0].slice(0, 160));
}
log(failed.length ? `RESULT: FAIL, ${failed.length}: ${failed.join(' | ')}` : 'RESULT: PASS');
await browser.close();
process.exit(failed.length ? 1 : 0);
