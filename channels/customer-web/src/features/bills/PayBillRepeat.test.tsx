import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, beforeEach, expect, it, vi } from 'vitest';
import type { Account } from '../../api/types';
import { PayBill } from './PayBill';

/*
 * A repeating bill with no day chosen starts on the day Review opened on. The answer to the first try is lost and the bank's
 * day moves on before the retry: the retry carries the same key and the same body, so it is the same request.
 */
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts = [{ accountId: 'a1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) }] as Account[];
const sent: Array<{ key: string | null; body: { requestedExecutionDate?: string } }> = [];

const server = setupServer(
  http.get('*/v1/payments/billers', () => HttpResponse.json({ data: [{ billerCode: 'SUNRISE', billerName: 'Sunrise Utilities', kind: 'UTILITY', referenceRegex: '^[0-9]{10}$' }] })),
  http.post(/\/billers\/SUNRISE:check-reference$/, () => new HttpResponse(null, { status: 204 })),
  http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })),
  http.post('*/v1/payments', async ({ request }) => {
    sent.push({ key: request.headers.get('Idempotency-Key'), body: (await request.json()) as { requestedExecutionDate?: string } });
    return sent.length === 1 ? HttpResponse.error() : HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' }, { status: 202 });
  }),
);
beforeAll(() => server.listen());
// 11:00 on 28 December at the bank.
beforeEach(() => void vi.useFakeTimers({ now: new Date('2026-12-28T03:00:00Z'), toFake: ['Date'] }));
afterEach(() => {
  vi.useRealTimers();
  sent.length = 0;
  cleanup();
  server.resetHandlers();
});
afterAll(() => server.close());

const press = async (name: string | RegExp) => {
  await screen.findAllByRole('button', { name });
  await userEvent.click(screen.getAllByRole('button', { name }).at(-1) as HTMLElement);
};

it('sends the same key and the same day when a repeating bill is tried again after midnight', async () => {
  const nothing = () => undefined;
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <PayBill accounts={accounts} onExit={nothing} onUpcoming={nothing} />
    </QueryClientProvider>,
  );
  await press(/Sunrise/);
  await userEvent.type(await screen.findByLabelText('Account number'), '4821009317');
  await press('Continue');
  await press('5');
  await press(/Today/);
  await press(/^Repeat/);
  await userEvent.click(await screen.findByRole('radio', { name: 'Every month' }));
  await press('Done');
  await press('Done');
  await press('Review');
  await press('Schedule S$5.00');
  await screen.findByText(/We did not get an answer/);

  vi.setSystemTime(new Date('2026-12-28T16:05:00Z'));
  await press('Try again');
  await vi.waitFor(() => expect(sent).toHaveLength(2));

  expect(sent[0]?.body.requestedExecutionDate).toBe('2026-12-28');
  expect(sent[1]?.key).toBe(sent[0]?.key);
  expect(sent[1]?.body).toEqual(sent[0]?.body);
});
