import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Account } from '../../api/types';
import { forget, keep, openOrder, ownerOf, type OpenOrder } from './openOrder';

const account = (accountId: string): Account => ({ accountId, name: 'Everyday', maskedNumber: '0001', balance: { currency: 'SGD', amountMinor: 1 }, availableBalance: { currency: 'SGD', amountMinor: 1 } });
const DAY = 86_400_000;
const note = async (owner = 'a1', over: Partial<OpenOrder> = {}): Promise<OpenOrder> => {
  const requestKey = over.requestKey ?? 'k1';
  return { requestKey, form: 'overseas', route: 'SWIFT', startedAt: new Date().toISOString(), overAt: new Date(Date.now() + 120_000).toISOString(), owner: await ownerOf(requestKey, owner), ...over };
};
const daysAgo = (n: number) => new Date(Date.now() - n * DAY).toISOString();
const mine = () => openOrder('overseas', [account('a1'), account('a2')]);
const stored = () => JSON.stringify({ ...localStorage });

afterEach(() => localStorage.clear());

describe('an order without an answer, noted on the device', () => {
  it('is there again until it is forgotten, and does not hold the account in plain', async () => {
    const order = await note('100-200001-1');
    keep(order);
    expect(stored()).not.toContain('100-200001-1');
    expect(await openOrder('overseas', [account('100-200001-1')])).toEqual(order);
    forget('k1');
    expect(await openOrder('overseas', [account('100-200001-1')])).toBeNull();
  });

  it("another customer's note is not used, and is still there for them", async () => {
    keep(await note('someone-else'));
    expect(await mine()).toBeNull();
    expect((await openOrder('overseas', [account('someone-else')]))?.requestKey).toBe('k1');
  });

  it("an own note stays however old it is; another customer's goes after seven days, one that cannot be read at once", async () => {
    keep(await note('a1', { startedAt: daysAgo(40) }));
    keep(await note('someone-else', { requestKey: 'k2', startedAt: daysAgo(8) }));
    keep(await note('someone-else', { requestKey: 'k4', startedAt: daysAgo(6) }));
    localStorage.setItem('open-order:k3', '{');
    expect((await mine())?.requestKey).toBe('k1');
    expect(Object.keys(localStorage).sort()).toEqual(['open-order:k1', 'open-order:k4']);
  });

  it('when the hash fails, no note counts as the own one and none is lost', async () => {
    keep(await note('a1', { startedAt: daysAgo(8) }));
    const before = stored();
    const digest = vi.spyOn(crypto.subtle, 'digest').mockRejectedValue(new Error('no hash here'));
    await expect(mine()).rejects.toThrow();
    expect(stored()).toBe(before);
    digest.mockRestore();
    expect((await mine())?.requestKey).toBe('k1');
  });

  it('a note with the account in plain is rewritten, for its owner and for another customer', async () => {
    keep(await note('a1', { owner: 'plain-1' }));
    keep(await note('a1', { requestKey: 'k2', owner: 'plain-2' }));
    expect((await openOrder('overseas', [account('plain-1')]))?.requestKey).toBe('k1');
    expect(stored()).not.toContain('plain-');
    expect((await openOrder('overseas', [account('plain-2')]))?.requestKey).toBe('k2');
  });

  it('a note of the earlier form, which has no request key, is removed', async () => {
    localStorage.setItem('overseas-unanswered:a1', JSON.stringify({ quoteId: 'fxq_1', accountId: 'a1' }));
    expect(await mine()).toBeNull();
    expect(localStorage).toHaveLength(0);
  });
});
