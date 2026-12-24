import { expect, it } from 'vitest';
import { orderTone } from './labels';

// The order states are those of the payments contract (OrderStateV2). SETTLED is the one that means finished.
it('shows a settled payment as done, green, not as waiting', () => {
  expect(orderTone('SETTLED')).toBe('ok');
});

it('keeps an unfinished or troubled payment out of green', () => {
  expect(orderTone('SENT')).toBe('wait');
  expect(orderTone('ROUTED')).toBe('wait');
  expect(orderTone('PENDING_AUTH')).toBe('wait');
  expect(orderTone('UNKNOWN')).toBe('bad');
  expect(orderTone('RETURNED')).toBe('bad');
});
