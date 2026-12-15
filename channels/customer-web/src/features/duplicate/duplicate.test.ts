import { describe, expect, it } from 'vitest';
import { duplicateOf, type PaymentStatus } from '../../api/types';
import { agoLine } from '../../clock';
import { maskedName } from './DuplicateWarning';

const status = (extra: object): PaymentStatus => ({ paymentId: 'p1', status: 'PENDING', type: 'SG_FAST_ACCOUNT', amount: { currency: 'SGD', amountMinor: 25000 }, ...extra });
const earlier = { payeeNameMasked: 'Ben L***', amount: { currency: 'SGD', amountMinor: 25000 }, createdAt: '2026-12-14T12:38:00Z' };

describe('repeat-payment warning', () => {
  it("reads the customer's own earlier payment", () => {
    expect(duplicateOf(status({ duplicate: { earlier } }))).toEqual(earlier);
  });

  it('treats a missing or malformed duplicate as none, so the payment shows as sending', () => {
    expect(duplicateOf(status({}))).toBeNull();
    expect(duplicateOf(status({ duplicate: {} }))).toBeNull();
    expect(duplicateOf(status({ duplicate: { earlier: { ...earlier, createdAt: 'x' } } }))).toBeNull();
    expect(duplicateOf(status({ duplicate: { earlier: { ...earlier, amount: { currency: 'SGD', amountMinor: 2.5 } } } }))).toBeNull();
  });

  it('words how long ago from the server instant', () => {
    const at = new Date('2026-12-14T12:42:00Z');
    expect(agoLine(earlier.createdAt, at)).toBe('4 minutes ago');
    expect(agoLine('2026-12-14T12:41:40Z', at)).toBe('just now');
    expect(agoLine('2026-12-14T10:00:00Z', at)).toBe('2 hours ago');
  });

  it('masks a typed name like the server does, and leaves a masked one alone', () => {
    expect(maskedName('Ben Lim')).toBe('Ben L***');
    expect(maskedName('Tan Wei Ming')).toBe('Tan W*** M***');
    expect(maskedName('Ben L***')).toBe('Ben L***');
  });
});
