import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, renderHook } from '@testing-library/react';
import type { PaymentStatus } from './types';

const fetchPayment = vi.fn();
vi.mock('./queries', () => ({ fetchPayment: (id: string) => fetchPayment(id) }));

import { closePaymentStream } from './paymentStream';
import { usePaymentOutcome } from './usePaymentOutcome';

class FakeSource {
  static last: FakeSource | undefined;
  onmessage: ((e: MessageEvent<string>) => void) | null = null;
  onerror: (() => void) | null = null;
  closed = false;
  constructor() {
    FakeSource.last = this;
  }
  addEventListener() {}
  close() {
    this.closed = true;
  }
  push(p: object) {
    this.onmessage?.({ data: JSON.stringify(p) } as MessageEvent<string>);
  }
}

const base = { paymentId: 'p1', amount: { currency: 'SGD', amountMinor: 12000 } } as unknown as PaymentStatus;
const pending = { ...base, status: 'PENDING' };
const completed = { ...base, status: 'COMPLETED' };
const withRef = { ...completed, hubReference: 'HUB-20261224-000002' };
const ok = (payment: object, retryAfterSeconds: number | null = null) => Promise.resolve({ payment, retryAfterSeconds });

async function pushCompleted() {
  await act(async () => {
    FakeSource.last?.push(completed);
  });
}
const tick = (ms: number) => act(async () => void (await vi.advanceTimersByTimeAsync(ms)));

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal('EventSource', FakeSource);
  fetchPayment.mockReset();
  FakeSource.last = undefined;
});
afterEach(() => {
  cleanup();
  closePaymentStream();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('bank reference after COMPLETED (#619)', () => {
  it('reads again when the first read is still PENDING and shows the reference', async () => {
    fetchPayment.mockImplementationOnce(() => ok(pending)); // initial catch-up read
    const { result } = renderHook(() => usePaymentOutcome('p1'));
    await tick(0);
    fetchPayment.mockImplementationOnce(() => ok(pending)).mockImplementationOnce(() => ok({ ...withRef }));
    await pushCompleted();
    await tick(250);
    expect(result.current.status?.hubReference).toBeUndefined();
    await tick(500);
    expect(result.current.status?.status).toBe('COMPLETED');
    expect(result.current.status?.hubReference).toBe('HUB-20261224-000002');
    const calls = fetchPayment.mock.calls.length;
    await tick(10000);
    expect(fetchPayment.mock.calls.length).toBe(calls);
  });

  it('gives up silently, within a bounded number of reads, when the reference never arrives', async () => {
    fetchPayment.mockImplementation(() => ok(pending));
    const { result } = renderHook(() => usePaymentOutcome('p1'));
    await tick(0);
    fetchPayment.mockClear();
    await pushCompleted();
    await tick(30000);
    expect(fetchPayment).toHaveBeenCalledTimes(4);
    expect(result.current.status?.status).toBe('COMPLETED');
    expect(result.current.status?.hubReference).toBeUndefined();
  });

  it('stops its timers on unmount', async () => {
    fetchPayment.mockImplementation(() => ok(pending));
    const { unmount } = renderHook(() => usePaymentOutcome('p1'));
    await tick(0);
    fetchPayment.mockClear();
    await pushCompleted();
    unmount();
    await tick(30000);
    expect(fetchPayment).not.toHaveBeenCalled();
  });

  it('stops when the payment id changes', async () => {
    fetchPayment.mockImplementation(() => ok(pending));
    const { rerender } = renderHook(({ id }) => usePaymentOutcome(id), { initialProps: { id: 'p1' } });
    await tick(0);
    await pushCompleted();
    fetchPayment.mockClear();
    rerender({ id: 'p2' });
    await tick(30000);
    expect(fetchPayment.mock.calls.every(([id]) => id === 'p2')).toBe(true);
  });

  it('never moves from COMPLETED back to PENDING', async () => {
    fetchPayment.mockImplementation(() => ok(pending));
    const seen: Array<string | undefined> = [];
    const { result } = renderHook(() => {
      const r = usePaymentOutcome('p1');
      seen.push(r.status?.status);
      return r;
    });
    await tick(0);
    await pushCompleted();
    await tick(30000);
    await act(async () => FakeSource.last?.push(pending));
    expect(result.current.status?.status).toBe('COMPLETED');
    expect(seen.slice(seen.indexOf('COMPLETED'))).not.toContain('PENDING');
  });

  it('waits at least as long as Retry-After asks, capped', async () => {
    fetchPayment.mockImplementation(() => ok(pending, 2));
    renderHook(() => usePaymentOutcome('p1'));
    await tick(0);
    fetchPayment.mockClear();
    await pushCompleted();
    await tick(250);
    expect(fetchPayment).toHaveBeenCalledTimes(1);
    await tick(1900);
    expect(fetchPayment).toHaveBeenCalledTimes(1);
    await tick(200);
    expect(fetchPayment).toHaveBeenCalledTimes(2);
  });
});
