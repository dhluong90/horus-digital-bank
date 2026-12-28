import { afterEach, describe, expect, it } from 'vitest';
import type { Account } from '../../api/types';
import { forget, keep, openOrder, type OpenOrder } from './openOrder';

const account = (accountId: string): Account => ({ accountId, name: 'Everyday', maskedNumber: '0001', balance: { currency: 'SGD', amountMinor: 1 }, availableBalance: { currency: 'SGD', amountMinor: 1 } });
const DAY = 86_400_000;
const note = (over: Partial<OpenOrder> = {}): OpenOrder => ({ requestKey: 'k1', form: 'overseas', route: 'SWIFT', startedAt: new Date().toISOString(), overAt: new Date(Date.now() + 120_000).toISOString(), owner: 'a1', ...over });
const mine = () => openOrder('overseas', [account('a1'), account('a2')]);

afterEach(() => localStorage.clear());

describe('an order without an answer, noted on the device', () => {
  it('is there again until it is forgotten', () => {
    keep(note());
    expect(mine()).toEqual(note({ startedAt: mine()?.startedAt ?? '', overAt: mine()?.overAt ?? '' }));
    forget('k1');
    expect(mine()).toBeNull();
  });

  it("another customer's note is neither shown nor removed", () => {
    keep(note({ requestKey: 'k2', owner: 'someone-else' }));
    expect(mine()).toBeNull();
    expect(openOrder('overseas', [account('someone-else')])?.requestKey).toBe('k2');
  });

  it("an own note stays however old it is; another customer's goes after 30 days, one that cannot be read at once", () => {
    keep(note({ startedAt: new Date(Date.now() - 40 * DAY).toISOString() }));
    keep(note({ requestKey: 'k2', owner: 'someone-else', startedAt: new Date(Date.now() - 31 * DAY).toISOString() }));
    localStorage.setItem('open-order:k3', '{');
    expect(mine()?.requestKey).toBe('k1');
    expect(Object.keys(localStorage)).toEqual(['open-order:k1']);
  });
});
