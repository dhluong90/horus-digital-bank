import type { ReactElement } from 'react';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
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
import { PayAccount } from '../features/payacct/PayAccount';
import { Sent } from '../features/payacct/Sent';
import { Payees } from '../features/payees/Payees';
import { PayProxy } from '../features/paynow/PayProxy';
import { Receive } from '../features/paynow/Receive';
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
const plan = { instructionId: 'sti_1', status: 'ACTIVE', paymentType: 'SG_BILL', fromAccountId: 'a1', amount: sgd(5000), payeeLabel: 'SUNRISE', frequency: 'MONTHLY', nextRun: '2027-01-05', startDate: '2027-01-05' };

const later = (ms: number) => new Date(Date.now() + ms).toISOString();
const challenge = () => ({ challengeId: 'sup_1', action: 'X', method: 'SMS_OTP', status: 'PENDING', expiresAt: later(300_000), attemptsRemaining: 3 });
const problem = (status: number, code: string, headers: Record<string, string> = {}) =>
  HttpResponse.json({ status, code, title: 'Raw title', detail: status >= 500 ? 'Payments are busy. Nothing was sent.' : `Raw words ${code}` }, { status, headers: { 'Content-Type': 'application/problem+json', ...headers } });
const tooMany = () => problem(429, 'RATE_LIMITED', { 'Retry-After': '1' });

let limit: object;
let locks: object[];
let mandates: object[];
let verified = 0;
const reads = [
  http.get('*/v1/payments/fast-participants', () => HttpResponse.json({ data: [{ bankCode: 'DBSSSGSG', bankName: 'Other Bank', active: true }] })),
  http.get('*/v1/payments/payees', () => HttpResponse.json({ data: [payee] })),
  http.get('*/v1/payments/billers', () => HttpResponse.json({ data: [{ billerCode: 'SUNRISE', billerName: 'Sunrise Utilities', kind: 'UTILITY', referenceRegex: '^[0-9]{10}$' }] })),
  http.post(/\/billers\/SUNRISE:check-reference$/, () => new HttpResponse(null, { status: 204 })),
  http.post('*/v1/payments/proxy-lookups', () => HttpResponse.json({ lookupId: 'pxl_1', method: 'PAYNOW_MOBILE', proxyType: 'MOBILE', proxyValueMasked: '****4567', payeeNameMasked: 'Mei L***', onUs: false, status: 'PENDING', expiresAt: later(900_000), createdAt: later(0) })),
  http.get('*/v1/payments/proxy-registrations', () => HttpResponse.json({ registrations: [{ registrationId: 'reg_1', proxyType: 'MOBILE', maskedProxy: '****4567', accountId: 'a1' }] })),
  http.get('*/v1/payments/limits', () => HttpResponse.json({ limits: [limit] })),
  http.get('*/v1/payments/money-locks', () => HttpResponse.json({ locks })),
  http.get('*/v1/payments/money-locks/availability', () => HttpResponse.json({ accountId: 'a1', balance: sgd(500000), availableBalance: sgd(500000) })),
  http.get('*/v1/payments/money-locks/policy', () => HttpResponse.json({ unlockWaitHours: 48 })),
  http.get('*/v1/payments/direct-debits', () => HttpResponse.json({ directDebits: mandates })),
  http.get('*/v1/payments/standing-instructions', () => HttpResponse.json({ data: [plan] })),
  http.get('*/v1/payments/:id/receipt', () => HttpResponse.json({ payment: { paymentId: 'pmt_1', amount: sgd(1000), payeeName: 'Mei L***', status: 'COMPLETED', createdAt: later(0) }, fromAccountId: 'a1' })),
  http.post('*/v1/payments/step-ups', () => HttpResponse.json(challenge(), { status: 201 })),
  http.post('*/v1/payments/step-ups/sup_1/verify', () => HttpResponse.json({ challengeId: 'sup_1', status: 'VERIFIED', stepUpToken: `sut_${++verified}` })),
];
const server = setupServer(...reads);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  server.resetHandlers();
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

const show = (ui: ReactElement) => render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{ui}</QueryClientProvider>);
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
  /** The first send happens inside `start` (the code sheet), and `send` is only the retry. */
  sentByStart?: boolean;
  /** Where the customer is told to look before starting over. */
  look?: string;
}

const PAYMENT = /\/v1\/payments$/;
const cases: Case[] = [
  { screen: 'move money', path: PAYMENT, look: 'Check Activity', send: 'Move S$5.00', start: async () => { show(<TransferFlow accounts={accounts} onExit={nothing} />); await press('Continue'); await digits('5'); await press('Review'); } },
  { screen: 'pay an account', path: PAYMENT, look: 'Check Activity', send: /^Send S\$5/, start: async () => { show(<PayAccount accounts={accounts} payee={payee} onExit={nothing} />); await digits('5'); await press('Review'); } },
  { screen: 'pay with PayNow', path: PAYMENT, look: 'Check Activity', send: /^(Send|Pay) S\$5/, start: async () => { show(<PayProxy mode="proxy" accounts={accounts} payee={proxyPayee} onExit={nothing} />); await press('Continue'); await digits('5'); await press('Review'); } },
  { screen: 'pay a bill', path: PAYMENT, look: 'Check Activity', send: 'Pay S$5.00', start: async () => { show(<PayBill accounts={accounts} onExit={nothing} onUpcoming={nothing} />); await press(/Sunrise/); await userEvent.type(await screen.findByLabelText('Account number'), '4821009317'); await press('Continue'); await digits('5'); await press('Review'); } },
  { screen: 'answer the repeat warning', path: /duplicate-answer$/, send: "Don't send it again", start: async () => { show(<DuplicateWarning paymentId="pmt_1" earlier={{ payeeNameMasked: 'Mei L***', amount: sgd(500), createdAt: later(-60_000) }} amount={sgd(500)} name="Mei Lin" onAnswered={nothing} />); } },
  { screen: 'ask for a payment back', path: /\/recall$/, send: 'Send request', start: async () => { show(<AskBack paymentId="pmt_1" onBack={nothing} onSent={nothing} onExisting={nothing} />); } },
  { screen: 'skip a scheduled payment', path: /:skip$/, send: 'Skip this payment', start: async () => { show(<Upcoming accounts={accounts} onPay={nothing} onExit={nothing} />); await press(/S\$50\.00/); await press(/^Skip/); } },
  { screen: 'stop a scheduled plan', path: /:stop$/, send: 'Stop all payments', start: async () => { show(<Upcoming accounts={accounts} onPay={nothing} onExit={nothing} />); await press(/S\$50\.00/); await press(/^Stop/); } },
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
    await c.start();
    if (!c.sentByStart) await press(c.send);

    await screen.findByText(/We did not get an answer/);
    expect(screen.getByRole('alert')).toHaveTextContent('We do not know yet');
    expect(screen.getByRole('alert')).not.toHaveTextContent(FALSE_CLAIM);
    if (c.look) expect(screen.getByRole('alert')).toHaveTextContent(c.look);

    await press(c.send);
    await screen.findByText(/Too many tries/);
    const wait = screen.getByRole('alert');
    expect(wait).toHaveTextContent('Wait 1 second, then try again.');
    expect(wait).not.toHaveTextContent(FALSE_CLAIM);
    if (c.look) expect(wait).toHaveTextContent(c.look);
    expect(button(c.send)).toBeDisabled();

    // When the button is back, the line no longer tells the customer to wait.
    await waitFor(() => expect(button(c.send)).toBeEnabled(), { timeout: 3000 });
    expect(screen.getByRole('alert')).toHaveTextContent('You can try again now.');
    expect(screen.getByRole('alert')).not.toHaveTextContent(/Wait \d/);

    expect(seen).toHaveLength(2);
    expect(seen[0]?.key).toBeTruthy();
    expect(seen[1]).toEqual(seen[0]);
  });

  it('a 503 is not proof that nothing was sent, whatever its text says', async () => {
    const seen = command(PAYMENT, [() => problem(503, 'SERVICE_UNAVAILABLE'), () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' }, { status: 202 })]);
    server.use(http.get('*/v1/payments/pmt_1', () => HttpResponse.json({ paymentId: 'pmt_1', status: 'PENDING' })));
    show(<PayAccount accounts={accounts} payee={payee} onExit={nothing} />);
    await digits('5');
    await press('Review');
    await press(/^Send S\$5/);
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('We did not get an answer. We do not know yet if this was sent. Trying again here is safe. Check Activity before you start a new payment.');
    await press(/^Send S\$5/);
    await waitFor(() => expect(seen).toHaveLength(2));
    expect(seen[1]).toEqual(seen[0]);
  });
});

describe('the code sheet, after the code was accepted', () => {
  const sheet = (run: (token: string, key: string) => Promise<void>) => show(<ConfirmItsYou action="PAYMENT_ORDER_SIGN" binding={{}} doing="payment" onToken={run} onCancel={nothing} />);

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
});
