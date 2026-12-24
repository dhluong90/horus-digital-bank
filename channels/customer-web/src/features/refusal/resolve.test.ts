import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PaymentStatus } from '../../api/types';
import type { Money } from '../../money';
import { REFUSAL_DEADLINE_MS, rejectionOf } from './resolve';

// A limit refusal says the same whichever way it reaches the app (#635). The push leaves before the payment is closed,
// so the read that follows it can still answer PENDING, without the reason and the figures.
const sgd = (amountMinor: number): Money => ({ currency: 'SGD', amountMinor });
const limit = { daily: sgd(20000), usedToday: sgd(16000), remaining: sgd(4000), resetsAt: '2026-12-24T16:00:00Z', perPayment: sgd(20000), sendable: sgd(4000) };
const base = { paymentId: 'pmt_1', type: 'SG_FAST_ACCOUNT', amount: sgd(21000) } as const;
const pushed = { ...base, status: 'REJECTED', reasonCode: 'LIMIT_EXCEEDED', reasonMessage: 'Over your daily limit.' } as PaymentStatus;
const pending = { ...base, status: 'PENDING' };
const refused = { ...pushed, limit };

const server = setupServer();
beforeAll(() => server.listen());
afterAll(() => server.close());
beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
});
afterEach(() => {
  vi.useRealTimers();
  server.resetHandlers();
});

/** Answers the reads in this order; the last answer repeats. */
function reads(...answers: Array<() => Response | Promise<Response>>) {
  let n = 0;
  server.use(http.get('*/v1/payments/:id', () => answers[Math.min(n++, answers.length - 1)]!() as Promise<HttpResponse<null>>));
  return () => n;
}
const says = (body: object, headers: Record<string, string> = {}) => () => HttpResponse.json(body, { headers });
const broken = () => HttpResponse.json({ status: 503 }, { status: 503 });

/** Settles the refusal, moving the clock on until it is known; fails when it takes longer than the deadline. */
async function settle(p: Promise<unknown>) {
  let over = false;
  void p.finally(() => (over = true)).catch(() => undefined);
  let waited = 0;
  for (; !over && waited <= REFUSAL_DEADLINE_MS; waited += 50) {
    await new Promise((r) => setImmediate(r));
    await vi.advanceTimersByTimeAsync(50);
    await new Promise((r) => setImmediate(r));
  }
  expect(over, 'the refusal is known before the deadline').toBe(true);
  return waited;
}

describe('a pushed limit refusal gives the figures of the payment read', () => {
  it('reads again while the payment is still PENDING', async () => {
    const count = reads(says(pending, { 'Retry-After': '1' }), says(pending, { 'Retry-After': '1' }), says(refused));
    const p = rejectionOf('pmt_1', pushed);
    await settle(p);
    expect(await p).toEqual({ code: 'LIMIT_EXCEEDED', message: 'Over your daily limit.', limit });
    expect(count()).toBe(3);
  });

  it('is the same answer as a refusal that arrived by the read', async () => {
    reads(says(pending), says(refused));
    const byPush = rejectionOf('pmt_1', pushed);
    await settle(byPush);
    expect(await byPush).toEqual(await rejectionOf('pmt_1', refused as PaymentStatus));
  });

  it('reads again after a read that failed', async () => {
    reads(broken, says(refused));
    const p = rejectionOf('pmt_1', pushed);
    await settle(p);
    expect((await p).limit).toEqual(limit);
  });
});

describe('without figures the refusal is plain, and it always comes', () => {
  const plain = { code: 'LIMIT_EXCEEDED', message: 'Over your daily limit.', limit: null };

  it('when every read fails', async () => {
    const count = reads(broken);
    const p = rejectionOf('pmt_1', pushed);
    await settle(p);
    expect(await p).toEqual(plain);
    expect(count()).toBeGreaterThan(1);
  });

  it('when the payment stays PENDING', async () => {
    reads(says(pending, { 'Retry-After': '60' }));
    const p = rejectionOf('pmt_1', pushed);
    await settle(p);
    expect(await p).toEqual(plain);
  });

  it('when a read never answers', async () => {
    reads(() => new Promise<Response>(() => undefined));
    const p = rejectionOf('pmt_1', pushed);
    await settle(p);
    expect(await p).toEqual(plain);
  });

  it('at once when the closed payment has no figures', async () => {
    const count = reads(says(pushed));
    const p = rejectionOf('pmt_1', pushed);
    expect(await settle(p)).toBeLessThan(1000);
    expect(await p).toEqual(plain);
    expect(count()).toBe(1);
  });

  it('at once and without a read when the reason is no limit', async () => {
    const count = reads(says(pending));
    expect(await rejectionOf('pmt_1', { ...pushed, reasonCode: 'FUNDS_LOCKED' } as PaymentStatus)).toEqual({ code: 'FUNDS_LOCKED', message: 'Over your daily limit.', limit: null });
    expect(count()).toBe(0);
  });
});

it('stops reading when the screen is left', async () => {
  const count = reads(says(pending));
  const left = new AbortController();
  void rejectionOf('pmt_1', pushed, left.signal);
  await vi.advanceTimersByTimeAsync(0);
  await vi.waitFor(() => expect(count()).toBe(1));
  left.abort();
  await vi.advanceTimersByTimeAsync(REFUSAL_DEADLINE_MS);
  expect(count()).toBe(1);
});
