import { describe, expect, it } from 'vitest';
import { appliesTo } from '../approvals/model';
import { groupCaps, limitTypeOptions, sortCaps, switchTypeOptions } from './LimitsScreen';

const sgd = (amountMinor: number) => ({ currency: 'SGD', amountMinor });
const cap = (limitType: string, channel: string, per: number) => ({ limitType, channel, dailyLimit: sgd(100_000), perPaymentLimit: sgd(per), approvedBy: 'u', approvedAt: '2026-12-23T00:00:00Z' });

describe('bank caps by channel', () => {
  it('keeps one payment type together, all channels first', () => {
    const rows = sortCaps([cap('SG_FAST', 'WEB', 20_000), cap('SG_P2P', 'ALL', 1), cap('SG_FAST', 'MOBILE', 10_000), cap('SG_FAST', 'ALL', 50_000)]);
    expect(rows.map((c) => `${c.limitType}/${c.channel}`)).toEqual(['SG_FAST/ALL', 'SG_FAST/MOBILE', 'SG_FAST/WEB', 'SG_P2P/ALL']);
  });

  it('names the channel so three caps of one type read differently', () => {
    expect(['ALL', 'WEB', 'MOBILE'].map((ch) => appliesTo({ limitType: 'SG_FAST', channel: ch }))).toEqual(['Pay Anyone (any kind), All channels', 'Pay Anyone (any kind), Web', 'Pay Anyone (any kind), Mobile']);
  });

  it('offers bills once, also after a cap on bills is in force', () => {
    const configured = ['SG_P2P', 'SG_FAST', 'SG_BILL', 'SG_INTERNAL_THIRD_PARTY'];
    expect(limitTypeOptions([], configured)).toEqual(configured);
    expect(limitTypeOptions(['BILL_PAYMENT'], configured)).toEqual(['BILL_PAYMENT', 'SG_P2P', 'SG_FAST', 'SG_INTERNAL_THIRD_PARTY']);
  });

  it('keeps a limit on internal transfers apart from one on own transfers', () => {
    expect(limitTypeOptions(['INTERNAL_TRANSFER', 'OWN_TRANSFER'], [])).toEqual(['INTERNAL_TRANSFER', 'OWN_TRANSFER']);
  });

  it('names a payment type once over its channels', () => {
    const groups = groupCaps([cap('SG_FAST', 'WEB', 20_000), cap('SG_P2P', 'ALL', 1), cap('SG_FAST', 'ALL', 50_000)]);
    expect(groups.map((g) => [g.limitType, g.caps.map((c) => c.channel)])).toEqual([['SG_FAST', ['ALL', 'WEB']], ['SG_P2P', ['ALL']]]);
  });
});

describe('switch of a payment type', () => {
  it('offers each type of the server once, in plain words', () => {
    const options = switchTypeOptions(['INTERNAL_TRANSFER', 'SG_BILL', 'SG_FAMILY_ALLOWANCE', 'SG_FAST_ACCOUNT', 'SG_P2P', 'SG_SWIFT_OUT', 'SG_XB_PAYNOW']);
    expect(options.map((o) => o.label)).toEqual(['Bill payment', 'Family allowance', 'Overseas by bank transfer', 'Overseas by PayNow', 'Pay Anyone to an account', 'PayNow', 'Transfer between own accounts']);
    expect(options.find((o) => o.label.startsWith('Pay Anyone'))?.code).toBe('SG_FAST_ACCOUNT');
  });
});
