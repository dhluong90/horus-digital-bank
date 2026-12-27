import type { ActEntry, ActPayment } from '../../api/activityApi';
import type { Account } from '../../api/types';

/**
 * A transfer between two of the customer's own accounts has no payee. The server names the two accounts, and the app reads the other
 * one from the customer's own list. An id that is not in the list is never shown, so a payment to anyone else gains no name.
 */
export function withOwnAccountName(p: ActPayment, viewing: string, accounts: Account[]): ActPayment {
  if (p.payeeName || !p.fromAccountId || !p.toAccountId) return p;
  const other = p.fromAccountId === viewing ? p.toAccountId : p.toAccountId === viewing ? p.fromAccountId : undefined;
  const name = accounts.find((a) => a.accountId === other)?.name;
  return name ? { ...p, payeeName: name } : p;
}

export const entryWithOwnName = (e: ActEntry, viewing: string, accounts: Account[]): ActEntry =>
  e.payment ? { ...e, payment: withOwnAccountName(e.payment, viewing, accounts) } : e;
