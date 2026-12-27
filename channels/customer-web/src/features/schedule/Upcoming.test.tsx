import { QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, expect, it, vi } from 'vitest';
import { createQueryClient } from '../../api/queryClient';
import { Upcoming } from './Upcoming';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const once = (n: number, payeeName: string, runsOn: string) => ({ paymentId: `pmt_${n}`, paymentType: 'SG_FAST_ACCOUNT', status: 'SCHEDULED', amount: sgd(n * 100), payeeName, runsOn });
const server = setupServer(
  http.get('*/v1/payments/billers', () => HttpResponse.json({ data: [] })),
  http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [] })),
);
beforeAll(() => server.listen());
afterEach(() => {
  cleanup();
  server.resetHandlers();
});
afterAll(() => server.close());

const open = (over: Partial<Parameters<typeof Upcoming>[0]> = {}) =>
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Upcoming accounts={[]} onPayAccount={() => undefined} onPayBill={() => undefined} onExit={() => undefined} {...over} />
    </QueryClientProvider>,
  );

it('lists the payments made on another device, every page of them, with the payee as the bank masks it', async () => {
  server.use(
    http.get('*/v1/payments/scheduled', ({ request }) =>
      new URL(request.url).searchParams.get('cursor') === 'c2'
        ? HttpResponse.json({ data: [once(20, 'Siti R***', '2027-02-01')], hasNext: false })
        : HttpResponse.json({ data: [once(10, 'Lim M*** L***', '2027-01-04')], nextCursor: 'c2', hasNext: true }),
    ),
  );
  open();
  expect(await screen.findByRole('button', { name: /Lim M\*\*\* L\*\*\*/ })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /Siti R\*\*\*/ })).toBeInTheDocument();
});

it('offers both payments that can wait when nothing is scheduled', async () => {
  server.use(http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })));
  const onPayAccount = vi.fn();
  const onPayBill = vi.fn();
  open({ onPayAccount, onPayBill });
  await screen.findByRole('heading', { name: 'Nothing scheduled' });
  await userEvent.click(screen.getByRole('button', { name: 'Pay an account number' }));
  await userEvent.click(screen.getByRole('button', { name: 'Pay a bill' }));
  expect(onPayAccount).toHaveBeenCalledOnce();
  expect(onPayBill).toHaveBeenCalledOnce();
});

it('does not say that nothing is scheduled when the list cannot be read', async () => {
  server.use(http.get('*/v1/payments/scheduled', () => HttpResponse.json({ status: 400 }, { status: 400 })));
  open();
  expect(await screen.findByText('We could not load your payments.')).toBeInTheDocument();
  expect(screen.queryByText('Nothing scheduled')).toBeNull();
});
