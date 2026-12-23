import type { DailyLimit } from '../../api/types';

/** A payment the bank refused, as the payment read gives it (payments-bff contract: `reasonCode`, `reasonMessage`, `limit`). */
export interface Rejection {
  code: string | null;
  message: string | null;
  /** Today's limit position, sent with LIMIT_EXCEEDED when the server knows it. */
  limit: DailyLimit | null;
}

/** The payment routes that end on a refusal. Each one shows the same Harbour refusal screen. */
export const PAY_ROUTES = ['transfer', 'account', 'paynow', 'qr', 'bill'] as const;
export type PayRoute = (typeof PAY_ROUTES)[number];

/** A next step on the refusal screen. The first one is the primary button. */
export type RefusalAction = 'sendLeft' | 'change' | 'again' | 'checkAgain' | 'scanAgain' | 'payAgain' | 'moneyLock' | 'home' | 'done';

/** Which body the screen draws: the daily limit gauge, the locked rows, the opening time, or a heading and one sentence. */
export type RefusalKind = 'dailyLimit' | 'locked' | 'coolingOff' | 'plain';

/** The wording stems under `reject.<key>.title` and `reject.<key>.body`. */
export const WORDED = [
  'LIMIT_EXCEEDED',
  'PER_PAYMENT_LIMIT_EXCEEDED',
  'NEW_PAYEE_CAP_EXCEEDED',
  'FUNDS_LOCKED',
  'INSUFFICIENT_FUNDS',
  'PAYMENT_BLOCKED',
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
}

export interface RefusalContext {
  /** False when the amount cannot change (a QR that fixes it): "Change amount" becomes a fresh start. */
  amountEditable: boolean;
  /** False when the route has no way to Money Lock: the locked screen then offers home. */
  canOpenMoneyLock: boolean;
}

const ANY_ROUTE: ReadonlySet<string> = new Set([
  'LIMIT_EXCEEDED',
  'PER_PAYMENT_LIMIT_EXCEEDED',
  'NEW_PAYEE_CAP_EXCEEDED',
  'FUNDS_LOCKED',
  'INSUFFICIENT_FUNDS',
  'PAYMENT_BLOCKED',
  'COOLING_OFF_ACTIVE',
  'HUB_REJECTED',
  'STEP_UP_EXPIRED',
  'STEP_UP_ATTEMPTS_EXCEEDED',
  'HOLD_CANCELLED',
  'DUPLICATE_DECLINED',
  'DUPLICATE_NOT_CONFIRMED',
]);
const QR_CODES: ReadonlySet<string> = new Set(['QR_AMOUNT_MISMATCH', 'QR_REFERENCE_MISMATCH', 'QR_EXPIRED']);

const plan = (kind: RefusalKind, wording: RefusalPlan['wording'], actions: readonly RefusalAction[], extra: Partial<RefusalPlan> = {}): RefusalPlan => ({
  kind,
  wording,
  actions,
  namesAmount: false,
  showsEnteredName: false,
  ...extra,
});

/**
 * One mapping from the BFF `reasonCode` to the refusal screen, for every payment route. The screen always says nothing was sent;
 * this decides the heading, the body and the next steps. A code the route does not know falls to the default wording.
 */
export function refusalFor(code: string | null, route: PayRoute, ctx: RefusalContext): RefusalPlan {
  const change: RefusalAction = ctx.amountEditable ? 'change' : route === 'qr' ? 'scanAgain' : 'again';
  const known = code !== null && (ANY_ROUTE.has(code) || (QR_CODES.has(code) && (route === 'qr' || route === 'paynow')) || (code === 'NAME_MISMATCH' && route !== 'transfer' && route !== 'bill')) ? code : null;
  switch (known) {
    case 'PAYMENT_BLOCKED':
      // Paused: a new amount would be refused again, so home is the only way on.
      return plan('plain', 'PAYMENT_BLOCKED', ['home']);
    case 'FUNDS_LOCKED':
      return plan('locked', 'FUNDS_LOCKED', [change, ctx.canOpenMoneyLock ? 'moneyLock' : 'home']);
    case 'LIMIT_EXCEEDED':
      return plan('dailyLimit', 'LIMIT_EXCEEDED', ctx.amountEditable ? ['sendLeft', change, 'home'] : [change, 'home']);
    case 'PER_PAYMENT_LIMIT_EXCEEDED':
      return plan('plain', 'PER_PAYMENT_LIMIT_EXCEEDED', [change, 'home'], { namesAmount: true });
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
      return plan('plain', 'DUPLICATE_DECLINED', ['done']);
    case 'NAME_MISMATCH':
      // A PayNow or QR name is never shown again here: a fresh check shows its own.
      return route === 'account' ? plan('plain', 'NAME_MISMATCH', ['again', 'home'], { showsEnteredName: true }) : plan('plain', 'CHECK_AGAIN', ['checkAgain', 'home']);
    case 'QR_AMOUNT_MISMATCH':
    case 'QR_REFERENCE_MISMATCH':
    case 'QR_EXPIRED':
      return plan('plain', known, ['scanAgain', 'home']);
    default:
      return plan('plain', 'default', [change, 'home']);
  }
}
