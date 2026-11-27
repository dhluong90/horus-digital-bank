// A stand-in for the edge, customer-bff and payments-bff, used when the real stack is not running.
// It follows experience/*/api/openapi.yaml: cookie session, accounts, idempotent POST /v1/payments (202),
// server-sent events on /v1/payments/stream and the polling resource. Seed data: Satish, SGD 5,000 and SGD 10,000.
// Daily limit SGD 3,000 across the day; a LIMIT_EXCEEDED rejection carries the `limit` object (payments-bff contract).
import { createServer } from 'node:http';
import { randomBytes } from 'node:crypto';

const PORT = Number(process.env.MOCK_PORT ?? 8099);
const DAILY_LIMIT = 300000;
const DAY_MS = 86_400_000;
const SGT_MS = 8 * 3_600_000;
/** The next midnight in Singapore (UTC+8, no daylight saving), as RFC 3339. */
const nextSgMidnight = () => new Date(Math.floor((Date.now() + SGT_MS) / DAY_MS) * DAY_MS + DAY_MS - SGT_MS).toISOString();
const sgd = (amountMinor) => ({ currency: 'SGD', amountMinor });
const EDGE = 'http://127.0.0.1';
const ulid = () => randomBytes(13).toString('hex').toUpperCase().slice(0, 26);

let accounts;
let usedToday = 0;
const payments = new Map();
const keys = new Map();
const streams = new Set();
const sessions = new Set();
function reset() {
  accounts = [
    { accountId: 'acc_01JZ0000000000000000000001', name: 'Everyday', maskedNumber: '0001', balance: { currency: 'SGD', amountMinor: 500000 }, availableBalance: { currency: 'SGD', amountMinor: 500000 } },
    { accountId: 'acc_01JZ0000000000000000000002', name: 'Savings', maskedNumber: '0002', balance: { currency: 'SGD', amountMinor: 1000000 }, availableBalance: { currency: 'SGD', amountMinor: 1000000 } },
  ];
  usedToday = 0;
  payments.clear();
  keys.clear();
  sessions.clear();
}
reset();

const problem = (res, status, code, title, extra = {}) => {
  res.writeHead(status, { 'Content-Type': 'application/problem+json', ...extra });
  res.end(JSON.stringify({ type: 'about:blank', title, status, code, correlationId: ulid() }));
};
const json = (res, status, body, headers = {}) => {
  res.writeHead(status, { 'Content-Type': 'application/json', ...headers });
  res.end(JSON.stringify(body));
};
const body = (req) => new Promise((ok) => { let d = ''; req.on('data', (c) => (d += c)); req.on('end', () => ok(d ? JSON.parse(d) : {})); });
const authed = (req) => /(^|;\s*)hb_session=([^;]+)/.test(req.headers.cookie ?? '') && sessions.has(RegExp.$2);

function push(p) {
  // As on the real stream: status and reason only. The limit position is on GET /v1/payments/{id}.
  const { limit: _limit, ...pushed } = p;
  for (const s of streams) s.write(`event: payment.status\ndata: ${JSON.stringify(pushed)}\n\n`);
}

createServer(async (req, res) => {
  const url = new URL(req.url, EDGE);
  const path = url.pathname;
  if (req.method === 'POST' && path === '/__reset') { reset(); return json(res, 204, {}); }
  if (req.method === 'POST' && path === '/v1/sessions') {
    const b = await body(req);
    if (b.username === 'satish' && b.password === 'Satish-demo-1') {
      const sid = ulid();
      sessions.add(sid);
      return json(res, 201, { displayName: 'Satish' }, { 'Set-Cookie': `hb_session=${sid}; HttpOnly; SameSite=Lax; Path=/` });
    }
    return problem(res, 401, 'INVALID_CREDENTIALS', 'Unauthorized');
  }
  if (req.method === 'DELETE' && path === '/v1/sessions/current') {
    res.writeHead(204, { 'Set-Cookie': 'hb_session=; Max-Age=0; Path=/' });
    return res.end();
  }
  if (!path.startsWith('/v1/')) { res.writeHead(404); return res.end(); }
  if (!authed(req)) return problem(res, 401, 'UNAUTHENTICATED', 'Unauthorized');

  if (path === '/v1/home') return json(res, 200, { displayName: 'Satish', accounts });
  if (path === '/v1/accounts') return json(res, 200, { data: accounts, hasNext: false });
  if (path === '/v1/payments/stream') {
    res.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
    res.write(': keep-alive\n\n');
    streams.add(res);
    req.on('close', () => streams.delete(res));
    return;
  }
  if (req.method === 'POST' && path === '/v1/payments') {
    const key = req.headers['idempotency-key'];
    if (!key) return problem(res, 400, 'VALIDATION_FAILED', 'Idempotency-Key required');
    const b = await body(req);
    const prior = keys.get(key);
    if (prior) return json(res, 202, { paymentId: prior, status: 'PENDING' }, { Location: `/v1/payments/${prior}`, 'Idempotency-Replayed': 'true' });
    const paymentId = `pmt_${ulid()}`;
    keys.set(key, paymentId);
    const p = { paymentId, status: 'PENDING', type: 'OWN_TRANSFER', fromAccountId: b.fromAccountId, toAccountId: b.toAccountId, amount: b.amount, createdAt: new Date().toISOString() };
    payments.set(paymentId, p);
    setTimeout(() => {
      const from = accounts.find((a) => a.accountId === b.fromAccountId);
      const to = accounts.find((a) => a.accountId === b.toAccountId);
      if (usedToday + b.amount.amountMinor > DAILY_LIMIT) {
        const limit = { daily: sgd(DAILY_LIMIT), usedToday: sgd(usedToday), remaining: sgd(DAILY_LIMIT - usedToday), resetsAt: nextSgMidnight() };
        Object.assign(p, { status: 'REJECTED', reasonCode: 'LIMIT_EXCEEDED', reasonMessage: "This payment would take today's total above your daily limit.", limit });
      } else if (from && to && b.amount.amountMinor > from.balance.amountMinor) {
        Object.assign(p, { status: 'REJECTED', reasonCode: 'INSUFFICIENT_FUNDS', reasonMessage: 'Your account does not have enough for this.' });
      } else if (from && to) {
        for (const [a, sign] of [[from, -1], [to, 1]]) { a.balance.amountMinor += sign * b.amount.amountMinor; a.availableBalance.amountMinor += sign * b.amount.amountMinor; }
        usedToday += b.amount.amountMinor;
        Object.assign(p, { status: 'COMPLETED', completedAt: new Date().toISOString() });
      }
      push(p);
    }, Number(process.env.MOCK_DELAY_MS ?? 1200));
    return json(res, 202, { paymentId, status: 'PENDING' }, { Location: `/v1/payments/${paymentId}` });
  }
  const m = path.match(/^\/v1\/payments\/(pmt_\w+)$/);
  if (m && req.method === 'GET') {
    const p = payments.get(m[1]);
    if (!p) return problem(res, 404, 'PAYMENT_NOT_FOUND', 'Not found');
    return json(res, 200, p, p.status === 'PENDING' ? { 'Retry-After': '1' } : {});
  }
  problem(res, 404, 'NOT_FOUND', 'Not found');
}).listen(PORT, '127.0.0.1', () => console.log(`mock edge on :${PORT}`));
