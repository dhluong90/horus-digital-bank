import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { FakeEventSource } from '../../test/fakeEventSource';
import { usePaymentPush } from './usePaymentPush';

beforeEach(() => {
  FakeEventSource.reset();
  vi.stubGlobal('EventSource', FakeEventSource);
});
afterEach(() => vi.unstubAllGlobals());

it('reads an open tracking page again when its payment has a new step, and not for another payment', () => {
  const qc = new QueryClient();
  const read = vi.spyOn(qc, 'invalidateQueries');
  const wrapper = ({ children }: { children: ReactNode }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
  renderHook(() => usePaymentPush('pmt_A', true, ['tracking', 'pmt_A']), { wrapper });

  act(() => FakeEventSource.instances[0]?.emit({ paymentId: 'pmt_B' }, 'payment.tracking'));
  expect(read).not.toHaveBeenCalled();
  act(() => FakeEventSource.instances[0]?.emit({ paymentId: 'pmt_A' }, 'payment.tracking'));
  expect(read).toHaveBeenCalledWith({ queryKey: ['tracking', 'pmt_A'] });
});
