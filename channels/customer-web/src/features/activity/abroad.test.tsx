import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { FakeEventSource } from '../../test/fakeEventSource';
import { Order } from '../overseas/Order';
import { Tracking } from '../overseas/Tracking';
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
  FAILED: ['Not sent', 'The payment could not be completed. No money moved.'],
  RETURNED: ['It came back', 'The money is back in your account.'],
};

/** What the payments answers say. As in the real ones, the order of a payment abroad carries no payee name; the read of the payment does. */
let state: { type: string; status: string; tracking: object | null; reason?: string; readable: boolean; settledAt?: string };
/** The payment read follows the process: it completes when the order settles, and is rejected when the network refuses it. */
const CASE: Record<string, string> = { SENT: 'PENDING', UNKNOWN: 'PENDING', PENDING_REVIEW: 'PENDING', PENDING_AUTH: 'PENDING_AUTH', BLOCKED: 'REJECTED', REJECTED: 'REJECTED', FAILED: 'REJECTED' };
beforeEach(() => {
  state = { type: 'SG_SWIFT_OUT', status: 'SETTLED', tracking: { steps: [SENT, AT_BANK], late: false }, readable: true };
});

const payment = () => {
  const [headline, detail] = WORDS[state.status] ?? ['', ''];
  return { paymentId: PMT, paymentType: state.type, status: state.status, amount: sgd(137620), createdAt: '2026-12-15T01:59:00Z', ...(state.status === 'SETTLED' || state.settledAt ? { settledAt: state.settledAt ?? '2026-12-15T02:00:00Z' } : {}), progress: { headline, detail } };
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
          paymentId: PMT, status: CASE[state.status] ?? 'COMPLETED', type: 'SG_FAST_ACCOUNT', amount: sgd(137620), ...(state.reason ? { reasonMessage: state.reason } : {}),
          creditor: { country: 'US', bank: 'BOFAUS3N', nameMasked: 'M*** G***', accountMasked: '***7890', creditAmount: { currency: 'USD', amountMinor: 100000 }, caseVersion: 'v1' },
        })
      : HttpResponse.json({ status: 503 }, { status: 503 }),
  ),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  server.resetHandlers();
  vi.unstubAllGlobals();
  FakeEventSource.reset();
});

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
    expect(screen.getByRole('heading', { name: 'Track payment' })).toBeInTheDocument();
    expect(screen.getByText('Overseas bank transfer')).toBeInTheDocument();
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
    const user = await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: 'We are looking into it' })).toBeInTheDocument();
    expect(screen.getByText('Do not pay again. We will tell you.')).toBeInTheDocument();
    expect(screen.queryByText(/repair|unknown/i)).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Track this payment' }));
    await screen.findByText('You paid');
    expect(screen.getByText('Do not pay again. We will tell you.')).toBeInTheDocument();
  });

  it('a late payment the network still has: do not pay again either', async () => {
    Object.assign(state, { status: 'SENT', tracking: { steps: [SENT], ...LATE } });
    await openDetails(/Overseas bank transfer/);
    expect(await screen.findByRole('heading', { name: 'We are looking into it' })).toBeInTheDocument();
    expect(screen.getByText('Do not pay again. We will tell you.')).toBeInTheDocument();
    expect(screen.queryByText(/few seconds/)).not.toBeInTheDocument();
  });

  it.each(['FAILED', 'REJECTED', 'BLOCKED', 'RETURNED'])('%s: the amounts agree with the message', async (status) => {
    Object.assign(state, { status, tracking: null });
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: status === 'RETURNED' ? 'It came back' : 'It was not sent' });
    expect(screen.queryByText('They get')).not.toBeInTheDocument();
    expect(screen.queryByText('US$1,000.00')).not.toBeInTheDocument();
    expect(screen.getByText('S$1,376.20')).toBeInTheDocument();
    expect(document.body.textContent).not.toMatch(/[−-]S\$/);
  });

  it('with only the first step so far, the details mark "Sent" as the current step, as the tracking does', async () => {
    Object.assign(state, { status: 'SENT', tracking: { steps: [SENT], late: false } });
    await openDetails(/Overseas bank transfer/);
    const items = within(await screen.findByRole('list', { name: 'Payment' })).getAllByRole('listitem');
    expect(items).toHaveLength(1);
    expect(items[0]).toHaveClass('now');
  });

  it('a payment that has left keeps the minus and what they get', async () => {
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'With another bank' });
    expect(screen.getByText('−S$1,376.20')).toBeInTheDocument();
    expect(screen.getByText('They get')).toBeInTheDocument();
    // The details list the same steps as the tracking.
    expect(within(screen.getByRole('list', { name: 'Payment' })).getAllByRole('listitem').map((li) => li.querySelector('b')?.textContent)).toEqual(['Sent · Everyday', 'With another bank']);
  });

  it('tracking opened with no name or amount from the screen before reads them from the payment', async () => {
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <Tracking paymentId={PMT} who="" route="SWIFT" gets={null} debit={sgd(137620)} onBack={() => undefined} onDone={() => undefined} />
      </QueryClientProvider>,
    );
    expect(await screen.findByText('M*** G***')).toBeInTheDocument();
    expect(screen.getByText('US$1,000.00')).toBeInTheDocument();
  });

  it('the details of a returned payment do not date the return with the day it was sent', async () => {
    Object.assign(state, { status: 'RETURNED', settledAt: '2026-12-15T02:00:00Z' });
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'It came back' });
    expect(within(screen.getByRole('list', { name: 'Payment' })).getAllByRole('listitem').at(-1)?.textContent).toBe('Money came back');
  });

  it('the time in a row stays on one line', async () => {
    const user = await openDetails(/Overseas bank transfer/);
    await user.click(await screen.findByRole('button', { name: 'Done' }));
    const line = (await screen.findByRole('button', { name: /Overseas bank transfer/ })).querySelector('.s')?.textContent;
    expect(line).toMatch(/^Sent ·\u00a0\d+:\d\d\u00a0[ap]m$/);
  });

  it('the row says that a bank transfer was sent', async () => {
    await openDetails(/Overseas bank transfer.*Sent ·\u00a0/);
    expect(await screen.findByRole('heading', { name: 'With another bank' })).toBeInTheDocument();
  });

  it('once it arrived the receipt is the main button, and the tracking stays one tap away', async () => {
    Object.assign(state, { type: 'SG_XB_PAYNOW', tracking: { steps: [], late: false } });
    await openDetails(/Overseas PayNow/);
    await screen.findByRole('heading', { name: 'Arrived' });
    expect(screen.getByRole('button', { name: 'See receipt' })).toHaveClass('primary');
    expect(screen.getByRole('button', { name: 'Track this payment' })).not.toHaveClass('primary');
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
    expect(screen.getByText('Overseas PayNow link')).toBeInTheDocument();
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
    const user = await openDetails(/Overseas bank transfer/);
    expect(await screen.findByText('We could not load the steps.')).toBeInTheDocument();
    expect(document.querySelector('.sttile.moved')).toBeNull();
    expect(screen.queryByText(/reached/i)).not.toBeInTheDocument();
    Object.assign(state, { tracking: { steps: [SENT, AT_BANK], late: false } });
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('heading', { name: 'With another bank' })).toBeInTheDocument();
  });

  it('offers to ask for it back only when the bank allows it', async () => {
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'With another bank' });
    expect(screen.queryByRole('button', { name: 'Ask for it back' })).not.toBeInTheDocument();
  });
});

describe('an open page follows its payment abroad (#658)', () => {
  const ROUTES = [['bank transfer', 'SG_SWIFT_OUT', /Overseas bank transfer/, [SENT]], ['PayNow', 'SG_XB_PAYNOW', /Overseas PayNow/, []]] as const;
  const REASON = 'The receiving bank refused it. No money moved.';
  beforeEach(() => vi.stubGlobal('EventSource', FakeEventSource));
  const live = () => FakeEventSource.instances.filter((s) => !s.closed);
  /** As payments-bff pushes an overseas payment: the type its read has, and nothing of the person it goes to. */
  const push = (data: object, event?: string) => act(() => live().forEach((s) => s.emit({ paymentId: PMT, type: 'SG_FAST_ACCOUNT', ...data }, event)));
  const refocus = () => act(() => { window.dispatchEvent(new Event('visibilitychange')); });

  async function openTracking(row: RegExp) {
    const user = await openDetails(row);
    await user.click(await screen.findByRole('button', { name: 'Track this payment' }));
    await screen.findByText('You paid');
    return user;
  }
  const refused = async () => {
    expect(await screen.findByRole('heading', { name: 'It was not sent' })).toBeInTheDocument();
    expect(await screen.findByText(REASON)).toBeInTheDocument();
    expect(screen.queryByText('On its way')).not.toBeInTheDocument();
    expect(screen.queryByText('Where it is')).not.toBeInTheDocument();
    expect(screen.queryByText('You paid')).not.toBeInTheDocument();
    expect(screen.queryByText('US$1,000.00')).not.toBeInTheDocument();
    expect(document.body.textContent).not.toMatch(/−/);
    expect(screen.queryByText(/^Sent/)).not.toBeInTheDocument();
    expect(document.querySelector('.sttile.moved')).toBeNull();
  };

  describe.each(ROUTES)('%s', (_name, type, row, steps) => {
    beforeEach(() => Object.assign(state, { type, status: 'SENT', tracking: { steps, late: false } }));

    it('refused while the tracking is open: a live update says it was not sent', async () => {
      await openTracking(row);
      Object.assign(state, { status: 'FAILED', reason: REASON });
      push({ status: 'REJECTED' });
      await refused();
    });

    it('refused while the tracking is open: a refetch says it was not sent', async () => {
      await openTracking(row);
      Object.assign(state, { status: 'FAILED', reason: REASON });
      refocus();
      await refused();
    });

    it('refused while late: no longer "We are looking into it"', async () => {
      Object.assign(state, { status: 'UNKNOWN', tracking: { steps, ...LATE } });
      await openTracking(row);
      expect(screen.getByRole('heading', { name: 'We are looking into it' })).toBeInTheDocument();
      Object.assign(state, { status: 'FAILED', reason: REASON });
      push({ status: 'REJECTED' });
      await refused();
    });

    it('refused while the details are open: not sent, and nothing to track', async () => {
      await openDetails(row);
      await screen.findByRole('button', { name: 'Track this payment' });
      Object.assign(state, { status: 'FAILED', reason: REASON });
      push({ status: 'REJECTED' });
      await refused();
      expect(track()).toBeNull();
    });

    it('returned while the tracking is open: it came back, and no step is current', async () => {
      Object.assign(state, { status: 'SETTLED' });
      await openTracking(row);
      Object.assign(state, { status: 'RETURNED' });
      refocus();
      expect(await screen.findByRole('heading', { name: 'It came back' })).toBeInTheDocument();
      expect(screen.getByText('The money is back in your account.')).toBeInTheDocument();
      expect(document.querySelector('.tline .now')).toBeNull();
      // The last step says it came back. The bank gives no time for that, so none is shown.
      if (steps.length > 0) expect(within(screen.getByRole('list', { name: 'Where it is' })).getAllByRole('listitem').at(-1)?.textContent).toBe('Money came back');
    });
  });

  it('a PayNow payment that settles while its details are open has arrived', async () => {
    Object.assign(state, { type: 'SG_XB_PAYNOW', status: 'SENT', tracking: { steps: [], late: false } });
    await openDetails(/Overseas PayNow/);
    await screen.findByRole('heading', { name: 'On its way' });
    Object.assign(state, { status: 'SETTLED' });
    push({ status: 'COMPLETED' });
    expect(await screen.findByRole('heading', { name: 'Arrived' })).toBeInTheDocument();
  });

  it.each([
    ['without a status', { step: 'CREDITED' }, 'payment.status'],
    ['with a status it does not know', { status: 'TRACKED' }, 'payment.status'],
    ['with no event name', { step: 'CREDITED' }, 'message'],
  ])('a settled bank transfer still moves: an update %s reads the steps again', async (_what, data, event) => {
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'With another bank' });
    state.tracking = { steps: [SENT, AT_BANK, CREDITED], late: false };
    push(data, event);
    expect(await screen.findByRole('heading', { name: 'Credited' })).toBeInTheDocument();
  });

  it.each(['details', 'tracking'])('a new step reaches the open %s page', async (page) => {
    if (page === 'details') await openDetails(/Overseas bank transfer/);
    else await openTracking(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'With another bank' });
    state.tracking = { steps: [SENT, AT_BANK, CREDITED], late: false };
    // The event has the payment's id and nothing else (#659).
    act(() => live().forEach((s) => s.emit({ paymentId: PMT }, 'payment.tracking')));
    expect(await screen.findByRole('heading', { name: 'Credited' })).toBeInTheDocument();
  });

  it('refused before the stream was connected: opening it reads again', async () => {
    Object.assign(state, { status: 'SENT', tracking: { steps: [SENT], late: false } });
    await openTracking(/Overseas bank transfer/);
    Object.assign(state, { status: 'FAILED', reason: REASON });
    act(() => live().forEach((s) => s.open()));
    await refused();
  });

  it("another payment's update changes nothing", async () => {
    let reads = 0;
    server.events.on('request:start', () => void (reads += 1));
    await openTracking(/Overseas bank transfer/);
    const before = reads;
    push({ paymentId: 'pmt_other', status: 'REJECTED' });
    await new Promise((ok) => setTimeout(ok, 50));
    expect(reads).toBe(before);
    server.events.removeAllListeners();
    await waitFor(() => expect(screen.getByRole('heading', { name: 'With another bank' })).toBeInTheDocument());
  });
});

describe('a refresh that fails never takes away what the customer sees (#721)', () => {
  beforeEach(() => {
    vi.stubGlobal('EventSource', FakeEventSource);
    Object.assign(state, { type: 'SG_SWIFT_OUT', status: 'SENT', tracking: { steps: [SENT, AT_BANK], late: false } });
  });
  const tooMany = () => server.use(http.get('*/v1/payments/*', () => HttpResponse.json({ type: 'about:blank', title: 'Too Many Requests', status: 429, code: 'RATE_LIMITED' }, { status: 429, headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '30' } })));
  const refocus = () => act(() => void window.dispatchEvent(new Event('visibilitychange')));

  it('the details stay and say that they may be old', async () => {
    await openDetails(/Overseas bank transfer/);
    await screen.findByRole('heading', { name: 'With another bank' });
    tooMany();
    refocus();
    expect(await screen.findByText(/could not refresh this/i)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'With another bank' })).toBeInTheDocument();
    expect(screen.getByText('US$1,000.00')).toBeInTheDocument();
    expect(screen.queryByText(/could not open this payment/i)).not.toBeInTheDocument();
    expect(track()).toBeInTheDocument();
  });

  it('so do the tracking, the details after Back, and the list; a good answer takes the line away', async () => {
    const user = await openDetails(/Overseas bank transfer/);
    await user.click(await screen.findByRole('button', { name: 'Track this payment' }));
    await screen.findByRole('list', { name: 'Where it is' });
    tooMany();
    refocus();
    expect(await screen.findByText(/could not refresh this/i)).toBeInTheDocument();
    expect(within(screen.getByRole('list', { name: 'Where it is' })).getAllByRole('listitem')).toHaveLength(2);
    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(await screen.findByRole('heading', { name: 'With another bank' })).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Back' }));
    expect(await screen.findByRole('button', { name: /Overseas bank transfer/ })).toBeInTheDocument();
    server.resetHandlers();
    refocus();
    await waitFor(() => expect(screen.queryByText(/could not refresh this/i)).not.toBeInTheDocument());
  });

  it('with nothing to show yet, the page says so and offers another try', async () => {
    tooMany();
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <ActivityHub root="activity" accounts={accounts} startAt={PMT} />
      </QueryClientProvider>,
    );
    expect(await screen.findByText('We could not open this payment')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument();
  });
});

describe('the result after sending, opened again with Back from the tracking (#658)', () => {
  beforeEach(() => vi.stubGlobal('EventSource', FakeEventSource));
  const push = () => act(() => FakeEventSource.instances.filter((i) => !i.closed).forEach((i) => i.emit({ paymentId: PMT, status: 'COMPLETED', type: 'SG_FAST_ACCOUNT' })));
  const onTrack = vi.fn();
  /** As after Back: nothing is left of the confirmation, only the payment's id, its route and what was debited. */
  function openResult(route: 'SWIFT' | 'PAYNOW_XB') {
    state.type = route === 'SWIFT' ? 'SG_SWIFT_OUT' : 'SG_XB_PAYNOW';
    onTrack.mockClear();
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <Order paymentId={PMT} route={route} debit={sgd(137620)} onNewRate={() => undefined} onTrack={onTrack} onExit={() => undefined} />
      </QueryClientProvider>,
    );
  }
  const trackButton = () => screen.findByRole('button', { name: 'Track this payment' });

  it('a bank transfer on its way shows what they get, not what was debited', async () => {
    openResult('SWIFT');
    expect(await screen.findByText('It should arrive in 1 to 3 working days')).toBeInTheDocument();
    expect(await screen.findByText('US$1,000.00')).toBeInTheDocument();
    expect(screen.queryByText('S$1,376.20')).not.toBeInTheDocument();
    await userEvent.click(await trackButton());
    expect(onTrack).toHaveBeenCalledWith('M*** G***', { currency: 'USD', amountMinor: 100000 });
  });

  it('PayNow that arrived says who got what', async () => {
    state.tracking = { steps: [], late: false };
    openResult('PAYNOW_XB');
    expect(await screen.findByText('Arrived')).toBeInTheDocument();
    expect(await screen.findByText('US$1,000.00 reached M*** G***.')).toBeInTheDocument();
    expect(screen.queryByText('S$1,376.20')).not.toBeInTheDocument();
  });

  it('a credited bank transfer uses the words of its last step', async () => {
    state.tracking = { steps: [SENT, AT_BANK, CREDITED], late: false };
    openResult('SWIFT');
    expect(await screen.findByText('Credited')).toBeInTheDocument();
    expect(screen.queryByText(/working days/)).not.toBeInTheDocument();
  });

  it('a late payment says so, and not to pay again', async () => {
    state.tracking = { steps: [SENT], ...LATE };
    openResult('SWIFT');
    expect(await screen.findByText('We are looking into it')).toBeInTheDocument();
    expect(screen.getByText('Do not pay again. We will tell you.')).toBeInTheDocument();
    expect(screen.queryByText(/working days/)).not.toBeInTheDocument();
  });

  it('PayNow whose tracking cannot be read has not arrived', async () => {
    state.tracking = null;
    openResult('PAYNOW_XB');
    await trackButton();
    expect(screen.getByText('On its way')).toBeInTheDocument();
    expect(screen.queryByText(/arrived|reached/i)).not.toBeInTheDocument();
  });

  it.each(['SWIFT', 'PAYNOW_XB'] as const)('%s that came back: no longer sent or arrived, and the amount is the customer\'s own', async (route) => {
    Object.assign(state, { status: 'RETURNED', tracking: { steps: route === 'SWIFT' ? [SENT] : [], late: false } });
    openResult(route);
    expect(await screen.findByText('It came back')).toBeInTheDocument();
    expect(screen.getByText('The money is back in your account.')).toBeInTheDocument();
    expect(screen.getByText('S$1,376.20')).toBeInTheDocument();
    expect(screen.queryByText('US$1,000.00')).not.toBeInTheDocument();
    expect(screen.queryByText(/arrived|reached|working days/i)).not.toBeInTheDocument();
  });

  it.each(['SWIFT', 'PAYNOW_XB'] as const)('%s refused or returned while the result is open: a live update changes the page', async (route) => {
    state.tracking = { steps: route === 'SWIFT' ? [SENT] : [], late: false };
    openResult(route);
    await trackButton();
    Object.assign(state, { status: 'RETURNED' });
    push();
    expect(await screen.findByText('It came back')).toBeInTheDocument();
    Object.assign(state, { status: 'FAILED', reason: 'The receiving bank refused it. No money moved.' });
    push();
    expect(await screen.findByText('It was not sent')).toBeInTheDocument();
    expect(await screen.findByText('The receiving bank refused it. No money moved.')).toBeInTheDocument();
    expect(screen.queryByText(/arrived|reached|working days|came back/i)).not.toBeInTheDocument();
    expect(track()).toBeNull();
  });
});
