import { describe, expect, it } from 'vitest';
import { fitsFormat, maskReference, normaliseReference } from './mask';

describe('bill reference', () => {
  it('shows only the last four characters once typed', () => {
    expect(maskReference('4821 0093 17')).toBe('••• 9317');
    expect(maskReference('AB12345678')).toBe('••• 5678');
    expect(maskReference('4821009317')).not.toContain('4821');
  });

  it('sends the reference without spaces and in upper case', () => {
    expect(normaliseReference(' ab12 3456 78 ')).toBe('AB12345678');
  });

  it('follows the biller format, and trusts the server when the pattern cannot be read', () => {
    expect(fitsFormat('^[0-9]{10}$', '4821 0093 17')).toBe(true);
    expect(fitsFormat('^[0-9]{10}$', '48210')).toBe(false);
    expect(fitsFormat('^[A-Z]{2}[0-9]{8}$', 'ab12345678')).toBe(true);
    expect(fitsFormat('([', '123')).toBe(true);
    expect(fitsFormat('^.*$', '')).toBe(false);
  });
});
