import { QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, expect, it, vi } from 'vitest';
import { createQueryClient } from '../../api/queryClient';
import type { Biller } from '../../api/types';
import { AlreadyScheduled, type To } from './already';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const lim: To = { name: 'Lim Mei Ling', accountNumber: '0123456789' };
const once = { paymentId: 'pmt_1', paymentType: 'SG_FAST_ACCOUNT', status: 'SCHEDULED', amount: sgd(5000), payeeName: 'Lim M*** L***', runsOn: '2027-01-11' };
const plan = { instructionId: 'sti_1', status: 'ACTIVE', paymentType: 'SG_FAST_ACCOUNT', amount: sgd(5000), payeeLabel: '••••6789', frequency: 'MONTHLY', interval: 1, nextOccurrence: 1, nextRun: '2027-01-13' };

let answered = 0;
const server = setupServer();
const bank = (lists: { plans?: object[] | null; listed?: object[] | null; asked?: string }) => {
  answered = 0;
  const list = (data: object[] | null | undefined) => () => {
    answered += 1;
    return data === null ? HttpResponse.json({ status: 400 }, { status: 400 }) : HttpResponse.json({ data: data ?? [], hasNext: false });
  };
  server.use(
    http.get('*/v1/payments/billers', () => HttpResponse.json({ data: [] })),
    http.get('*/v1/payments/standing-instructions', list(lists.plans)),
    http.get('*/v1/payments/scheduled', list(lists.listed)),
    http.get('*/v1/payments/pmt_1', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING', type: 'SG_FAST_ACCOUNT', amount: sgd(5000), scheduledFor: lists.asked, runsOn: '2027-01-11' })),
  );
};
const show = (day: string, to: To = lim, amountMinor = 5000) =>
  render(
    <QueryClientProvider client={createQueryClient()}>
      <AlreadyScheduled to={to} amount={sgd(amountMinor)} day={day} />
    </QueryClientProvider>,
  );
/** Both lists have answered and the screen has settled. */
const quiet = async () => {
  await waitFor(() => expect(answered).toBeGreaterThanOrEqual(2));
  await new Promise((r) => setTimeout(r, 50));
  expect(screen.queryByRole('status')).toBeNull();
};

beforeAll(() => {
  vi.useFakeTimers({ now: new Date('2026-12-28T03:00:00Z'), toFake: ['Date'] });
  server.listen();
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
});
afterAll(() => {
  vi.useRealTimers();
  server.close();
});

it('tells of a single payment with the same payee, amount and day', async () => {
  bank({ listed: [once] });
  show('2027-01-11');
  expect(await screen.findByText('You already have S$50.00 to Lim M*** L*** on Mon, 11 Jan 2027.')).toBeInTheDocument();
});

it('knows a payment asked for on the same weekend day, although the bank moved it', async () => {
  bank({ listed: [once], asked: '2027-01-09' });
  show('2027-01-09');
  expect(await screen.findByText('You already have S$50.00 to Lim M*** L*** on Mon, 11 Jan 2027.')).toBeInTheDocument();
});

it.each([
  ['another amount', '2027-01-11', lim, 5001],
  ['another payee', '2027-01-11', { ...lim, name: 'Tan Ah Kow' }, 5000],
  ['another day', '2027-01-10', lim, 5000],
])('says nothing about a single payment with %s', async (_what, day, to, amount) => {
  bank({ listed: [once], asked: '2027-01-11' });
  show(day, to, amount);
  await quiet();
});

it('tells of a plan with the same payee and amount, whatever its day, by its name or else its account', async () => {
  bank({ plans: [plan] });
  show('2027-02-20');
  expect(await screen.findByText('You already have S$50.00 to Account ••• 6789 on Wed, 13 Jan 2027.')).toBeInTheDocument();
  cleanup();
  bank({ plans: [{ ...plan, payeeName: 'Lim M*** L***' }] });
  show('2027-02-20');
  expect(await screen.findByText('You already have S$50.00 to Lim M*** L*** on Wed, 13 Jan 2027.')).toBeInTheDocument();
});

it('knows the plan of a biller by its code', async () => {
  bank({ plans: [{ ...plan, payeeLabel: 'SUNRISE', payeeName: 'Sunrise Energy' }] });
  show('2027-02-20', { biller: { billerCode: 'SUNRISE', billerName: 'Sunrise Energy' } as Biller });
  expect(await screen.findByText('You already have S$50.00 to Sunrise Energy on Wed, 13 Jan 2027.')).toBeInTheDocument();
});

it('says nothing about a stopped plan', async () => {
  bank({ plans: [{ ...plan, status: 'STOPPED', nextRun: undefined }] });
  show('2027-01-13');
  await quiet();
});

it('goes by the list that can be read when the other cannot', async () => {
  bank({ plans: [plan], listed: null });
  show('2027-01-13');
  expect(await screen.findByText('You already have S$50.00 to Account ••• 6789 on Wed, 13 Jan 2027.')).toBeInTheDocument();
  cleanup();
  bank({ plans: null, listed: [once] });
  show('2027-01-11');
  expect(await screen.findByText('You already have S$50.00 to Lim M*** L*** on Mon, 11 Jan 2027.')).toBeInTheDocument();
  cleanup();
  bank({ plans: null, listed: null });
  show('2027-01-11');
  await quiet();
});
