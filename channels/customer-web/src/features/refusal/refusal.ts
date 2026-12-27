import type { DailyLimit } from '../../api/types';

/** A payment the bank refused, as the payment read gives it (payments-bff contract: `reasonCode`, `reasonMessage`, `limit`). */
export interface Rejection {
  code: string | null;
  message: string | null;
  /** Where the limits stand, sent with a limit refusal when the server knows it. */
  limit: DailyLimit | null;
}

/** The payment routes that end on a refusal. Each one shows the same Harbour refusal screen. */
export const PAY_ROUTES = ['transfer', 'account', 'paynow', 'qr', 'bill'] as const;
export type PayRoute = (typeof PAY_ROUTES)[number];

/** A next step on the refusal screen. The first one is the primary button. */
export type RefusalAction = 'sendLeft' | 'change' | 'again' | 'checkAgain' | 'scanAgain' | 'payAgain' | 'choosePayee' | 'moneyLock' | 'changeLimit' | 'home' | 'done';

/** Which body the screen draws: the daily limit gauge, the most one payment can be, a limit of zero, the locked rows, the opening time, or a heading and one sentence. */
export type RefusalKind = 'dailyLimit' | 'onePayment' | 'limitZero' | 'locked' | 'coolingOff' | 'plain';

/** The wording stems under `reject.<key>.title` and `reject.<key>.body`. */
export const WORDED = [
  'LIMIT_EXCEEDED',
  'PER_PAYMENT_LIMIT_EXCEEDED',
  'NEW_PAYEE_CAP_EXCEEDED',
  'FUNDS_LOCKED',
  'INSUFFICIENT_FUNDS',
  'PAYMENT_BLOCKED',
  'PAYMENT_TYPE_SUSPENDED',
  'DIGITAL_PAYMENTS_FROZEN',
  'HUB_REJECTED',
  'NAME_MISMATCH',
  'CHECK_AGAIN',
  'STEP_UP_EXPIRED',
  'STEP_UP_ATTEMPTS_EXCEEDED',
  'HOLD_CANCELLED',
  'DUPLICATE_DECLINED',
  'DUPLICATE_NOT_CONFIRMED',
  'QR_AMOUNT_MISMATCH',
  'QR_REFERENCE_MISMATCH',
  'QR_EXPIRED',
  'PROXY_KIND_NOT_ALLOWED',
] as const;
export type Worded = (typeof WORDED)[number];

export interface RefusalPlan {
  kind: RefusalKind;
  /** The wording stem; `default` for a reason the app has no words for. */
  wording: Worded | 'default';
  /** Next steps, primary first. Never empty. */
  actions: readonly RefusalAction[];
  /** The title names the amount asked (a limit for one payment). */
  namesAmount: boolean;
  /** The name the customer typed is shown under the sentence. */
  showsEnteredName: boolean;
  /**
   * Where the sentence under the heading comes from: our wording for every reason we map, the bank's `reasonMessage` only for a reason
   * we have no words for (and for the limit of one payment when its figure is not known), none when the heading says it all.
   */
  body: 'ours' | 'bank' | 'none';
}

export interface RefusalContext {
  /** False when the amount cannot change (a QR that fixes it): "Change amount" becomes a fresh start. */
  amountEditable: boolean;
  /** False when the route has no way to Money Lock: the locked screen then offers home. */
  canOpenMoneyLock: boolean;
  /** True when the limits are known and leave nothing to send: every amount would be refused, so home is the only way on. */
  noLimitLeft?: boolean | undefined;
  /** True when the server gave the most that can be sent now within every limit. */
  sendableKnown?: boolean | undefined;
  /** True when nothing can be sent although the day is not used up: the limit for one payment is zero, and midnight changes nothing. */
  onePaymentZero?: boolean | undefined;
  /** True when the customer's own daily limit refused and the route can open Limits, where it is changed. */
  canChangeLimit?: boolean | undefined;
}

const ANY_ROUTE: ReadonlySet<string> = new Set([
  'LIMIT_EXCEEDED',
  'PER_PAYMENT_LIMIT_EXCEEDED',
  'NEW_PAYEE_CAP_EXCEEDED',
  'FUNDS_LOCKED',
  'INSUFFICIENT_FUNDS',
  'PAYMENT_BLOCKED',
  'PAYMENT_TYPE_SUSPENDED',
  'DIGITAL_PAYMENTS_FROZEN',
  'COOLING_OFF_ACTIVE',
  'HUB_REJECTED',
  'STEP_UP_EXPIRED',
  'STEP_UP_ATTEMPTS_EXCEEDED',
  'HOLD_CANCELLED',
  'DUPLICATE_DECLINED',
  'DUPLICATE_NOT_CONFIRMED',
]);
/** Raised when a PayNow payee or a scanned QR is checked against the payment type, so only those routes word it. */
const PAYEE_CODES: ReadonlySet<string> = new Set(['PROXY_KIND_NOT_ALLOWED']);
const QR_CODES: ReadonlySet<string> = new Set(['QR_AMOUNT_MISMATCH', 'QR_REFERENCE_MISMATCH', 'QR_EXPIRED']);

const plan = (kind: RefusalKind, wording: RefusalPlan['wording'], actions: readonly RefusalAction[], extra: Partial<RefusalPlan> = {}): RefusalPlan => ({
  kind,
  wording,
  actions,
  namesAmount: false,
  showsEnteredName: false,
  body: wording === 'default' ? 'bank' : 'ours',
  ...extra,
});

/**
 * One mapping from the BFF `reasonCode` to the refusal screen, for every payment route. The screen always says nothing was sent;
 * this decides the heading, the body and the next steps. A code the route does not know falls to the default wording.
 */
export function refusalFor(code: string | null, route: PayRoute, ctx: RefusalContext): RefusalPlan {
  const change: RefusalAction = ctx.amountEditable ? 'change' : route === 'qr' ? 'scanAgain' : 'again';
  const known = code !== null && (ANY_ROUTE.has(code) || (QR_CODES.has(code) && (route === 'qr' || route === 'paynow')) || (PAYEE_CODES.has(code) && (route === 'qr' || route === 'paynow')) || (code === 'NAME_MISMATCH' && route !== 'transfer' && route !== 'bill')) ? code : null;
  switch (known) {
    case 'PAYMENT_BLOCKED':
    case 'PAYMENT_TYPE_SUSPENDED':
    case 'DIGITAL_PAYMENTS_FROZEN':
      // Paused or switched off: a new amount would be refused again, so home is the only way on.
      return plan('plain', known, ['home']);
    case 'FUNDS_LOCKED':
      return plan('locked', 'FUNDS_LOCKED', [change, ctx.canOpenMoneyLock ? 'moneyLock' : 'home']);
    case 'LIMIT_EXCEEDED':
      if (ctx.onePaymentZero) return plan('limitZero', 'PER_PAYMENT_LIMIT_EXCEEDED', ['home']);
      if (ctx.noLimitLeft) return plan('dailyLimit', 'LIMIT_EXCEEDED', ctx.canChangeLimit ? ['home', 'changeLimit'] : ['home']);
      return plan('dailyLimit', 'LIMIT_EXCEEDED', [...(ctx.amountEditable ? (['sendLeft'] as const) : []), change, ...(ctx.canChangeLimit ? (['changeLimit'] as const) : []), 'home']);
    case 'PER_PAYMENT_LIMIT_EXCEEDED':
      // Without the figure the bank's sentence stands; it never says "today", because midnight changes nothing here.
      if (!ctx.sendableKnown) return plan('plain', 'PER_PAYMENT_LIMIT_EXCEEDED', [change, 'home'], { namesAmount: true, body: 'bank' });
      if (ctx.noLimitLeft) return plan('limitZero', 'PER_PAYMENT_LIMIT_EXCEEDED', ['home']);
      return plan('onePayment', 'PER_PAYMENT_LIMIT_EXCEEDED', ctx.amountEditable ? ['sendLeft', change, 'home'] : [change, 'home'], { namesAmount: true });
    case 'NEW_PAYEE_CAP_EXCEEDED':
    case 'INSUFFICIENT_FUNDS':
      return plan('plain', known, [change, 'home']);
    case 'COOLING_OFF_ACTIVE':
      // Only the time payments open again: no smaller amount, no reason, no limit.
      return plan('coolingOff', 'default', ['done']);
    case 'HUB_REJECTED':
    case 'STEP_UP_EXPIRED':
    case 'STEP_UP_ATTEMPTS_EXCEEDED':
    case 'DUPLICATE_NOT_CONFIRMED':
      return plan('plain', known, ['again', 'home']);
    case 'HOLD_CANCELLED':
      return plan('plain', 'HOLD_CANCELLED', ['payAgain']);
    case 'DUPLICATE_DECLINED':
      // The heading says it all: the customer chose not to send it.
      return plan('plain', 'DUPLICATE_DECLINED', ['done'], { body: 'none' });
    case 'NAME_MISMATCH':
      // A PayNow or QR name is never shown again here: a fresh check shows its own.
      return route === 'account' ? plan('plain', 'NAME_MISMATCH', ['again', 'home'], { showsEnteredName: true }) : plan('plain', 'CHECK_AGAIN', ['checkAgain', 'home']);
    case 'QR_AMOUNT_MISMATCH':
    case 'QR_REFERENCE_MISMATCH':
    case 'QR_EXPIRED':
      return plan('plain', known, ['scanAgain', 'home']);
    case 'PROXY_KIND_NOT_ALLOWED':
      // A new amount would be refused again: the way on is another payee.
      return plan('plain', 'PROXY_KIND_NOT_ALLOWED', ['choosePayee', 'home']);
    default:
      return plan('plain', 'default', [change, 'home']);
  }
}

/**
 * Every code the payments BFF words for customers (its `RefusalWording` list), with what this screen does with it. A test reads the
 * BFF list and fails when a code appears here without a deliberate decision.
 * - `mapped`: `refusalFor` gives it its own heading, sentence and next steps.
 * - `bank`: the plain refusal with the bank's sentence and "Change amount"; the code is not a payment refusal on these routes, or
 *   needs no more than the bank's words.
 * - `overseas`: raised only by the overseas flow, which has its own screen and never reaches this one.
 */
export const BFF_CODE_DECISIONS: Readonly<Record<string, 'mapped' | 'bank' | 'overseas'>> = {
  QR_AMOUNT_MISMATCH: 'mapped',
  QR_REFERENCE_MISMATCH: 'mapped',
  QR_EXPIRED: 'mapped',
  NAME_MISMATCH: 'mapped',
  LIMIT_EXCEEDED: 'mapped',
  // Mapped, but keeps the bank's sentence when the figure is not known.
  PER_PAYMENT_LIMIT_EXCEEDED: 'mapped',
  INSUFFICIENT_FUNDS: 'mapped',
  FUNDS_LOCKED: 'mapped',
  NEW_PAYEE_CAP_EXCEEDED: 'mapped',
  COOLING_OFF_ACTIVE: 'mapped',
  HOLD_CANCELLED: 'mapped',
  PAYMENT_TYPE_SUSPENDED: 'mapped',
  DIGITAL_PAYMENTS_FROZEN: 'mapped',
  PAYMENT_BLOCKED: 'mapped',
  PROXY_KIND_NOT_ALLOWED: 'mapped',
  DUPLICATE_DECLINED: 'mapped',
  DUPLICATE_NOT_CONFIRMED: 'mapped',
  STEP_UP_EXPIRED: 'mapped',
  STEP_UP_ATTEMPTS_EXCEEDED: 'mapped',
  // Raised at the scan or name check, before a payment exists.
  QR_PAYLOAD_INVALID: 'bank',
  QR_PROXY_TYPE_UNSUPPORTED: 'bank',
  PROXY_LOOKUP_MISMATCH: 'bank',
  PROXY_LOOKUP_EXPIRED: 'bank',
  NAME_CHECK_REQUIRED: 'bank',
  // Scheduled payments, limit settings and bill references have their own screens.
  SCHEDULE_CANCELLED: 'bank',
  LIMIT_ABOVE_BANK_MAXIMUM: 'bank',
  LIMIT_TYPE_UNKNOWN: 'bank',
  LIMIT_CHANGED: 'bank',
  LIMIT_NO_RAISE_WAITING: 'bank',
  BILLER_REFERENCE_INVALID: 'bank',
  CREDITOR_ACCOUNT_CLOSED: 'bank',
  CREDITOR_ACCOUNT_INVALID: 'bank',
  CORRIDOR_CAP_EXCEEDED: 'overseas',
  CORRIDOR_NOT_AVAILABLE: 'overseas',
  FX_PAIR_NOT_SUPPORTED: 'overseas',
  FX_QUOTE_RATE_LIMITED: 'overseas',
  FX_QUOTE_EXPIRED: 'overseas',
  FX_QUOTE_USED: 'overseas',
  FX_QUOTE_MISMATCH: 'overseas',
  FX_QUOTE_UNKNOWN: 'overseas',
  FX_QUOTE_REQUIRED: 'overseas',
  FX_QUOTE_NOT_APPLICABLE: 'overseas',
  PURPOSE_REQUIRED: 'overseas',
  PURPOSE_NOT_ALLOWED: 'overseas',
  CHARGE_BEARER_NOT_OFFERED: 'overseas',
  CREDITOR_KIND_NOT_ALLOWED: 'overseas',
  BENEFICIARY_INCOMPLETE: 'overseas',
};
