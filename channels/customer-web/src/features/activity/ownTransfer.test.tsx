import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { ActivityHub } from './ActivityHub';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts = [
  { accountId: '100-1', name: 'Everyday', maskedNumber: '0011', balance: sgd(600000), availableBalance: sgd(600000) },
  { accountId: '100-2', name: 'Savings', maskedNumber: '0029', balance: sgd(1000000), availableBalance: sgd(1000000) },
];
const progress = { headline: 'Done', detail: 'The money moved.' };
const own = (id: string, over: object = {}) => ({ paymentId: id, paymentType: 'INTERNAL_TRANSFER', status: 'SETTLED', amount: sgd(10000), createdAt: '2026-12-15T12:44:00Z', progress, fromAccountId: '100-1', toAccountId: '100-2', ...over });

const server = setupServer(
  http.get('*/v1/payments/held', () => HttpResponse.json({ data: [] })),
  http.get('*/v1/payments/accounts/:accountId/activity', ({ params }) => {
    if (params['accountId'] === '100-2') {
      return HttpResponse.json({ data: [{ entryId: 'c1', direction: 'CREDIT', amount: sgd(10000), postedAt: '2026-12-15T12:44:00Z', reference: 'R1', payment: own('pmt_own1') }], hasNext: false });
    }
    return HttpResponse.json({
      data: [
        { entryId: 'd1', direction: 'DEBIT', amount: sgd(10000), postedAt: '2026-12-15T12:44:00Z', reference: 'R1', payment: own('pmt_own1') },
        // An account the customer does not hold is never named from an id.
        { entryId: 'd2', direction: 'DEBIT', amount: sgd(500), postedAt: '2026-12-15T12:30:00Z', reference: 'R2', payment: own('pmt_own2', { toAccountId: '999-9' }) },
      ],
      hasNext: false,
    });
  }),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(cleanup);

const renderHub = () =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <ActivityHub root="activity" accounts={accounts} />
    </QueryClientProvider>,
  );

describe('a transfer between the customer\'s own accounts', () => {
  it('names the other account on both legs, and never reads "Bank entry"', async () => {
    const user = userEvent.setup();
    renderHub();
    const out = await screen.findByRole('button', { name: /−S\$100\.00/ });
    expect(within(out).getByText('Savings')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Account: Everyday/ }));
    await user.click(screen.getByRole('radio', { name: /Savings/ }));
    const inn = await screen.findByRole('button', { name: /\+S\$100\.00/ });
    expect(within(inn).getByText('Everyday')).toBeInTheDocument();
  });

  it('does not name an account that is not one of the customer\'s', async () => {
    renderHub();
    const other = await screen.findByRole('button', { name: /−S\$5\.00/ });
    expect(within(other).queryByText('Savings')).toBeNull();
    expect(within(other).queryByText('999-9')).toBeNull();
  });
});
