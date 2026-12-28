import { QueryClientProvider } from '@tanstack/react-query';
import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../../api/client';
import { createQueryClient } from '../../api/queryClient';

const fetchPayment = vi.fn();
vi.mock('../../api/queries', async (real) => ({ ...(await real<object>()), fetchPayment: (id: string) => fetchPayment(id) }));
vi.mock('../stepup/ConfirmItsYou', () => ({
  ConfirmItsYou: (p: { signing?: { firstDay?: string; repeats?: string } }) => (
    <div>
      <p>code</p>
      {p.signing?.firstDay ? <p>first: {p.signing.firstDay}</p> : null}
      {p.signing?.repeats ? <p>repeats: {p.signing.repeats}</p> : null}
    </div>
  ),
  deliverToPayment: vi.fn(),
}));
import { Booking } from './Booking';

const none = () => undefined;
const onBooked = vi.fn();
const onReject = vi.fn();
const open = (extra: Partial<React.ComponentProps<typeof Booking>> = {}) =>
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Booking paymentId="p1" amount={{ currency: 'SGD', amountMinor: 100 }} who="Rohan" rows={[]} {...extra} onBooked={onBooked} onReject={onReject} onSeeUpcoming={none} onExit={none} />
    </QueryClientProvider>,
  );
const minute = () => act(() => vi.advanceTimersByTimeAsync(60_000));
beforeEach(() => void vi.useFakeTimers({ now: new Date('2026-12-28T03:00:00Z') }));
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  fetchPayment.mockReset();
  onBooked.mockReset();
  onReject.mockReset();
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

const reads = (payment: object) => fetchPayment.mockResolvedValue({ payment: { paymentId: 'p1', amount: { currency: 'SGD', amountMinor: 100 }, ...payment }, retryAfterSeconds: null });
const settle = () => act(() => vi.advanceTimersByTimeAsync(100));

it('names the working day the bank moved the payment to', async () => {
  reads({ status: 'PENDING', scheduledFor: '2027-01-02', runsOn: '2027-01-04' });
  open();
  await settle();
  expect(screen.getByRole('heading', { name: 'Goes on Mon, 4 Jan 2027' })).toBeInTheDocument();
  expect(screen.getByText(/Sat, 2 Jan 2027 is not a working day/)).toBeInTheDocument();
  expect(onBooked).toHaveBeenCalledExactlyOnceWith('2027-01-04');
});

it('does not call a plan that starts today scheduled: its first payment is on its way, then sent', async () => {
  reads({ status: 'PENDING', scheduledFor: '2026-12-28' });
  open();
  await settle();
  expect(screen.queryByText('Scheduled')).toBeNull();
  expect(onBooked).not.toHaveBeenCalled();
  reads({ status: 'COMPLETED', scheduledFor: '2026-12-28' });
  await act(() => vi.advanceTimersByTimeAsync(2000));
  expect(screen.getByRole('heading', { name: 'The first payment is sent' })).toBeInTheDocument();
});

it('shows the call-back hold and the repeat question of a first payment made today', async () => {
  reads({ status: 'PENDING', scheduledFor: '2026-12-28', hold: { callBackBy: '2026-12-28T08:00:00Z', holdExpiresAt: '2026-12-29T08:00:00Z' } });
  open();
  await settle();
  expect(screen.getByText('We will call you before sending this')).toBeInTheDocument();
  cleanup();
  reads({ status: 'PENDING', scheduledFor: '2026-12-28', duplicate: { earlier: { payeeNameMasked: 'Rohan N***', amount: { currency: 'SGD', amountMinor: 100 }, createdAt: '2026-12-28T02:56:00Z' } } });
  open();
  await settle();
  expect(screen.getByRole('heading', { name: 'This looks like a payment you just made' })).toBeInTheDocument();
});

it('hands over a refusal with its limit', async () => {
  reads({ status: 'REJECTED', reasonCode: 'STEP_UP_EXPIRED', reasonMessage: 'Not confirmed.' });
  open();
  await settle();
  expect(onReject).toHaveBeenCalledWith(expect.objectContaining({ code: 'STEP_UP_EXPIRED' }));
});

it('shows the first day and the repeat of a plan on the code sheet, as Review showed them (12 x S$3,000 every month)', async () => {
  reads({ status: 'PENDING_AUTH', authentication: { kind: 'SIGNING' } });
  open({ amount: { currency: 'SGD', amountMinor: 300000 }, plan: { firstDay: '2027-01-13', repeats: 'Every month, 12 payments' } });
  await settle();
  expect(screen.getByText('first: Wed, 13 Jan 2027')).toBeInTheDocument();
  expect(screen.getByText('repeats: Every month, 12 payments')).toBeInTheDocument();
});

it('shows no plan lines for a single payment', async () => {
  reads({ status: 'PENDING_AUTH', authentication: { kind: 'SIGNING' } });
  open();
  await settle();
  expect(screen.getByText('code')).toBeInTheDocument();
  expect(screen.queryByText(/^first:/)).toBeNull();
  expect(screen.queryByText(/^repeats:/)).toBeNull();
});
