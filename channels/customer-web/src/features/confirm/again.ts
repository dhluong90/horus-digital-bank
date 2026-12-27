import type { Receipt } from '../../api/activityApi';
import type { Money } from '../../money';

export type AgainForm = 'transfer' | 'account' | 'paynow' | 'qr' | 'bills' | 'overseas';

/** What is known of a payment that was not sent, to fill in the form for a new one. The bank never reads a payee back unmasked, so the customer chooses the payee again. */
export interface Again {
  form: AgainForm;
  amount?: Money;
  fromAccountId?: string;
  toAccountId?: string;
  /** The bank's own type, for one it added by configuration. */
  channelType?: string;
}

const FORM_OF: Readonly<Record<string, AgainForm>> = {
  OWN_TRANSFER: 'transfer',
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
export function againOf(receipt: Receipt, channelType?: string): Again | null {
  const p = receipt.payment;
  // A type the bank added is paid on the PayNow screen, under its own name.
  const form = channelType ? 'paynow' : FORM_OF[p.paymentType ?? ''];
  if (!form) return null;
  return {
    form,
    ...(p.amount ? { amount: p.amount } : {}),
    ...(receipt.fromAccountId ? { fromAccountId: receipt.fromAccountId } : {}),
    ...(channelType ? { channelType } : {}),
    ...(p.toAccountId ? { toAccountId: p.toAccountId } : {}),
  };
}
