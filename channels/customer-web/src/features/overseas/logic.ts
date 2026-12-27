import type { FxQuote, CorridorRoute, OverseasCreditorView, OverseasTracking } from '../../api/overseasApi';
import type { PaymentRequest, PaymentStatus } from '../../api/types';
import { t } from '../../i18n';
import { formatMoney, type Money } from '../../money';

/**
 * Is this payment one abroad?
 *
 * Known contract gap (#338): a payment abroad reads back as `type: SG_FAST_ACCOUNT`, so the type cannot tell it from an
 * account payment. The `creditor` view is present for a payment abroad only. When the read-back carries the true type,
 * this is the one function to change.
 */
export function isOverseas(status: Pick<PaymentStatus, 'creditor'> | null | undefined): boolean {
  return status?.creditor !== undefined && status.creditor !== null;
}

export type RouteKind = CorridorRoute['route'];

/** The payment type the order and the quote are sent with, by route. */
export const PAYMENT_TYPE: Record<RouteKind, 'SG_SWIFT_OUT' | 'SG_XB_PAYNOW'> = { SWIFT: 'SG_SWIFT_OUT', PAYNOW_XB: 'SG_XB_PAYNOW' };

/** The route of a payment read from activity or a receipt, or null when it is not a payment abroad. */
export function routeOfType(paymentType: string | undefined): RouteKind | null {
  if (paymentType === PAYMENT_TYPE.SWIFT) return 'SWIFT';
  return paymentType === PAYMENT_TYPE.PAYNOW_XB ? 'PAYNOW_XB' : null;
}

/** How a payment abroad ended without the money reaching anyone. */
type Stopped = 'NOT_SENT' | 'RETURNED';

const REFUSED = new Set(['REJECTED', 'FAILED', 'BLOCKED', 'EXPIRED']);

/** Reads the states the bank gave for one payment. Any of them can be the first to say that it ended. */
function stoppedBy(...states: (string | undefined)[]): Stopped | null {
  if (states.includes('RETURNED')) return 'RETURNED';
  return states.some((s) => s !== undefined && REFUSED.has(s)) ? 'NOT_SENT' : null;
}

export interface WhereItIs {
  /** ARRIVED only when the money is with the person it was sent to. */
  state: 'MOVING' | 'ARRIVED' | Stopped;
  title: string;
  line: string;
  /** What the customer must not do meanwhile: while the outcome is open, paying again could send the money twice. */
  note?: string;
}

interface Read {
  route: RouteKind;
  tracking: OverseasTracking | undefined;
  /** The read of the payment itself: it has the bank's reason when the payment was refused. */
  payment?: { status?: string; reasonMessage?: string } | undefined;
  /** The payment on its receipt: its state, and the bank's words for it. */
  receipt?: { status: string; progress: { detail: string } } | undefined;
  gets: Money | null;
  name?: string | undefined;
}

/**
 * Where a payment abroad stands, in the bank's words, or null while nothing is known. A payment that was refused or came back says so
 * whatever its steps say. A settled bank transfer has only left us: it arrives with its CREDITED step. The instant route has no steps,
 * so there settled is the arrival.
 */
export function whereItIs({ route, tracking, payment, receipt, gets, name }: Read): WhereItIs | null {
  const stopped = stoppedBy(tracking?.status, payment?.status, receipt?.status);
  if (stopped === 'NOT_SENT') return { state: stopped, title: t('os.rejected.title'), line: payment?.reasonMessage ?? t('os.rejected.default') };
  if (stopped === 'RETURNED') return { state: stopped, title: t('os.returned.title'), line: t('os.returned.line') };
  if (!tracking) return null;
  // The outcome is open once the network does not answer (UNKNOWN), and from the customer's side also when the payment is only late.
  const note = receipt?.status === 'UNKNOWN' ? receipt.progress.detail || t('os.late.note') : tracking.late ? t('os.late.note') : undefined;
  const open = note ? { note } : {};
  if (tracking.late && tracking.lateNotice) return { state: 'MOVING', title: tracking.lateNotice.title ?? '', line: tracking.lateNotice.line ?? '', ...open };
  const last = [...tracking.steps].sort((a, b) => a.sequence - b.sequence).at(-1);
  if (last) {
    const credited = tracking.steps.some((s) => s.step === 'CREDITED');
    return { state: credited ? 'ARRIVED' : 'MOVING', title: last.title, line: last.line, ...(credited ? {} : open) };
  }
  if (route === 'PAYNOW_XB' && (tracking.status === 'SETTLED' || tracking.status === 'COMPLETED')) {
    return { state: 'ARRIVED', title: t('os.arrived.title'), line: gets && name ? t('os.arrived.line', { amount: formatMoney(gets), name }) : '' };
  }
  return { state: 'MOVING', title: t('os.track.onWay'), line: t(`os.route.${route}.sub`), ...open };
}

/** Whole seconds left on a quote, never negative. The server decides; this only draws the countdown. */
export function secondsLeft(expiresAt: string, nowMs: number): number {
  const ms = Date.parse(expiresAt) - nowMs;
  return Number.isFinite(ms) ? Math.max(0, Math.ceil(ms / 1000)) : 0;
}

/** Share of the hold still left, 0 to 100, in integer arithmetic. */
export function holdPercent(quote: Pick<FxQuote, 'quotedAt' | 'expiresAt'>, nowMs: number): number {
  const total = Date.parse(quote.expiresAt) - Date.parse(quote.quotedAt);
  const left = Date.parse(quote.expiresAt) - nowMs;
  if (!(total > 0) || !(left > 0)) return 0;
  return Math.min(100, Math.floor((left * 100) / total));
}

/** "1:36" */
export function clockText(seconds: number): string {
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

/** The corridor words for the fields a route asks for. A field the app does not know is asked as plain text with a readable label. */
export type FieldId = string;
export interface FieldSpec {
  id: FieldId;
  /** Where it goes in the order. */
  target: 'beneficiary.name' | 'beneficiary.address' | 'beneficiary.accountNumber' | 'beneficiary.iban' | 'bank.bic' | 'bank.localClearingCode';
}

const FIELD_TARGET: Readonly<Record<string, FieldSpec['target']>> = {
  NAME: 'beneficiary.name',
  ADDRESS: 'beneficiary.address',
  ACCOUNT_NUMBER: 'beneficiary.accountNumber',
  IBAN: 'beneficiary.iban',
  BANK_BIC: 'bank.bic',
  BANK_ABA: 'bank.localClearingCode',
  BANK_IFSC: 'bank.localClearingCode',
};

/** The fields to draw, in the bank's order. A field with no known place in the order is left out: the server would refuse it. */
export function fieldsOf(route: CorridorRoute): FieldSpec[] {
  return route.beneficiaryFields.flatMap((id) => {
    const target = FIELD_TARGET[id];
    return target ? [{ id, target }] : [];
  });
}

export type Typed = Readonly<Record<FieldId, string>>;

/** A bank code or account number as typed: spaces and dashes dropped, capitals for a code. */
export const cleanCode = (s: string) => s.replace(/[\s-]/g, '').toUpperCase();

/** Only a format check; the server decides the rest. */
export function formatOk(id: FieldId, value: string): boolean {
  const v = value.trim();
  switch (id) {
    case 'NAME':
    case 'ADDRESS':
      return v.length >= 2;
    case 'ACCOUNT_NUMBER':
      return cleanCode(v).length >= 4;
    case 'IBAN':
      return /^[A-Z]{2}\d{2}[A-Z0-9]{8,30}$/.test(cleanCode(v));
    case 'BANK_BIC':
      return /^[A-Z]{4}[A-Z]{2}[A-Z0-9]{2}([A-Z0-9]{3})?$/.test(cleanCode(v));
    case 'BANK_ABA':
      return /^\d{9}$/.test(cleanCode(v));
    case 'BANK_IFSC':
      return /^[A-Z]{4}0[A-Z0-9]{6}$/.test(cleanCode(v));
    default:
      return v.length > 0;
  }
}

export function allFieldsOk(fields: readonly FieldSpec[], typed: Typed): boolean {
  return fields.every((f) => formatOk(f.id, typed[f.id] ?? ''));
}

type Creditor = NonNullable<PaymentRequest['creditorAccount']>;

export interface OrderInput {
  route: RouteKind;
  country: string;
  quote: FxQuote;
  chargeBearer: 'OUR' | 'SHA' | 'BEN';
  purposeCode?: string | undefined;
  fields: readonly FieldSpec[];
  typed: Typed;
  /** PayNow link: the proxy the customer checked, and the lookup that checked it. */
  proxy?: { method: string; value: string; lookupId: string } | undefined;
}

/** The creditor of a payment abroad, from what was typed. Nothing is computed from it; it is passed on as typed. */
export function creditorOf(i: OrderInput): Creditor {
  const beneficiary: Record<string, unknown> = {};
  const bank: Record<string, string> = {};
  for (const f of i.fields) {
    const raw = (i.typed[f.id] ?? '').trim();
    switch (f.target) {
      case 'beneficiary.name':
        beneficiary['name'] = raw;
        break;
      case 'beneficiary.address':
        beneficiary['address'] = { townName: raw, country: i.country };
        break;
      case 'beneficiary.accountNumber':
        beneficiary['accountNumber'] = cleanCode(raw);
        break;
      case 'beneficiary.iban':
        beneficiary['iban'] = cleanCode(raw);
        break;
      case 'bank.bic':
        bank['bic'] = cleanCode(raw);
        break;
      case 'bank.localClearingCode':
        bank['localClearingCode'] = cleanCode(raw);
        break;
    }
  }
  if (i.proxy) beneficiary['proxy'] = { method: i.proxy.method, value: i.proxy.value };
  return {
    kind: 'OVERSEAS',
    country: i.country,
    beneficiary,
    ...(Object.keys(bank).length > 0 ? { bank } : {}),
    quoteId: i.quote.quoteId,
    creditAmount: i.quote.creditAmount,
    chargeBearer: i.chargeBearer,
    ...(i.purposeCode ? { purposeCode: i.purposeCode } : {}),
    ...(i.proxy ? { proxyLookupId: i.proxy.lookupId } : {}),
  };
}

/** What leaves the customer's account under one way of sharing the fees. */
export function totalFor(quote: FxQuote, bearer: 'OUR' | 'SHA' | 'BEN'): Money | null {
  return quote.feeOptions.find((o) => o.chargeBearer === bearer)?.total ?? null;
}

/** The fee choices the bank offers on this quote, in the design's order: share, I pay all, they pay. */
export const FEE_ORDER = ['SHA', 'OUR', 'BEN'] as const;

/** True when the masked view of the confirmed order is not the one the customer last saw. */
export function viewChanged(seen: OverseasCreditorView | null, now: OverseasCreditorView): boolean {
  return seen !== null && seen.caseVersion !== now.caseVersion;
}

/** The step the tracking shows as current: the last one reached. */
export function currentStep(steps: readonly { sequence: number }[]): number {
  return steps.reduce((m, s) => Math.max(m, s.sequence), 0);
}
