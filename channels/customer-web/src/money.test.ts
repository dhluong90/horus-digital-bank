import { describe, expect, it } from 'vitest';
import { formatMoney, formatMoneyShort, parseAmountInput, pressKey, sharePercent, toAmountInput } from './money';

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
  it('shortens whole amounts for headlines and keeps real cents', () => {
    expect(formatMoneyShort({ currency: 'SGD', amountMinor: 280000 })).toBe('S$2,800');
    expect(formatMoneyShort({ currency: 'SGD', amountMinor: 280050 })).toBe('S$2,800.50');
  });
  it('turns a known amount back into keypad text that parses to the same minor units', () => {
    for (const amountMinor of [280000, 280050, 5, 100]) {
      const text = toAmountInput({ currency: 'SGD', amountMinor });
      expect(parseAmountInput(text, 'SGD')).toBe(amountMinor);
    }
    expect(toAmountInput({ currency: 'SGD', amountMinor: 280000 })).toBe('2800');
  });
  it('draws shares in integer arithmetic, clamped to the whole', () => {
    const daily = { currency: 'SGD', amountMinor: 300000 };
    expect(sharePercent({ currency: 'SGD', amountMinor: 20000 }, daily)).toBe(6.6);
    expect(sharePercent({ currency: 'SGD', amountMinor: 400000 }, daily)).toBe(100);
  });
});
