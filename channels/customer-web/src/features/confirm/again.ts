import type { Receipt } from '../../api/activityApi';
import type { Money } from '../../money';

export type AgainForm = 'transfer' | 'account' | 'paynow' | 'qr' | 'bills' | 'overseas';

/** What is known of a payment that was not sent, to fill in the form for a new one. The bank reads a payee back masked, so only a saved one can be filled in. */
export interface Again {
  form: AgainForm;
  /** What was to be sent; abroad, what they were to get, in their currency. */
  amount?: Money;
  fromAccountId?: string;
  toAccountId?: string;
  /** The bank's own type, for one it added by configuration. */
  channelType?: string;
  payeeId?: string;
}

const FORM_OF: Readonly<Record<string, AgainForm>> = {
  OWN_TRANSFER: 'transfer',
  INTERNAL_TRANSFER: 'transfer',
  SG_INTERNAL_OWN: 'transfer',
  SG_FAST: 'account',
  SG_FAST_ACCOUNT: 'account',
  SG_P2P: 'paynow',
  PAYNOW_PROXY: 'paynow',
  SGQR: 'qr',
  BILL: 'bills',
  BILL_PAYMENT: 'bills',
  SG_BILL: 'bills',
  SG_SWIFT_OUT: 'overseas',
  SG_XB_PAYNOW: 'overseas',
};

/** The form that makes the same kind of payment, or null for a kind this app has no form for (D-107). */
export function againOf(receipt: Receipt, known: { type?: string | undefined; channelType?: string | undefined; payeeId?: string | undefined; creditAmount?: Money | null | undefined } = {}): Again | null {
  const p = receipt.payment;
  // A type the bank added is paid on the PayNow screen, under its own name.
  // The type it was started with comes first: on the receipt a QR payment reads as PayNow.
  const form = known.channelType ? 'paynow' : (FORM_OF[known.type ?? ''] ?? FORM_OF[p.paymentType ?? '']);
  if (!form) return null;
  const amount = form === 'overseas' ? known.creditAmount : p.amount;
  return {
    form,
    ...(amount ? { amount } : {}),
    ...(receipt.fromAccountId ? { fromAccountId: receipt.fromAccountId } : {}),
    ...(known.channelType ? { channelType: known.channelType } : {}),
    ...(known.payeeId ? { payeeId: known.payeeId } : {}),
    ...(p.toAccountId ? { toAccountId: p.toAccountId } : {}),
  };
}
