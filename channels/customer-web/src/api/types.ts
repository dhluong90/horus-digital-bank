import type { components as C } from './generated/customer-bff';
import type { components as P } from './generated/payments-bff';

export type Account = C['schemas']['Account'];
export type Home = C['schemas']['Home'];
export type Money = P['schemas']['Money'];
export type PaymentRequest = P['schemas']['PaymentRequest'];
export type PaymentState = P['schemas']['PaymentState'];

/**
 * Where today's daily limit stands, sent with a LIMIT_EXCEEDED rejection (agreed with payments-bff, D-053 money).
 * Optional: older servers do not send it, and the screen then explains the rejection without numbers.
 */
export interface DailyLimit {
  daily: Money;
  usedToday: Money;
  remaining: Money;
  /** RFC 3339: the next midnight in Singapore. */
  resetsAt: string;
}

type GeneratedStatus = P['schemas']['PaymentStatus'];
/** Local extension until the `limit` field is in the generated contract; a no-op once it is. */
export type PaymentStatus = GeneratedStatus & ('limit' extends keyof GeneratedStatus ? unknown : { limit?: DailyLimit });

export function isTerminal(state: PaymentState): boolean {
  return state === 'COMPLETED' || state === 'REJECTED';
}

/** Reads the limit object defensively: it arrives over a push channel as untyped JSON. */
export function dailyLimitOf(status: PaymentStatus | null | undefined): DailyLimit | null {
  const raw: unknown = status && 'limit' in status ? status.limit : undefined;
  if (!raw || typeof raw !== 'object') return null;
  const l = raw as Partial<Record<keyof DailyLimit, unknown>>;
  const isMoney = (m: unknown): m is Money =>
    !!m && typeof m === 'object' && typeof (m as Money).currency === 'string' && Number.isSafeInteger((m as Money).amountMinor);
  if (!isMoney(l.daily) || !isMoney(l.usedToday) || !isMoney(l.remaining) || typeof l.resetsAt !== 'string') return null;
  if (Number.isNaN(Date.parse(l.resetsAt))) return null;
  return { daily: l.daily, usedToday: l.usedToday, remaining: l.remaining, resetsAt: l.resetsAt };
}

export type Payee = P['schemas']['Payee'];
export type Participant = P['schemas']['Participant'];
export type StepUpChallenge = P['schemas']['StepUpChallenge'];
export type StepUpVerified = P['schemas']['StepUpVerified'];
export type ProxyLookup = P['schemas']['ProxyLookup'];
export type ProxyRegistration = P['schemas']['ProxyRegistration'];
export type ProxyRegistrationRequest = P['schemas']['ProxyRegistrationRequest'];
export type AddPayeeRequest = P['schemas']['AddPayeeRequest'];
export type MoneyLock = P['schemas']['MoneyLock'];
export type MoneyLockRead = P['schemas']['MoneyLockRead'];
export type MoneyLockAvailability = P['schemas']['MoneyLockAvailability'];
export type MoneyLockPolicy = P['schemas']['MoneyLockPolicy'];
export type CustomerLimit = P['schemas']['CustomerLimit'];
export type CustomerLimitList = P['schemas']['CustomerLimitList'];
export type Authentication = P['schemas']['Authentication'];

export interface CallBackHold {
  callBackBy: string;
  holdExpiresAt: string;
}

/** Reads the call-back hold defensively (it also arrives as untyped JSON on the push channel). A malformed hold counts as none. */
export function holdOf(status: PaymentStatus | null | undefined): CallBackHold | null {
  const raw: unknown = status && 'hold' in status ? status.hold : undefined;
  if (!raw || typeof raw !== 'object') return null;
  const h = raw as Partial<Record<keyof CallBackHold, unknown>>;
  const ok = (v: unknown): v is string => typeof v === 'string' && !Number.isNaN(Date.parse(v));
  return ok(h.callBackBy) && ok(h.holdExpiresAt) ? { callBackBy: h.callBackBy, holdExpiresAt: h.holdExpiresAt } : null;
}

export interface EarlierPayment {
  payeeNameMasked: string;
  amount: Money;
  createdAt: string;
}

/** The customer's own earlier payment, when the server waits for the answer to the repeat warning. Anything malformed counts as none. */
export function duplicateOf(status: PaymentStatus | null | undefined): EarlierPayment | null {
  const raw: unknown = status && 'duplicate' in status ? status.duplicate : undefined;
  const earlier: unknown = raw && typeof raw === 'object' && 'earlier' in raw ? raw.earlier : undefined;
  if (!earlier || typeof earlier !== 'object') return null;
  const e = earlier as Partial<Record<keyof EarlierPayment, unknown>>;
  const m = e.amount as Money | undefined;
  const moneyOk = !!m && typeof m === 'object' && typeof m.currency === 'string' && Number.isSafeInteger(m.amountMinor);
  if (typeof e.payeeNameMasked !== 'string' || !moneyOk || typeof e.createdAt !== 'string' || Number.isNaN(Date.parse(e.createdAt))) return null;
  return { payeeNameMasked: e.payeeNameMasked, amount: m, createdAt: e.createdAt };
}
