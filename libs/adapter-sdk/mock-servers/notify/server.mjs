// Mock notification adapter (W50): zero dependencies, Node 22.
// Implements libs/adapter-sdk/api/notification-adapter.yaml: POST/GET /notify/v1/messages, GET /notify/v1/ping.
// Control API: POST /control/reset, POST /control/mode {"mode":"down"|"normal"}.
import { createServer } from 'node:http';
import { fileURLToPath } from 'node:url';

export function createNotify() {
  let messages, byKey, mode, seq;
  const reset = () => {
    messages = [];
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
    type: `https://errors.horus.bank/notify/${code.toLowerCase().replaceAll('_', '-')}`,
    title, status, code, ...(detail ? { detail } : {}), correlationId: 'notify-mock',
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
    if (req.method === 'GET' && path === '/notify/v1/ping') {
      return json(res, 200, { service: 'notify-mock', downstream: [] });
    }
    if (path.startsWith('/notify/v1/') && mode === 'down') {
      return problem(res, 503, 'NOTIFY_UNAVAILABLE', 'Notification provider unavailable');
    }

    if (req.method === 'POST' && path === '/notify/v1/messages') {
      const body = await readBody(req);
      if (!key || !body || !body.partyId || !body.channel || !body.message) {
        return problem(res, 400, 'NOTIFY_BAD_REQUEST', 'partyId, channel, message and Idempotency-Key are required');
      }
      const fingerprint = JSON.stringify({
        partyId: body.partyId,
        channel: body.channel,
        event: body.event ?? null,
        template: body.template ?? null,
        message: body.message,
        amount: body.amount ?? null,
        payeeNameMasked: body.payeeNameMasked ?? null,
        reference: body.reference ?? null,
      });
      if (byKey.has(key)) {
        const stored = byKey.get(key);
        if (stored.fingerprint !== fingerprint) {
          return problem(res, 422, 'IDEMPOTENCY_KEY_REUSE_MISMATCH', 'Idempotency key reused with a different payload');
        }
        return json(res, 200, stored.receipt);
      }
      const receipt = {
        notificationId: `NTF-${String(++seq).padStart(6, '0')}`,
        partyId: body.partyId,
        channel: body.channel,
        ...(body.event ? { event: body.event } : {}),
        ...(body.template ? { template: body.template } : {}),
        message: body.message,
        ...(body.amount ? { amount: body.amount } : {}),
        ...(body.payeeNameMasked ? { payeeNameMasked: body.payeeNameMasked } : {}),
        ...(body.reference ? { reference: body.reference } : {}),
        status: 'SENT',
        sentAt: new Date().toISOString(),
      };
      messages.push(receipt);
      byKey.set(key, { fingerprint, receipt });
      return json(res, 201, receipt);
    }

    if (req.method === 'GET' && path === '/notify/v1/messages') {
      const partyId = url.searchParams.get('partyId');
      const limitParam = Number(url.searchParams.get('limit') ?? 50);
      const limit = Number.isInteger(limitParam) && limitParam > 0 ? Math.min(limitParam, 200) : 50;
      const filtered = partyId ? messages.filter((m) => m.partyId === partyId) : messages;
      return json(res, 200, { items: filtered.slice(0, limit) });
    }

    return problem(res, 404, 'NOTIFY_NOT_FOUND', 'Not found');
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 9091);
  createNotify().listen(port, () => console.log(JSON.stringify({ msg: 'notify-mock listening', port })));
}
