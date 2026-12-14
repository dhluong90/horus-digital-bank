// Mock fraud adapter (W102b): zero dependencies, Node 22.
// Implements libs/adapter-sdk/api/fraud-adapter.yaml:
//   POST /fraud/v1/mule-checks, POST /fraud/v1/payee-risk-assessments, GET /fraud/v1/ping.
// Control API (tests and demos only): POST /control/reset, POST /control/mode {"mode":"down"|"normal"},
//   POST /control/mule-list {"scheme","value"} adds a mule-list entry.
// The mock returns a raw score and signal codes only. Cut-offs belong to the bank profile (D-103).
import { createServer } from 'node:http';
import { fileURLToPath } from 'node:url';

// Open string like the contract: any upper snake case scheme is accepted (new schemes are minor versions).
const SCHEME_PATTERN = /^[A-Z][A-Z0-9_]*$/;
const LIST_SOURCE = 'SEEDED_MULE_LIST';

// Seeded for the M2 demo: a payee on the mule list.
const SEED_MULES = [
  ['ACCOUNT', '8888000001'],
  ['ACCOUNT', '8888000002'],
  ['MOBILE', '+6591110001'],
  ['UEN', '201900001MULE'],
];
// Seeded: reported by other banks, not (yet) on the list.
const SEED_REPORTED = new Set(['ACCOUNT:7777000001', 'MOBILE:+6592220001']);
// Seeded: account opened days ago.
const SEED_NEW_ACCOUNTS = new Set(['ACCOUNT:6666000001']);
// Seeded: a signal code newer than the contract's known values, so consumers prove they cope with it.
const SEED_NEW_CODE = new Map([['ACCOUNT:3333000001', 'NEW_DEVICE_LINKED']]);
// Above this many minor units to a payee the bank has not seen before (mock-only scenario value).
const UNUSUAL_AMOUNT_MINOR = 1_000_000;
const UNKNOWN_PAYEE_PREFIX = '5555';

const entryKey = (payee) => `${payee.scheme}:${payee.value}`;

function isValidPayee(p) {
  return p && typeof p === 'object' && typeof p.scheme === 'string' && SCHEME_PATTERN.test(p.scheme)
    && typeof p.value === 'string' && p.value.length > 0 && p.value.length <= 64;
}
function isValidMoney(m) {
  return m && typeof m === 'object' && typeof m.currency === 'string' && /^[A-Z]{3}$/.test(m.currency)
    && Number.isInteger(m.amountMinor) && m.amountMinor >= 0;
}

export function createFraud() {
  let mules, byKey, mode, seq, seqRisk;
  const reset = () => {
    mules = new Set(SEED_MULES.map(([scheme, value]) => entryKey({ scheme, value })));
    byKey = new Map();
    mode = 'normal';
    seq = 0;
    seqRisk = 0;
  };
  reset();

  const score = (payee, amount) => {
    const k = entryKey(payee);
    const signals = [];
    let s = 5;
    if (mules.has(k)) { signals.push('MULE_LISTED'); s = 95; }
    else if (SEED_REPORTED.has(k)) { signals.push('REPORTED_BY_OTHER_BANKS'); s = 60; }
    else if (SEED_NEW_ACCOUNTS.has(k)) { signals.push('RECENTLY_OPENED_ACCOUNT'); s = 35; }
    if (SEED_NEW_CODE.has(k)) { signals.push(SEED_NEW_CODE.get(k)); s = 45; }
    if (!signals.includes('MULE_LISTED') && payee.value.startsWith(UNKNOWN_PAYEE_PREFIX)
        && amount.amountMinor >= UNUSUAL_AMOUNT_MINOR) {
      signals.push('UNUSUAL_AMOUNT_FOR_PAYEE');
      s = Math.min(100, s + 30);
    }
    return { score: s, signals, muleListed: mules.has(k) };
  };

  const json = (res, status, body) => {
    res.writeHead(status, {
      'content-type': status >= 400 ? 'application/problem+json' : 'application/json',
      'cache-control': 'no-store',
    });
    res.end(JSON.stringify(body));
  };
  const problem = (res, status, code, title, detail) => json(res, status, {
    type: `https://errors.horus.bank/fraud/${code.toLowerCase().replaceAll('_', '-')}`,
    title, status, code, ...(detail ? { detail } : {}), correlationId: 'fraud-mock',
  });
  const readBody = (req) => new Promise((resolve) => {
    let data = '';
    req.on('data', (c) => { data += c; });
    req.on('end', () => { try { resolve(data ? JSON.parse(data) : {}); } catch { resolve(null); } });
  });

  // Shared idempotency handling: returns true when the response was written.
  const replayOrMismatch = (res, key, fingerprint) => {
    if (!byKey.has(key)) return false;
    const stored = byKey.get(key);
    if (stored.fingerprint !== fingerprint) {
      problem(res, 422, 'IDEMPOTENCY_KEY_REUSE_MISMATCH', 'Idempotency key reused with a different payload');
    } else {
      json(res, 200, stored.result);
    }
    return true;
  };

  return createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const path = url.pathname;
    const key = req.headers['idempotency-key'];

    if (req.method === 'GET' && path === '/health') return json(res, 200, { status: 'UP' });
    if (req.method === 'POST' && path === '/control/reset') {
      reset();
      return json(res, 200, { reset: true });
    }
    if (req.method === 'POST' && path === '/control/mode') {
      const body = await readBody(req);
      mode = body?.mode === 'down' ? 'down' : 'normal';
      return json(res, 200, { mode });
    }
    if (req.method === 'POST' && path === '/control/mule-list') {
      const body = await readBody(req);
      if (!isValidPayee(body)) return problem(res, 400, 'FRAUD_BAD_REQUEST', 'scheme and value are required');
      mules.add(entryKey(body));
      return json(res, 200, { added: true });
    }
    if (req.method === 'GET' && path === '/fraud/v1/ping') {
      return json(res, 200, { service: 'fraud-mock', downstream: [] });
    }
    if (path.startsWith('/fraud/v1/') && mode === 'down') {
      return problem(res, 503, 'FRAUD_UNAVAILABLE', 'Fraud provider unavailable');
    }

    if (req.method === 'POST' && path === '/fraud/v1/mule-checks') {
      const body = await readBody(req);
      if (!key || !body || !isValidPayee(body.payee)) {
        return problem(res, 400, 'FRAUD_BAD_REQUEST', 'payee and Idempotency-Key are required');
      }
      const fingerprint = `mule:${JSON.stringify({ s: body.payee.scheme, v: body.payee.value, b: body.payee.bankCode ?? null })}`;
      if (replayOrMismatch(res, key, fingerprint)) return;
      const listed = mules.has(entryKey(body.payee));
      const result = {
        checkRef: `MUL-${String(++seq).padStart(6, '0')}`,
        listed,
        listSource: listed ? LIST_SOURCE : null,
        checkedAt: new Date().toISOString(),
      };
      byKey.set(key, { fingerprint, result });
      return json(res, 200, result);
    }

    if (req.method === 'POST' && path === '/fraud/v1/payee-risk-assessments') {
      const body = await readBody(req);
      if (!key || !body || typeof body.partyId !== 'string' || !body.partyId
          || !isValidPayee(body.payee) || !isValidMoney(body.amount)) {
        return problem(res, 400, 'FRAUD_BAD_REQUEST', 'partyId, payee, amount and Idempotency-Key are required');
      }
      const fingerprint = `risk:${JSON.stringify({
        p: body.partyId, s: body.payee.scheme, v: body.payee.value, b: body.payee.bankCode ?? null,
        c: body.countryCode ?? null, m: body.amount.currency, a: body.amount.amountMinor,
      })}`;
      if (replayOrMismatch(res, key, fingerprint)) return;
      const result = {
        assessmentRef: `PRA-${String(++seqRisk).padStart(6, '0')}`,
        ...score(body.payee, body.amount),
        checkedAt: new Date().toISOString(),
      };
      byKey.set(key, { fingerprint, result });
      return json(res, 200, result);
    }

    return problem(res, 404, 'FRAUD_NOT_FOUND', 'Not found');
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 9093);
  createFraud().listen(port, () => console.log(JSON.stringify({ msg: 'fraud-mock listening', port })));
}
