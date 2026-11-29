// Mock screening adapter (W25): zero dependencies, Node 22.
// Implements libs/adapter-sdk/api/screening-adapter.yaml: POST /screening/v1/screen, GET /screening/v1/ping.
// Control API: POST /control/reset, POST /control/mode {"mode":"down"|"normal"}.
import { createServer } from 'node:http';
import { fileURLToPath } from 'node:url';

const VALID_DIRECTIONS = new Set(['OUTBOUND', 'INBOUND']);

function evaluateCounterparty(counterpartyName) {
  const upper = counterpartyName.toUpperCase();
  if (upper.includes('DOWN') || upper.includes('UNAVAILABLE')) {
    return { unavailable: true };
  }
  if (upper.includes('SANCTIONS') || upper.includes('TRUE_HIT')) {
    return { status: 'TRUE_HIT', matchedList: 'OFAC_SDN', score: 100 };
  }
  if (upper.includes('POSSIBLE') || upper.includes('FUZZY')) {
    return { status: 'POSSIBLE_HIT', matchedList: 'MAS_WATCHLIST', score: 75 };
  }
  return { status: 'CLEAR', matchedList: null, score: 0 };
}

function isValidRequest(body) {
  if (!body || typeof body !== 'object') return false;
  if (typeof body.partyId !== 'string' || !body.partyId) return false;
  if (!VALID_DIRECTIONS.has(body.direction)) return false;
  if (typeof body.counterpartyName !== 'string' || !body.counterpartyName) return false;
  if (!body.amount || typeof body.amount !== 'object') return false;
  if (typeof body.amount.currency !== 'string' || !/^[A-Z]{3}$/.test(body.amount.currency)) return false;
  if (!Number.isInteger(body.amount.amountMinor) || body.amount.amountMinor < 0) return false;
  return true;
}

export function createScreening() {
  let byKey, mode, seq;
  const reset = () => {
    byKey = new Map();
    mode = 'normal';
    seq = 0;
  };
  reset();

  const json = (res, status, body) => {
    res.writeHead(status, { 'content-type': status >= 400 ? 'application/problem+json' : 'application/json' });
    res.end(JSON.stringify(body));
  };
  const problem = (res, status, code, title, detail) => json(res, status, {
    type: `https://errors.horus.bank/screening/${code.toLowerCase().replaceAll('_', '-')}`,
    title, status, code, ...(detail ? { detail } : {}), correlationId: 'screening-mock',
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
    if (req.method === 'POST' && path === '/control/reset') {
      reset();
      return json(res, 200, { reset: true });
    }
    if (req.method === 'POST' && path === '/control/mode') {
      const body = await readBody(req);
      mode = body?.mode === 'down' ? 'down' : 'normal';
      return json(res, 200, { mode });
    }
    if (req.method === 'GET' && path === '/screening/v1/ping') {
      return json(res, 200, { service: 'screening-mock', downstream: [] });
    }
    if (path.startsWith('/screening/v1/') && mode === 'down') {
      return problem(res, 503, 'SCREENING_UNAVAILABLE', 'Screening provider unavailable');
    }

    if (req.method === 'POST' && path === '/screening/v1/screen') {
      const body = await readBody(req);
      if (!key || !isValidRequest(body)) {
        return problem(
          res,
          400,
          'SCREENING_BAD_REQUEST',
          'partyId, direction, counterpartyName, amount and Idempotency-Key are required',
        );
      }

      const fingerprint = JSON.stringify({
        partyId: body.partyId,
        direction: body.direction,
        counterpartyName: body.counterpartyName,
        countryCode: body.countryCode ?? null,
        remittance: body.remittance ?? null,
        amount: {
          currency: body.amount.currency,
          amountMinor: body.amount.amountMinor,
        },
      });

      if (byKey.has(key)) {
        const stored = byKey.get(key);
        if (stored.fingerprint !== fingerprint) {
          return problem(res, 422, 'IDEMPOTENCY_KEY_REUSE_MISMATCH', 'Idempotency key reused with a different payload');
        }
        return json(res, 200, stored.result);
      }

      const verdict = evaluateCounterparty(body.counterpartyName);
      if (verdict.unavailable) {
        return problem(
          res,
          503,
          'SCREENING_UNAVAILABLE',
          'Screening provider unavailable',
          `Screening service unavailable for counterparty ${body.counterpartyName}`,
        );
      }

      const result = {
        screeningRef: `SCR-${String(++seq).padStart(6, '0')}`,
        status: verdict.status,
        matchedList: verdict.matchedList,
        score: verdict.score,
        checkedAt: new Date().toISOString(),
      };
      byKey.set(key, { fingerprint, result });
      return json(res, 200, result);
    }

    return problem(res, 404, 'SCREENING_NOT_FOUND', 'Not found');
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 9092);
  createScreening().listen(port, () => console.log(JSON.stringify({ msg: 'screening-mock listening', port })));
}
