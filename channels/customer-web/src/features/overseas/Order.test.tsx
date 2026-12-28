import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { FakeEventSource } from '../../test/fakeEventSource';
import { Order, SLOW_MS } from './Order';

// A payment abroad that the bank holds for a check shows the held page of a payment at home, and follows the bank's decision (#783).
const PMT = `pmt_${'9'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const HOLD = { callBackBy: '2026-12-15T11:42:00Z', holdExpiresAt: '2026-12-16T12:42:00Z', contact: { phoneMasked: '+65 •••• 0001', bankName: 'Harbour Bank' } };

let read: Record<string, unknown>;
const server = setupServer(
  http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId/tracking', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId', () => HttpResponse.json(read)),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
beforeEach(() => {
  vi.stubGlobal('EventSource', FakeEventSource);
  read = { paymentId: PMT, status: 'PENDING', type: 'SG_FAST_ACCOUNT', amount: sgd(137620), hold: HOLD };
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  FakeEventSource.reset();
});

function open(route: 'SWIFT' | 'PAYNOW_XB', onExit: () => void = () => undefined) {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <Order paymentId={PMT} route={route} debit={sgd(137620)} onNewRate={() => undefined} onTrack={() => undefined} onExit={onExit} />
    </QueryClientProvider>,
  );
}
const push = (frame: object) => act(() => FakeEventSource.instances.filter((i) => !i.closed).forEach((i) => i.emit({ paymentId: PMT, type: 'SG_FAST_ACCOUNT', ...frame })));

describe.each(['PAYNOW_XB', 'SWIFT'] as const)('a payment abroad by %s held for a check', (route) => {
  it('shows the held page of a payment at home, with no reason and no "Sending"', async () => {
    const onExit = vi.fn();
    open(route, onExit);
    expect(await screen.findByRole('heading', { name: 'We will call you before sending this' })).toBeInTheDocument();
    expect(screen.getByText(/^We will call you by /)).toBeInTheDocument();
    expect(screen.getByText('+65 •••• 0001')).toBeInTheDocument();
    expect(screen.getByText('No money has left your account.')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Sending' })).not.toBeInTheDocument();
    expect(screen.queryByText(/scam|fraud|risk|suspicious|sanction|compliance/i)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Done' }));
    expect(onExit).toHaveBeenCalledOnce();
  });

  it('follows the bank when it decides not to send', async () => {
    open(route);
    await screen.findByRole('heading', { name: 'We will call you before sending this' });
    read = { paymentId: PMT, status: 'REJECTED', type: 'SG_FAST_ACCOUNT', amount: sgd(137620), reasonMessage: 'The bank could not reach you in time. Nothing was sent.' };
    push({ status: 'REJECTED', reasonMessage: 'The bank could not reach you in time. Nothing was sent.' });
    expect(await screen.findByRole('heading', { name: 'It was not sent' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'We will call you before sending this' })).not.toBeInTheDocument();
  });

  it('follows the bank when the hold ends and the payment goes on', async () => {
    open(route);
    await screen.findByRole('heading', { name: 'We will call you before sending this' });
    push({ status: 'PENDING' });
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
  });
});

describe('a payment that stays pending for another reason', () => {
  it('says it is slow after a while and can be left', async () => {
    read = { paymentId: PMT, status: 'PENDING', type: 'SG_FAST_ACCOUNT', amount: sgd(137620) };
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const onExit = vi.fn();
    open('PAYNOW_XB', onExit);
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Done' })).not.toBeInTheDocument();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(SLOW_MS + 100);
    });
    expect(screen.getByText(/taking longer than usual/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Done' }));
    expect(onExit).toHaveBeenCalledOnce();
  });
});
