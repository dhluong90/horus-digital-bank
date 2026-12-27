import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { shippedMethods } from '../../../e2e/shipped-methods.mjs';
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
    expect(ids(null)).toEqual(['transfer', 'account', 'paynow', 'qr', 'overseas', 'payees', 'receive', 'bills', 'upcoming']);
  });

  it('draws one Overseas row for the two payment types abroad', () => {
    const rows = hubRows([{ type: 'SG_XB_PAYNOW', available: true }, { type: 'SG_SWIFT_OUT', available: true }]).map((r) => r.id);
    expect(rows.filter((id) => id === 'overseas')).toHaveLength(1);
  });

  it.each([
    { paynow: true, swift: true, usable: true },
    { paynow: true, swift: false, usable: true },
    { paynow: false, swift: true, usable: true },
    { paynow: false, swift: false, usable: false },
  ])('Overseas with PayNow abroad $paynow and SWIFT $swift can be tapped: $usable', ({ paynow, swift, usable }) => {
    render(<PayHub onAction={() => {}} methods={[{ type: 'SG_XB_PAYNOW', available: paynow }, { type: 'SG_SWIFT_OUT', available: swift }]} />);
    const row = screen.getByRole<HTMLButtonElement>('button', { name: /overseas/i });
    expect(row.disabled).toBe(!usable);
    expect(row.textContent?.includes('Not available at your bank')).toBe(!usable);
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

describe('PayHub with the ways to pay the bank ships (#680)', () => {
  const shipped = shippedMethods(readFileSync(resolve(process.cwd(), '../../experience/payments-bff/src/main/resources/application.yml'), 'utf8'));
  // Types that are offered but have no screen in this app, each with its reason.
  const NO_SCREEN: Record<string, string> = { FAMILY_ALLOWANCE: 'added by configuration to show a new type (#340); it is paid through the API' };
  const screenRows = (type: string) => ids([{ type, available: true }]).filter((id) => !ids([]).includes(id));

  it('draws one Overseas row, after the ways to pay in Singapore', () => {
    expect(ids(shipped.map((type) => ({ type, available: true })))).toEqual(['transfer', 'account', 'paynow', 'qr', 'overseas', 'payees', 'receive', 'bills', 'upcoming']);
  });

  it('has a screen for every type, or a reason why not', () => {
    expect(shipped.filter((type) => screenRows(type).length === 0)).toEqual(Object.keys(NO_SCREEN));
  });
});
