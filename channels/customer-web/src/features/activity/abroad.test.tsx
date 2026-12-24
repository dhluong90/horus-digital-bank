import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { ActivityHub } from './ActivityHub';

// A payment abroad takes days: the customer finds it again in Activity and follows it from there (#658).
const PMT = `pmt_${'8'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts = [{ accountId: '100-1', name: 'Everyday', maskedNumber: '0011', balance: sgd(600000), availableBalance: sgd(600000) }];

type Step = { step: string; sequence: number; title: string; line: string; trackedAt: string };
const SENT: Step = { step: 'SENT', sequence: 1, title: 'Sent', line: 'Your bank has sent the payment.', trackedAt: '2026-12-15T02:00:00Z' };
const AT_BANK: Step = { step: 'AT_INTERMEDIARY', sequence: 2, title: 'With another bank', line: 'The payment is with a bank on the way to the recipient.', trackedAt: '2026-12-16T02:00:00Z' };
const CREDITED: Step = { step: 'CREDITED', sequence: 3, title: 'Credited', line: "The recipient's bank has credited the payment.", trackedAt: '2026-12-17T02:00:00Z' };
const LATE = { late: true, lateNotice: { title: 'We are looking into it', line: 'This is taking longer than usual.' } };

const WORDS: Record<string, [string, string]> = {
  SETTLED: ['Sent', 'The money reached the receiving bank.'],
  SENT: ['On its way', 'The payment network has it. This usually takes a few seconds.'],
  UNKNOWN: ['Checking your payment', 'Do not pay again. We will tell you.'],
  PENDING_AUTH: ['Waiting for you', 'Confirm it is you to send this payment.'],
  PENDING_REVIEW: ['Checking your payment', 'It is taking a little longer. We will tell you when it is done. No money has moved yet.'],
  BLOCKED: ['On hold', 'This payment is on hold. Nothing was sent. Contact us if you need help.'],
  REJECTED: ['Not sent', 'The payment was not sent and no money moved.'],
  RETURNED: ['It came back', 'The money is back in your account.'],
};

/** What the payments answers say. As in the real ones, the order of a payment abroad carries no payee name; the read of the payment does. */
let state: { type: string; status: string; tracking: object | null; reason?: string; readable: boolean };
beforeEach(() => {
  state = { type: 'SG_SWIFT_OUT', status: 'SETTLED', tracking: { steps: [SENT, AT_BANK], late: false }, readable: true };
});

const payment = () => {
  const [headline, detail] = WORDS[state.status] ?? ['', ''];
  return { paymentId: PMT, paymentType: state.type, status: state.status, amount: sgd(137620), createdAt: '2026-12-15T01:59:00Z', ...(state.status === 'SETTLED' ? { settledAt: '2026-12-15T02:00:00Z' } : {}), progress: { headline, detail } };
};
const server = setupServer(
  http.get('*/v1/payments/accounts/:accountId/activity', () =>
    ['SENT', 'UNKNOWN'].includes(state.status)
      ? HttpResponse.json({ data: [], inProgress: [payment()], hasNext: false })
      : HttpResponse.json({ data: [{ entryId: 'e1', direction: 'DEBIT', amount: sgd(137620), postedAt: '2026-12-15T02:00:00Z', reference: 'R1', description: 'OUT 8842', payment: payment() }], hasNext: false }),
  ),
  http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ payment: payment(), fromAccountId: '100-1', recallOptions: { allowed: false, reasonCode: 'TYPE_NOT_RECALLABLE', message: 'x', stepUpRequired: false } })),
  http.get('*/v1/payments/:paymentId/tracking', () => (state.tracking ? HttpResponse.json({ paymentId: PMT, status: state.status === 'UNKNOWN' ? 'SENT' : state.status, ...state.tracking }) : HttpResponse.json({ status: 503 }, { status: 503 }))),
  http.get('*/v1/payments/:paymentId', () =>
    state.readable
      ? HttpResponse.json({
          paymentId: PMT, status: 'COMPLETED', type: 'SG_FAST_ACCOUNT', amount: sgd(137620), ...(state.reason ? { reasonMessage: state.reason } : {}),
          creditor: { country: 'US', bank: 'BOFAUS3N', nameMasked: 'M*** G***', accountMasked: '***7890', creditAmount: { currency: 'USD', amountMinor: 100000 }, caseVersion: 'v1' },
        })
      : HttpResponse.json({ status: 503 }, { status: 503 }),
  ),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(cleanup);

async function openDetails(row: RegExp) {
  const user = userEvent.setup();
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <ActivityHub root="activity" accounts={accounts} />
    </QueryClientProvider>,
  );
  await user.click(await screen.findByRole('button', { name: row }));
  return user;
}
const track = () => screen.queryByRole('button', { name: 'Track this payment' });

describe('a payment abroad in Activity (#658)', () => {
  it('opens the details, then the tracking, and back returns to the details', async () => {
    const user = await openDetails(/Overseas bank transfer/);
    // The payments order is settled within seconds; the money is still with another bank.
    expect(await screen.findByRole('heading', { name: 'With another bank' })).toBeInTheDocument();
    expect(screen.queryByText(/reached the receiving bank/i)).not.toBeInTheDocument();
    expect(screen.getByText('M*** G***')).toBeInTheDocument();
    expect(screen.getByText('Overseas bank transfer')).toBeInTheDocument();
    expect(screen.getByText('US$1,000.00')).toBeInTheDocument();
    expect(document.querySelector('.sttile.moved')).toBeNull();

    await user.click(screen.getByRole('button', { name: 'Track this payment' }));
    const steps = await screen.findByRole('list', { name: 'Where it is' });
    expect(within(steps).getAllByRole('listitem')).toHaveLength(2);
    expect(screen.getByText('M*** G***')).toBeInTheDocument();
    expect(screen.getByText('Bank transfer')).toBeInTheDocument();
    expect(screen.getByText('S$1,376.20')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Back to Home' })).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(await screen.findByRole('button', { name: 'Track this payment' })).toBeInTheDocument();
  });

  it('says it is credited only when the receiving bank has the money', async () => {
    state.tracking = { steps: [SENT, AT_BANK, CREDITED], late: false };
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: 'Credited' })).toBeInTheDocument();
    expect(document.querySelector('.sttile.moved')).not.toBeNull();
  });

  it('a late payment says we are looking into it', async () => {
    Object.assign(state, { status: 'UNKNOWN', tracking: { steps: [SENT], ...LATE } });
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: 'We are looking into it' })).toBeInTheDocument();
    expect(track()).toBeInTheDocument();
    expect(screen.queryByText(/repair|unknown/i)).not.toBeInTheDocument();
  });

  it('a payment just sent is on its way, for days and not for seconds', async () => {
    Object.assign(state, { status: 'SENT', tracking: { steps: [], late: false } });
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: 'On its way' })).toBeInTheDocument();
    expect(screen.getByText('Usually in 1 to 3 working days.')).toBeInTheDocument();
    expect(screen.queryByText(/seconds/)).not.toBeInTheDocument();
  });

  it('a PayNow payment abroad has no steps: settled means it arrived', async () => {
    Object.assign(state, { type: 'SG_XB_PAYNOW', tracking: { steps: [], late: false } });
    const user = await openDetails(/Overseas PayNow/);
    expect(await screen.findByRole('heading', { name: 'Arrived' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Track this payment' }));
    expect(await screen.findByRole('heading', { name: 'Arrived' })).toBeInTheDocument();
    expect(screen.getByText('PayNow link')).toBeInTheDocument();
    expect(screen.queryByText('Where it is')).not.toBeInTheDocument();
  });

  it.each(['BLOCKED', 'REJECTED'])('%s reads as not sent, never as held, and has nothing to track', async (status) => {
    Object.assign(state, { status, tracking: null, reason: 'This payment cannot be made right now. Nothing was sent.' });
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: 'It was not sent' })).toBeInTheDocument();
    expect(screen.getByText('This payment cannot be made right now. Nothing was sent.')).toBeInTheDocument();
    expect(screen.queryByText(/hold|screen|review|sanction/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/^Sent/)).not.toBeInTheDocument();
    expect(track()).toBeNull();
  });

  it.each([['PENDING_AUTH', 'Waiting for you'], ['PENDING_REVIEW', 'Checking your payment']])('%s has not left yet: no "Sent" and nothing to track', async (status, title) => {
    Object.assign(state, { status, tracking: null });
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: title })).toBeInTheDocument();
    expect(screen.queryByText(/hold|screen|review/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/^Sent/)).not.toBeInTheDocument();
    expect(track()).toBeNull();
  });

  it('does not look finished when the steps cannot be read, and still opens', async () => {
    Object.assign(state, { tracking: null, readable: false });
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByText('We could not load the steps. Please try again.')).toBeInTheDocument();
    expect(document.querySelector('.sttile.moved')).toBeNull();
    expect(screen.queryByText(/reached/i)).not.toBeInTheDocument();
  });

  it('offers to ask for it back only when the bank allows it', async () => {
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'With another bank' });
    expect(screen.queryByRole('button', { name: 'Ask for it back' })).not.toBeInTheDocument();
  });
});
