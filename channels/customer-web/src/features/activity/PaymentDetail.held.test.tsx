import { afterAll, afterEach, beforeAll, beforeEach, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { FakeEventSource } from '../../test/fakeEventSource';
import { PaymentDetail } from './PaymentDetail';

// A payment held for a call that the bank lets go to "waiting for the code" must not stay on the held page while the page is open.
const PMT = `pmt_${'4'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts = [{ accountId: 'a1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) }];
const later = (ms: number) => new Date(Date.now() + ms).toISOString();
const nothing = () => undefined;

let status = 'PENDING';
let heldReads = 0;
const server = setupServer(
  http.get('*/v1/payments/held', () => {
    heldReads += 1;
    return status === 'PENDING'
      ? HttpResponse.json({ data: [{ paymentId: PMT, type: 'SG_FAST', amount: sgd(2500), title: 'x', hold: { callBackBy: later(600_000), holdExpiresAt: later(3_600_000), contact: { phoneMasked: '+65 ****1234', bankName: 'Bank' } } }], toConfirm: [] })
      : HttpResponse.json({ data: [], toConfirm: [{ paymentId: PMT, type: 'FAST_TRANSFER', fromAccountId: 'a1', amount: sgd(2500), createdAt: later(-1000), confirmBy: later(3_600_000), state: 'WAITING', payeeNameMasked: 'Mei L***' }] });
  }),
  http.get('*/v1/payments/:id/receipt', () =>
    HttpResponse.json({ payment: { paymentId: PMT, paymentType: 'SG_FAST', status, pending: true, progress: { headline: 'h', detail: 'd' }, amount: sgd(2500), payeeName: 'Mei Lin', createdAt: later(-1000) }, fromAccountId: 'a1' }),
  ),
  http.get('*/v1/payments/:id', () => HttpResponse.json({ paymentId: PMT, status, amount: sgd(2500), authentication: { kind: 'STEP_UP' } })),
  http.post('*/v1/payments/step-ups', () => HttpResponse.json({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 }, { status: 201 })),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'bypass' }));
afterAll(() => server.close());
beforeEach(() => {
  vi.stubGlobal('EventSource', FakeEventSource);
  status = 'PENDING';
  heldReads = 0;
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  vi.unstubAllGlobals();
  FakeEventSource.reset();
});

it('reads the held list once more when the payment moves on, and leaves the held page', async () => {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <PaymentDetail paymentId={PMT} accounts={accounts} onBack={nothing} onTrack={nothing} onReceipt={nothing} onAsk={nothing} onCase={nothing} onDone={nothing} />
    </QueryClientProvider>,
  );
  expect(await screen.findByRole('heading', { name: 'We will call you before sending this' })).toBeInTheDocument();
  const before = heldReads;
  status = 'PENDING_AUTH';
  act(() => FakeEventSource.instances.filter((i) => !i.closed).forEach((i) => i.emit({ paymentId: PMT, status: 'PENDING_AUTH' })));
  await waitFor(() => expect(screen.queryByRole('heading', { name: 'We will call you before sending this' })).not.toBeInTheDocument());
  // One read for the change, and no loop after it.
  await act(() => new Promise((r) => setTimeout(r, 600)));
  expect(heldReads).toBe(before + 1);
});
