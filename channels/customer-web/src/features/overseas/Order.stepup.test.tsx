import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { delay, http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { FakeEventSource } from '../../test/fakeEventSource';
import { Order } from './Order';

// With the real code sheet: the sheet opens a step-up as soon as it is shown, so every sheet shown is a step-up started (#783).
const PMT = `pmt_${'8'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const VIEW = { country: 'US', bank: 'BOFAUS3N', nameMasked: 'Maria G***', accountMasked: '***7890', quoteId: 'q1', creditAmount: { currency: 'USD', amountMinor: 100000 }, caseVersion: 'v1' };
const later = (ms: number) => new Date(Date.now() + ms).toISOString();
const base = { paymentId: PMT, type: 'SG_SWIFT_OUT', amount: sgd(137620) };

let read: Record<string, unknown>;
let readDelay = 0;
let readFails = false;
const started: unknown[] = [];
const server = setupServer(
  http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId/tracking', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId', async () => {
    if (readDelay) await delay(readDelay);
    return readFails ? HttpResponse.json({ status: 503 }, { status: 503 }) : HttpResponse.json(read);
  }),
  http.post('*/v1/payments/step-ups', async ({ request }) => {
    started.push(await request.json());
    return HttpResponse.json({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 }, { status: 201 });
  }),
  http.post('*/v1/payments/step-ups/sup_1/verify', () => HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: 'sut_1' })),
  http.post('*/v1/payments/:paymentId/step-up', () => new HttpResponse(null, { status: 202 })),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
beforeEach(() => {
  vi.stubGlobal('EventSource', FakeEventSource);
  read = { ...base, status: 'PENDING_AUTH', creditor: VIEW };
  readDelay = 0;
  readFails = false;
  started.length = 0;
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  vi.unstubAllGlobals();
  FakeEventSource.reset();
});

const exited = vi.fn();
function open() {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <Order paymentId={PMT} route="SWIFT" debit={sgd(137620)} onNewRate={() => undefined} onTrack={() => undefined} onExit={exited} />
    </QueryClientProvider>,
  );
}
const push = (status: string) => act(() => FakeEventSource.instances.filter((i) => !i.closed).forEach((i) => i.emit({ paymentId: PMT, type: 'SG_SWIFT_OUT', status })));
const settle = () => act(() => new Promise((r) => setTimeout(r, 400)));
const confirm = () => screen.findByRole('button', { name: 'Confirm and pay' });

describe('the code sheet belongs to the question it was opened for', () => {
  it('after a code, a second question shows the payee first and starts no step-up before the customer taps', async () => {
    open();
    await userEvent.click(await confirm());
    await userEvent.type(await screen.findByLabelText('Code'), '246810');
    await userEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
    expect(started).toHaveLength(1);
    read = { ...base, status: 'PENDING', creditor: VIEW };
    push('PENDING');
    await screen.findByRole('heading', { name: 'Sending' });
    read = { ...base, status: 'PENDING_AUTH', creditor: { ...VIEW, caseVersion: 'v2' } };
    push('PENDING_AUTH');
    await confirm();
    await settle();
    expect(started).toHaveLength(1);
    expect(screen.queryByLabelText('Code')).not.toBeInTheDocument();
    await userEvent.click(await confirm());
    await screen.findByLabelText('Code');
    expect(started).toHaveLength(2);
    expect(JSON.stringify(started[1])).toContain('v2');
  });

  it('when the payment moves on and back to waiting before a code was given, the payee shows first and no step-up starts', async () => {
    open();
    await userEvent.click(await confirm());
    await screen.findByLabelText('Code');
    expect(started).toHaveLength(1);
    read = { ...base, status: 'PENDING', creditor: VIEW };
    push('PENDING');
    await screen.findByRole('heading', { name: 'Sending' });
    read = { ...base, status: 'PENDING_AUTH', creditor: { ...VIEW, caseVersion: 'v2' } };
    push('PENDING_AUTH');
    await confirm();
    await settle();
    expect(started).toHaveLength(1);
    expect(screen.queryByLabelText('Code')).not.toBeInTheDocument();
  });
});

it('offers a way out when the payee cannot be read again after a code', async () => {
  open();
  await userEvent.click(await confirm());
  await userEvent.type(await screen.findByLabelText('Code'), '246810');
  await userEvent.click(screen.getByRole('button', { name: 'Confirm' }));
  await screen.findByRole('heading', { name: 'Sending' });
  read = { ...base, status: 'PENDING', creditor: VIEW };
  push('PENDING');
  await screen.findByRole('heading', { name: 'Sending' });
  readFails = true;
  push('PENDING_AUTH');
  expect(await screen.findByRole('button', { name: 'Try again' })).toBeInTheDocument();
  await userEvent.click(screen.getByRole('button', { name: 'Back to home' }));
  expect(exited).toHaveBeenCalled();
  readFails = false;
  read = { ...base, status: 'PENDING_AUTH', creditor: { ...VIEW, caseVersion: 'v2' } };
  await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
  expect(await confirm()).toBeInTheDocument();
  expect(started).toHaveLength(1);
});
