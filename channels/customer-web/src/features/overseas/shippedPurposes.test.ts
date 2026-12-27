import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { shippedPurposes } from '../../../e2e/shipped-purposes.mjs';

/** The browser tests run against a stand-in server; it must offer the purposes the bank ships, no more and no less (#691). */
describe('the purposes the stand-in server offers', () => {
  const yaml = readFileSync(resolve(process.cwd(), '../../services/payments/src/main/resources/application.yml'), 'utf8');

  it.each([
    ['US', ['Family support', 'Education fees', 'Purchase of goods', 'Services', 'Rent', 'Supplier payment', 'Salary', 'Other']],
    ['GB', ['Family support', 'Education fees', 'Purchase of goods', 'Services', 'Rent', 'Tax payment', 'Loan repayment', 'Supplier payment', 'Other']],
    ['IN', ['Family support', 'Education fees', 'Medical treatment', 'Purchase of goods', 'Charity or donation', 'Other']],
  ])('are the shipped ones for %s, in order', (country, labels) => {
    expect(shippedPurposes(yaml, country).map((p) => p.label)).toEqual(labels);
  });

  it('stops when a country has no list, instead of offering nothing', () => {
    expect(() => shippedPurposes(yaml, 'MY')).toThrow('no SWIFT purposes');
  });
});
