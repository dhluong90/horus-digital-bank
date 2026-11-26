import { describe, expect, it } from 'vitest';
import { formatMoney, parseAmountInput, pressKey } from './money';

describe('money', () => {
  it('formats SGD minor units with separators and no floats', () => {
    expect(formatMoney({ currency: 'SGD', amountMinor: 500000 })).toBe('S$5,000.00');
    expect(formatMoney({ currency: 'SGD', amountMinor: 5 })).toBe('S$0.05');
    expect(formatMoney({ currency: 'SGD', amountMinor: 123456789 })).toBe('S$1,234,567.89');
    expect(formatMoney({ currency: 'SGD', amountMinor: -3250 })).toBe('−S$32.50');
  });
  it('parses typed amounts to integer minor units', () => {
    expect(parseAmountInput('100', 'SGD')).toBe(10000);
    expect(parseAmountInput('0.1', 'SGD')).toBe(10);
    expect(parseAmountInput('19.99', 'SGD')).toBe(1999);
    expect(parseAmountInput('0', 'SGD')).toBeNull();
    expect(parseAmountInput('', 'SGD')).toBeNull();
    expect(parseAmountInput('1.234', 'SGD')).toBeNull();
  });
  it('keypad keeps two decimals and one point', () => {
    let s = '';
    for (const k of ['1', '.', '5', '5', '9', '.']) s = pressKey(s, k, 'SGD');
    expect(s).toBe('1.55');
    expect(pressKey('', '.', 'SGD')).toBe('0.');
    expect(pressKey('0', '7', 'SGD')).toBe('7');
  });
});
