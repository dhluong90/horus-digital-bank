import { describe, expect, it } from 'vitest';
import { cleanAmountText, groupAmountText } from './MoneyInput';

describe('money input text', () => {
  it('groups thousands while typing', () => {
    expect(groupAmountText('5000')).toBe('5,000');
    expect(groupAmountText('1234567.5')).toBe('1,234,567.5');
    expect(groupAmountText('')).toBe('');
  });
  it('keeps digits, one point and the exponent of the currency', () => {
    expect(cleanAmountText('5,000.456', 'SGD')).toBe('5000.45');
    expect(cleanAmountText('12a3', 'SGD')).toBe('123');
    expect(cleanAmountText('1,250,000.5', 'VND')).toBe('1250000');
  });
});
