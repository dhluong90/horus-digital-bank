import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { delay, http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { FakeEventSource } from '../../test/fakeEventSource';
import { Order } from './Order';

// With the real code sheet: the customer leaves for the message with the code and comes back (#792). The sheet, what was typed and the
// one request for a code stay as they were; a real change of the case still asks again.
const PMT = `pmt_${'8'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const VIEW = { country: 'US', bank: 'BOFAUS3N', nameMasked: 'Maria G***', accountMasked: '***7890', quoteId: 'q1', creditAmount: { currency: 'USD', amountMinor: 100000 }, caseVersion: 'v1' };
const later = (ms: number) => new Date(Date.now() + ms).toISOString();
const base = { paymentId: PMT, type: 'SG_SWIFT_OUT', amount: sgd(137620) };

let read: Record<string, unknown>;
let readFails = false;
const started: unknown[] = [];
const delivered: string[] = [];
const server = setupServer(
  http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId/tracking', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId', async () => {
    await delay(120);
    return readFails ? HttpResponse.json({ status: 503 }, { status: 503 }) : HttpResponse.json(read);
  }),
  http.post('*/v1/payments/step-ups', async ({ request }) => {
    started.push(await request.json());
    return HttpResponse.json({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 }, { status: 201 });
  }),
  // The check of the code is slow, so the read can fail while it runs.
  http.post('*/v1/payments/step-ups/sup_1/verify', async () => {
    await delay(400);
    return HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: 'sut_1' });
  }),
  http.post('*/v1/payments/:paymentId/step-up', async ({ request }) => {
    delivered.push(await request.text());
    return new HttpResponse(null, { status: 202 });
  }),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
beforeEach(() => {
  vi.stubGlobal('EventSource', FakeEventSource);
  read = { ...base, status: 'PENDING_AUTH', creditor: VIEW };
  readFails = false;
  started.length = 0;
  delivered.length = 0;
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  vi.unstubAllGlobals();
  FakeEventSource.reset();
});

function open() {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <Order paymentId={PMT} route="SWIFT" debit={sgd(137620)} onNewRate={() => undefined} onTrack={() => undefined} onExit={() => undefined} />
    </QueryClientProvider>,
  );
}
/** The app goes to the background and comes back: the browser says the page was hidden, then shown. */
async function leaveAndReturn() {
  for (const state of ['hidden', 'visible']) {
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state as DocumentVisibilityState);
    await act(async () => void document.dispatchEvent(new Event('visibilitychange', { bubbles: true })));
  }
}
const settle = (ms = 400) => act(() => new Promise((r) => setTimeout(r, ms)));
const confirm = () => screen.findByRole('button', { name: 'Confirm and pay' });

describe('leaving for the message with the code and coming back', () => {
  it('keeps the sheet, the typed digits and the one request for a code', async () => {
    open();
    await userEvent.click(await confirm());
    await userEvent.type(await screen.findByLabelText('Code'), '2468');
    expect(started).toHaveLength(1);
    await leaveAndReturn();
    // While the read runs, and after it: the same sheet.
    expect(screen.queryByRole('heading', { name: 'Getting your payment ready' })).not.toBeInTheDocument();
    await settle();
    expect(screen.getByLabelText('Code')).toHaveValue('2468');
    expect(started).toHaveLength(1);
    // The code just received still fits.
    await userEvent.type(screen.getByLabelText('Code'), '10');
    await userEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
    expect(started).toHaveLength(1);
  });

  it('a real change of the case still asks again', async () => {
    open();
    await userEvent.click(await confirm());
    await screen.findByLabelText('Code');
    await userEvent.type(screen.getByLabelText('Code'), '2468');
    // The same payment comes back with a new caseVersion: the page shows it again, from a new read.
    read = { ...base, status: 'PENDING_AUTH', creditor: { ...VIEW, caseVersion: 'v2', nameMasked: 'Maria Q***' } };
    await leaveAndReturn();
    await settle();
    // The payee page with the notice, no sheet, and nothing typed is sent.
    expect(await screen.findByText('Maria Q***')).toBeInTheDocument();
    expect(screen.getByText('Some details changed. Please check them again.')).toBeInTheDocument();
    expect(screen.queryByLabelText('Code')).not.toBeInTheDocument();
    expect(await confirm()).toBeInTheDocument();
    expect(delivered).toHaveLength(0);
  });

  it('a failed read on the payee page says only that the details could not be got', async () => {
    open();
    await confirm();
    readFails = true;
    await leaveAndReturn();
    expect(await screen.findByText('We could not get your payment details.', { exact: true })).toBeInTheDocument();
  });

  it('says nothing about "Nothing was sent" or "could not get" when the read fails while the code is checked', async () => {
    open();
    await userEvent.click(await confirm());
    await userEvent.type(await screen.findByLabelText('Code'), '246810');
    await userEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    readFails = true;
    await leaveAndReturn();
    await settle(300);
    expect(screen.queryByText('We could not get your payment details.')).not.toBeInTheDocument();
    expect(screen.queryByText(/Nothing was sent/)).not.toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
    expect(started).toHaveLength(1);
  });
});
