import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { shippedMethodList, shippedMethods } from '../../../e2e/shipped-methods.mjs';
import { PayHub, hubRows } from './PayHub';

const ids = (m: Parameters<typeof hubRows>[0], directDebits = false) => hubRows(m, { directDebits }).map((r) => r.key);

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

  it('offers direct debits only when the bank says it offers them (#681)', () => {
    expect(ids([], true).at(-1)).toBe('giro');
    expect(ids([], false)).not.toContain('giro');
    // A list that could not be read says nothing about direct debits.
    expect(ids(null)).not.toContain('giro');
  });

  it('shows a type the bank added under its own name and opens PayNow with that type (#682)', async () => {
    const onAction = vi.fn();
    render(<PayHub onAction={onAction} methods={[{ type: 'PAYNOW_PROXY', available: true }, { type: 'CHILD_BONUS', available: true, displayName: 'Child bonus', paidLike: 'PAYNOW_PROXY', proxyMethods: ['PAYNOW_MOBILE', 'PAYNOW_NRIC', 'PAYNOW_UEN'] }]} />);
    await userEvent.click(screen.getByRole('button', { name: /child bonus/i }));
    expect(onAction).toHaveBeenCalledExactlyOnceWith({ type: 'CHILD_BONUS', name: 'Child bonus', proxyMethods: ['PAYNOW_MOBILE', 'PAYNOW_NRIC', 'PAYNOW_UEN'] });
  });

  it('says which proxy kinds an added type takes, and hides one whose kinds the app does not know (#682)', async () => {
    const onAction = vi.fn();
    const added = { type: 'CHILD_BONUS', available: true, displayName: 'Child bonus', paidLike: 'PAYNOW_PROXY' };
    render(<PayHub onAction={onAction} methods={[{ ...added, proxyMethods: ['PAYNOW_MOBILE', 'PAYNOW_FACE'] }]} />);
    const row = screen.getByRole('button', { name: /child bonus/i });
    expect(row).toHaveTextContent('Pay a mobile number');
    expect(row).not.toHaveTextContent(/NRIC|UEN/);
    await userEvent.click(row);
    expect(onAction).toHaveBeenCalledExactlyOnceWith({ type: 'CHILD_BONUS', name: 'Child bonus', proxyMethods: ['PAYNOW_MOBILE'] });
    expect(ids([{ ...added, proxyMethods: ['PAYNOW_FACE'] }])).toEqual(ids([]));
  });

  it('hides an added type with no kinds of proxy and keeps PayNow and QR, as with a payments service from before the field (#682)', () => {
    const methods = [{ type: 'PAYNOW_PROXY', available: true }, { type: 'CHILD_BONUS', available: true, displayName: 'Child bonus', paidLike: 'PAYNOW_PROXY' }, { type: 'SGQR', available: true }];
    expect(ids(methods)).toEqual(['paynow', 'qr', ...ids([])]);
  });

  it('hides a type the bank added when the app does not know how it is paid (#682)', () => {
    expect(ids([{ type: 'CHILD_BONUS', available: true, displayName: 'Child bonus', paidLike: 'CARD_PUSH', proxyMethods: ['PAYNOW_UEN'] }])).toEqual(ids([]));
    expect(ids([{ type: 'CHILD_BONUS', available: true, paidLike: 'PAYNOW_PROXY', proxyMethods: ['PAYNOW_UEN'] }])).toEqual(ids([]));
  });

  it('shows a type the bank added and switched off as plain text, under its own name', () => {
    render(<PayHub onAction={() => {}} methods={[{ type: 'CHILD_BONUS', available: false, displayName: 'Child bonus', paidLike: 'PAYNOW_PROXY', proxyMethods: ['PAYNOW_UEN'] }]} />);
    const row = screen.getByRole('button', { name: /child bonus/i });
    expect(row).toBeDisabled();
    expect(row).toHaveTextContent('Not available at your bank');
  });

  it('shows no method while the list is loading', () => {
    render(<PayHub onAction={() => {}} methods={null} loading />);
    expect(screen.queryByRole('button')).toBeNull();
  });
});

describe('PayHub with the ways to pay the bank ships (#680)', () => {
  const yaml = readFileSync(resolve(process.cwd(), '../../experience/payments-bff/src/main/resources/application.yml'), 'utf8');
  const shipped = shippedMethods(yaml);
  const profile = readFileSync(resolve(process.cwd(), '../../profiles/bank-a/profile.yaml'), 'utf8');
  const list = shippedMethodList(yaml, profile);
  // Types that are offered but have no screen in this app, each with its reason.
  const NO_SCREEN: Record<string, string> = {};
  const screenRows = (type: string) => ids([{ type, available: true }]).filter((id) => !ids([]).includes(id));

  it('draws Family allowance right after PayNow, one Overseas row after the ways to pay in Singapore, and direct debits last', () => {
    expect(ids(list.data, list.directDebitsOffered)).toEqual(['transfer', 'account', 'paynow', 'FAMILY_ALLOWANCE', 'qr', 'overseas', 'payees', 'receive', 'bills', 'upcoming', 'giro']);
  });

  it('has a screen for every type, or a reason why not', () => {
    const screens = (type: string) => ids(list.data.filter((m) => m.type === type)).filter((id) => !ids([]).includes(id));
    expect(shipped.filter((type) => screens(type).length === 0)).toEqual(Object.keys(NO_SCREEN));
    expect(screenRows('OWN_TRANSFER')).toEqual(['transfer']);
  });

  it('shows a type added by configuration only, with no change to the app (#682)', () => {
    // Add a type the way the how-to guide says: a channel type, a proxy type and its name, over a type of the bank profile.
    const added = yaml
      .replace(/^( {4}channel-types:[^\n]*\n)/m, '$1      CHILD_BONUS: SG_CHILD_BONUS\n')
      .replace(/^( {4}proxy-types: \[)/m, '$1CHILD_BONUS, ')
      .replace(/^( {4}names:[^\n]*\n)/m, '$1      CHILD_BONUS: Child bonus\n');
    const more = shippedMethodList(added, `${profile}\npaymentTypes:\n  SG_CHILD_BONUS: { creditorKinds: [PROXY], methods: [PAYNOW_UEN] }\n`);
    render(<PayHub onAction={() => {}} methods={more.data} />);
    expect(screen.getByRole('button', { name: /child bonus/i })).toBeEnabled();
    expect(screen.getByRole('button', { name: /child bonus/i })).toHaveTextContent('Pay a UEN');
    expect(screen.getByRole('button', { name: /family allowance/i })).toBeEnabled();
  });
});
