import { cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { t } from '../../i18n';
import { formatMoneyShort, type Money } from '../../money';
import { HarbourRefusal } from './HarbourRefusal';
import { PAY_ROUTES, type PayRoute } from './refusal';
import type { DailyLimit } from '../../api/types';

const sgd = (amountMinor: number): Money => ({ currency: 'SGD', amountMinor });
const amount = sgd(250000);
const accounts = [{ accountId: '100-200001-1', name: 'Everyday', maskedNumber: '0001', balance: sgd(300000), availableBalance: sgd(200000) }];

const server = setupServer(
  http.get('*/v1/home', () => HttpResponse.json({ displayName: 'Satish', accounts })),
  http.get('*/v1/payments/money-locks', () => HttpResponse.json({ locks: [{ lockId: 'lck_1', accountId: '100-200001-1', amount: sgd(100000), status: 'LOCKED', lockedAt: '2026-12-12T09:00:00Z' }] })),
  http.get('*/v1/payments/money-locks/availability', () => HttpResponse.json({ accountId: '100-200001-1', balance: sgd(300000), availableBalance: sgd(200000) })),
  http.get('*/v1/payments/:id', ({ params }) => HttpResponse.json({ paymentId: params['id'], status: 'REJECTED', type: 'SG_FAST_ACCOUNT', reasonCode: 'COOLING_OFF_ACTIVE', opensAt: '2026-12-24T04:00:00Z' })),
);
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterAll(() => server.close());
afterEach(() => {
  cleanup();
  server.resetHandlers();
});

interface Options {
  message?: string | null;
  limit?: DailyLimit | null;
  withAmount?: Money | null;
  amountEditable?: boolean;
  moneyLock?: boolean;
}

function show(route: PayRoute, code: string | null, { message = null, limit = null, withAmount = amount, amountEditable = true, moneyLock = true }: Options = {}) {
  const handlers = { onSend: vi.fn(), onChange: vi.fn(), onAgain: vi.fn(), onExit: vi.fn(), onOpenMoneyLock: vi.fn() };
  const { onOpenMoneyLock, ...rest } = handlers;
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <HarbourRefusal
        route={route}
        paymentId="pmt_1"
        rejection={{ code, message, limit }}
        amount={withAmount}
        toName="Mei"
        amountEditable={amountEditable}
        {...rest}
        {...(moneyLock ? { onOpenMoneyLock } : {})}
      />
    </QueryClientProvider>,
  );
  return handlers;
}

/** The labelled actions under the sheet, in order; the scene's back arrow is not one of them. */
const actions = () =>
  within(document.querySelector('.opts') as HTMLElement)
    .getAllByRole('button')
    .map((b) => b.textContent);

describe.each(PAY_ROUTES)('the Harbour refusal on the %s route', (route) => {
  it('paused shows only Back to home', async () => {
    const h = show(route, 'PAYMENT_BLOCKED');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.PAYMENT_BLOCKED.title'));
    expect(actions()).toEqual([t('reject.close')]);
    expect(screen.queryByRole('button', { name: t('reject.again') })).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: t('reject.close') }));
    expect(h.onExit).toHaveBeenCalledTimes(1);
  });

  it('FUNDS_LOCKED shows the locked screen with the locked rows', async () => {
    const h = show(route, 'FUNDS_LOCKED', { message: 'This payment needs money you have locked.' });
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('ml.refusal.title'));
    const rows = document.querySelector('.jrows.plain') ?? (await screen.findByText(t('ml.row.locked'))).closest('dl');
    expect(rows).not.toBeNull();
    expect(await screen.findByText('S$1,000.00')).toBeVisible();
    expect(await screen.findByText('S$2,000.00')).toBeVisible();
    expect(screen.getByText(t('ml.row.available'))).toBeVisible();
    expect(actions()).toEqual([t('reject.change'), t('ml.refusal.open')]);
    await userEvent.click(screen.getByRole('button', { name: t('ml.refusal.open') }));
    expect(h.onOpenMoneyLock).toHaveBeenCalledTimes(1);
  });

  it('PER_PAYMENT_LIMIT_EXCEEDED names the limit for one payment', () => {
    show(route, 'PER_PAYMENT_LIMIT_EXCEEDED');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.PER_PAYMENT_LIMIT_EXCEEDED.titleAmount', { amount: formatMoneyShort(amount) }));
    expect(actions()).toEqual([t('reject.change'), t('reject.close')]);
  });

  it('LIMIT_EXCEEDED names the daily limit', () => {
    show(route, 'LIMIT_EXCEEDED');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('limit.title', { amount: formatMoneyShort(amount) }));
    expect(screen.getByText(t('limit.reset'))).toBeVisible();
  });

  it('NEW_PAYEE_CAP_EXCEEDED names the new payee limit', () => {
    show(route, 'NEW_PAYEE_CAP_EXCEEDED');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.NEW_PAYEE_CAP_EXCEEDED.title'));
  });

  it.each(['PAYMENT_BLOCKED', 'FUNDS_LOCKED', 'LIMIT_EXCEEDED', 'PER_PAYMENT_LIMIT_EXCEEDED', 'INSUFFICIENT_FUNDS', 'COOLING_OFF_ACTIVE', 'HUB_REJECTED', 'SOMETHING_NEW'])('%s says Nothing was sent', (code) => {
    show(route, code);
    expect(within(screen.getByRole('alert')).getByText(t('reject.kicker'))).toBeVisible();
  });
});

describe('the Harbour refusal, wording', () => {
  const BANK = 'The bank said this in its own words.';

  it.each([
    ['PAYMENT_BLOCKED', 'reject.PAYMENT_BLOCKED.body'],
    ['INSUFFICIENT_FUNDS', 'reject.INSUFFICIENT_FUNDS.body'],
    ['HUB_REJECTED', 'reject.HUB_REJECTED.body'],
    ['PAYMENT_TYPE_SUSPENDED', 'reject.PAYMENT_TYPE_SUSPENDED.body'],
    ['DIGITAL_PAYMENTS_FROZEN', 'reject.DIGITAL_PAYMENTS_FROZEN.body'],
  ] as const)('%s shows our sentence, not the bank message', (code, key) => {
    show('account', code, { message: BANK });
    expect(screen.getByText(t(key))).toBeVisible();
    expect(screen.queryByText(BANK)).toBeNull();
  });

  it('the locked screen shows our sentence, not the bank message', () => {
    show('account', 'FUNDS_LOCKED', { message: BANK });
    expect(screen.getByText(t('reject.FUNDS_LOCKED.body'))).toBeVisible();
    expect(screen.queryByText(BANK)).toBeNull();
  });

  it('the daily limit without figures shows our sentence, not the bank message', () => {
    show('transfer', 'LIMIT_EXCEEDED', { message: BANK });
    expect(screen.getByText(t('reject.LIMIT_EXCEEDED.body'))).toBeVisible();
    expect(screen.queryByText(BANK)).toBeNull();
  });

  it('the limit for one payment keeps the bank sentence, which names the cap', () => {
    show('transfer', 'PER_PAYMENT_LIMIT_EXCEEDED', { message: 'Send S$200 or less in one payment.' });
    expect(screen.getByText('Send S$200 or less in one payment.')).toBeVisible();
  });

  it('a declined repeat shows its heading alone', () => {
    show('paynow', 'DUPLICATE_DECLINED', { message: BANK });
    const alert = screen.getByRole('alert');
    expect(within(alert).getByRole('heading', { level: 1 }).textContent).toBe(t('reject.DUPLICATE_DECLINED.title'));
    expect(alert.querySelectorAll('p')).toHaveLength(1);
    expect(screen.queryByText(BANK)).toBeNull();
  });

  it('PAYMENT_TYPE_SUSPENDED and DIGITAL_PAYMENTS_FROZEN offer only Back to home', () => {
    show('account', 'PAYMENT_TYPE_SUSPENDED');
    expect(actions()).toEqual([t('reject.close')]);
    cleanup();
    show('paynow', 'DIGITAL_PAYMENTS_FROZEN');
    expect(actions()).toEqual([t('reject.close')]);
  });

  it('daily limit with nothing left offers only Back to home', () => {
    const resetsAt = new Date(Date.now() + 3_600_000).toISOString();
    show('transfer', 'LIMIT_EXCEEDED', { limit: { daily: sgd(300000), usedToday: sgd(300000), remaining: sgd(0), resetsAt } });
    expect(screen.getByText(t('limit.usedUp'))).toBeVisible();
    expect(actions()).toEqual([t('reject.close')]);
  });

  it('daily limit with some left keeps sending what is left and Change amount', () => {
    const resetsAt = new Date(Date.now() + 3_600_000).toISOString();
    show('transfer', 'LIMIT_EXCEEDED', { limit: { daily: sgd(300000), usedToday: sgd(100000), remaining: sgd(200000), resetsAt } });
    expect(actions()).toEqual([t('limit.sendNow', { amount: formatMoneyShort(sgd(200000)) }), t('reject.change'), t('reject.close')]);
  });

  it('daily limit with an unknown position keeps Change amount', () => {
    show('transfer', 'LIMIT_EXCEEDED');
    expect(actions()).toEqual([t('reject.change'), t('reject.close')]);
  });
});

describe('the Harbour refusal, details', () => {
  it('an unknown code gets the default wording and the server message is kept as the body', () => {
    show('account', 'SOMETHING_ODD', { message: 'Server said no' });
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.default.title'));
    expect(screen.getByText('Server said no')).toBeTruthy();
  });

  it('PER_PAYMENT_LIMIT_EXCEEDED without an amount falls back to the plain title', () => {
    show('transfer', 'PER_PAYMENT_LIMIT_EXCEEDED', { withAmount: null });
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.PER_PAYMENT_LIMIT_EXCEEDED.title'));
  });

  it('Change amount and Back to home each do their job', async () => {
    const h = show('bill', 'INSUFFICIENT_FUNDS');
    await userEvent.click(screen.getByRole('button', { name: t('reject.change') }));
    await userEvent.click(screen.getByRole('button', { name: t('reject.close') }));
    expect(h.onChange).toHaveBeenCalledTimes(1);
    expect(h.onExit).toHaveBeenCalledTimes(1);
  });

  it('a QR that fixes the amount is locked out with Scan again, which starts over', async () => {
    const h = show('qr', 'FUNDS_LOCKED', { amountEditable: false });
    expect(actions()).toEqual([t('reject.scanAgain'), t('ml.refusal.open')]);
    await userEvent.click(screen.getByRole('button', { name: t('reject.scanAgain') }));
    expect(h.onAgain).toHaveBeenCalledTimes(1);
    expect(h.onChange).not.toHaveBeenCalled();
  });

  it('the locked screen offers home when there is no way to Money Lock', () => {
    show('paynow', 'FUNDS_LOCKED', { moneyLock: false });
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('ml.refusal.title'));
    expect(actions()).toEqual([t('reject.change'), t('reject.close')]);
  });

  it('cooling off gives the opening time from the payment read and Done only', async () => {
    show('account', 'COOLING_OFF_ACTIVE');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('cool.title'));
    expect(await screen.findByText(/^Payments open again on 24 Dec, 12:00 pm\.$/)).toBeVisible();
    expect(actions()).toEqual([t('common.done')]);
  });
});
