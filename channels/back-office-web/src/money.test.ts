import { describe, expect, it } from 'vitest';
import { formatMoney } from './money';

describe('money', () => {
  it('groups thousands and keeps minor units without floating point', () => {
    expect(formatMoney({ currency: 'SGD', amountMinor: 500_000 })).toBe('S$5,000.00');
    expect(formatMoney({ currency: 'SGD', amountMinor: 5 })).toBe('S$0.05');
    expect(formatMoney({ currency: 'SGD', amountMinor: 2_000_000_007 })).toBe('S$20,000,000.07');
  });
  it('uses the exponent of the currency', () => {
    expect(formatMoney({ currency: 'VND', amountMinor: 1_250_000 }).replace(/\s/g, ' ')).toBe('VND 1,250,000');
    expect(formatMoney({ currency: 'USD', amountMinor: 100_000 })).toBe('US$1,000.00');
  });
  it('shows a negative amount with a minus sign', () => {
    expect(formatMoney({ currency: 'SGD', amountMinor: -12_345 })).toBe('−S$123.45');
  });
});
