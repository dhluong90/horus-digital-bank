import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { t } from '../../i18n';
import { formatMoneyShort, type Money } from '../../money';
import { RejectedStep } from './Rejected';

afterEach(cleanup);

const amount: Money = { currency: 'SGD', amountMinor: 250000 };

function show(code: string | null, message: string | null = null, withAmount: Money | null = amount) {
  const handlers = { onSend: vi.fn(), onChange: vi.fn(), onExit: vi.fn() };
  render(<RejectedStep rejection={{ code, message, limit: null }} amount={withAmount} toName="Mei" {...handlers} />);
  return handlers;
}

describe('a refused payment (Refused view)', () => {
  it('PER_PAYMENT_LIMIT_EXCEEDED names the amount in the title', () => {
    show('PER_PAYMENT_LIMIT_EXCEEDED');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(
      t('reject.PER_PAYMENT_LIMIT_EXCEEDED.titleAmount', { amount: formatMoneyShort(amount) }),
    );
  });

  it('PER_PAYMENT_LIMIT_EXCEEDED without an amount falls back to the plain title', () => {
    show('PER_PAYMENT_LIMIT_EXCEEDED', null, null);
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.PER_PAYMENT_LIMIT_EXCEEDED.title'));
  });

  it('an unknown code gets the default wording and the server message is kept as the body', () => {
    show('SOMETHING_ODD', 'Server said no');
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe(t('reject.default.title'));
    expect(screen.getByText('Server said no')).toBeTruthy();
  });

  it('offers change amount and back to home, and each does its job', async () => {
    const h = show('INSUFFICIENT_FUNDS');
    await userEvent.click(screen.getByRole('button', { name: t('reject.change') }));
    await userEvent.click(screen.getByRole('button', { name: t('reject.close') }));
    expect(h.onChange).toHaveBeenCalledTimes(1);
    expect(h.onExit).toHaveBeenCalledTimes(1);
  });

  it('PAYMENT_BLOCKED offers only the way home, since a new amount would be refused again', () => {
    show('PAYMENT_BLOCKED');
    expect(screen.queryByRole('button', { name: t('reject.change') })).toBeNull();
    expect(screen.getByRole('button', { name: t('reject.close') })).toBeTruthy();
  });
});
