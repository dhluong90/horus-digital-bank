import { QueryClientProvider } from '@tanstack/react-query';
import { act, cleanup, render } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { createQueryClient } from '../../api/queryClient';

const fetchPayment = vi.fn();
vi.mock('../../api/queries', async (real) => ({ ...(await real<object>()), fetchPayment: (id: string) => fetchPayment(id) }));
vi.mock('../stepup/ConfirmItsYou', () => ({ ConfirmItsYou: () => <p>code</p>, deliverToPayment: vi.fn() }));
import { Booking } from './Booking';

const none = () => undefined;
const open = () =>
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Booking paymentId="p1" amount={{ currency: 'SGD', amountMinor: 100 }} who="Rohan" rows={[]} onBooked={none} onReject={none} onSeeUpcoming={none} onExit={none} />
    </QueryClientProvider>,
  );
const minute = () => act(() => vi.advanceTimersByTimeAsync(60_000));
beforeEach(() => void vi.useFakeTimers());
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  fetchPayment.mockReset();
});

it('reads a few times a minute while the customer enters the code (#721)', async () => {
  fetchPayment.mockResolvedValue({ payment: { paymentId: 'p1', status: 'PENDING_AUTH' }, retryAfterSeconds: null });
  open();
  await minute();
  expect(fetchPayment.mock.calls.length).toBeLessThanOrEqual(7);
  expect(fetchPayment.mock.calls.length).toBeGreaterThan(4);
});

it('is quick at first and then slower while the bank works on it', async () => {
  fetchPayment.mockResolvedValue({ payment: { paymentId: 'p1', status: 'PENDING' }, retryAfterSeconds: null });
  open();
  await act(() => vi.advanceTimersByTimeAsync(5000));
  expect(fetchPayment.mock.calls.length).toBeGreaterThanOrEqual(4);
  await minute();
  expect(fetchPayment.mock.calls.length).toBeLessThanOrEqual(18);
});

it('waits as long as the bank asks', async () => {
  fetchPayment.mockRejectedValue(new ApiError({ status: 429, retryAfterSeconds: 30 }));
  open();
  await minute();
  expect(fetchPayment.mock.calls.length).toBeLessThanOrEqual(3);
});
