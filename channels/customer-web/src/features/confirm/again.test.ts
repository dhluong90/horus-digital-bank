import { expect, it } from 'vitest';
import type { Receipt } from '../../api/activityApi';
import { againOf } from './again';

const receipt = (paymentType: string) => ({ fromAccountId: '100-1', payment: { paymentId: 'p1', paymentType, status: 'EXPIRED', toAccountId: '100-2', amount: { currency: 'SGD', amountMinor: 5000 }, progress: { headline: '', detail: '' } } }) as unknown as Receipt;

it('a transfer between own accounts starts again on the transfer form (#716)', () => {
  expect(againOf(receipt('INTERNAL_TRANSFER'))).toMatchObject({ form: 'transfer', toAccountId: '100-2', amount: { amountMinor: 5000 } });
});

it('a QR payment starts again with the scan, although its receipt says PayNow (#716)', () => {
  expect(againOf(receipt('SG_P2P'), { type: 'SGQR' })?.form).toBe('qr');
  expect(againOf(receipt('SG_P2P'))?.form).toBe('paynow');
});

it('a kind this app has no form for offers no new start', () => {
  expect(againOf(receipt('SOMETHING_NEW'))).toBeNull();
});
