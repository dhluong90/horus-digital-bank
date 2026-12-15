import { afterEach, describe, expect, it } from 'vitest';
import { heldList, holdOf, type PaymentStatus } from '../../api/types';
import { setClock } from '../../clock';
import { callByLine } from './HoldView';
import { noticeLine } from './Held';
import { answerIsSettled } from '../../api/duplicateApi';
import { ApiError } from '../../api/client';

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

const hold = { callBackBy: '2026-12-15T03:42:00Z', holdExpiresAt: '2026-12-15T12:42:00Z' };
const item = { paymentId: 'p1', status: 'PENDING', type: 'OWN_TRANSFER', amount: { currency: 'SGD', amountMinor: 75000 }, createdAt: '2026-12-14T12:42:00Z', hold, title: 'A payment is on hold', notice: 'x' };

describe('hold contact (screen 25)', () => {
  it('reads the masked phone and bank name', () => {
    const contact = { phoneMasked: '+65 •••• 0001', bankName: 'Harbour Bank' };
    expect(holdOf(status({ hold: { ...hold, contact } }))?.contact).toEqual(contact);
  });

  it('shows the time alone when the contact is missing or malformed', () => {
    expect(holdOf(status({ hold }))?.contact).toBeUndefined();
    expect(holdOf(status({ hold: { ...hold, contact: { phoneMasked: '', bankName: 'Harbour Bank' } } }))).toEqual(hold);
    expect(holdOf(status({ hold: { ...hold, contact: 'x' } }))).toEqual(hold);
  });
});

describe('held list (screens 26 and 27)', () => {
  it('reads each held payment', () => {
    const [h] = heldList({ data: [item] });
    expect(h).toMatchObject({ paymentId: 'p1', type: 'OWN_TRANSFER', amount: { amountMinor: 75000 }, title: 'A payment is on hold', hold });
  });

  it('is empty for anything that is not a list, and skips items that are not well formed (D-107)', () => {
    expect(heldList(undefined)).toEqual([]);
    expect(heldList({ data: 'x' })).toEqual([]);
    expect(heldList({ data: [{ ...item, hold: {} }, { ...item, amount: { currency: 'SGD', amountMinor: 1.5 } }, null, item] })).toHaveLength(1);
  });

  it('keeps an unknown payment type and status, and falls back to no title', () => {
    const [h] = heldList({ data: [{ ...item, type: 'NEW_THING', status: 'LATER', title: undefined }] });
    expect(h?.type).toBe('NEW_THING');
    expect(h?.title).toBe('');
  });

  it('words the cancel notice with the date and time in the bank time zone, and no reason (D-105)', () => {
    const line = noticeLine(hold);
    expect(line).toBe('If we cannot reach you by 15 Dec, 8:42 pm, we will cancel it');
    expect(line).not.toMatch(/scam|fraud|risk|suspicious/i);
  });
});

describe('answer to the repeat warning', () => {
  it('treats 404 like 409: the payment status decides, not "try again"', () => {
    expect(answerIsSettled(new ApiError({ status: 409 }))).toBe(true);
    expect(answerIsSettled(new ApiError({ status: 404 }))).toBe(true);
    expect(answerIsSettled(new ApiError({ status: 503 }))).toBe(false);
    expect(answerIsSettled(new Error('x'))).toBe(false);
  });
});
