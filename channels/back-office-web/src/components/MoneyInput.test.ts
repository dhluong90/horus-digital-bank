import { describe, expect, it } from 'vitest';
import { cleanAmountText, groupAmountText, padAmountText } from './MoneyInput';

describe('money input text', () => {
  it('groups thousands while typing', () => {
    expect(groupAmountText('5000')).toBe('5,000');
    expect(groupAmountText('1234567.5')).toBe('1,234,567.5');
    expect(groupAmountText('')).toBe('');
  });
  it('pads to whole minor units when the person leaves the field', () => {
    expect(groupAmountText(padAmountText('1234567.5', 'SGD'))).toBe('1,234,567.50');
    expect(padAmountText('250000', 'SGD')).toBe('250000.00');
    expect(padAmountText('', 'SGD')).toBe('');
    expect(padAmountText('1250000', 'VND')).toBe('1250000');
  });
  it('keeps digits, one point and the exponent of the currency', () => {
    expect(cleanAmountText('5,000.456', 'SGD')).toBe('5000.45');
    expect(cleanAmountText('12a3', 'SGD')).toBe('123');
    expect(cleanAmountText('1,250,000.5', 'VND')).toBe('1250000');
  });
});
