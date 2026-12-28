import { describe, expect, it } from 'vitest';
import { linkedCustomers } from './token';

describe('the linked-customer claim', () => {
  it('is a list of customer ids, or one id, or nothing', () => {
    expect(linkedCustomers(['C-1', 'C-2'])).toEqual(['C-1', 'C-2']);
    expect(linkedCustomers('C-1')).toEqual(['C-1']);
    expect(linkedCustomers(undefined)).toEqual([]);
  });

  it('treats the marker NONE as a person who is no customer', () => {
    expect(linkedCustomers(['NONE'])).toEqual([]);
    expect(linkedCustomers('NONE')).toEqual([]);
  });
});
