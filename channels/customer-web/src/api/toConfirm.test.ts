import { afterEach, describe, expect, it } from 'vitest';
import { setClock } from '../clock';
import { limitText } from '../features/confirm/Waiting';
import { againOf } from '../features/confirm/again';
import { forgetSeen, markSeen, seenPayments } from '../features/confirm/seen';
import type { Receipt } from './activityApi';
import { toConfirmList } from './toConfirm';

const item = { paymentId: 'pmt_1', type: 'SG_FAST_ACCOUNT', payeeNameMasked: 'Rohan N***', amount: { currency: 'SGD', amountMinor: 5000 }, createdAt: '2026-12-28T01:00:00Z', confirmBy: '2026-12-28T07:40:00Z', state: 'WAITING' };

afterEach(() => setClock(null));

describe('payments that wait for the code (#716)', () => {
  it('keeps the bank order and tells the waiting ones from those that ran out of time', () => {
    const list = toConfirmList({ data: [], toConfirm: [item, { ...item, paymentId: 'pmt_2', state: 'NOT_CONFIRMED' }] });
    expect(list.map((p) => [p.paymentId, p.timedOut])).toEqual([['pmt_1', false], ['pmt_2', true]]);
  });

  it('has nothing to confirm when the list is missing, and leaves out unknown states and malformed items', () => {
    expect(toConfirmList({ data: [] })).toEqual([]);
    expect(toConfirmList({ toConfirm: [{ ...item, state: 'PAUSED' }, { ...item, confirmBy: 'soon' }, { ...item, amount: { currency: 'SGD', amountMinor: 1.5 } }, null, 'x'] })).toEqual([]);
  });

  it('gives the limit as a time of day, with the day when it is not today', () => {
    setClock(() => new Date('2026-12-28T05:40:00Z'));
    expect(limitText('2026-12-28T07:40:00Z')).toBe('3:40 pm');
    expect(limitText('2026-12-28T17:10:00Z')).toBe('tomorrow 1:10 am');
    expect(limitText('2026-12-31T07:40:00Z')).toBe('31 Dec, 3:40 pm');
  });

  it('starts again on the form of the same kind of payment, and on none for a kind it does not know', () => {
    const receipt = (paymentType: string): Receipt => ({ payment: { paymentId: 'pmt_1', status: 'EXPIRED', pending: false, paymentType, amount: item.amount, progress: { headline: '', detail: '' } }, fromAccountId: '100-1' });
    expect(againOf(receipt('SG_FAST_ACCOUNT'))).toEqual({ form: 'account', amount: item.amount, fromAccountId: '100-1' });
    expect(againOf(receipt('SG_FAMILY_ALLOWANCE'), { channelType: 'FAMILY' })).toMatchObject({ form: 'paynow', channelType: 'FAMILY' });
    // Abroad the form takes what they get, never the amount taken from the account here.
    expect(againOf(receipt('SG_XB_PAYNOW'))).toEqual({ form: 'overseas', fromAccountId: '100-1' });
    expect(againOf(receipt('SG_XB_PAYNOW'), { creditAmount: { currency: 'INR', amountMinor: 900000 } })?.amount).toEqual({ currency: 'INR', amountMinor: 900000 });
    expect(againOf(receipt('SOMETHING_NEW'))).toBeNull();
  });
});

describe('payments that ran out of time and were opened on this device', () => {
  afterEach(() => localStorage.clear());

  it('keeps the payment id only, for a day at most, and drops all of them at sign-out', () => {
    const at = Date.parse('2026-12-28T05:00:00Z');
    markSeen('pmt_1', at);
    markSeen('pmt_2', at + 3_600_000);
    expect(localStorage.length).toBe(1);
    expect(localStorage.getItem(localStorage.key(0) ?? '')).toBe(JSON.stringify({ pmt_1: at, pmt_2: at + 3_600_000 }));
    expect([...seenPayments(at + 24 * 3_600_000)]).toEqual(['pmt_2']);
    expect(localStorage.getItem(localStorage.key(0) ?? '')).not.toContain('pmt_1');
    forgetSeen();
    expect(localStorage.length).toBe(0);
  });

  it('shows the news when the device keeps something else under the name', () => {
    localStorage.setItem('seen-not-confirmed', 'not json');
    expect(seenPayments().size).toBe(0);
  });
});
