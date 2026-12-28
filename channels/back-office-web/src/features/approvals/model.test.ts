import { describe, expect, it } from 'vitest';
import type { BankLimitChange, KillSwitchChange, OperatorRecall, PaymentBlock, RepairCase, RepairCaseDetail } from '../../api/queries';
import { SCOPE } from '../../config';
import { blockDiff, blockItem, blockOutcome, changeOutcome, isOwn, liftHint, recallAnswerSentence, recallItem, recallPayee, recallPayment, repairOutcome, stopsChanged, stopsInForce, stopsPayments } from './model';
import { word } from '../../labels';

const block = (over: Partial<PaymentBlock>): PaymentBlock =>
  ({ blockId: 'blk_1', status: 'PENDING_APPROVAL', reason: 'Scam alert', createdBy: 'usr_a', createdAt: '2026-12-24T00:00:00Z', expiresAt: '2026-12-24T12:00:00Z', version: 1, ...over }) as PaymentBlock;

describe('an operator block in the approvals', () => {
  it('names the customer and the payment type, so the approver sees all of what it stops', () => {
    const both = block({ partyId: 'party_siti', paymentType: 'SG_P2P' });
    expect(blockItem(both).title).toMatch(/^Block payments from .*siti: PayNow$/);
    expect(blockDiff(both).map((r) => r.after).slice(1)).toEqual([expect.stringContaining('siti'), 'PayNow']);
  });

  it.each<[PaymentBlock['paymentType'] | undefined, string, string]>([
    ['SG_FAST', 'SG_FAST_ACCOUNT', 'Pay Anyone to an account'],
    [undefined, 'SG_SWIFT_OUT', word('paymentType', 'SG_SWIFT_OUT')],
    [undefined, 'SG_NEW_TYPE', word('paymentType', 'SG_NEW_TYPE')],
  ])('reads the name orders are sent under, so a block listed as %s is not shown as covering every type', (paymentType, orderPaymentType, name) => {
    const one = block({ partyId: 'party_siti', ...(paymentType ? { paymentType } : {}), orderPaymentType });
    expect(name).not.toBe('');
    expect(blockItem(one).title).toMatch(new RegExp(`siti: ${name}$`));
    expect(blockDiff(one).at(-1)?.after).toBe(name);
  });

  it('says all payment types when none is named', () => {
    expect(blockItem(block({ partyId: 'party_siti' })).title).toMatch(/siti$/);
    expect(blockDiff(block({ partyId: 'party_siti' })).at(-1)?.after).toBe('All payment types');
  });

  it('tells the approver of a block what keeps running', () => {
    expect(stopsPayments(blockItem(block({ partyId: 'party_siti' })))).toBe(true);
  });
});

describe('lifting a block', () => {
  const now = new Date('2026-12-24T01:00:00Z');
  const siti = block({ partyId: 'party_siti' });

  it('says the customer can pay again when no other block is in force', () => {
    const over = [
      block({ blockId: 'blk_2', partyId: 'party_siti', status: 'LIFTED' }),
      block({ blockId: 'blk_3', partyId: 'party_siti', expiresAt: '2026-12-24T00:30:00Z' }),
      block({ blockId: 'blk_4', partyId: 'party_ravi', status: 'APPROVED' }),
    ];
    expect(liftHint(siti, [siti, ...over], now)).toBe('The customer can pay again at once.');
    const everyone = { ...siti, partyId: undefined } as unknown as PaymentBlock;
    expect(liftHint(everyone, [everyone], now)).toBe('Customers can pay again at once.');
    expect(blockItem(everyone).title).toMatch(/ from every customer$/);
  });

  it.each([
    ['the same customer', block({ blockId: 'blk_2', partyId: 'party_siti', status: 'APPROVED' })],
  ])('does not promise it while a block on %s stays in force', (_, other) => {
    expect(liftHint(siti, [siti, other], now)).toBe('Another block still stops payments.');
  });
});

describe('a request to resume a payment type', () => {
  const stop = (changeId: string, reason: string) => ({ changeId, reason, approvedBy: 'usr_b', approvedAt: '2026-12-24T00:00:00Z' });
  const state = (...stops: ReturnType<typeof stop>[]) => [{ paymentType: 'SG_P2P', killSwitch: true, reason: 'x', changeId: 'x', approvedBy: 'usr_b', approvedAt: '2026-12-24T00:00:00Z', stops }];
  const resume = (liftsChangeIds?: string[]) => ({ changeId: 'ksc_on', paymentType: 'SG_P2P', killSwitch: false, liftsChangeIds }) as KillSwitchChange;

  it('shows every stop it lifts', () => {
    expect(stopsInForce(resume(['a', 'b']), state(stop('a', 'Fraud case 77'), stop('b', 'Core maintenance'))).map((s) => s.reason)).toEqual(['Fraud case 77', 'Core maintenance']);
  });

  it('is out of date once the stops in force are others than it was asked for', () => {
    const both = state(stop('a', 'Fraud case 77'), stop('b', 'Core maintenance'));
    expect(stopsChanged(resume(['b', 'a']), both)).toBe(false);
    expect(stopsChanged(resume(['b']), both)).toBe(true);
    expect(stopsChanged(resume(undefined), both)).toBe(true);
    expect(stopsChanged({ ...resume(), killSwitch: true }, both)).toBe(false);
  });
});

describe('how a request ended', () => {
  const asked = { status: 'AWAITING_APPROVAL', preparedAt: '2026-12-24T01:00:00Z', rejectCount: 0 } as RepairCase;
  it('says nothing while a request waits', () => {
    expect(changeOutcome({ status: 'PENDING_APPROVAL' } as BankLimitChange)).toBeUndefined();
    expect(blockOutcome(block({}))).toBeUndefined();
    expect(repairOutcome({ repairCase: asked, audit: [] }, asked)).toBeUndefined();
  });

  it('names who decided a limit or a switch, when and why', () => {
    const at = '2026-12-24T02:00:00Z';
    expect(changeOutcome({ status: 'APPROVED', decidedBy: 'usr_b', decidedAt: at } as BankLimitChange)).toMatchObject({ verb: 'approved', by: 'usr_b', at });
    expect(changeOutcome({ status: 'REJECTED', decidedBy: 'usr_b', decidedAt: at, decisionReason: 'Too tight' } as KillSwitchChange)).toMatchObject({ verb: 'rejected', reason: 'Too tight' });
  });

  it('tells a lifted block from one that ran out with nobody deciding', () => {
    expect(blockOutcome(block({ status: 'APPROVED', approvedBy: 'usr_b' }))).toMatchObject({ verb: 'approved', by: 'usr_b' });
    expect(blockOutcome(block({ status: 'LIFTED', liftedBy: 'usr_b', liftedByName: 'Omar Lee', liftedReason: 'Phone found' }))).toMatchObject({ verb: 'lifted', by: 'usr_b', byName: 'Omar Lee', reason: 'Phone found' });
    expect(blockOutcome(block({ status: 'LAPSED' }))).toMatchObject({ verb: 'lapsed', by: undefined, at: '2026-12-24T12:00:00Z' });
  });

  it('reads a repair back in the queue as sent back', () => {
    const refused = { action: 'REJECTED', actor: 'usr_b', actorName: 'Daniel Koh', at: '2026-12-24T02:00:00Z', detail: 'Check again' } as RepairCaseDetail['audit'][number];
    const now = (c: Partial<RepairCase>, audit: RepairCaseDetail['audit'] = []) => ({ repairCase: { ...asked, ...c }, audit });
    expect(repairOutcome(now({ status: 'OPEN', preparedAt: undefined as never }, [refused]), asked)).toMatchObject({ verb: 'rejected', byName: 'Daniel Koh', reason: 'Check again' });
    expect(repairOutcome(now({ status: 'DONE', decidedByName: 'Daniel Koh' }), asked)).toMatchObject({ verb: 'approved', byName: 'Daniel Koh' });
    expect(repairOutcome(now({ status: 'DONE', outcome: 'SUPERSEDED' }), asked)).toMatchObject({ verb: 'endedByHub', by: undefined });

    // A newer proposal was approved, or sent back too: the earlier one keeps its own refusal, whatever the order of the entries.
    const later = { ...refused, actorName: 'Omar Lee', at: '2026-12-24T04:00:00Z', detail: 'Second reason' };
    expect(repairOutcome(now({ status: 'DONE', preparedAt: '2026-12-24T03:00:00Z', decidedByName: 'Omar Lee' }, [refused]), asked)).toMatchObject({ verb: 'rejected', byName: 'Daniel Koh' });
    expect(repairOutcome(now({ status: 'OPEN' }, [later, refused]), asked)).toMatchObject({ verb: 'rejected', byName: 'Daniel Koh', reason: 'Check again' });
  });
});

describe('a block carries names, and a checker lifts it', () => {
  it('names the customer by the masked name and the maker by name, never by id', () => {
    const item = blockItem(block({ partyId: 'party_siti', partyNameMasked: 'Siti N***', createdByName: 'Rina Lau' }));
    expect(item.title).toBe('Block payments from Siti N***');
    expect(item.preparedByName).toBe('Rina Lau');
    expect(blockItem(block({ partyId: 'C-5520' })).title).toBe('Block payments from Customer ••••5520');
  });

  it('is decided by a checker, so a maker only reads it', () => {
    expect(blockItem(block({})).decideScope).toBe(SCOPE.check);
  });
});

describe('a request for money back in the approvals', () => {
  const recall = (over: { [K in keyof OperatorRecall]?: OperatorRecall[K] | undefined } = {}): OperatorRecall =>
    ({ recallId: 'rcl_1', paymentId: 'pay_1', partyId: 'C-1001', status: 'REQUESTED', requestedAt: '2026-12-24T00:00:00Z', amount: { currency: 'SGD', amountMinor: 25000 }, creditorNameMasked: 'Ben L***', ...over }) as OperatorRecall;

  it('shows the amount without a payee name, and says that the name is missing', () => {
    const noName = recall({ creditorNameMasked: undefined });
    expect(recallItem(noName).title).toBe('S$250.00 back, no payee name');
    expect(recallPayment(noName)).toBe('S$250.00, no payee name on record');
    expect(recallAnswerSentence('SENT', recallPayee(noName))).toBe("Approved. We asked the payee's bank.");
    expect(recallPayment(recall())).toBe('S$250.00 to Ben L***');
  });

  it('reads as the amount and the masked payee, or plainly when the amount is missing', () => {
    expect(recallItem(recall()).title).toBe('S$250.00 back from Ben L***');
    expect(recallItem(recall({ amount: undefined })).title).toBe('Money back request');
  });

  it('is decided with the recall scope', () => {
    expect(recallItem(recall()).decideScope).toBe(SCOPE.recall);
  });

  it('is the caller\'s own when the token links them to the customer, and never when it links nobody', () => {
    const item = recallItem(recall());
    expect(isOwn(item, { subject: 'usr_a', linkedCustomers: ['C-9', 'C-1001'] })).toBe(true);
    expect(isOwn(item, { subject: 'usr_a', linkedCustomers: [] })).toBe(false);
    expect(isOwn(blockItem(block({})), { subject: 'usr_a', linkedCustomers: ['C-1001'] })).toBe(true);
  });

  it.each([
    ['APPROVED', "Approved. We are asking Ben L***'s bank."],
    ['SENT', "Approved. We asked Ben L***'s bank."],
    ['ACCEPTED', 'Their bank agreed.'],
    ['REFUSED', 'Their bank said no.'],
    ['REJECTED', 'Turned down. The customer can see it.'],
  ] as const)('says %s in words', (status, sentence) => {
    expect(recallAnswerSentence(status, 'Ben L***')).toBe(sentence);
  });
});
