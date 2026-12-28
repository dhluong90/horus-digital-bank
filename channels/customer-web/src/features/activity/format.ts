import { BANK_TIME_ZONE, formatDay, formatInstant, formatTime, now } from '../../clock';
import { t, type MessageKey } from '../../i18n';
import { formatMoney, type Money } from '../../money';
import type { ActEntry, ActNotSent, ActPayment } from '../../api/activityApi';

const dayKey = (d: Date) => new Intl.DateTimeFormat('en-CA', { timeZone: BANK_TIME_ZONE, year: 'numeric', month: '2-digit', day: '2-digit' }).format(d);

/** The instant an entry is shown at: when it posted, else the start of its booking day. */
export function entryInstant(e: ActEntry): string | undefined {
  return e.postedAt ?? (e.bookingDate ? `${e.bookingDate}T00:00:00+08:00` : undefined);
}

/** "Today", "Yesterday" or "12 Dec": the app's labels on server instants, in the bank's time zone. */
export function dayLabel(iso: string | undefined, from: Date = now()): string {
  if (!iso) return '';
  const at = new Date(iso);
  if (dayKey(at) === dayKey(from)) return t('activity.today');
  // Singapore has no daylight saving: the day before is 24 hours back.
  if (dayKey(at) === dayKey(new Date(from.getTime() - 86_400_000))) return t('activity.yesterday');
  return formatDay(iso);
}

/** One line of the list: an entry of the account, or a payment that was not sent. */
export type ActLine = { at: string | undefined; entry: ActEntry } | { at: string; notSent: ActPayment };

/** Entries in the order the server sent them, with each payment that was not sent at its place in time. */
export function linesOf(entries: ActEntry[], notSent: ActNotSent[]): ActLine[] {
  const lines: ActLine[] = [];
  const left = [...notSent].sort((a, b) => Date.parse(b.at) - Date.parse(a.at));
  const add = (n: ActNotSent) => lines.push({ at: n.at, notSent: n.payment });
  for (const entry of entries) {
    const at = entryInstant(entry);
    while (at && left[0] && Date.parse(left[0].at) > Date.parse(at)) add(left.shift()!);
    lines.push({ at, entry });
  }
  left.forEach(add);
  return lines;
}

/** Lines grouped by day label, in the order given. */
export function groupByDay(lines: ActLine[], from: Date = now()): Array<{ label: string; lines: ActLine[] }> {
  const groups: Array<{ label: string; lines: ActLine[] }> = [];
  for (const line of lines) {
    const label = dayLabel(line.at, from);
    const last = groups[groups.length - 1];
    if (last && last.label === label) last.lines.push(line);
    else groups.push({ label, lines: [line] });
  }
  return groups;
}

const KNOWN_TYPES = new Set(['SG_FAST', 'SG_FAST_ACCOUNT', 'SG_P2P', 'SG_BILL', 'BILL_PAYMENT', 'OWN_TRANSFER', 'INTERNAL_TRANSFER', 'SG_INTERNAL_OWN', 'SG_INTERNAL_THIRD_PARTY', 'SG_SWIFT_OUT', 'SG_XB_PAYNOW']);

/** The bank's name of a type it added (#682); else the app's words for a type it knows; else a plain "Payment" (D-107). */
export function methodLabel(p: { paymentType?: string; paymentTypeName?: string } | undefined): string {
  const type = p?.paymentType;
  if (p?.paymentTypeName) return p.paymentTypeName;
  return type && KNOWN_TYPES.has(type) ? t(`activity.type.${type}` as MessageKey) : t('activity.type.other');
}

/** "−S$250.00" out, "+S$50.00" in. Integer minor units only. */
export function signed(money: Money, direction: 'DEBIT' | 'CREDIT'): string {
  const abs = { currency: money.currency, amountMinor: Math.abs(money.amountMinor) };
  return `${direction === 'CREDIT' ? '+' : '−'}${formatMoney(abs)}`;
}

/** A payment is settled, or came back: the two states in which the money has moved for good. */
export const MOVED = new Set(['SETTLED', 'COMPLETED', 'RETURNED']);
export const isMoved = (p: ActPayment): boolean => MOVED.has(p.status);

/** Nothing was sent and nothing will be: such a payment never shows a step or a debit. */
const NOT_SENT: ReadonlySet<string> = new Set(['REJECTED', 'BLOCKED', 'FAILED', 'EXPIRED']);
export const isNotSent = (status: string | undefined): boolean => status !== undefined && NOT_SENT.has(status);

export const when = (iso: string | undefined): string => (iso ? formatInstant(iso) : '');
export const clock = (iso: string | undefined): string => (iso ? formatTime(iso) : '');

/** The time in a row, never broken before "pm". */
export const rowClock = (iso: string | undefined): string => clock(iso).replace(/\s/g, '\u00a0');
