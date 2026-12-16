import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { PayHub, hubRows } from './PayHub';

const ids = (m: Parameters<typeof hubRows>[0]) => hubRows(m).map((r) => r.id);

afterEach(cleanup);

describe('PayHub reads the ways to pay from the bank', () => {
  it('follows the order the bank sends and drops types it has no screen for', () => {
    const rows = ids([
      { type: 'SGQR', available: true },
      { type: 'NEW_RAIL', available: true },
      { type: 'OWN_TRANSFER', available: true },
    ]);
    expect(rows).toEqual(['qr', 'transfer', 'payees', 'receive', 'bills', 'upcoming']);
  });

  it('shows an unavailable method as plain text that cannot be tapped', async () => {
    const onAction = vi.fn();
    render(<PayHub onAction={onAction} methods={[{ type: 'SG_FAST_ACCOUNT', available: true }, { type: 'SGQR', available: false }]} />);
    const qr = screen.getByRole('button', { name: /scan or paste a qr/i });
    expect(qr).toBeDisabled();
    expect(qr).toHaveTextContent('Not available at your bank');
    await userEvent.click(qr);
    await userEvent.click(screen.getByRole('button', { name: /to an account number/i }));
    expect(onAction).toHaveBeenCalledExactlyOnceWith('account');
  });

  it('offers every method when the list could not be read, so the payment decides', () => {
    expect(ids(null)).toEqual(['transfer', 'account', 'paynow', 'qr', 'payees', 'receive', 'bills', 'upcoming']);
  });

  it('offers direct debits only when the feature is on', () => {
    expect(hubRows(null).map((r) => r.id)).not.toContain('giro');
    expect(hubRows(null, { giro: true }).map((r) => r.id).at(-1)).toBe('giro');
  });

  it('shows no method while the list is loading', () => {
    render(<PayHub onAction={() => {}} methods={null} loading />);
    expect(screen.queryByRole('button')).toBeNull();
  });
});
