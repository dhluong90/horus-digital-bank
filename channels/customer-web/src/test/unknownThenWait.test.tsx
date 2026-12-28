import { cloneElement, type ReactElement } from 'react';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import type { Account, Payee } from '../api/types';
import { AskBack } from '../features/activity/Recall';
import { PayBill } from '../features/bills/PayBill';
import { DuplicateWarning } from '../features/duplicate/DuplicateWarning';
import { DirectDebits } from '../features/giro/DirectDebits';
import { Limits } from '../features/limits/Limits';
import { MoneyLock } from '../features/moneylock/MoneyLock';
import { PayAccount, Sending } from '../features/payacct/PayAccount';
import { Sent } from '../features/payacct/Sent';
import { Order } from '../features/overseas/Order';
import { Overseas } from '../features/overseas/Overseas';
import { Payees } from '../features/payees/Payees';
import { PayProxy } from '../features/paynow/PayProxy';
import { Receive } from '../features/paynow/Receive';
import { Booking } from '../features/schedule/Booking';
import { Upcoming } from '../features/schedule/Upcoming';
import { ConfirmItsYou, deliverToPayment } from '../features/stepup/ConfirmItsYou';
import { TransferFlow } from '../features/transfer/TransferFlow';

/*
 * The answer to a command is lost, the customer tries again, and that try is refused with a 429. The first try may have gone
 * through, so neither message may say that nothing happened (#642, #645), and every try carries the same key.
 */
const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const accounts: Account[] = [
  { accountId: 'a1', name: 'Everyday', maskedNumber: '0001', balance: sgd(500000), availableBalance: sgd(500000) },
  { accountId: 'a2', name: 'Savings', maskedNumber: '0002', balance: sgd(500000), availableBalance: sgd(500000) },
];
const payee = { payeeId: 'pye_1', name: 'Mei Lin', bankCode: 'DBSSSGSG', accountId: '1234567890', createdAt: '2026-12-01T00:00:00Z', newPayee: false } as unknown as Payee;
const proxyPayee = { payeeId: 'pye_2', name: 'Mei Lin', proxyType: 'MOBILE', proxyValue: '+6591234567', createdAt: '2026-12-01T00:00:00Z', newPayee: false } as unknown as Payee;
const mandate = (over: object) => ({ mandateId: 'mdt_1', accountId: 'a1', billerId: 'b1', billerName: 'City Water', requestedLimit: sgd(30000), requestedAt: '2026-12-01T00:00:00Z', requestExpiresAt: '2099-12-08T00:00:00Z', suspended: false, cancelling: false, recentDebits: [], ...over });
const firstPlan = { instructionId: 'sti_1', status: 'ACTIVE', paymentType: 'SG_BILL', fromAccountId: 'a1', amount: sgd(5000), payeeLabel: 'SUNRISE', frequency: 'MONTHLY', nextOccurrence: 3, nextRun: '2027-01-05', startDate: '2027-01-05' };

const later = (ms: number) => new Date(Date.now() + ms).toISOString();
const challenge = () => ({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 });
const problem = (status: number, code: string, headers: Record<string, string> = {}) =>
  HttpResponse.json({ status, code, title: 'Raw title', detail: status >= 500 ? 'Payments are busy. Nothing was sent.' : `Raw words ${code}` }, { status, headers: { 'Content-Type': 'application/problem+json', ...headers } });
const tooMany = () => problem(429, 'RATE_LIMITED', { 'Retry-After': '1' });

let plan = firstPlan;
let payees = [payee];
let limit: object = {};
let locks: object[] = [];
let mandates: object[] = [];
let verified = 0;
const reads = [
  http.get('*/v1/payments/fast-participants', () => HttpResponse.json({ data: [{ bankCode: 'DBSSSGSG', bankName: 'Other Bank', active: true }] })),
  http.get('*/v1/payments/payees', () => HttpResponse.json({ data: payees })),
  http.get('*/v1/payments/billers', () => HttpResponse.json({ data: [{ billerCode: 'SUNRISE', billerName: 'Sunrise Utilities', kind: 'UTILITY', referenceRegex: '^[0-9]{10}$' }] })),
  http.post(/\/billers\/SUNRISE:check-reference$/, () => new HttpResponse(null, { status: 204 })),
  http.post('*/v1/payments/proxy-lookups', () => HttpResponse.json({ lookupId: 'pxl_1', method: 'PAYNOW_MOBILE', proxyType: 'MOBILE', proxyValueMasked: '****4567', payeeNameMasked: 'Mei L***', onUs: false, status: 'PENDING', expiresAt: later(900_000), createdAt: later(0) })),
  http.get('*/v1/payments/proxy-registrations', () => HttpResponse.json({ registrations: [{ registrationId: 'reg_1', proxyType: 'MOBILE', maskedProxy: '****4567', accountId: 'a1' }] })),
  http.get('*/v1/payments/limits', () => HttpResponse.json({ limits: [limit] })),
  http.get('*/v1/payments/money-locks', () => HttpResponse.json({ locks })),
  http.get('*/v1/payments/money-locks/availability', () => HttpResponse.json({ accountId: 'a1', balance: sgd(500000), availableBalance: sgd(500000) })),
  http.get('*/v1/payments/money-locks/policy', () => HttpResponse.json({ unlockWaitHours: 48 })),
  http.get('*/v1/payments/direct-debits', () => HttpResponse.json({ directDebits: mandates })),
  http.get('*/v1/payments/scheduled', () => HttpResponse.json({ data: [], hasNext: false })),
  http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [plan] })),
  http.get('*/v1/payments/:id/receipt', () => HttpResponse.json({ payment: { paymentId: 'pmt_1', amount: sgd(1000), payeeName: 'Mei L***', status: 'COMPLETED', createdAt: later(0) }, fromAccountId: 'a1' })),
  http.post('*/v1/payments/step-ups', () => HttpResponse.json(challenge(), { status: 201 })),
  http.post('*/v1/payments/step-ups/sup_1/verify', () => HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: `sut_${++verified}` })),
];
const server = setupServer(...reads);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  localStorage.clear();
  cleanup();
  server.resetHandlers();
  vi.restoreAllMocks();
  plan = firstPlan;
  payees = [payee];
  limit = {};
  locks = [];
  mandates = [];
  verified = 0;
});

interface Seen {
  key: string | null;
  text: string;
}
/** Answers the command at `path` with each answer in turn, and keeps what was sent. */
function command(path: RegExp, answers: Array<() => Response>): Seen[] {
  const seen: Seen[] = [];
  server.use(
    http.all(path, async ({ request }) => {
      if (request.method === 'GET') return undefined;
      seen.push({ key: request.headers.get('Idempotency-Key'), text: `${request.headers.get('X-Step-Up-Token') ?? ''} ${await request.text()}` });
      return (answers[seen.length - 1] ?? (() => problem(503, 'SERVICE_UNAVAILABLE')))();
    }),
  );
  return seen;
}
const lost = () => HttpResponse.error();

let shown: { ui: ReactElement; client: QueryClient; view: ReturnType<typeof render> };
const show = (ui: ReactElement, client = new QueryClient({ defaultOptions: { queries: { retry: false } } })) => {
  shown = { ui, client, view: render(<QueryClientProvider client={client}>{ui}</QueryClientProvider>) };
};
/** The app comes back into focus: everything is read again, and the bank has moved on in the meantime. */
const readAgain = async () => {
  plan = { ...plan, nextRun: '2027-02-05' };
  payees = [{ ...payee, name: 'M Lin' }];
  limit = { ...limit, limit: sgd(180000), used: sgd(100) };
  mandates = mandates.map((m) => ({ ...m, requestedLimit: sgd(40000) }));
  const { ui, client, view } = shown;
  const next = (ui.props as { accounts?: Account[] }).accounts ? cloneElement(ui, { accounts: [...accounts].reverse() } as object) : ui;
  await act(async () => {
    view.rerender(<QueryClientProvider client={client}>{next}</QueryClientProvider>);
    await client.refetchQueries();
  });
};
/** The accounts are read again and the list has changed. */
const relist = async (next: Account[]) => {
  const { ui, client, view } = shown;
  await act(async () => view.rerender(<QueryClientProvider client={client}>{cloneElement(ui, { accounts: next } as object)}</QueryClientProvider>));
};
const offline = () => vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
/** The last match: a confirmation sheet sits after the row that opened it, sometimes with the same words. */
const button = (name: string | RegExp) => screen.getAllByRole('button', { name }).at(-1) as HTMLElement;
const press = async (name: string | RegExp) => {
  await screen.findAllByRole('button', { name });
  await userEvent.click(button(name));
};
const digits = async (text: string) => {
  for (const d of text) await userEvent.click(await screen.findByRole('button', { name: d }));
};
const enterCode = async () => {
  await userEvent.type(await screen.findByLabelText('Code'), '246810');
  await press('Confirm');
};
const nothing = () => undefined;

const FALSE_CLAIM = /nothing (was|has|is)|not (been )?(sent|moved|changed|saved)|no money/i;

interface Case {
  screen: string;
  path: RegExp;
  start: () => Promise<void>;
  /** The button that sends it, and sends it again. */
  send: string | RegExp;
  /** The retry has its own words. */
  retry?: string;
  /** The first send happens inside `start` (the code sheet), and `send` is only the retry. */
  sentByStart?: boolean;
  /** Where the customer is told to look before starting over. */
  look?: string;
}

const PAYMENT = /\/v1\/payments$/;
const cases: Case[] = [
  { screen: 'move money', path: PAYMENT, look: 'Check Activity', send: 'Move S$5.00', retry: 'Try again', start: async () => { show(<TransferFlow accounts={accounts} onExit={nothing} />); await press('Continue'); await digits('5'); await press('Review'); } },
  { screen: 'pay an account', path: PAYMENT, look: 'Check Activity', send: /^Send S\$5/, retry: 'Try again', start: async () => { show(<PayAccount accounts={accounts} payee={payee} onExit={nothing} onUpcoming={nothing} />); await digits('5'); await press('Review'); } },
  { screen: 'pay with PayNow', path: PAYMENT, look: 'Check Activity', send: /^(Send|Pay) S\$5/, retry: 'Try again', start: async () => { show(<PayProxy mode="proxy" accounts={accounts} payee={proxyPayee} onExit={nothing} />); await press('Continue'); await digits('5'); await press('Review'); } },
  { screen: 'pay a bill', path: PAYMENT, look: 'Check Activity', send: 'Pay S$5.00', retry: 'Try again', start: async () => { show(<PayBill accounts={accounts} onExit={nothing} onUpcoming={nothing} />); await press(/Sunrise/); await userEvent.type(await screen.findByLabelText('Account number'), '4821009317'); await press('Continue'); await digits('5'); await press('Review'); } },
  { screen: 'answer the repeat warning', path: /duplicate-answer$/, send: "Don't send it again", start: async () => { show(<DuplicateWarning paymentId="pmt_1" earlier={{ payeeNameMasked: 'Mei L***', amount: sgd(500), createdAt: later(-60_000) }} amount={sgd(500)} name="Mei Lin" onAnswered={nothing} />); } },
  { screen: 'ask for a payment back', path: /\/recall$/, send: 'Send request', start: async () => { show(<AskBack paymentId="pmt_1" onBack={nothing} onSent={nothing} onExisting={nothing} />); } },
  { screen: 'skip a scheduled payment', path: /:skip$/, send: 'Skip this payment', start: async () => { show(<Upcoming accounts={accounts} onPayAccount={nothing} onPayBill={nothing} onExit={nothing} />); await press(/S\$50\.00/); await press(/^Skip/); } },
  { screen: 'stop a scheduled plan', path: /:stop$/, send: 'Stop payments', start: async () => { show(<Upcoming accounts={accounts} onPayAccount={nothing} onPayBill={nothing} onExit={nothing} />); await press(/S\$50\.00/); await press(/^Stop/); } },
  { screen: 'lower the amount of a plan', path: /:change-amount$/, send: 'Save', start: async () => { show(<Upcoming accounts={accounts} onPayAccount={nothing} onPayBill={nothing} onExit={nothing} />); await press(/S\$50\.00/); await press(/^Change the amount/); await userEvent.keyboard('{Backspace}'); } },
  { screen: 'lower a limit', path: /:set$/, send: 'Save limit', start: async () => { limit = { limitType: 'SG_P2P', currency: 'SGD', bankMaximum: sgd(500000), limit: sgd(200000), used: sgd(0) }; show(<Limits onExit={nothing} />); await press(/PayNow/); await digits('150'); } },
  { screen: 'lock money', path: /\/money-locks$/, send: 'Lock S$5.00', start: async () => { show(<MoneyLock accounts={accounts} onExit={nothing} />); await press('Lock money'); await digits('5'); } },
  { screen: 'keep money locked', path: /:cancel-unlock$/, send: 'Keep it locked', start: async () => { locks = [{ lockId: 'lck_1', accountId: 'a1', amount: sgd(300000), status: 'UNLOCKING', lockedAt: later(-1000), unlockAt: later(86_400_000), balance: sgd(500000), availableBalance: sgd(200000) }]; show(<MoneyLock accounts={accounts} onExit={nothing} />); } },
  { screen: 'decline a direct debit', path: /:reject$/, send: 'Try again', sentByStart: true, start: async () => { mandates = [mandate({ status: 'PENDING_APPROVAL' })]; show(<DirectDebits accounts={accounts} onExit={nothing} />); await press(/City Water/); await press('Decline'); } },
  { screen: 'approve a direct debit', path: /:approve$/, send: 'Try again', sentByStart: true, start: async () => { mandates = [mandate({ status: 'PENDING_APPROVAL' })]; show(<DirectDebits accounts={accounts} onExit={nothing} />); await press(/City Water/); await press('Approve'); await enterCode(); } },
  { screen: 'cancel a direct debit', path: /:cancel$/, send: 'Try again', sentByStart: true, start: async () => { mandates = [mandate({ status: 'ACTIVE', perDebitLimit: sgd(30000), decidedAt: later(-1000) })]; show(<DirectDebits accounts={accounts} onExit={nothing} />); await press(/City Water/); await press('Cancel direct debit'); await press('Cancel with Face ID'); await enterCode(); } },
  { screen: 'rename a payee', path: /:rename$/, send: 'Save name', start: async () => { show(<Payees onPay={nothing} onSubview={nothing} />); await press(/Mei Lin/); await press('Rename'); await userEvent.type(await screen.findByRole('textbox'), ' Tan'); } },
  { screen: 'delete a payee', path: /\/payees\/pye_1$/, send: 'Try again', sentByStart: true, start: async () => { show(<Payees onPay={nothing} onSubview={nothing} />); await press(/Mei Lin/); await press('Delete payee'); await press('Delete'); } },
  { screen: 'save a payee after paying', path: /\/payees$/, send: /^Save Mei/, start: async () => { show(<Sent amount={sgd(500)} name="Mei Lin" rows={[]} onDone={nothing} save={{ label: 'Mei Lin', input: { name: 'Mei Lin', bankCode: 'DBSSSGSG', accountNumber: '1234567890' }, binding: {} }} />); } },
  { screen: 'remove a PayNow link', path: /\/proxy-registrations\/reg_1$/, send: 'Remove link', start: async () => { show(<Receive accounts={accounts} onExit={nothing} />); await press('Remove link'); await screen.findByText('Remove this link?'); } },
  { screen: 'link a number for PayNow', path: /\/proxy-registrations$/, send: 'Try again', sentByStart: true, start: async () => { show(<Receive accounts={accounts} onExit={nothing} />); await userEvent.type(await screen.findByRole('textbox'), '91234567'); await press(/^Link/); await enterCode(); } },
];

describe('an answer that never came, then too many tries', () => {
  it.each(cases)('$screen: neither message says nothing happened, and every try has the same key', async (c) => {
    const seen = command(c.path, [lost, tooMany]);
    const again = c.retry ?? c.send;
    await c.start();
    if (!c.sentByStart) await press(c.send);

    await screen.findByText(/We did not get an answer/);
    expect(screen.getByRole('alert')).toHaveTextContent('We do not know yet');
    expect(screen.getByRole('alert')).not.toHaveTextContent(FALSE_CLAIM);
    if (c.look) expect(screen.getByRole('alert')).toHaveTextContent(c.look);

    await press(again);
    await screen.findByText(/Too many tries/);
    const wait = screen.getByRole('alert');
    expect(wait).toHaveTextContent('Wait 1 second, then try again.');
    expect(wait).not.toHaveTextContent(FALSE_CLAIM);
    if (c.look) expect(wait).toHaveTextContent(c.look);
    expect(button(again)).toBeDisabled();

    // When the button is back, the line no longer tells the customer to wait.
    await waitFor(() => expect(button(again)).toBeEnabled(), { timeout: 3000 });
    expect(screen.getByRole('alert')).toHaveTextContent('You can try again now.');
    expect(screen.getByRole('alert')).not.toHaveTextContent(/Wait \d/);

    expect(seen).toHaveLength(2);
    expect(seen[0]?.key).toBeTruthy();
    expect(seen[1]).toEqual(seen[0]);
  });

  it.each(cases)('$screen: everything read again in between changes neither the request nor its key', async (c) => {
    const seen = command(c.path, [lost, tooMany]);
    await c.start();
    if (!c.sentByStart) await press(c.send);
    await screen.findByText(/We did not get an answer/);
    await readAgain();
    await press(c.retry ?? c.send);
    await waitFor(() => expect(seen).toHaveLength(2));
    expect(seen[0]?.key).toBeTruthy();
    expect(seen[1]).toEqual(seen[0]);
  });

  it('a 503 is not proof that nothing was sent, whatever its text says', async () => {
    const seen = command(PAYMENT, [() => problem(503, 'SERVICE_UNAVAILABLE'), () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' }, { status: 202 })]);
    server.use(http.get('*/v1/payments/pmt_1', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' })));
    show(<PayAccount accounts={accounts} payee={payee} onExit={nothing} onUpcoming={nothing} />);
    await digits('5');
    await press('Review');
    await press(/^Send S\$5/);
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('We did not get an answer. We do not know yet if this was sent. Trying again here is safe. Check Activity before you start a new payment.');
    await press('Try again');
    await waitFor(() => expect(seen).toHaveLength(2));
    expect(seen[1]).toEqual(seen[0]);
  });

  it.each(cases.filter((c) => ['pay an account', 'pay with PayNow', 'pay a bill', 'lock money'].includes(c.screen)))('$screen: an account that is no longer listed is not swapped for another', async (c) => {
    const seen = command(c.path, [lost, tooMany]);
    await c.start();
    await press(c.send);
    await screen.findByText(/We did not get an answer/);
    await relist([accounts[1] as Account]);
    await press(c.retry ?? c.send);
    await waitFor(() => expect(seen).toHaveLength(2));
    expect(seen[0]?.text).toContain('"a1"');
    expect(seen[1]).toEqual(seen[0]);
  });

  it.each([
    ['listed in another order', [...accounts].reverse()],
    ['no longer listed', [accounts[1] as Account]],
  ])('pay abroad: an account %s between two tries changes neither the request nor its key', async (_, next) => {
    server.use(
      http.get('*/v1/payments/overseas/corridors', () => HttpResponse.json({ data: [{ country: 'US', name: 'United States', currency: 'USD', routes: [{ route: 'SWIFT', purposeRequired: false, purposes: [], beneficiaryFields: ['NAME'], identifierMethods: [] }] }] })),
      http.post('*/v1/payments/fx-quotes', () =>
        HttpResponse.json({ quoteId: 'fxq_1', paymentType: 'SG_SWIFT_OUT', country: 'US', creditAmount: { currency: 'USD', amountMinor: 500 }, convertedAmount: sgd(671), rate: '1.3412', displayRate: { baseCurrency: 'USD', quoteCurrency: 'SGD', value: '1.3412' }, feeOptions: [{ chargeBearer: 'SHA', fee: sgd(1500), total: sgd(2171), estimate: false }], quotedAt: later(0), expiresAt: later(120_000) }),
      ),
    );
    server.use(http.get('*/v1/payments/requests/:key', () => HttpResponse.json({ state: 'NONE' })));
    const seen = command(PAYMENT, [lost, lost]);
    show(<Overseas accounts={accounts} onExit={nothing} onActivity={nothing} />);
    await press(/United States/);
    await userEvent.type(await screen.findByLabelText('Full name, as on their account'), 'Maria Gonzalez');
    await press('Continue');
    await digits('5');
    await press('Get my rate');
    await press('Continue');
    await screen.findByText('We are checking your payment');
    await relist(next);
    await waitFor(() => expect(seen).toHaveLength(2), { timeout: 4000 });
    expect(seen[0]?.text).toContain('"a1"');
    expect(seen[0]?.key).toBeTruthy();
    expect(seen[1]).toEqual(seen[0]);
  });
});

describe('leaving the code sheet', () => {
  const needsCode = () => problem(403, 'STEP_UP_REQUIRED');
  const waiting = (over: object = {}) => () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING_AUTH', type: 'SG_FAST_ACCOUNT', amount: sgd(500), createdAt: later(0), ...over });
  const signed = /\/pmt_1\/step-up$/;
  /** Every screen that opens the sheet, up to the open sheet, and the command the code allows. */
  const sheets: Array<{ screen: string; path: RegExp; open: () => Promise<void> }> = [
    { screen: 'a payment to a new payee', path: signed, open: async () => { server.use(http.post(PAYMENT, () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' }, { status: 202 })), http.get('*/v1/payments/pmt_1', waiting())); show(<PayAccount accounts={accounts} payee={{ ...payee, newPayee: true }} onExit={nothing} onUpcoming={nothing} />); await digits('5'); await press('Review'); await press(/^Send S\$5/); } },
    { screen: 'a payment the bank wants approved', path: signed, open: async () => { server.use(http.get('*/v1/payments/pmt_1', waiting({ authentication: { kind: 'SIGNING' } }))); show(<Sending paymentId="pmt_1" amount={sgd(500)} name="Mei Lin" rows={[]} onReject={nothing} onExit={nothing} />); } },
    { screen: 'a scheduled payment', path: signed, open: async () => { server.use(http.get('*/v1/payments/pmt_1', waiting())); show(<Booking paymentId="pmt_1" amount={sgd(500)} who="Mei Lin" rows={[]} onBooked={nothing} onReject={nothing} onSeeUpcoming={nothing} onExit={nothing} />); } },
    { screen: 'a payment abroad', path: signed, open: async () => { server.use(http.get('*/v1/payments/pmt_1', waiting({ creditor: { country: 'US', nameMasked: 'M*** G***', caseVersion: 'v1' } }))); show(<Order paymentId="pmt_1" route="SWIFT" debit={sgd(500)} onNewRate={nothing} onTrack={nothing} onExit={nothing} />); await press('Confirm and pay'); } },
    { screen: 'a direct debit', path: /:approve$/, open: async () => { mandates = [mandate({ status: 'PENDING_APPROVAL' })]; show(<DirectDebits accounts={accounts} onExit={nothing} />); await press(/City Water/); await press('Approve'); } },
    { screen: 'a higher limit', path: /:set$/, open: async () => { command(/:set$/, [needsCode]); limit = { limitType: 'SG_P2P', currency: 'SGD', bankMaximum: sgd(500000), limit: sgd(200000), used: sgd(0) }; show(<Limits onExit={nothing} />); await press(/PayNow/); await digits('3000'); await press('Save limit'); } },
    { screen: 'unlocking money', path: /:request-unlock$|:unlock$/, open: async () => { locks = [{ lockId: 'lck_1', accountId: 'a1', amount: sgd(300000), status: 'LOCKED', lockedAt: later(-1000), balance: sgd(500000), availableBalance: sgd(200000) }]; show(<MoneyLock accounts={accounts} onExit={nothing} />); await press('Unlock money'); } },
    { screen: 'a PayNow link', path: /\/proxy-registrations$/, open: async () => { show(<Receive accounts={accounts} onExit={nothing} />); await userEvent.type(await screen.findByRole('textbox'), '91234567'); await press(/^Link/); } },
    { screen: 'a payee being renamed', path: /:rename$/, open: async () => { command(/:rename$/, [needsCode]); show(<Payees onPay={nothing} onSubview={nothing} />); await press(/Mei Lin/); await press('Rename'); await userEvent.type(await screen.findByRole('textbox'), ' Tan'); await press('Save name'); } },
    { screen: 'a payee saved after paying', path: /\/payees$/, open: async () => { command(/\/payees$/, [needsCode]); show(<Sent amount={sgd(500)} name="Mei Lin" rows={[]} onDone={nothing} save={{ label: 'Mei Lin', input: { name: 'Mei Lin', bankCode: 'DBSSSGSG', accountNumber: '1234567890' }, binding: {} }} />); await press(/^Save Mei/); } },
  ];
  /** Holds the answer to the code until it is let go. */
  const heldCheck = () => {
    let letGo: () => void = nothing;
    const held = new Promise<void>((r) => (letGo = r));
    let asked = 0;
    let answered = 0;
    server.use(
      http.post('*/v1/payments/step-ups/sup_1/verify', async () => {
        asked++;
        await held;
        answered++;
        return HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: 'sut_held' });
      }),
    );
    return { asked: () => asked, answer: async () => { letGo(); await waitFor(() => expect(answered).toBe(1)); await act(() => new Promise((r) => setTimeout(r, 100))); } };
  };

  it.each(sheets)('$screen: Cancel while the code is checked sends nothing afterwards', async ({ path, open }) => {
    await open();
    await screen.findByLabelText('Code');
    const seen = command(path, []);
    const check = heldCheck();
    await enterCode();
    await waitFor(() => expect(check.asked()).toBe(1));
    await press('Cancel');
    await check.answer();
    expect(seen).toHaveLength(0);
    expect(JSON.stringify(shown.client.getMutationCache().getAll().map((m) => m.state))).not.toContain('sut_held');
  });

  it.each(sheets)('$screen: without Cancel the same steps do send it', async ({ path, open }) => {
    await open();
    await screen.findByLabelText('Code');
    const seen = command(path, []);
    const check = heldCheck();
    await enterCode();
    await waitFor(() => expect(check.asked()).toBe(1));
    await check.answer();
    await waitFor(() => expect(seen).toHaveLength(1));
    expect(seen[0]?.text).toContain('sut_held');
  });

  it.each(sheets)('$screen: once it has left, the way out does not say cancel', async ({ path, open }) => {
    await open();
    await screen.findByLabelText('Code');
    let left = false;
    let end: () => void = nothing;
    const held = new Promise<void>((r) => (end = r));
    server.use(http.all(path, async () => { left = true; await held; return problem(503, 'SERVICE_UNAVAILABLE'); }));
    try {
      await enterCode();
      await waitFor(() => expect(left).toBe(true));
      expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
      await press('Close');
      expect(document.body.textContent).not.toMatch(/cancelled|not sent|nothing (was|has)/i);
    } finally {
      end();
    }
  });

  it('Cancel during Face ID does not even check the proof', async () => {
    let scanned: (c: unknown) => void = nothing;
    Object.defineProperty(navigator, 'credentials', { configurable: true, value: { get: () => new Promise((r) => (scanned = r)) } });
    try {
      server.use(http.post('*/v1/payments/step-ups', () => HttpResponse.json({ ...challenge(), method: 'PASSKEY', methodData: { nonce: 'AAAA' } }, { status: 201 })));
      const check = heldCheck();
      const seen = command(signed, []);
      show(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{}} doing="payment" cover={{ amount: { currency: 'SGD', amountMinor: 2000 }, to: 'Mei Lin' }} onToken={(token, key, left) => deliverToPayment('pmt_1', token, key, left)} onCancel={nothing} />);
      await press('Use Face ID');
      await press('Cancel');
      const bytes = new ArrayBuffer(4);
      await act(async () => {
        scanned({ id: 'cred', response: { clientDataJSON: bytes, authenticatorData: bytes, signature: bytes } });
        await new Promise((r) => setTimeout(r, 100));
      });
      expect(check.asked()).toBe(0);
      expect(seen).toHaveLength(0);
    } finally {
      Reflect.deleteProperty(navigator, 'credentials');
    }
  });
});

describe('the code sheet, after the code was accepted', () => {
  const sheet = (run: (token: string, key: string) => Promise<void>) => show(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{}} doing="payment" cover={{ amount: { currency: 'SGD', amountMinor: 2000 }, to: 'Mei Lin' }} onToken={run} onCancel={nothing} />);

  it('sends only the payment again after a wait, with the same confirmation and key', async () => {
    const seen = command(/\/pmt_1\/step-up$/, [tooMany, () => new HttpResponse(null, { status: 202 })]);
    let done = false;
    sheet(async (token, key) => { await deliverToPayment('pmt_1', token, key); done = true; });
    await enterCode();
    expect(await screen.findByRole('alert')).toHaveTextContent('Too many tries');
    expect(screen.getByRole('alert')).toHaveTextContent('This try did not go through. Wait 1 second, then try again.');
    expect(screen.queryByLabelText('Code')).toBeNull();
    const again = screen.getByRole('button', { name: 'Try again' });
    expect(again).toBeDisabled();
    await waitFor(() => expect(again).toBeEnabled(), { timeout: 3000 });
    await userEvent.click(again);
    await waitFor(() => expect(done).toBe(true));
    expect(verified).toBe(1);
    expect(seen).toHaveLength(2);
    expect(seen[1]).toEqual(seen[0]);
  });

  it('asks for a new confirmation when the first one ran out during the wait', async () => {
    const seen = command(/\/pmt_1\/step-up$/, [tooMany, () => problem(422, 'STEP_UP_INVALID'), () => new HttpResponse(null, { status: 202 })]);
    let done = false;
    sheet(async (token, key) => { await deliverToPayment('pmt_1', token, key); done = true; });
    await enterCode();
    const again = await screen.findByRole('button', { name: 'Try again' });
    await waitFor(() => expect(again).toBeEnabled(), { timeout: 3000 });
    await userEvent.click(again);
    await press('Start again');
    await enterCode();
    await waitFor(() => expect(done).toBe(true));
    expect(seen[0]?.text).toContain('sut_1');
    expect(seen[1]).toEqual(seen[0]);
    expect(seen[2]?.text).toContain('sut_2');
    expect(seen[2]?.key).not.toBe(seen[0]?.key);
  });

  it('stops after five tries when the payment is not ready to be signed', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      const seen = command(/\/pmt_1\/step-up$/, Array.from({ length: 30 }, () => () => problem(409, 'PAYMENT_NOT_PENDING')));
      const ended = deliverToPayment('pmt_1', 'sut_1', 'key_1').then(() => 'sent', () => 'gave up');
      await vi.advanceTimersByTimeAsync(60_000);
      expect(await ended).toBe('gave up');
      expect(seen).toHaveLength(5);
      expect(new Set(seen.map((s) => s.key))).toEqual(new Set(['key_1']));
    } finally {
      vi.useRealTimers();
    }
  });

  it('an unknown result then a wait never says nothing was sent', async () => {
    const seen = command(/\/pmt_1\/step-up$/, [lost, tooMany]);
    sheet((token, key) => deliverToPayment('pmt_1', token, key));
    await enterCode();
    expect(await screen.findByRole('alert')).toHaveTextContent('We do not know yet if this was sent.');
    await press('Try again');
    await screen.findByText('Too many tries');
    expect(screen.getByRole('alert')).not.toHaveTextContent(FALSE_CLAIM);
    expect(screen.getByRole('alert')).toHaveTextContent('Check Activity');
    expect(seen[1]).toEqual(seen[0]);
  });

  it('no longer asks for the confirmation it has, and its way out does not say cancel', async () => {
    command(/\/pmt_1\/step-up$/, [lost]);
    sheet((token, key) => deliverToPayment('pmt_1', token, key));
    await screen.findByLabelText('Code');
    expect(screen.getByText('Confirm it’s you to continue.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Cancel' })).toBeInTheDocument();
    await enterCode();
    await screen.findByRole('button', { name: 'Try again' });
    expect(screen.queryByText('Confirm it’s you to continue.')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Close' })).toBeInTheDocument();
  });

  it('stops sending when the customer leaves', async () => {
    const seen = command(/\/pmt_1\/step-up$/, Array.from({ length: 30 }, () => () => problem(409, 'PAYMENT_NOT_PENDING')));
    show(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{}} doing="payment" cover={{ amount: { currency: 'SGD', amountMinor: 2000 }, to: 'Mei Lin' }} onToken={(token, key, left) => deliverToPayment('pmt_1', token, key, left)} onCancel={nothing} />);
    await enterCode();
    await waitFor(() => expect(seen).toHaveLength(1));
    shown.view.unmount();
    await new Promise((r) => setTimeout(r, 1500));
    expect(seen).toHaveLength(1);
  });
});

describe('a new payee whose payment ended before it was confirmed', () => {
  const start = async () => {
    server.use(
      http.post('*/v1/payments', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' }, { status: 202 })),
      http.get('*/v1/payments/pmt_1', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'REJECTED', amount: sgd(500), reasonCode: 'HUB_REJECTED', createdAt: later(0) })),
    );
    show(<PayAccount accounts={accounts} payee={{ ...payee, newPayee: true }} onExit={nothing} onUpcoming={nothing} />);
    await digits('5');
    await press('Review');
    await press(/^Send S\$5/);
  };

  it('shows how it ended when the confirmation is not taken', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      const seen = command(/\/pmt_1\/step-up$/, Array.from({ length: 30 }, () => () => problem(409, 'PAYMENT_NOT_PENDING')));
      await start();
      await enterCode();
      await act(() => vi.advanceTimersByTimeAsync(25_000));
      await screen.findByText('The receiving bank did not accept it');
      expect(seen).toHaveLength(5);
    } finally {
      vi.useRealTimers();
    }
  });

  it('shows how it ended when there is nothing left to confirm', async () => {
    server.use(http.post('*/v1/payments/step-ups', () => problem(409, 'PAYMENT_NOT_PENDING')));
    await start();
    await screen.findByText('The receiving bank did not accept it', {}, { timeout: 3500 });
  });
});

describe('skipping one payment of a plan', () => {
  const upcoming = <Upcoming accounts={accounts} onPayAccount={nothing} onPayBill={nothing} onExit={nothing} />;
  const openSkip = async () => {
    await press(/S\$50\.00/);
    await press(/^Skip/);
  };
  const skipped = () => HttpResponse.json({ ...plan, nextOccurrence: 4, nextRun: '2027-02-05', cancelledOccurrence: 3 });
  // The dates name their year only when it is not this one.
  beforeEach(() => void vi.useFakeTimers({ now: new Date('2026-12-28T03:00:00Z'), toFake: ['Date'] }));
  afterEach(() => void vi.useRealTimers());

  it('keeps its date and key when the plan moves on after a try with no answer', async () => {
    const seen = command(/:skip$/, [lost, skipped]);
    show(upcoming);
    await openSkip();
    await press('Skip this payment');
    await screen.findByText(/We did not get an answer/);
    await readAgain();
    expect(screen.getByRole('dialog')).toHaveTextContent('Skip Tue, 5 Jan 2027?');
    await press('Skip this payment');
    await screen.findByText('Skipped. Next payment Fri, 5 Feb 2027.');
    expect(seen).toHaveLength(2);
    expect(seen[1]).toEqual(seen[0]);
    expect(JSON.parse(seen[0]?.text ?? '')).toEqual({ occurrence: 3 });
  });

  it.each([['nothing was tried yet', []], ['the bank refused the try', [() => problem(409, 'STATE_CONFLICT')]]] as Array<[string, Array<() => Response>]>)('closes when the plan moves on and %s', async (_, answers) => {
    const seen = command(/:skip$/, answers);
    show(upcoming);
    await openSkip();
    if (answers.length) {
      await press('Skip this payment');
      await screen.findByText(/This payment has changed/);
    }
    await readAgain();
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('The next payment is now Fri, 5 Feb 2027.');
    expect(seen).toHaveLength(answers.length);
  });

  it('closes when the plan moves on and the date on the sheet has come, even after a try with no answer', async () => {
    plan = { ...plan, nextRun: new Date(Date.now() + 8 * 3_600_000).toISOString().slice(0, 10) };
    const seen = command(/:skip$/, [lost]);
    show(upcoming);
    await openSkip();
    await press('Skip this payment');
    await screen.findByText(/We did not get an answer/);
    await readAgain();
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByRole('status')).toHaveTextContent('Check Activity to see if it was paid. The next payment is now Fri, 5 Feb 2027.');
    expect(seen).toHaveLength(1);
  });

  it('keeps the key for the same date when it is opened again, and takes a new one for the next date', async () => {
    const seen = command(/:skip$/, [lost, lost, lost, lost]);
    show(upcoming);
    await openSkip();
    await press('Skip this payment');
    await screen.findByText(/We did not get an answer/);
    await press('Keep it');
    await press(/^Skip/);
    await press('Skip this payment');
    await waitFor(() => expect(seen).toHaveLength(2));
    // Out of the whole journey and back in.
    const { client, view } = shown;
    view.unmount();
    show(upcoming, client);
    await openSkip();
    await press('Skip this payment');
    await waitFor(() => expect(seen).toHaveLength(3));
    expect(new Set(seen.map((s) => s.key)).size).toBe(1);
    await screen.findByText(/We did not get an answer/);
    await press('Keep it');
    await readAgain();
    await press('Skip Fri, 5 Feb 2027');
    await press('Skip this payment');
    await waitFor(() => expect(seen).toHaveLength(4));
    expect(seen[3]?.key).not.toBe(seen[0]?.key);
  });
});

describe('a screen opened again after a try with no answer', () => {
  const toReview: Record<string, Case> = Object.fromEntries(cases.map((c) => [c.screen, c]));
  it.each(['move money', 'pay an account', 'pay with PayNow', 'pay a bill'])('%s: a try while offline speaks only about itself', async (name) => {
    const c = toReview[name] as Case;
    command(c.path, [lost]);
    await c.start();
    await press(c.send);
    await screen.findByText(/We did not get an answer/);
    await press('Back');
    await press('Review');
    offline();
    await press(c.send);
    const alert = await screen.findByText(/No internet connection/);
    expect(alert).toHaveTextContent('This try was not sent. Connect, then try again.');
    expect(alert).not.toHaveTextContent(/nothing was/i);
  });

  it('approve a direct debit: a wrong code speaks only about this try', async () => {
    command(/:approve$/, [() => problem(504, 'MANDATE_RESULT_UNKNOWN')]);
    await toReview['approve a direct debit']?.start();
    await press('Back');
    server.use(http.post('*/v1/payments/step-ups/sup_1/verify', () => problem(422, 'STEP_UP_PROOF_INVALID')));
    await press('Approve');
    await enterCode();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('That did not match');
    expect(alert).toHaveTextContent('This try was not sent. Try again.');
  });
});

describe('a direct debit limit', () => {
  it('lowered again after another change is a new request', async () => {
    mandates = [mandate({ status: 'ACTIVE', requestedLimit: sgd(50000), perDebitLimit: sgd(30000), decidedAt: later(-1000) })];
    const set = (minor: number) => () => { mandates = [{ ...mandates[0], perDebitLimit: sgd(minor) }]; return HttpResponse.json(mandates[0] as object); };
    const seen = command(/:set-limit$/, [lost, set(20000), set(10000)]);
    const lower = async (to: string) => {
      await press('Change the most each time');
      for (let i = 0; i < 6; i++) await press('Back');
      await digits(to);
      await press(/^Save/);
    };
    show(<DirectDebits accounts={accounts} onExit={nothing} />);
    await press(/City Water/);
    await lower('100');
    await screen.findByText(/We did not get an answer/);
    await press('Back');
    await lower('200');
    await screen.findByText('S$200.00');
    await lower('100');
    await waitFor(() => expect(seen).toHaveLength(3));
    expect(new Set(seen.map((s) => s.key)).size).toBe(3);
  });
});
