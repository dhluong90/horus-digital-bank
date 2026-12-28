import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { http, HttpResponse, delay, type RequestHandler } from 'msw';
import { shippedMethodList } from '../../e2e/shipped-methods.mjs';

/** An in-memory stand-in for customer-bff and payments-bff, with the seeded demo data (Satish).
 *  The daily limit counts every completed payment of the day; a LIMIT_EXCEEDED rejection carries the `limit` object. */
export interface MockBank {
  handlers: RequestHandler[];
  seen: { idempotencyKeys: string[]; traceparents: string[]; posts: number; bodies: Record<string, unknown>[] };
  /** The final status record of a payment, as the push channel would deliver it. */
  finalOf: (paymentId: string) => Record<string, unknown> | undefined;
  /** In manual mode a payment stays PENDING on the status resource until released. */
  release: (paymentId: string) => void;
  /** The methods list the bank answers. */
  methods: typeof METHODS;
}

/** The methods list as payments-bff answers it with the configuration it ships (#680, #681, #682). */
export const METHODS = shippedMethodList(
  readFileSync(resolve(process.cwd(), '../../experience/payments-bff/src/main/resources/application.yml'), 'utf8'),
  readFileSync(resolve(process.cwd(), '../../profiles/bank-a/profile.yaml'), 'utf8'),
);

interface Money { currency: string; amountMinor: number }
interface Acct { accountId: string; name: string; maskedNumber: string; balance: Money; availableBalance: Money }

function acct(accountId: string, name: string, maskedNumber: string, minor: number): Acct {
  return { accountId, name, maskedNumber, balance: { currency: 'SGD', amountMinor: minor }, availableBalance: { currency: 'SGD', amountMinor: minor } };
}

export function createMockBank(opts: { dailyLimitMinor?: number; manual?: boolean; resetsAt?: string; withLimit?: boolean } = {}): MockBank & { reset: () => void } {
  const limit = opts.dailyLimitMinor ?? 300000;
  const resetsAt = opts.resetsAt ?? '2026-11-27T16:00:00Z';
  let usedToday = 0;
  let signedIn = false;
  let accounts: Acct[] = [];
  const byKey = new Map<string, { paymentId: string }>();
  const payments = new Map<string, Record<string, unknown>>();
  const seen: MockBank['seen'] = { idempotencyKeys: [], traceparents: [], posts: 0, bodies: [] };
  const lookups = new Map<string, { proxyValueMasked: string; payeeNameMasked: string }>();
  const released = new Set<string>();

  const reset = () => {
    signedIn = false;
    usedToday = 0;
    accounts = [
      acct('100-200001-1', 'Everyday', '0001', 500000),
      acct('100-200002-9', 'Savings', '0002', 1000000),
    ];
    byKey.clear();
    payments.clear();
    seen.idempotencyKeys.length = 0;
    seen.traceparents.length = 0;
    seen.posts = 0;
    seen.bodies.length = 0;
    lookups.clear();
    released.clear();
  };
  reset();

  const unauthorized = () =>
    HttpResponse.json({ type: 'about:blank', title: 'Unauthorized', status: 401, code: 'UNAUTHENTICATED' }, { status: 401, headers: { 'Content-Type': 'application/problem+json' } });

  const handlers = [
    http.get('*/v1/payments/methods', () => HttpResponse.json(METHODS)),
    http.get('*/v1/payments/direct-debits', () => HttpResponse.json({ directDebits: [] })),
    http.post('*/v1/payments/proxy-lookups', async ({ request }) => {
      const body = (await request.json()) as { method: string; value: string };
      const lookupId = `plk_${String(lookups.size + 1).padStart(26, '0')}`;
      const found = { proxyValueMasked: `•••• ${body.value.slice(-4)}`, payeeNameMasked: 'Mei Ling T.' };
      lookups.set(lookupId, found);
      const at = '2026-11-27T06:19:00Z';
      return HttpResponse.json({ lookupId, method: body.method, proxyType: 'MOBILE', ...found, onUs: false, status: 'PENDING', expiresAt: '2026-11-27T06:24:00Z', createdAt: at }, { status: 201 });
    }),
    http.get('*/v1/payments/held', () => HttpResponse.json({ data: [] })),
    http.get('*/v1/payments/accounts/:accountId/activity', () => HttpResponse.json({ data: [], hasNext: false })),
    http.get('*/v1/payments/alerts', () => HttpResponse.json({ data: [], hasNext: false })),
    http.post('*/v1/sessions', async ({ request }) => {
      const body = (await request.json()) as { username: string; password: string };
      if (body.username === 'satish' && body.password === 'Satish-demo-1') {
        signedIn = true;
        return HttpResponse.json({ displayName: 'Satish' }, { status: 201 });
      }
      return HttpResponse.json({ type: 'about:blank', title: 'Unauthorized', status: 401, code: 'BAD_CREDENTIALS' }, { status: 401, headers: { 'Content-Type': 'application/problem+json' } });
    }),
    http.delete('*/v1/sessions/current', () => {
      signedIn = false;
      return new HttpResponse(null, { status: 204 });
    }),
    http.get('*/v1/home', ({ request }) => {
      seen.traceparents.push(request.headers.get('traceparent') ?? '');
      return signedIn ? HttpResponse.json({ displayName: 'Satish', accounts }) : unauthorized();
    }),
    http.get('*/v1/accounts', () => (signedIn ? HttpResponse.json({ data: accounts, hasNext: false }) : unauthorized())),
    http.post('*/v1/payments', async ({ request }) => {
      const key = request.headers.get('Idempotency-Key') ?? '';
      seen.idempotencyKeys.push(key);
      const body = (await request.json()) as { type?: string; fromAccountId: string; toAccountId?: string; lookupId?: string; amount: { currency: string; amountMinor: number } };
      seen.bodies.push(body);
      const replay = byKey.get(key);
      if (replay) return HttpResponse.json({ paymentId: replay.paymentId, status: 'PENDING' }, { status: 202, headers: { Location: `/v1/payments/${replay.paymentId}`, 'Idempotency-Replayed': 'true' } });
      seen.posts += 1;
      await delay(5);
      const paymentId = `pmt_${String(seen.posts).padStart(26, '0')}`;
      byKey.set(key, { paymentId });
      const from = accounts.find((a) => a.accountId === body.fromAccountId);
      const to = accounts.find((a) => a.accountId === body.toAccountId);
      const amountMinor = body.amount.amountMinor;
      if (from && body.lookupId && lookups.has(body.lookupId)) {
        payments.set(paymentId, { paymentId, status: 'COMPLETED', amount: body.amount, type: body.type, completedAt: '2026-11-27T12:43:00Z' });
        return HttpResponse.json({ paymentId, status: 'PENDING' }, { status: 202, headers: { Location: `/v1/payments/${paymentId}` } });
      }
      if (!from || !to) return HttpResponse.json({ type: 'about:blank', title: 'Unknown account', status: 422, code: 'ACCOUNT_NOT_FOUND' }, { status: 422 });
      if (usedToday + amountMinor > limit) {
        const sgd = (minor: number) => ({ currency: 'SGD', amountMinor: minor });
        const position = opts.withLimit === false ? {} : { limit: { daily: sgd(limit), usedToday: sgd(usedToday), remaining: sgd(limit - usedToday), resetsAt } };
        payments.set(paymentId, { paymentId, status: 'REJECTED', type: 'OWN_TRANSFER', amount: body.amount, reasonCode: 'LIMIT_EXCEEDED', reasonMessage: "This payment would take today's total above your daily limit.", ...position });
      } else {
        for (const [a, sign] of [[from, -1], [to, 1]] as const) {
          a.balance.amountMinor += sign * amountMinor;
          a.availableBalance.amountMinor += sign * amountMinor;
        }
        usedToday += amountMinor;
        payments.set(paymentId, { paymentId, status: 'COMPLETED', amount: body.amount, type: 'OWN_TRANSFER', reference: 'Top up savings', completedAt: '2026-11-27T12:43:00Z' });
      }
      return HttpResponse.json({ paymentId, status: 'PENDING' }, { status: 202, headers: { Location: `/v1/payments/${paymentId}` } });
    }),
    http.get('*/v1/payments/:paymentId', ({ params }) => {
      const id = String(params['paymentId']);
      const p = payments.get(id);
      if (p && opts.manual && !released.has(id)) return HttpResponse.json({ paymentId: id, status: 'PENDING', type: 'OWN_TRANSFER', amount: p['amount'] }, { headers: { 'Retry-After': '1' } });
      return p ? HttpResponse.json(p) : HttpResponse.json({ type: 'about:blank', title: 'Not found', status: 404, code: 'PAYMENT_NOT_FOUND' }, { status: 404 });
    }),
  ];
  return { handlers, seen, reset, methods: METHODS, finalOf: (id) => payments.get(id), release: (id) => void released.add(id) };
}
