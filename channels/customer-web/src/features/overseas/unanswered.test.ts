import { afterEach, describe, expect, it, vi } from 'vitest';
import type { FxQuote } from '../../api/overseasApi';
import type { Account } from '../../api/types';
import { forget, keep, kept, unanswered } from './unanswered';

const quote = { quoteId: 'fxq_1', quotedAt: '2026-12-28T04:00:00Z', expiresAt: '2026-12-28T04:02:00Z' } as FxQuote;
const own = (...ids: string[]) => ids.map((accountId) => ({ accountId }) as Account);

afterEach(() => {
  vi.restoreAllMocks();
  forget('a1');
  forget('b1');
});

describe('an overseas order whose answer has not come', () => {
  it('is over only after the full hold, counted on this device, whatever its clock says', () => {
    const wrongClock = Date.parse('2027-06-01T00:00:00Z');
    expect(unanswered(quote, wrongClock, 'a1', 'SWIFT').overAt).toBeGreaterThan(wrongClock + 120_000);
  });

  it('is kept for its own customer, and another customer neither sees nor replaces it', () => {
    const first = unanswered(quote, 0, 'a1', 'SWIFT');
    keep(first);
    expect(kept(own('b1'))).toBeNull();
    keep(unanswered({ ...quote, quoteId: 'fxq_2' }, 0, 'b1', 'PAYNOW_XB'));
    expect(kept(own('a2', 'a1'))).toEqual(first);
    forget('b1');
    expect(kept(own('a1'))).toEqual(first);
    forget('a1');
    expect(kept(own('a1'))).toBeNull();
  });

  it('is kept until the app is closed when the device stores nothing', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked');
    });
    keep(unanswered(quote, 0, 'a1', 'SWIFT'));
    expect(kept(own('a1'))?.quoteId).toBe('fxq_1');
  });
});
