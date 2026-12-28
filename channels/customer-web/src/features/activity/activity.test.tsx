import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { renderToStaticMarkup } from 'react-dom/server';
import { setupServer } from 'msw/node';
import { Icon } from '../../components/Icon';
import { ActivityHub } from './ActivityHub';
import { ReceiptView } from './Receipt';
import { parsePayment, parseReceipt, payerNoteOf } from '../../api/activityApi';
import { groupByDay, methodLabel, signed } from './format';

const PMT = `pmt_${'7'.padStart(26, '0')}`;
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts = [
  { accountId: '100-1', name: 'Everyday', maskedNumber: '0011', balance: sgd(600000), availableBalance: sgd(600000) },
  { accountId: '100-2', name: 'Savings', maskedNumber: '0029', balance: sgd(1000000), availableBalance: sgd(1000000) },
];
const progress = { headline: 'Sent', detail: 'The money reached the receiving bank.' };
const payment = { paymentId: PMT, paymentType: 'SG_P2P', status: 'SETTLED', payeeName: 'Ben L***', amount: sgd(25000), createdAt: '2026-12-15T12:44:00Z', settledAt: '2026-12-15T12:44:05Z', progress };

const asked: string[] = [];
const sentBodies: unknown[] = [];
let caseBody: Record<string, unknown> = { recallId: 'rcl_1', status: 'REQUESTED', requestedAt: '2026-12-16T01:00:00Z' };
let recall: () => Response | Promise<Response> = () => HttpResponse.json({ recallId: 'rcl_1', status: 'REQUESTED' }, { status: 201 });
const server = setupServer(
  http.get('*/v1/payments/held', () => HttpResponse.json({ data: [] })),
  http.get('*/v1/payments/accounts/:accountId/activity', ({ params, request }) => {
    const cursor = new URL(request.url).searchParams.get('cursor');
    asked.push(`${String(params['accountId'])}${cursor ? `?cursor=${cursor}` : ''}`);
    if (params['accountId'] === '100-2') return HttpResponse.json({ data: [{ entryId: 'e9', direction: 'CREDIT', amount: sgd(342), postedAt: '2026-12-11T06:00:00+08:00', description: 'Savings interest' }], hasNext: false });
    if (cursor === 'c2') return HttpResponse.json({ data: [{ entryId: 'e2', direction: 'DEBIT', amount: sgd(9215), postedAt: '2026-12-10T09:02:00+08:00', description: 'Utilities' }], hasNext: false });
    return HttpResponse.json({
      data: [{ entryId: 'e1', direction: 'DEBIT', amount: sgd(25000), postedAt: '2026-12-15T12:44:00Z', reference: 'R1', payment }, { entryId: 'e3', direction: 'CREDIT', amount: sgd(5000), postedAt: '2026-12-15T13:00:00Z', reference: 'R3', counterpartyNameMasked: 'Tan W*** J***' }],
      hasNext: true,
      nextCursor: 'c2',
    });
  }),
  http.get('*/v1/payments/accounts/:accountId/activity/entry', () => HttpResponse.json({ entry: { entryId: 'e3', direction: 'CREDIT', amount: sgd(5000), postedAt: '2026-12-15T13:00:00Z', counterpartyNameMasked: 'Tan W*** J***' }, payerNote: '<b>Dinner with the whole family tonight at eight</b>' })),
  http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ payment, fromAccountId: '100-1' })),
  http.post('*/v1/payments/:paymentId/recall', async ({ request }) => {
    sentBodies.push(await request.json());
    return recall();
  }),
  http.get('*/v1/payments/:paymentId/recall', () => HttpResponse.json(caseBody)),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  server.resetHandlers();
  sentBodies.length = 0;
  caseBody = { recallId: 'rcl_1', status: 'REQUESTED', requestedAt: '2026-12-16T01:00:00Z' };
  asked.length = 0;
});

function renderHub() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <ActivityHub root="activity" accounts={accounts} />
    </QueryClientProvider>,
  );
}

describe('alerts', () => {
  it('opens the screen an alert is about, and never the money-received screen for a plan, a limit or a lock', async () => {
    const user = userEvent.setup();
    const row = (alertId: string, topic: string, title: string) => ({ alertId, kind: 'PAYMENT_RETURNED', topic, title, body: 'Nothing was sent.', createdAt: '2026-12-15T13:00:00Z' });
    server.use(
      http.get('*/v1/payments/alerts', () =>
        HttpResponse.json({ data: [row('a1', 'PLAN_PAYMENT_MISSED', 'Missed'), row('a2', 'LIMIT_RAISED', 'Raised'), row('a3', 'MONEY_LOCK_RELEASED', 'Unlocked'), row('a5', 'LIMIT_RAISE_REQUESTED', 'Higher asked'), row('a6', 'MONEY_LOCK_UNLOCK_REQUESTED', 'Unlock asked'), row('a7', 'MANDATE_REQUESTED', 'Debit asked'), row('a9', 'PLAN_STOPPED', 'Plan stopped'), row('a10', 'PLAN_PAYMENT_SKIPPED', 'One skipped'), { ...row('a11', 'SCHEDULED_PAYMENT_CANCELLED', 'One cancelled'), paymentId: PMT }, { ...row('a12', 'PLAN_NOT_SET_UP', 'Not set up'), paymentId: PMT }, { ...row('a8', 'RECALL_REFUSED', 'Not back'), paymentId: PMT }, { ...row('a4', 'PLAN_PAYMENT_FAILED', 'Failed'), paymentId: PMT }], hasNext: false }),
      ),
    );
    const opened: string[] = [];
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <ActivityHub root="alerts" accounts={accounts} onOpenScreen={(s) => opened.push(s)} />
      </QueryClientProvider>,
    );
    for (const title of ['Missed', 'Raised', 'Unlocked', 'Higher asked', 'Unlock asked', 'Debit asked', 'Plan stopped', 'One skipped', 'One cancelled', 'Not set up']) await user.click(await screen.findByRole('button', { name: new RegExp(title) }));
    expect(opened).toEqual(['upcoming', 'limits', 'moneylock', 'limits', 'moneylock', 'giro', 'upcoming', 'upcoming', 'upcoming', 'upcoming']);
    await user.click(screen.getByRole('button', { name: /Not back/ }));
    expect(await screen.findByText('Ben L***')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Back' }));
    await user.click(await screen.findByRole('button', { name: /Failed/ }));
    expect(await screen.findByText('Ben L***')).toBeInTheDocument();
  });
});

describe('activity per account (D-118) and paging (D-116)', () => {
  it('opens on the main account, pages by the server cursor and reloads for another account', async () => {
    const user = userEvent.setup();
    renderHub();
    expect(await screen.findByText('Ben L***')).toBeInTheDocument();
    expect(asked).toEqual(['100-1']);
    expect(screen.getByText('−S$250.00')).toBeInTheDocument();
    expect(screen.getByText('+S$50.00')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Show earlier' }));
    expect(await screen.findByText('Utilities')).toBeInTheDocument();
    expect(asked).toEqual(['100-1', '100-1?cursor=c2']);
    await user.click(screen.getByRole('button', { name: /Account: Everyday/ }));
    await user.click(screen.getByRole('radio', { name: /Savings/ }));
    expect(await screen.findByText('Savings interest')).toBeInTheDocument();
    expect(asked[asked.length - 1]).toBe('100-2');
    expect(screen.queryByText('Ben L***')).not.toBeInTheDocument();
  });
});

describe('a payment that came back (#658)', () => {
  // Sent on 15 December at 8:44 pm, settled the next morning. The bank does not say when it came back.
  const returned = { ...payment, status: 'RETURNED', settledAt: '2026-12-16T01:30:00Z', progress: { headline: 'It came back', detail: 'The money is back in your account.' } };
  const back = () => server.use(http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ payment: returned, fromAccountId: '100-1' })));

  it('its details show no time next to "Money came back"', async () => {
    back();
    renderHub();
    await userEvent.click(await screen.findByRole('button', { name: /Ben L/ }));
    await screen.findByRole('heading', { name: 'It came back' });
    const steps = within(screen.getByRole('list', { name: 'Payment' })).getAllByRole('listitem').map((li) => li.textContent);
    expect(steps).toEqual(['Sent · Everyday8:44 pm', 'Reached the receiving bank', 'Money came back']);
  });

  it('its receipt says when it was sent, and gives no other date', async () => {
    back();
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <ReceiptView paymentId={PMT} accounts={accounts} onBack={() => undefined} onDone={() => undefined} />
      </QueryClientProvider>,
    );
    expect(await screen.findByText('It came back')).toBeInTheDocument();
    expect(screen.getByText('Sent').nextElementSibling).toHaveTextContent('15 Dec, 8:44 pm');
    expect(screen.queryByText('Date')).not.toBeInTheDocument();
    expect(screen.queryByText(/9:30/)).not.toBeInTheDocument();
  });
});

describe('payments that were not sent stay in the list (#752)', () => {
  const gone = (n: number, payeeName: string, at: string) => ({ at, payment: { ...payment, paymentId: `pmt_${String(n).padStart(26, '0')}`, payeeName, status: 'REJECTED', createdAt: at, settledAt: undefined, progress: { headline: 'Not sent', detail: 'The payment was not sent and no money moved.' } } });
  const card = (n: number, postedAt: string) => ({ entryId: `c${n}`, direction: 'DEBIT', amount: sgd(1000 + n), postedAt, description: `Card ${n}` });
  const names = () => screen.getAllByRole('listitem').map((li) => /Card \d|Payee \d/.exec(li.textContent ?? '')?.[0]);
  const pagesAre = (first: object, second: object = {}) =>
    server.use(http.get('*/v1/payments/accounts/:accountId/activity', ({ request }) => HttpResponse.json(new URL(request.url).searchParams.get('cursor') ? { data: [], hasNext: false, ...second } : { data: [], hasNext: false, ...first })));

  it('at their place in time, over the pages, each once', async () => {
    pagesAre(
      { data: [card(1, '2026-12-15T10:00:00Z'), card(2, '2026-12-14T10:00:00Z')], notSent: [gone(1, 'Payee 1', '2026-12-15T11:00:00Z'), gone(2, 'Payee 2', '2026-12-14T11:00:00Z')], hasNext: true, nextCursor: 'n' },
      { data: [card(3, '2026-12-12T10:00:00Z')], notSent: [gone(2, 'Payee 2', '2026-12-14T11:00:00Z'), gone(3, 'Payee 3', '2026-12-13T11:00:00Z'), gone(4, 'Payee 4', '2026-12-11T11:00:00Z')] },
    );
    renderHub();
    expect(await screen.findByText('Payee 1')).toBeInTheDocument();
    expect(names()).toEqual(['Payee 1', 'Card 1', 'Payee 2', 'Card 2']);
    const row = screen.getByRole('button', { name: /Payee 1/ });
    expect(row).toHaveTextContent('Not sent');
    expect(row.textContent).toMatch(/[^−+]S\$250\.00$/);
    await userEvent.click(screen.getByRole('button', { name: 'Show earlier' }));
    expect(await screen.findByText('Card 3')).toBeInTheDocument();
    expect(names()).toEqual(['Payee 1', 'Card 1', 'Payee 2', 'Card 2', 'Payee 3', 'Card 3', 'Payee 4']);
  });

  it('opens its details, also when the account has no entry', async () => {
    pagesAre({ notSent: [gone(1, 'Payee 1', '2026-12-15T11:00:00Z')] });
    server.use(
      http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ payment: gone(1, 'Payee 1', '2026-12-15T11:00:00Z').payment, fromAccountId: '100-1' })),
      http.get('*/v1/payments/:paymentId', ({ params }) => HttpResponse.json({ paymentId: params['paymentId'], status: 'REJECTED', reasonCode: 'PAYMENT_DECLINED' })),
    );
    renderHub();
    await userEvent.click(await screen.findByRole('button', { name: /Payee 1/ }));
    expect(await screen.findByRole('heading', { name: /not sent$/i })).toBeInTheDocument();
  });

  it('is not listed again when an entry or a payment on its way tells it', async () => {
    const [a, b] = [gone(1, 'Payee 1', '2026-12-15T11:00:00Z'), gone(2, 'Payee 2', '2026-12-15T11:00:00Z')];
    pagesAre({ data: [{ ...card(1, '2026-12-15T10:00:00Z'), payment: a.payment }], inProgress: [{ ...b.payment, status: 'SENT' }], notSent: [a, b] });
    renderHub();
    expect(await screen.findByText('Payee 1')).toBeInTheDocument();
    expect(names()).toEqual(['Payee 2', 'Payee 1']);
  });
});

describe.each(['REJECTED', 'BLOCKED', 'FAILED', 'EXPIRED'])('a payment that was not sent: %s', (status) => {
  const unsent = { ...payment, status, settledAt: undefined, progress: { headline: 'Not sent', detail: 'The payment was not sent and no money moved.' } };
  const tile = (name: string) => renderToStaticMarkup(<span className={name}><Icon name="info" /></span>);
  const receiptIs = (p: object) => server.use(http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ payment: p, fromAccountId: '100-1' })));

  it('its row and its details show no step and no debit', async () => {
    receiptIs(unsent);
    server.use(
      http.get('*/v1/payments/accounts/:accountId/activity', () => HttpResponse.json({ data: [], inProgress: [unsent], hasNext: false })),
      http.get('*/v1/payments/:paymentId', () => HttpResponse.json({ paymentId: PMT, status, reasonCode: 'HUB_REJECTED' })),
    );
    renderHub();
    const row = await screen.findByRole('button', { name: /Ben L/ });
    expect.soft(row.textContent).toMatch(/[^−]S\$250\.00$/);
    // The clock on green is for a payment that is still open: this one is over (#752).
    expect.soft(row.querySelector('.ic-arch')?.outerHTML).toBe(tile('ic-arch'));
    await userEvent.click(row);
    expect(await screen.findByRole('heading', { name: /not sent$/i })).toBeInTheDocument();
    expect.soft(document.querySelector('.sttile')?.outerHTML).toBe(tile('sttile'));
    expect.soft(screen.queryByRole('list', { name: 'Payment' })).not.toBeInTheDocument();
    expect.soft(screen.queryByText(/^Sent/)).not.toBeInTheDocument();
    expect.soft(document.querySelector('.amtbig')?.textContent).toMatch(/^[^−]*S\$250\.00[^−]*$/);
    expect.soft(screen.getAllByRole('button').map((b) => b.textContent)).not.toContain('Receipt');
  });

  it('its receipt does not carry the tick of a sent payment', async () => {
    const icon = async (p: object) => {
      receiptIs(p);
      render(
        <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
          <ReceiptView paymentId={PMT} accounts={accounts} onBack={() => undefined} onDone={() => undefined} />
        </QueryClientProvider>,
      );
      await screen.findByRole('article');
      const svg = document.querySelector('.rcpt .st svg')?.outerHTML;
      cleanup();
      return svg;
    };
    expect(await icon(unsent)).not.toBe(await icon(payment));
  });
});

describe('who was paid', () => {
  const open = async (over: object) => {
    const mine = { ...payment, ...over };
    server.use(
      http.get('*/v1/payments/accounts/:accountId/activity', () => HttpResponse.json({ data: [{ entryId: 'e1', direction: 'DEBIT', amount: sgd(25000), postedAt: '2026-12-15T12:44:00Z', reference: 'R1', payment: mine }], hasNext: false })),
      http.get('*/v1/payments/:paymentId/receipt', () => HttpResponse.json({ payment: mine, fromAccountId: '100-1' })),
    );
    const user = userEvent.setup();
    renderHub();
    await user.click(await screen.findByRole('button', { name: /250\.00/ }));
    await screen.findByRole('button', { name: 'See receipt' });
    return document.querySelector('.amtcard > div')!;
  };

  it('the details name the payee and, once, the kind of payment', async () => {
    const card = await open({ payeeName: 'SP Services', paymentType: 'SG_P2P' });
    expect(card.querySelector('b')).toHaveTextContent('SP Services');
    expect(card.children).toHaveLength(2);
  });

  it('without a payee the kind of payment stands alone, once', async () => {
    const card = await open({ payeeName: undefined, paymentType: 'SG_P2P' });
    expect(card.children).toHaveLength(1);
    expect(card.textContent).toBe('PayNow');
  });
});

describe('the payer note (D-115)', () => {
  it('is cut at 35 characters and shown as plain text on the entry only', async () => {
    expect(payerNoteOf('x'.repeat(80))).toHaveLength(35);
    const user = userEvent.setup();
    renderHub();
    await screen.findByText('Ben L***');
    await user.click(screen.getByRole('button', { name: /Tan W\*\*\* J\*\*\*/ }));
    expect(await screen.findByText('Money received')).toBeInTheDocument();
    expect(screen.getByText('<b>Dinner with the whole family tonight at eight</b>'.slice(0, 35))).toBeInTheDocument();
    expect(document.querySelector('dl b')).toBeNull();
  });
});

describe('ask for it back (D-113, D-105)', () => {
  async function openAsk() {
    const user = userEvent.setup();
    renderHub();
    await user.click(await screen.findByRole('button', { name: /Ben L\*\*\*/ }));
    await user.click(await screen.findByRole('button', { name: 'Ask for it back' }));
    return user;
  }

  it('sends the chosen reason once and shows the request as sent', async () => {
    const user = await openAsk();
    await user.click(await screen.findByRole('radio', { name: 'I paid the wrong amount' }));
    await user.click(screen.getByRole('button', { name: 'Send request' }));
    expect(await screen.findByRole('heading', { name: 'Request sent' })).toBeInTheDocument();
  });

  it('says the bank is asked only after the team has checked, and promises no alert', async () => {
    const user = await openAsk();
    await user.click(await screen.findByRole('button', { name: 'Send request' }));
    expect(await screen.findByText('We check it first, then ask their bank.')).toBeInTheDocument();
    expect(screen.queryByText(/We will tell you/)).not.toBeInTheDocument();
  });

  it('sends the optional note as evidence, at most 105 characters, and leaves it out when empty', async () => {
    const user = await openAsk();
    await user.click(await screen.findByRole('button', { name: 'Send request' }));
    await screen.findByRole('heading', { name: 'Request sent' });
    expect(sentBodies).toEqual([{ reason: 'MISTAKE' }]);

    const again = await openAsk();
    const box = await screen.findByLabelText('Tell us more (optional)');
    expect(box).toHaveAttribute('maxlength', '105');
    expect(screen.getByText('Their bank may read this.')).toBeInTheDocument();
    await again.type(box, '  I picked the wrong Ben from my list.  ');
    await again.click(screen.getByRole('button', { name: 'Send request' }));
    await waitFor(() => expect(sentBodies).toHaveLength(2));
    expect(sentBodies[1]).toEqual({ reason: 'MISTAKE', evidence: 'I picked the wrong Ben from my list.' });
  });

  it('refuses in neutral words that never name a cause', async () => {
    recall = () => HttpResponse.json({ type: 'about:blank', title: 'x', status: 422, code: 'RECALL_WINDOW_PASSED' }, { status: 422, headers: { 'Content-Type': 'application/problem+json' } });
    const user = await openAsk();
    await user.click(await screen.findByRole('button', { name: 'Send request' }));
    expect(await screen.findByText('We cannot ask for this one back')).toBeInTheDocument();
    expect(screen.getByText(/Nothing has changed/)).toBeInTheDocument();
    expect(screen.getByRole('alert').textContent).not.toMatch(/scam|fraud|risk|window|days|30/i);
    recall = () => HttpResponse.json({ recallId: 'rcl_1', status: 'REQUESTED' }, { status: 201 });
  });
});

describe('words and money', () => {
  it('signs money from integer minor units and groups by the bank day', () => {
    expect(signed(sgd(1234567), 'DEBIT')).toBe('−S$12,345.67');
    expect(signed(sgd(5000), 'CREDIT')).toBe('+S$50.00');
    const g = groupByDay(
      [
        { at: '2026-12-15T12:44:00Z', entry: { entryId: 'a', direction: 'DEBIT', amount: sgd(1) } },
        { at: '2026-12-14T12:44:00Z', entry: { entryId: 'b', direction: 'DEBIT', amount: sgd(1) } },
      ],
      new Date('2026-12-15T13:00:00Z'),
    );
    expect(g.map((x) => x.label)).toEqual(['Today', 'Yesterday']);
  });
});

describe('a request the team turned down', () => {
  async function openCase() {
    const user = userEvent.setup();
    renderHub();
    await user.click(await screen.findByRole('button', { name: /Ben L\*\*\*/ }));
    await user.click(await screen.findByRole('button', { name: 'Ask for it back' }));
    await user.click(await screen.findByRole('button', { name: 'Send request' }));
    await user.click(await screen.findByRole('button', { name: 'See your request' }));
  }

  it('says the team turned it down, that nothing was returned, and shows two steps with the time it was decided', async () => {
    caseBody = { recallId: 'rcl_1', status: 'REJECTED', requestedAt: '2026-12-16T01:00:00Z', decidedAt: '2026-12-16T03:30:00Z' };
    await openCase();
    expect(await screen.findByRole('heading', { name: 'We turned down your request' })).toBeInTheDocument();
    expect(screen.getByText('Nothing was returned. Contact us if you need help.')).toBeInTheDocument();
    const steps = screen.getAllByRole('listitem');
    expect(steps.map((li) => li.querySelector('b')?.textContent)).toEqual(['Request sent', 'Our team checked it']);
    expect(steps[1]?.textContent).toMatch(/\d/);
    expect(screen.queryByText('We ask their bank')).not.toBeInTheDocument();
  });

  it('keeps the old words when their bank is the one that said no', async () => {
    caseBody = { recallId: 'rcl_1', status: 'REFUSED', requestedAt: '2026-12-16T01:00:00Z', answeredAt: '2026-12-17T01:00:00Z' };
    await openCase();
    expect(await screen.findByRole('heading', { name: 'It could not be recalled' })).toBeInTheDocument();
    expect(screen.getByText('Nothing was returned.')).toBeInTheDocument();
  });
});

describe('a payment type the bank added by configuration (#682)', () => {
  const family = { ...payment, paymentType: 'SG_FAMILY_ALLOWANCE', paymentTypeName: 'Family allowance' };

  it('reads under the bank\'s name in Activity and on the receipt', () => {
    expect(methodLabel(parsePayment(family))).toBe('Family allowance');
    expect(methodLabel(parseReceipt({ payment: family, fromAccountId: '100-1' })?.payment)).toBe('Family allowance');
  });

  it('a type with no name from the bank reads as a plain payment, and a known one keeps the app\'s words', () => {
    expect(methodLabel(parsePayment({ ...payment, paymentType: 'SG_FAMILY_ALLOWANCE' }))).toBe('Payment');
    expect(methodLabel(parsePayment(payment))).toBe('PayNow');
  });
});

describe('a payment without a payee name', () => {
  it('reads as its type with the time alone, never as the text of the core', async () => {
    const { payeeName: _none, ...bill } = { ...payment, paymentType: 'SG_BILL' };
    server.use(
      http.get('*/v1/payments/accounts/:accountId/activity', () =>
        HttpResponse.json({ data: [{ entryId: 'e5', direction: 'DEBIT', amount: sgd(9215), postedAt: '2026-12-15T12:44:00Z', description: 'BILLPMT 0042', payment: bill }], hasNext: false }),
      ),
    );
    renderHub();
    const type = methodLabel(parsePayment(bill));
    const row = await screen.findByRole('button', { name: new RegExp(`^\\W*${type}`) });
    expect(row.querySelector('.t')?.textContent).toBe(type);
    expect(row.querySelector('.s')?.textContent).toMatch(/^\d{1,2}:\d{2}/);
    expect(screen.queryByText(/BILLPMT/)).not.toBeInTheDocument();
  });
});
