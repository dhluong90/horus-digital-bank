import type { Money } from './types';

/**
 * One payment that waits for the customer's code, or that ran out of time for it a short while ago. The bank decides how long both
 * last. Nothing here says why the payment waits.
 */
export interface ToConfirm {
  paymentId: string;
  type: string;
  amount: Money;
  /** The customer's own account it is paid from. */
  fromAccountId: string;
  /** The saved payee, when it was made to one; empty otherwise. */
  payeeId: string;
  /** Masked by the bank; empty when it sends none. */
  payeeName: string;
  /** The bank's own type, for one it added by configuration; its name is in the list of ways to pay. */
  channelType: string;
  /** The code must be in by this time. */
  confirmBy: string;
  /** The time ran out: nothing was sent, and nothing can be confirmed any more. */
  timedOut: boolean;
}

const text = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');

/**
 * The payments to confirm, in the bank's order: waiting first, the soonest to end on top, then those that ran out of time, newest first.
 * The only place that knows the field names of `toConfirm` in `GET /v1/payments/held` (#716). An item that is not well formed is left
 * out; a server that does not send the list has nothing to confirm.
 */
export function toConfirmList(raw: unknown): ToConfirm[] {
  const list: unknown = raw && typeof raw === 'object' ? (raw as { toConfirm?: unknown }).toConfirm : undefined;
  if (!Array.isArray(list)) return [];
  return (list as unknown[]).flatMap((item): ToConfirm[] => {
    if (!item || typeof item !== 'object') return [];
    const i = item as Record<string, unknown>;
    const a = i['amount'] as Partial<Money> | null | undefined;
    const paymentId = text(i['paymentId']);
    const confirmBy = text(i['confirmBy']);
    // A state this app does not know is left out, as the contract asks (D-107).
    const state = text(i['state']);
    if (!paymentId || Number.isNaN(Date.parse(confirmBy)) || (state !== 'WAITING' && state !== 'NOT_CONFIRMED')) return [];
    if (!a || typeof a.currency !== 'string' || !Number.isSafeInteger(a.amountMinor)) return [];
    return [
      {
        paymentId,
        type: text(i['type']),
        amount: { currency: a.currency, amountMinor: a.amountMinor as number },
        fromAccountId: text(i['fromAccountId']),
        payeeId: text(i['payeeId']),
        payeeName: text(i['payeeNameMasked']),
        channelType: text(i['channelType']),
        confirmBy,
        timedOut: state === 'NOT_CONFIRMED',
      },
    ];
  });
}
