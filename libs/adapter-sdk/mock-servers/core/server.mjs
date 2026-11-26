// Mock bank core (D-033): zero dependencies, Node 22. Seeded from seed.json, state in memory.
// Implements the POC subset of libs/adapter-sdk/api/core-adapter.yaml (AP-24): accounts, holds, postings.
// Control API (not part of the adapter contract): POST /control/reset, POST /control/mode {"mode":"down"|"normal"}.
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const loadSeed = () => JSON.parse(readFileSync(process.env.SEED_FILE ?? join(here, 'seed.json'), 'utf8'));

export function createCore() {
  let seed, accounts, holds, postings, holdByKey, mode, holdSeq, postSeq;
  const reset = () => {
    seed = loadSeed();
    accounts = new Map(seed.accounts.map((a) => [a.id, { ...a }]));
    holds = new Map();
    postings = new Map(); // idempotency key -> posting
    holdByKey = new Map();
    mode = 'normal';
    holdSeq = 0;
    postSeq = 0;
  };
  reset();

  const money = (minor) => ({ currency: seed.currency, amountMinor: minor });
  const activeHolds = (id) => [...holds.values()].filter((h) => h.accountId === id && h.status === 'ACTIVE')
    .reduce((sum, h) => sum + h.amount.amountMinor, 0);
  const view = (a) => ({
    accountId: a.id, name: a.name, balance: money(a.balanceMinor),
    availableBalance: money(a.balanceMinor - activeHolds(a.id)), businessDate: seed.businessDate,
  });
  const json = (res, status, body) => {
    res.writeHead(status, { 'content-type': status >= 400 ? 'application/problem+json' : 'application/json' });
    res.end(JSON.stringify(body));
  };
  const problem = (res, status, code, title) => json(res, status, {
    type: `https://errors.horus.bank/core/${code.toLowerCase().replaceAll('_', '-')}`, title, status, code, correlationId: 'core-mock',
  });
  const readBody = (req) => new Promise((resolve) => {
    let data = '';
    req.on('data', (c) => { data += c; });
    req.on('end', () => { try { resolve(data ? JSON.parse(data) : {}); } catch { resolve(null); } });
  });

  return createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const path = url.pathname;
    const key = req.headers['idempotency-key'];
    if (req.method === 'GET' && path === '/health') return json(res, 200, { status: 'UP' });
    if (req.method === 'POST' && path === '/control/reset') { reset(); return json(res, 200, { reset: true, accounts: accounts.size }); }
    if (req.method === 'POST' && path === '/control/mode') {
      const body = await readBody(req);
      mode = body?.mode === 'down' ? 'down' : 'normal';
      return json(res, 200, { mode });
    }
    if (req.method === 'GET' && path === '/core/v1/ping') return json(res, 200, { service: 'core-mock', downstream: [] });
    if (path.startsWith('/core/v1/') && mode === 'down') return problem(res, 503, 'CORE_UNAVAILABLE', 'Core is not available');

    if (req.method === 'GET' && path.startsWith('/core/v1/accounts/')) {
      const account = accounts.get(decodeURIComponent(path.split('/').pop()));
      return account ? json(res, 200, view(account)) : problem(res, 404, 'CORE_ACCOUNT_NOT_FOUND', 'Account not found');
    }
    if (req.method === 'POST' && path === '/core/v1/holds') {
      const body = await readBody(req);
      if (!key || !body?.accountId || !Number.isInteger(body?.amount?.amountMinor) || body.amount.amountMinor <= 0) {
        return problem(res, 400, 'CORE_BAD_REQUEST', 'accountId, amount and Idempotency-Key are required');
      }
      if (holdByKey.has(key)) return json(res, 200, holds.get(holdByKey.get(key)));
      const account = accounts.get(body.accountId);
      if (!account) return problem(res, 404, 'CORE_ACCOUNT_NOT_FOUND', 'Account not found');
      if (account.balanceMinor - activeHolds(account.id) < body.amount.amountMinor) {
        return problem(res, 422, 'CORE_INSUFFICIENT_FUNDS', 'Insufficient available balance');
      }
      const hold = { holdId: `HLD-${String(++holdSeq).padStart(6, '0')}`, accountId: account.id, amount: body.amount, status: 'ACTIVE' };
      holds.set(hold.holdId, hold);
      holdByKey.set(key, hold.holdId);
      return json(res, 201, hold);
    }
    const release = path.match(/^\/core\/v1\/holds\/([^/:]+):release$/);
    if (req.method === 'POST' && release) {
      const hold = holds.get(decodeURIComponent(release[1]));
      if (!hold) return problem(res, 404, 'CORE_HOLD_NOT_FOUND', 'Hold not found');
      if (hold.status === 'CONSUMED') return problem(res, 409, 'CORE_HOLD_STATE_CONFLICT', 'Hold is already consumed');
      hold.status = 'RELEASED';
      return json(res, 200, hold);
    }
    if (req.method === 'POST' && path === '/core/v1/postings') {
      const body = await readBody(req);
      if (!key || !body?.debitAccountId || !body?.creditAccountId || !Number.isInteger(body?.amount?.amountMinor) || body.amount.amountMinor <= 0) {
        return problem(res, 400, 'CORE_BAD_REQUEST', 'accounts, amount and Idempotency-Key are required');
      }
      if (postings.has(key)) return json(res, 200, postings.get(key));
      const debit = accounts.get(body.debitAccountId);
      const credit = accounts.get(body.creditAccountId);
      if (!debit || !credit) return problem(res, 404, 'CORE_ACCOUNT_NOT_FOUND', 'Account not found');
      const amount = body.amount.amountMinor;
      let hold = null;
      if (body.holdId) {
        hold = holds.get(body.holdId);
        if (!hold || hold.accountId !== debit.id) return problem(res, 404, 'CORE_HOLD_NOT_FOUND', 'Hold not found');
        if (hold.status !== 'ACTIVE') return problem(res, 409, 'CORE_HOLD_STATE_CONFLICT', 'Hold is not active');
      } else if (debit.balanceMinor - activeHolds(debit.id) < amount) {
        return problem(res, 422, 'CORE_INSUFFICIENT_FUNDS', 'Insufficient available balance');
      }
      if (hold) hold.status = 'CONSUMED';
      debit.balanceMinor -= amount;
      credit.balanceMinor += amount;
      const posting = {
        postingId: `PST-${String(++postSeq).padStart(6, '0')}`, debitAccountId: debit.id, creditAccountId: credit.id,
        amount: body.amount, ...(hold ? { holdId: hold.holdId } : {}), businessDate: seed.businessDate,
      };
      postings.set(key, posting);
      return json(res, 201, posting);
    }
    const query = path.match(/^\/core\/v1\/postings\/(.+)$/);
    if (req.method === 'GET' && query) {
      const posting = postings.get(decodeURIComponent(query[1]));
      return posting ? json(res, 200, posting) : problem(res, 404, 'CORE_POSTING_NOT_FOUND', 'Posting not found');
    }
    return problem(res, 404, 'CORE_NOT_FOUND', 'Not found');
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 9090);
  createCore().listen(port, () => console.log(JSON.stringify({ msg: 'core-mock listening', port })));
}
