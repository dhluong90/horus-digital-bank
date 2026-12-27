import { describe, expect, it } from 'vitest';
import { ApiError } from '../../api/client';
import type { PaymentBlock } from '../../api/queries';
import { blockTypeOptions, canBlock, whyNotLift, changedNote, customerCell, lookupOutcome, sortBlocks, stoppedWord } from './model';

const block = (over: Partial<PaymentBlock>): PaymentBlock =>
  ({ blockId: 'b', status: 'PENDING_APPROVAL', reason: 'x', createdBy: 'u', createdAt: '2026-12-27T01:00:00Z', expiresAt: '2026-12-28T01:00:00Z', version: 1, ...over }) as PaymentBlock;

describe('the list of blocks', () => {
  it('puts waiting blocks first, the nearest lapse on top, then approved ones newest first', () => {
    const rows = sortBlocks([
      block({ blockId: 'old', status: 'APPROVED', approvedAt: '2026-12-20T01:00:00Z' }),
      block({ blockId: 'late', expiresAt: '2026-12-28T09:00:00Z' }),
      block({ blockId: 'new', status: 'APPROVED', approvedAt: '2026-12-26T01:00:00Z' }),
      block({ blockId: 'soon', expiresAt: '2026-12-28T03:00:00Z' }),
    ]);
    expect(rows.map((b) => b.blockId)).toEqual(['soon', 'late', 'new', 'old']);
  });

  it('names the customer by the masked name, by the number alone when no name was checked, or as every customer', () => {
    expect(customerCell(block({ partyId: 'C-1001', partyNameMasked: 'Satish K***' }))).toEqual({ main: 'Satish K***', small: 'Customer ••••1001' });
    expect(customerCell(block({ partyId: 'C-5520' }))).toEqual({ main: 'Customer ••••5520', small: 'Name not checked' });
    expect(customerCell(block({}))).toEqual({ main: 'Every customer', small: undefined });
  });

  it('says every type unless the block names one, and reads the name its orders are sent under', () => {
    expect(stoppedWord(block({}))).toBe('All payment types');
    expect(stoppedWord(block({ orderPaymentType: 'SG_FAST_ACCOUNT' }))).toBe('Pay Anyone to an account');
  });

  it('lists the payment types the API names, by their wording', () => {
    expect(blockTypeOptions(['SG_P2P', 'SG_BILL']).map((o) => o.code)).toEqual(['SG_BILL', 'SG_P2P']);
  });
});

describe('finding a customer before a block', () => {
  const problem = (status: number, code?: string) => new ApiError({ status, ...(code ? { code } : {}) });

  it('reads a name as found, 404 and 422 as no such customer, and 503 as the lookup being down', () => {
    expect(lookupOutcome({ nameMasked: 'Satish K***' }, null)).toEqual({ state: 'found', name: 'Satish K***' });
    expect(lookupOutcome(undefined, problem(404, 'CUSTOMER_NOT_FOUND')).state).toBe('unknown');
    expect(lookupOutcome(undefined, problem(422, 'VALIDATION_FAILED')).state).toBe('unknown');
    expect(lookupOutcome(undefined, problem(503, 'CUSTOMER_UNAVAILABLE')).state).toBe('down');
    expect(lookupOutcome(undefined, null).state).toBe('idle');
  });

  it('keeps any other failure as a failure, so the block cannot start', () => {
    const outcome = lookupOutcome(undefined, problem(500));
    expect(outcome.state).toBe('failed');
    expect(canBlock(outcome, 'a reason')).toBe(false);
    expect(canBlock({ state: 'unknown' }, 'a reason')).toBe(false);
  });

  it('starts with a reason and a name found, or a lookup that was down, and never without a reason', () => {
    expect(canBlock({ state: 'found', name: 'x' }, 'Lost phone')).toBe(true);
    expect(canBlock({ state: 'down' }, 'Lost phone')).toBe(true);
    expect(canBlock({ state: 'found', name: 'x' }, '  ')).toBe(false);
    expect(canBlock({ state: 'idle' }, 'Lost phone')).toBe(false);
  });
});

describe('a block someone else changed', () => {
  const now = new Date('2026-12-27T02:00:00Z');
  it('says who lifted it, who approved it, or that it lapsed', () => {
    expect(changedNote(block({ status: 'LIFTED', liftedByName: 'Daniel Koh' }), now)).toBe('Daniel Koh already lifted this block.');
    expect(changedNote(block({ status: 'LIFTED' }), now)).toBe('A colleague already lifted this block.');
    expect(changedNote(block({ status: 'APPROVED', approvedByName: 'Daniel Koh' }), now)).toBe('Daniel Koh approved this block. You can still lift it.');
    expect(changedNote(block({ status: 'LAPSED' }), now)).toBe('This block has lapsed. The customer can pay.');
    expect(changedNote(block({ expiresAt: '2026-12-27T01:00:00Z' }), now)).toBe('This block has lapsed. The customer can pay.');
    expect(changedNote(block({}), now)).toBeNull();
  });
});

describe('who lifts an approved block', () => {
  const me = (subject: string, linkedCustomers: string[] = []) => ({ subject, linkedCustomers });
  it('is never the person who asked for it, nor the customer themselves', () => {
    const b = block({ status: 'APPROVED', createdBy: 'usr_a', partyId: 'C-1' });
    expect(whyNotLift(b, me('usr_a'))).toBe('asker');
    expect(whyNotLift(b, me('usr_b', ['C-1']))).toBe('ownAccount');
    expect(whyNotLift(b, me('usr_b'))).toBeNull();
  });
});
