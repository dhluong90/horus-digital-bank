import type { components as C } from './generated/customer-bff';
import type { components as P } from './generated/payments-bff';
import type { components as G } from './generated/payments-bff-giro';

export type Account = C['schemas']['Account'];
export type Home = C['schemas']['Home'];
export type Money = P['schemas']['Money'];
export type PaymentRequest = P['schemas']['PaymentRequest'];
export type PaymentState = P['schemas']['PaymentState'];

/**
 * Where the customer's limits stand, sent with a LIMIT_EXCEEDED or PER_PAYMENT_LIMIT_EXCEEDED rejection (D-053 money).
 * Optional: older servers do not send it, and the screen then explains the rejection without numbers.
 */
export interface DailyLimit {
  daily: Money;
  usedToday: Money;
  remaining: Money;
  /** RFC 3339: the next midnight in Singapore. */
  resetsAt: string;
  /** The most one payment can be, when such a limit applies. */
  perPayment?: Money;
  /** The most the customer can send now, within every limit that applies. Absent from older servers. */
  sendable?: Money;
  /** Present when `daily` is the limit the customer set, so they can change it. */
  ownLimit?: boolean;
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
  return {
    daily: l.daily,
    usedToday: l.usedToday,
    remaining: l.remaining,
    resetsAt: l.resetsAt,
    ...(isMoney(l.perPayment) ? { perPayment: l.perPayment } : {}),
    ...(isMoney(l.sendable) ? { sendable: l.sendable } : {}),
    ...(l.ownLimit === true ? { ownLimit: true } : {}),
  };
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

/** Who calls and on which number. The number is masked by the bank; the app never holds the full number. */
export interface CallBackContact {
  phoneMasked: string;
  bankName: string;
}

export interface CallBackHold {
  callBackBy: string;
  holdExpiresAt: string;
  /** Absent when the number cannot be read: the hold screen then shows only the time. */
  contact?: CallBackContact;
}

const isInstant = (v: unknown): v is string => typeof v === 'string' && !Number.isNaN(Date.parse(v));
const isText = (v: unknown): v is string => typeof v === 'string' && v.trim() !== '';

/** Reads one hold object defensively (it also arrives as untyped JSON). A malformed hold counts as none; a malformed contact as no contact. */
export function parseHold(raw: unknown): CallBackHold | null {
  if (!raw || typeof raw !== 'object') return null;
  const h = raw as Partial<Record<keyof CallBackHold, unknown>>;
  if (!isInstant(h.callBackBy) || !isInstant(h.holdExpiresAt)) return null;
  const c = h.contact as Partial<Record<keyof CallBackContact, unknown>> | null | undefined;
  const contact = c && typeof c === 'object' && isText(c.phoneMasked) && isText(c.bankName) ? { phoneMasked: c.phoneMasked, bankName: c.bankName } : undefined;
  return contact ? { callBackBy: h.callBackBy, holdExpiresAt: h.holdExpiresAt, contact } : { callBackBy: h.callBackBy, holdExpiresAt: h.holdExpiresAt };
}

/** Reads the call-back hold defensively (it also arrives as untyped JSON on the push channel). A malformed hold counts as none. */
export function holdOf(status: PaymentStatus | null | undefined): CallBackHold | null {
  return parseHold(status && 'hold' in status ? status.hold : undefined);
}

/** One payment held for a call-back, as the held list returns it. `status` and `type` may carry values this app does not know (D-107). */
export interface HeldPayment {
  paymentId: string;
  type: string;
  amount: Money;
  hold: CallBackHold;
  /** The server's banner words; empty when missing, and the app then uses its own. */
  title: string;
}

/** Reads the held list defensively: an item that is not well formed is left out, and anything else is treated as no list. */
export function heldList(raw: unknown): HeldPayment[] {
  const data: unknown = raw && typeof raw === 'object' ? (raw as { data?: unknown }).data : undefined;
  if (!Array.isArray(data)) return [];
  const out: HeldPayment[] = [];
  for (const item of data as unknown[]) {
    if (!item || typeof item !== 'object') continue;
    const i = item as Record<string, unknown>;
    const a = i['amount'] as Partial<Money> | undefined;
    const hold = parseHold(i['hold']);
    if (typeof i['paymentId'] !== 'string' || !hold || !a || typeof a.currency !== 'string' || !Number.isSafeInteger(a.amountMinor)) continue;
    out.push({ paymentId: i['paymentId'], type: typeof i['type'] === 'string' ? i['type'] : '', amount: { currency: a.currency, amountMinor: a.amountMinor as number }, hold, title: isText(i['title']) ? i['title'] : '' });
  }
  return out;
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

export type Biller = P['schemas']['Biller'];
export type BillerFigures = P['schemas']['BillerFigures'];
export type StandingInstruction = P['schemas']['StandingInstruction'];
export type Recurrence = P['schemas']['Recurrence'];
export type DirectDebit = G['schemas']['DirectDebit'];
export type DirectDebitDebit = G['schemas']['DirectDebitDebit'];
