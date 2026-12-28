import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { delay, http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { FakeEventSource } from '../../test/fakeEventSource';

// The two moves of a payment abroad that the page must follow: the repeat question before any code, and a new question after a code (#783).
const deliver = vi.fn(async () => undefined);
vi.mock('../stepup/ConfirmItsYou', () => ({
  ConfirmItsYou: (p: { onToken: (token: string, key: string, left: AbortSignal) => Promise<void> }) => (
    <button type="button" onClick={() => void p.onToken('tok', crypto.randomUUID(), new AbortController().signal).then(() => deliver())}>
      Give the code
    </button>
  ),
  deliverToPayment: async () => undefined,
}));
import { Order } from './Order';

const PMT = `pmt_${'8'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const VIEW = { country: 'US', bank: 'BOFAUS3N', nameMasked: 'Maria G***', accountMasked: '***7890', quoteId: 'q1', creditAmount: { currency: 'USD', amountMinor: 100000 }, caseVersion: 'v1' };
const EARLIER = { payeeNameMasked: 'Maria G***', amount: sgd(137620), createdAt: new Date(Date.now() - 4 * 60_000).toISOString() };

let read: Record<string, unknown>;
let readDelay = 0;
let reads = 0;
const answers: unknown[] = [];
const server = setupServer(
  http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId/tracking', () => HttpResponse.json({ status: 503 }, { status: 503 })),
  http.get('*/v1/payments/:paymentId', async () => {
    reads += 1;
    if (readDelay) await delay(readDelay);
    return HttpResponse.json(read);
  }),
  http.post('*/v1/payments/:paymentId/duplicate-answer', async ({ request }) => {
    answers.push(await request.json());
    return HttpResponse.json({ paymentId: PMT, status: 'PENDING' }, { status: 202 });
  }),
);
const base = { paymentId: PMT, type: 'SG_SWIFT_OUT', amount: sgd(137620) };
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
beforeEach(() => {
  vi.stubGlobal('EventSource', FakeEventSource);
  read = { ...base, status: 'PENDING', creditor: VIEW, duplicate: { earlier: EARLIER } };
  readDelay = 0;
  reads = 0;
  answers.length = 0;
  deliver.mockClear();
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  vi.unstubAllGlobals();
  FakeEventSource.reset();
});

function open(route: 'SWIFT' | 'PAYNOW_XB') {
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <Order paymentId={PMT} route={route} debit={sgd(137620)} onNewRate={() => undefined} onTrack={() => undefined} onExit={() => undefined} />
    </QueryClientProvider>,
  );
}
const push = (frame: object) => act(() => FakeEventSource.instances.filter((i) => !i.closed).forEach((i) => i.emit({ paymentId: PMT, type: 'SG_SWIFT_OUT', ...frame })));
const sending = () => screen.queryByRole('heading', { name: 'Sending' });
const question = () => screen.queryByRole('button', { name: 'Confirm and pay' });

describe.each(['PAYNOW_XB', 'SWIFT'] as const)('a payment abroad by %s that repeats an earlier one', (route) => {
  it('asks the customer once, as a payment at home does, and not "Sending"', async () => {
    open(route);
    expect(await screen.findByRole('heading', { name: 'This looks like a payment you just made' })).toBeInTheDocument();
    expect(screen.getAllByText('Maria G***').length).toBeGreaterThan(0);
    expect(sending()).not.toBeInTheDocument();
    expect(screen.queryByText(/scam|fraud|risk|suspicious|sanction|compliance/i)).not.toBeInTheDocument();
  });

  it('sends "send it again" once, then goes on with the payment', async () => {
    open(route);
    await userEvent.click(await screen.findByRole('button', { name: 'Send it again' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Yes, send it again' }));
    await waitFor(() => expect(sending()).toBeInTheDocument());
    expect(answers).toEqual([{ confirmed: true }]);
    // The payment goes on to the code.
    read = { ...base, status: 'PENDING_AUTH', creditor: VIEW };
    push({ status: 'PENDING_AUTH' });
    expect(await screen.findByRole('button', { name: 'Confirm and pay' })).toBeInTheDocument();
  });

  it('sends "do not send it again" once, and follows the bank to the end', async () => {
    open(route);
    await userEvent.click(await screen.findByRole('button', { name: "Don't send it again" }));
    await waitFor(() => expect(answers).toEqual([{ confirmed: false }]));
    read = { ...base, status: 'REJECTED', reasonMessage: 'You chose not to send it again.' };
    push({ status: 'REJECTED', reasonMessage: 'You chose not to send it again.' });
    expect(await screen.findByRole('heading', { name: 'It was not sent' })).toBeInTheDocument();
  });
});

describe('the bank asks for a code again after one was given', () => {
  async function giveCode() {
    read = { ...base, status: 'PENDING_AUTH', creditor: VIEW };
    open('SWIFT');
    await userEvent.click(await screen.findByRole('button', { name: 'Confirm and pay' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Give the code' }));
    await waitFor(() => expect(deliver).toHaveBeenCalledOnce());
  }

  it('stays on "Sending" while the status still says waiting: the old status is not a new question', async () => {
    await giveCode();
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
    push({ status: 'PENDING_AUTH' });
    push({ status: 'PENDING_AUTH' });
    expect(question()).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Give the code' })).not.toBeInTheDocument();
    expect(sending()).toBeInTheDocument();
    expect(deliver).toHaveBeenCalledOnce();
  });

  it('asks again only after the payment was seen to move on, reads it first, and never sends the old code again', async () => {
    await giveCode();
    read = { ...base, status: 'PENDING', creditor: VIEW };
    push({ status: 'PENDING' });
    await waitFor(() => expect(sending()).toBeInTheDocument());
    // It asks again, and what it asks about is read first: the answer is slow, and nothing of the old question shows meanwhile.
    read = { ...base, status: 'PENDING_AUTH', creditor: { ...VIEW, caseVersion: 'v2', nameMasked: 'Maria Q***' } };
    readDelay = 300;
    push({ status: 'PENDING_AUTH' });
    expect(await screen.findByRole('heading', { name: 'Getting your payment ready' })).toBeInTheDocument();
    expect(question()).not.toBeInTheDocument();
    expect(await screen.findByRole('button', { name: 'Confirm and pay' })).toBeInTheDocument();
    expect(screen.getByText('Maria Q***')).toBeInTheDocument();
    expect(deliver).toHaveBeenCalledOnce();
    // The customer gives a new code: it is sent once more, and only then.
    readDelay = 0;
    await userEvent.click(screen.getByRole('button', { name: 'Confirm and pay' }));
    await userEvent.click(await screen.findByRole('button', { name: 'Give the code' }));
    await waitFor(() => expect(deliver).toHaveBeenCalledTimes(2));
    expect(await screen.findByRole('heading', { name: 'Sending' })).toBeInTheDocument();
    expect(reads).toBeGreaterThan(0);
  });
});
