import { describe, expect, it } from 'vitest';
import { decimalPadding, groupTyped } from './AmountPad';

describe('typed amount display', () => {
  it('completes the cents while typing: 1,250.5 reads 1,250.50', () => {
    expect(groupTyped('1250.5') + decimalPadding('1250.5', 'SGD')).toBe('1,250.50');
  });
  it('pads both cents after the point and nothing before it', () => {
    expect(decimalPadding('1250.', 'SGD')).toBe('00');
    expect(decimalPadding('1250', 'SGD')).toBe('');
    expect(decimalPadding('1250.25', 'SGD')).toBe('');
  });
  it('adds nothing for a currency without minor units', () => {
    expect(decimalPadding('5000', 'VND')).toBe('');
  });
});
