import { useState } from 'react';
import type { Account } from '../../api/types';

/**
 * The account the money comes from: the first one until the customer chooses another. Accounts read again in another order, or
 * without this one, never swap it for another: the request stays the same and the bank decides whether it can still be used.
 */
export function useSource(accounts: ReadonlyArray<Account>, startWith?: string) {
  const [held, choose] = useState<Account | undefined>(accounts.find((a) => a.accountId === startWith) ?? accounts[0]);
  if (!held && accounts[0]) choose(accounts[0]);
  const source = accounts.find((a) => a.accountId === held?.accountId) ?? held;
  return [source, choose] as const;
}
