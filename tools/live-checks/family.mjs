// #699 on the shipped configuration, through the customer API at the edge (the app has no screen for this type):
// 1. a Family allowance to a mobile number is paid; 2. one to an NRIC the hub knows is refused with a clear message, and no money moves.
// Exit 1 on a failed check, 4 when sign-in did not answer.
const edge = 'http://localhost:8080', run = Date.now(), t0 = Date.now();
const log = (...a) => console.log(((Date.now() - t0) / 1000).toFixed(1) + 's', ...a);
const MESSAGE = 'This kind of payment does not take that PayNow payee. Nothing was sent. Choose another way to pay.';
let cookie = '', n = 0;
async function call(method, path, body) {
  const r = await fetch(edge + path, { method, headers: { cookie, ...(body ? { 'Content-Type': 'application/json', 'Idempotency-Key': `fa-${run}-${++n}` } : {}) }, ...(body ? { body: JSON.stringify(body) } : {}) });
  const text = await r.text();
  if (!r.ok) throw new Error(`${method} ${path} ${r.status} ${text.slice(0, 300)}`);
  return JSON.parse(text);
}
const everyday = async () => (await call('GET', '/v1/accounts')).data.find((a) => a.name === 'Everyday');
async function pay(method, value, amountMinor) {
  const { accountId } = await everyday();
  const { lookupId } = await call('POST', '/v1/payments/proxy-lookups', { method, value });
  if (!/^pxl_/.test(lookupId ?? '')) throw new Error(`${method}: the name check gave no id`);
  log(method, 'name check answered');
  const { paymentId } = await call('POST', '/v1/payments', { type: 'FAMILY_ALLOWANCE', fromAccountId: accountId, lookupId, amount: { currency: 'SGD', amountMinor } });
  for (let i = 0; i < 40; i++) {
    const p = await call('GET', `/v1/payments/${paymentId}`);
    if (p.status !== 'PENDING') { log(method, JSON.stringify({ status: p.status, type: p.type, channelType: p.channelType, reasonCode: p.reasonCode, reasonMessage: p.reasonMessage })); return p; }
    await new Promise((r) => setTimeout(r, 1500));
  }
  throw new Error(`${method}: still pending after 60 s`);
}
const money = (a) => JSON.stringify(Object.fromEntries(Object.entries(a).filter(([k]) => /balance|available/i.test(k))));
/** What each daily limit counts as used today. */
const used = async () => { const l = (await call('GET', '/v1/payments/limits')).limits; if (!l?.length) throw new Error('no limit was read'); return JSON.stringify(Object.fromEntries(l.map((x) => [x.limitType ?? x.type, x.used?.amountMinor ?? x.used]))); };
const settle = () => new Promise((r) => setTimeout(r, 5000));
let code = 0;
const check = (name, ok, why) => { log(`${name}: ${ok ? 'PASS' : 'FAIL ' + why}`); if (!ok) code = 1; };
try {
  const s = await fetch(edge + '/v1/sessions', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: 'satish', password: process.env.DEMO_USER_PASSWORD ?? 'Satish-demo-1' }) }).catch((e) => ({ ok: false, status: e.message }));
  if (!s.ok) { log('sign-in did not answer:', s.status); process.exit(4); }
  cookie = s.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
  const m0 = money(await everyday());
  if (m0 === '{}') throw new Error('no balance was read, so the check would prove nothing');
  const u0 = await used();
  const a = await pay('PAYNOW_MOBILE', '+6591112222', 5300); await settle();
  const m1 = money(await everyday());
  log('Everyday', m0, '->', m1);
  check('FAMILY ALLOWANCE TO A MOBILE NUMBER, PAID', a.status === 'COMPLETED' && a.channelType === 'FAMILY_ALLOWANCE' && m1 !== m0, `${a.status} ${a.reasonCode}`);
  const u1 = await used();
  log('used today', u0, '->', u1);
  check('THE PAID ALLOWANCE COUNTS IN THE DAILY LIMIT', u1 !== u0, 'the counter did not move, so the next check would prove nothing');
  const b = await pay('PAYNOW_NRIC', 'S1234567D', 5400); await settle();
  const m2 = money(await everyday());
  log('Everyday', m1, '->', m2);
  check('FAMILY ALLOWANCE TO AN NRIC, REFUSED', b.status === 'REJECTED' && b.reasonCode === 'PROXY_KIND_NOT_ALLOWED' && b.reasonMessage === MESSAGE && m2 === m1, `${b.status} ${b.reasonCode} "${b.reasonMessage}"`);
  const u2 = await used();
  log('used today', u1, '->', u2);
  check('THE REFUSED ALLOWANCE COUNTS IN NO DAILY LIMIT', u2 === u1, 'a refused payment changed the counter');
} catch (e) { code = 1; log('FAMILY: FAIL', e.message); }
process.exit(code);
