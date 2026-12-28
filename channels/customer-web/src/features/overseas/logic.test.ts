import { describe, expect, it } from 'vitest';
import type { CorridorRoute, FxQuote } from '../../api/overseasApi';
import { formatMoney } from '../../money';
import { allFieldsOk, clockText, creditorOf, fieldsOf, formatOk, holdPercent, isOverseas, secondsLeft, totalFor, viewChanged, whereItIs } from './logic';

const quote: FxQuote = {
  quoteId: 'fxq_1',
  paymentType: 'SG_SWIFT_OUT',
  country: 'US',
  creditAmount: { currency: 'USD', amountMinor: 100000 },
  convertedAmount: { currency: 'SGD', amountMinor: 134120 },
  rate: '1.3412',
  feeOptions: [
    { chargeBearer: 'OUR', fee: { currency: 'SGD', amountMinor: 3500 }, total: { currency: 'SGD', amountMinor: 137620 }, estimate: false },
    { chargeBearer: 'SHA', fee: { currency: 'SGD', amountMinor: 1500 }, total: { currency: 'SGD', amountMinor: 135620 }, estimate: false },
  ],
  quotedAt: '2026-12-16T09:00:00Z',
  expiresAt: '2026-12-16T09:02:00Z',
};
const route: CorridorRoute = { route: 'SWIFT', purposeRequired: true, purposes: [], beneficiaryFields: ['NAME', 'ADDRESS', 'ACCOUNT_NUMBER', 'BANK_BIC', 'BANK_ABA', 'SOMETHING_NEW'], identifierMethods: [] };

describe('isOverseas', () => {
  it('reads the creditor view, because a payment abroad reads back as an account payment', () => {
    expect(isOverseas({ creditor: { caseVersion: 'v1' } })).toBe(true);
    expect(isOverseas({})).toBe(false);
    expect(isOverseas(null)).toBe(false);
  });
});

describe('the quote countdown', () => {
  const at = (iso: string) => Date.parse(iso);
  it('counts whole seconds and stops at zero', () => {
    expect(secondsLeft(quote.expiresAt, at('2026-12-16T09:00:00Z'))).toBe(120);
    expect(secondsLeft(quote.expiresAt, at('2026-12-16T09:00:24.200Z'))).toBe(96);
    expect(secondsLeft(quote.expiresAt, at('2026-12-16T09:03:00Z'))).toBe(0);
    expect(secondsLeft('not a date', 0)).toBe(0);
  });
  it('draws the bar in integer percent', () => {
    expect(holdPercent(quote, at('2026-12-16T09:00:00Z'))).toBe(100);
    expect(holdPercent(quote, at('2026-12-16T09:01:00Z'))).toBe(50);
    expect(holdPercent(quote, at('2026-12-16T09:02:00Z'))).toBe(0);
  });
  it('writes minutes and seconds', () => {
    expect(clockText(96)).toBe('1:36');
    expect(clockText(5)).toBe('0:05');
  });
});

describe('money and fees', () => {
  it('formats the currencies of the corridors with thousand separators', () => {
    expect(formatMoney({ currency: 'INR', amountMinor: 3186000 })).toBe('₹31,860.00');
    expect(formatMoney({ currency: 'USD', amountMinor: 100000 })).toBe('US$1,000.00');
    expect(formatMoney({ currency: 'GBP', amountMinor: 123456789 })).toBe('£1,234,567.89');
  });
  it('takes the total from the bank option and never adds fees itself', () => {
    expect(totalFor(quote, 'SHA')).toEqual({ currency: 'SGD', amountMinor: 135620 });
    expect(totalFor(quote, 'BEN')).toBeNull();
  });
});

describe('the order from what was typed', () => {
  const fields = fieldsOf(route);
  it('asks only for fields it can place in the order', () => {
    expect(fields.map((f) => f.id)).toEqual(['NAME', 'ADDRESS', 'ACCOUNT_NUMBER', 'BANK_BIC', 'BANK_ABA']);
  });
  it('checks format only', () => {
    expect(formatOk('BANK_ABA', '026 009 593')).toBe(true);
    expect(formatOk('BANK_ABA', '02600')).toBe(false);
    expect(formatOk('BANK_BIC', 'bofaus3n')).toBe(true);
    expect(formatOk('IBAN', 'GB29 NWBK 6016 1331 9268 19')).toBe(true);
    expect(allFieldsOk(fields, { NAME: 'Maria Gonzalez' })).toBe(false);
  });
  it('sends the beneficiary as typed, the bank code in the bank, and the quote, amount, fee bearer and purpose', () => {
    const c = creditorOf({
      route: 'SWIFT',
      country: 'US',
      quote,
      chargeBearer: 'SHA',
      purposeCode: 'ALMY',
      fields,
      typed: { NAME: ' Maria Gonzalez ', ADDRESS: 'Miami', ACCOUNT_NUMBER: '0012 3456 7890', BANK_BIC: 'bofaus3n', BANK_ABA: '026009593' },
    });
    expect(c).toEqual({
      kind: 'OVERSEAS',
      country: 'US',
      beneficiary: { name: 'Maria Gonzalez', address: { townName: 'Miami', country: 'US' }, accountNumber: '001234567890' },
      bank: { bic: 'BOFAUS3N', localClearingCode: '026009593' },
      quoteId: 'fxq_1',
      creditAmount: { currency: 'USD', amountMinor: 100000 },
      chargeBearer: 'SHA',
      purposeCode: 'ALMY',
    });
  });
  it('carries the proxy and its lookup for a PayNow link, with no bank', () => {
    const c = creditorOf({ route: 'PAYNOW_XB', country: 'IN', quote, chargeBearer: 'SHA', fields: [], typed: {}, proxy: { method: 'XB_PROXY', value: '+919876543210', lookupId: 'pxl_1' } });
    expect(c.proxyLookupId).toBe('pxl_1');
    expect(c.beneficiary).toEqual({ proxy: { method: 'XB_PROXY', value: '+919876543210' } });
    expect(c.bank).toBeUndefined();
    expect(c.purposeCode).toBeUndefined();
  });
});

describe('the confirmed view', () => {
  it('is stale when its caseVersion changed', () => {
    expect(viewChanged({ caseVersion: 'a' }, { caseVersion: 'b' })).toBe(true);
    expect(viewChanged({ caseVersion: 'a' }, { caseVersion: 'a' })).toBe(false);
    expect(viewChanged(null, { caseVersion: 'a' })).toBe(false);
  });
});

describe('where a payment abroad is (#658)', () => {
  const step = (name: string, sequence: number, title: string) => ({ step: name, sequence, title, line: `${title}.`, trackedAt: '2026-12-15T02:00:00Z' });
  const sent = step('SENT', 1, 'Sent');
  const late = { late: true, lateNotice: { title: 'We are looking into it', line: 'This is taking longer than usual.' } };
  const track = (status: string, over: object = {}) => ({ paymentId: 'pmt_1', status, steps: [], late: false, ...over }) as Parameters<typeof whereItIs>[0]['tracking'];
  const routes = ['SWIFT', 'PAYNOW_XB'] as const;
  const whatever = [['nothing else', {}], ['steps', { steps: [sent] }], ['a late notice', { steps: [sent], ...late }]] as const;

  for (const route of routes) {
    for (const [what, over] of whatever) {
      it.each(['REJECTED', 'FAILED', 'BLOCKED', 'EXPIRED'])(`${route} with ${what}: %s is not sent`, (status) => {
        expect(whereItIs({ route, tracking: track(status, over), gets: null })).toEqual({ state: 'NOT_SENT', title: 'It was not sent', line: 'The payment was not sent and no money moved.' });
      });
      it(`${route} with ${what}: RETURNED came back`, () => {
        expect(whereItIs({ route, tracking: track('RETURNED', over), gets: null })).toEqual({ state: 'RETURNED', title: 'It came back', line: 'The money is back in your account.' });
      });
    }
    it(`${route}: the refusal is told in the bank's words, also when only the payment read has it`, () => {
      const payment = { status: 'REJECTED', reasonMessage: 'The receiving bank refused it.' };
      expect(whereItIs({ route, tracking: track('SENT', { steps: [sent] }), payment, gets: null })).toEqual({ state: 'NOT_SENT', title: 'It was not sent', line: 'The receiving bank refused it.' });
      expect(whereItIs({ route, tracking: undefined, payment, gets: null })?.state).toBe('NOT_SENT');
    });
    it(`${route}: a payment still with the network is on its way`, () => {
      expect(whereItIs({ route, tracking: track('SENT'), payment: { status: 'PENDING' }, gets: null })).toMatchObject({ state: 'MOVING', title: 'On its way' });
    });
  }

  it('nothing is said while nothing was read', () => {
    expect(whereItIs({ route: 'SWIFT', tracking: undefined, gets: null })).toBeNull();
  });
});
