import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { QueryObserver } from '@tanstack/react-query';
import { ApiError, type Problem } from './client';
import { followUntil, nextRead, type HeldPayments } from './heldApi';
import { createQueryClient } from './queryClient';
import { askAgain, retryRead } from './askAgain';
import type { ToConfirm } from './toConfirm';

const refused = (status: number, retryAfterSeconds?: number) => new ApiError({ status, title: 'x', ...(retryAfterSeconds ? { retryAfterSeconds } : {}) } as Problem);

describe('a refresh that failed (#721)', () => {
  beforeEach(() => void vi.useFakeTimers());
  afterEach(() => void vi.useRealTimers());
  const at = async (ms: number) => void (await vi.advanceTimersByTimeAsync(ms));

  function watch(read: () => Promise<string>, always = false) {
    const qc = createQueryClient();
    const o = new QueryObserver(qc, { queryKey: ['x'], queryFn: read, retry: false, ...(always ? { refetchInterval: askAgain(undefined, true) } : {}) });
    return { qc, o, stop: o.subscribe(() => undefined) };
  }

  it('keeps the data and asks again after 5, 10 and 20 s, and from 5 s again after a good answer', async () => {
    const read = vi.fn<() => Promise<string>>().mockResolvedValueOnce('first').mockRejectedValue(refused(503));
    const { qc, o, stop } = watch(read);
    await at(0);
    void qc.invalidateQueries();
    await at(0);
    expect(o.getCurrentResult()).toMatchObject({ data: 'first', isError: true });
    expect(read).toHaveBeenCalledTimes(2);
    for (const [pause, calls] of [[5000, 3], [10_000, 4], [20_000, 5]] as const) {
      await at(pause - 200);
      expect(read).toHaveBeenCalledTimes(calls - 1);
      await at(200);
      expect(read).toHaveBeenCalledTimes(calls);
    }
    read.mockResolvedValueOnce('second');
    await at(40_100);
    expect(o.getCurrentResult()).toMatchObject({ data: 'second', isError: false });
    const n = read.mock.calls.length;
    await at(300_000);
    expect(read).toHaveBeenCalledTimes(n);
    void qc.invalidateQueries();
    await at(5100);
    expect(read).toHaveBeenCalledTimes(n + 2);
    stop();
  });

  it('waits as long as the bank asks', async () => {
    const read = vi.fn<() => Promise<string>>().mockResolvedValueOnce('first').mockRejectedValue(refused(429, 30));
    const { qc, stop } = watch(read);
    await at(0);
    void qc.invalidateQueries();
    await at(29_000);
    expect(read).toHaveBeenCalledTimes(2);
    await at(1200);
    expect(read).toHaveBeenCalledTimes(3);
    stop();
  });

  it('does not ask again for an answer that stays the same, nor without data unless told to', async () => {
    const gone = vi.fn<() => Promise<string>>().mockResolvedValueOnce('first').mockRejectedValue(refused(404));
    const a = watch(gone);
    await at(0);
    void a.qc.invalidateQueries();
    await at(300_000);
    expect(gone).toHaveBeenCalledTimes(2);
    a.stop();
    const never = vi.fn<() => Promise<string>>().mockRejectedValue(refused(503));
    const b = watch(never);
    await at(300_000);
    expect(never).toHaveBeenCalledTimes(1);
    b.stop();
    const held = vi.fn<() => Promise<string>>().mockRejectedValueOnce(refused(503)).mockResolvedValue('there');
    const c = watch(held, true);
    await at(5100);
    expect(c.o.getCurrentResult().data).toBe('there');
    c.stop();
  });

  it('never repeats at once a read that was one too many', () => {
    expect(retryRead(0, refused(429))).toBe(false);
    expect(retryRead(0, refused(404))).toBe(false);
    expect(retryRead(0, refused(503))).toBe(true);
    expect(retryRead(0, new TypeError('no connection'))).toBe(true);
    expect(retryRead(2, refused(503))).toBe(false);
  });
});

describe('reading past the time limit of a payment to confirm (#716)', () => {
  const T = Date.parse('2026-12-28T02:00:00Z');
  const waits = (over: Partial<ToConfirm> = {}) => ({ paymentId: 'p1', confirmBy: new Date(T).toISOString(), timedOut: false, ...over }) as ToConfirm;
  const list = (toConfirm: ToConfirm[], until = 0): HeldPayments => ({ held: [], toConfirm, followUntil: until });

  it('reads at the limit, then every few seconds, and ever less often when the clock here is far ahead', () => {
    expect(nextRead(list([waits()]), T - 60_000)).toBe(60_000);
    expect(nextRead(list([waits()]), T + 1000)).toBe(4000);
    expect(nextRead(list([waits()]), T + 7_200_000)).toBe(60_000);
    expect(nextRead(list([waits({ timedOut: true })]), T)).toBe(false);
    expect(nextRead(undefined, T)).toBe(false);
  });

  it('reads on for a while when the payment has left the list and the bank has not said how it ended', () => {
    const until = followUntil(list([waits()]), [], T + 1000);
    expect(until).toBe(T + 30_000);
    expect(nextRead(list([], until), T + 1000)).toBe(4000);
    expect(nextRead(list([], until), T + 30_000)).toBe(false);
  });

  it('does not when it was confirmed long before its limit, or is told as not confirmed', () => {
    expect(followUntil(list([waits()]), [], T - 600_000)).toBe(0);
    expect(followUntil(list([waits()]), [waits({ timedOut: true })], T + 1000)).toBe(0);
  });
});
