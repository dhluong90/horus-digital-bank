import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { delay, http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import type { Account } from '../../api/types';
import { WaitingDetail } from './WaitingDetail';

// With the real code sheet, a payment at home opened from Activity or Home: leaving for the message with the code and coming back keeps
// the sheet, what was typed and the one request for a code (#792).
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts: Account[] = [{ accountId: 'a1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) }];
const nothing = () => undefined;
const later = (ms: number) => new Date(Date.now() + ms).toISOString();

let readFails = false;
let started = 0;
let reads = 0;
const server = setupServer(
  http.get('*/v1/payments/held', () => HttpResponse.json({ message: 'no' }, { status: 500 })),
  http.get('*/v1/payments/pmt_1', async () => {
    reads += 1;
    await delay(100);
    return readFails ? HttpResponse.json({ status: 503 }, { status: 503 }) : HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING_AUTH', amount: sgd(2500), authentication: { kind: 'STEP_UP' } });
  }),
  http.post('*/v1/payments/step-ups', () => {
    started += 1;
    return HttpResponse.json({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 }, { status: 201 });
  }),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'bypass' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  server.resetHandlers();
  readFails = false;
  started = 0;
  reads = 0;
});

const receipt = {
  payment: { paymentId: 'pmt_1', paymentType: 'SG_FAST', status: 'PENDING_AUTH', pending: true, progress: { headline: 'Waiting for you', detail: 'Confirm to send' }, amount: sgd(2500), payeeName: 'Mei Lin', createdAt: later(0) },
  fromAccountId: 'a1',
};

async function leaveAndReturn() {
  for (const state of ['hidden', 'visible']) {
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state as DocumentVisibilityState);
    await act(async () => void document.dispatchEvent(new Event('visibilitychange', { bubbles: true })));
  }
}

describe.each([false, true])('a payment at home opened again, the next read fails: %s', (fails) => {
  it('keeps the sheet, the typed digits and the one request for a code when the app comes back', async () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <WaitingDetail receipt={receipt as never} accounts={accounts} onBack={nothing} onTrack={nothing} onDone={nothing} onAgain={nothing} />
      </QueryClientProvider>,
    );
    const go = await screen.findByRole('button', { name: 'Confirm it’s you' });
    await waitFor(() => expect(go).toBeEnabled());
    await userEvent.click(go);
    await userEvent.type(await screen.findByLabelText('Code'), '2468');
    expect(started).toBe(1);
    readFails = fails;
    const before = reads;
    await leaveAndReturn();
    await act(() => new Promise((r) => setTimeout(r, 400)));
    expect(screen.getByLabelText('Code')).toHaveValue('2468');
    expect(reads).toBeGreaterThan(before);
    expect(started).toBe(1);
  });
});
