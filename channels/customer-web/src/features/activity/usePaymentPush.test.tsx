import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { receiptKey } from '../../api/activityApi';
import { overseasKeys } from '../../api/overseasApi';
import { FakeEventSource } from '../../test/fakeEventSource';
import { usePaymentPush } from './usePaymentPush';

beforeEach(() => {
  FakeEventSource.reset();
  vi.stubGlobal('EventSource', FakeEventSource);
});
afterEach(() => vi.unstubAllGlobals());

it('reads an open page again when its payment has a new step, and not for another payment', () => {
  const qc = new QueryClient();
  const read = vi.spyOn(qc, 'invalidateQueries');
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  renderHook(() => usePaymentPush('pmt_A', true), { wrapper });

  act(() => FakeEventSource.instances[0]?.emit({ paymentId: 'pmt_B' }, 'payment.tracking'));
  expect(read).not.toHaveBeenCalled();
  act(() => FakeEventSource.instances[0]?.emit({ paymentId: 'pmt_A' }, 'payment.tracking'));
  // The page never mixes an old answer with a new one: all three reads together.
  expect(read.mock.calls.map(([f]) => f?.queryKey)).toEqual([receiptKey('pmt_A'), overseasKeys.payment('pmt_A'), overseasKeys.tracking('pmt_A')]);
});

it('reads a receipt again when the payment changed while that read was still on its way', async () => {
  const { setupServer } = await import('msw/node');
  const { http, HttpResponse, delay } = await import('msw');
  const { useReceipt } = await import('../../api/activityApi');
  let status = 'PENDING';
  let reads = 0;
  const server = setupServer(
    http.get('*/v1/payments/:id/receipt', async () => {
      reads += 1;
      const seen = status;
      await delay(200);
      return HttpResponse.json({ payment: { paymentId: 'pmt_A', amount: { currency: 'SGD', amountMinor: 1000 }, status: seen, createdAt: '2026-12-28T03:00:00Z' }, fromAccountId: 'a1' });
    }),
  );
  server.listen({ onUnhandledFrame: 'error' });
  try {
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
    const { result } = renderHook(
      () => {
        usePaymentPush('pmt_A', true);
        return useReceipt('pmt_A');
      },
      { wrapper },
    );
    await vi.waitFor(() => expect(reads).toBe(1));
    // The bank moves it on and says so while the first read is still out: that read cannot have it.
    status = 'COMPLETED';
    act(() => FakeEventSource.instances[0]?.emit({ paymentId: 'pmt_A', status: 'COMPLETED' }, 'payment.status'));
    await vi.waitFor(() => expect(result.current.data?.payment.status).toBe('COMPLETED'), { timeout: 3000 });
    expect(reads).toBe(2);
  } finally {
    server.close();
  }
});
