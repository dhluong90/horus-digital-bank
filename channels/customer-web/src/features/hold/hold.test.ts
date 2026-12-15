import { afterEach, describe, expect, it } from 'vitest';
import { holdOf, type PaymentStatus } from '../../api/types';
import { setClock } from '../../clock';
import { callByLine } from './HoldView';

const status = (extra: object): PaymentStatus => ({ paymentId: 'p1', status: 'PENDING', type: 'SG_FAST_ACCOUNT', amount: { currency: 'SGD', amountMinor: 5000 }, ...extra });
// 8:42 pm on 14 Dec in Singapore.
const at = (iso: string) => setClock(() => new Date(iso));

afterEach(() => setClock(null));

describe('call-back hold', () => {
  it('reads a well-formed hold', () => {
    const h = { callBackBy: '2026-12-15T03:42:00Z', holdExpiresAt: '2026-12-15T12:42:00Z' };
    expect(holdOf(status({ hold: h }))).toEqual(h);
  });

  it('treats a malformed or missing hold as none (unknown shapes are safe)', () => {
    expect(holdOf(status({}))).toBeNull();
    expect(holdOf(status({ hold: 'yes' }))).toBeNull();
    expect(holdOf(status({ hold: { callBackBy: 'soon', holdExpiresAt: '2026-12-15T12:42:00Z' } }))).toBeNull();
    expect(holdOf(null)).toBeNull();
  });

  it('words the call-back time in the bank time zone: tomorrow when it falls on the next day (D-105)', () => {
    at('2026-12-14T12:42:00Z');
    expect(callByLine({ callBackBy: '2026-12-15T03:42:00Z', holdExpiresAt: '2026-12-15T12:42:00Z' })).toBe('We will call you by tomorrow 11:42 am.');
  });

  it('words a call-back on the same day with the time only, and a later day with the date', () => {
    at('2026-12-14T01:00:00Z');
    expect(callByLine({ callBackBy: '2026-12-14T05:00:00Z', holdExpiresAt: '2026-12-15T01:00:00Z' })).toBe('We will call you by 1:00 pm.');
    expect(callByLine({ callBackBy: '2026-12-17T05:00:00Z', holdExpiresAt: '2026-12-18T01:00:00Z' })).toBe('We will call you by 17 Dec, 1:00 pm.');
  });

  it('never mentions why', () => {
    at('2026-12-14T01:00:00Z');
    expect(callByLine({ callBackBy: '2026-12-14T05:00:00Z', holdExpiresAt: '2026-12-15T01:00:00Z' })).not.toMatch(/scam|fraud|risk|suspicious/i);
  });
});
