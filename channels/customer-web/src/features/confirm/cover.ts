import type { Money } from '../../api/types';

/**
 * What the code sheet shows of the payment it covers. Every row is optional: a row with no value is left out, and the app never
 * makes one up. The amount is the one the bank sends in the payment's status.
 */
export interface Cover {
  amount: Money;
  to?: string;
  account?: string;
  /** The account the money comes from, when the bank's answer names it (a payment opened again from Activity). */
  from?: string;
  /** A plan: its first day and how it repeats, as the customer read them on Review. */
  firstDay?: string;
  repeats?: string;
  /** The customer has not paid this payee before, and Review said so. */
  first?: boolean;
}

interface Who {
  to?: string | undefined;
  account?: string | undefined;
  from?: string | undefined;
  firstDay?: string | undefined;
  repeats?: string | undefined;
  first?: boolean | undefined;
  /** Words for "To" when a large payment has no payee name; a small one leaves the row out. */
  signingTo?: string | undefined;
}

const present = (v: string | undefined) => (v && v.trim() !== '' ? v : undefined);

/** A payment's sheet may take a code only when it shows the amount and who is paid. */
export const hasDetails = (c: Cover | undefined): c is Cover => !!c && !!present(c.to);

/** The rows of a cover, in the order they are shown, with the empty ones left out. */
export function coverRows(c: Cover): Array<{ key: 'amount' | 'to' | 'account' | 'from' | 'firstDay' | 'repeats'; value: string }> {
  return [
    ...(present(c.to) ? [{ key: 'to' as const, value: c.to as string }] : []),
    ...(present(c.account) ? [{ key: 'account' as const, value: c.account as string }] : []),
    ...(present(c.from) ? [{ key: 'from' as const, value: c.from as string }] : []),
    ...(present(c.firstDay) ? [{ key: 'firstDay' as const, value: c.firstDay as string }] : []),
    ...(present(c.repeats) ? [{ key: 'repeats' as const, value: c.repeats as string }] : []),
  ];
}

/**
 * The props the code sheet takes from a payment's status: `signing` when the bank asks for a signature (the sheet is then titled
 * for approval), `cover` for any other code. Nothing here changes what is sent or which approval is made.
 */
export function coverOf(
  status: { amount?: Money | undefined; authentication?: { kind: string } | undefined } | null | undefined,
  who: Who,
): { signing: Cover } | { cover: Cover } | Record<string, never> {
  if (!status?.amount) return {};
  const base = (to: string | undefined): Cover => ({
    amount: status.amount as Money,
    ...(present(to) ? { to: to as string } : {}),
    ...(present(who.account) ? { account: who.account as string } : {}),
    ...(present(who.from) ? { from: who.from as string } : {}),
    ...(present(who.firstDay) ? { firstDay: who.firstDay as string } : {}),
    ...(present(who.repeats) ? { repeats: who.repeats as string } : {}),
    ...(who.first ? { first: true } : {}),
  });
  return status.authentication?.kind === 'SIGNING' ? { signing: base(present(who.to) ?? who.signingTo) } : { cover: base(who.to) };
}
