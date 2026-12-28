import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import type { Account } from '../../api/types';
import { WaitingDetail } from './WaitingDetail';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts: Account[] = [{ accountId: 'a1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) }];
const nothing = () => undefined;
const later = (ms: number) => new Date(Date.now() + ms).toISOString();

let named = true;
const server = setupServer(
  http.get('*/v1/payments/held', () => HttpResponse.json({ message: 'no' }, { status: 500 })),
  http.get('*/v1/payments/pmt_1', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING_AUTH', amount: sgd(2500), authentication: { kind: 'STEP_UP' } })),
  http.post('*/v1/payments/step-ups', () => HttpResponse.json({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 }, { status: 201 })),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'bypass' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  server.resetHandlers();
  named = true;
});

const receipt = () => ({
  payment: { paymentId: 'pmt_1', paymentType: 'SG_FAST', status: 'PENDING_AUTH', pending: true, progress: { headline: 'Waiting for you', detail: 'Confirm to send' }, amount: sgd(2500), ...(named ? { payeeName: 'Mei Lin' } : {}), createdAt: later(0) },
  fromAccountId: 'a1',
});

async function open() {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <WaitingDetail receipt={receipt() as never} accounts={accounts} onBack={nothing} onTrack={nothing} onDone={nothing} onAgain={nothing} />
    </QueryClientProvider>,
  );
  const go = await screen.findByRole('button', { name: 'Confirm it’s you' });
  await waitFor(() => expect(go).toBeEnabled());
  await userEvent.click(go);
}

describe('a payment opened again from Activity', () => {
  it('the code sheet also shows the account the money comes from', async () => {
    await open();
    const list = await waitFor(() => {
      const l = document.querySelector('dl.jrows');
      expect(l).not.toBeNull();
      return l as HTMLElement;
    });
    expect(list).toHaveTextContent('Mei Lin');
    expect(list).toHaveTextContent('From');
    expect(list).toHaveTextContent('Everyday ••• 0001');
    expect(await screen.findByLabelText('Code')).toBeInTheDocument();
  });

  it('with no payee name in the answer there is no code field, only a way to try again', async () => {
    named = false;
    await open();
    expect(await screen.findByRole('alert')).toHaveTextContent('We could not read this payment');
    expect(screen.queryByLabelText('Code')).toBeNull();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument();
  });
});
