import { BANK_TIME_ZONE, now } from '../../clock';
import { t } from '../../i18n';
import type { PaymentRequest, PaymentStatus } from '../../api/types';

/** How a payment repeats. `none` is a single payment. The server owns every run date after the first. */
export type Repeat = 'none' | 'WEEKLY' | 'MONTHLY' | 'YEARLY';
export type Ends = { by: 'count'; count: number } | { by: 'date'; date: string };

/** When to pay. `date` is the day the customer asked for (YYYY-MM-DD), or null for now. */
export interface Schedule {
  date: string | null;
  repeat: Repeat;
  ends: Ends;
}

export const PAY_NOW: Schedule = { date: null, repeat: 'none', ends: { by: 'count', count: 6 } };

/** Today on the bank's calendar, as YYYY-MM-DD. */
export function todayIso(at: Date = now()): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: BANK_TIME_ZONE, year: 'numeric', month: '2-digit', day: '2-digit' }).format(at);
}

const utc = (iso: string) => new Date(`${iso}T00:00:00Z`);

/** Shows the year of a day that is not in this year, or when `always`: the days of a yearly plan look alike without it. */
const yearOf = (iso: string, always: boolean): { year?: 'numeric' } => (always || iso.slice(0, 4) !== todayIso().slice(0, 4) ? { year: 'numeric' } : {});

/** "Fri, 18 Dec", and "Wed, 13 Jan 2027" in another year: a calendar day, worded only. */
export function formatDate(iso: string, withYear = false): string {
  return new Intl.DateTimeFormat('en-SG', { timeZone: 'UTC', weekday: 'short', day: 'numeric', month: 'short', ...yearOf(iso, withYear) }).format(utc(iso));
}

/** "18 Dec 2027" */
export function formatDateLong(iso: string): string {
  return new Intl.DateTimeFormat('en-SG', { timeZone: 'UTC', day: 'numeric', month: 'short', year: 'numeric' }).format(utc(iso));
}

/** "13 Jan", or "13 Jan 2027" in another year. */
export function formatDayMonth(iso: string, withYear = false): string {
  return new Intl.DateTimeFormat('en-SG', { timeZone: 'UTC', day: 'numeric', month: 'short', ...yearOf(iso, withYear) }).format(utc(iso));
}

/** The month, the day and, where it is needed, the year for a date tile: ["Jan", "13", "2027"]. */
export function dateTile(iso: string, withYear = false): [string, string, string] {
  const month = new Intl.DateTimeFormat('en-SG', { timeZone: 'UTC', month: 'short' }).format(utc(iso));
  return [month, String(utc(iso).getUTCDate()), yearOf(iso, withYear).year ? iso.slice(0, 4) : ''];
}

export interface MonthGrid {
  label: string;
  /** Empty cells before day 1, Monday first. */
  blanks: number;
  days: number;
  year: number;
  /** 0 to 11 */
  month: number;
}

/** The calendar page of one month. Layout only: nothing here decides which day is a working day. */
export function monthGrid(year: number, month: number): MonthGrid {
  const first = new Date(Date.UTC(year, month, 1));
  const days = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
  const label = new Intl.DateTimeFormat('en-SG', { timeZone: 'UTC', month: 'long', year: 'numeric' }).format(first);
  return { label, blanks: (first.getUTCDay() + 6) % 7, days, year: first.getUTCFullYear(), month: first.getUTCMonth() };
}

export const isoOf = (g: MonthGrid, day: number): string => `${g.year}-${String(g.month + 1).padStart(2, '0')}-${String(day).padStart(2, '0')}`;

export const monthOfIso = (iso: string): { year: number; month: number } => ({ year: Number(iso.slice(0, 4)), month: Number(iso.slice(5, 7)) - 1 });

export const isDay = (s: string): boolean => /^\d{4}-\d{2}-\d{2}$/.test(s);

/** The repeat ends before its first payment, so nothing would ever be sent. Moving the first day can cause it as well as typing the end. */
export function endsTooEarly(s: Schedule): boolean {
  return s.repeat !== 'none' && s.ends.by === 'date' && isDay(s.ends.date) && s.ends.date < (s.date ?? todayIso());
}

/** A repeat needs an end the server accepts: a count of at least 1, or a day that is not before the first payment. */
export function repeatReady(s: Schedule): boolean {
  if (s.repeat === 'none') return true;
  return s.ends.by === 'count' ? s.ends.count >= 1 : isDay(s.ends.date) && !endsTooEarly(s);
}

/** "Every month, 6 payments" for a screen line, empty when it does not repeat. */
export function repeatLine(s: Schedule): string {
  if (s.repeat === 'none') return '';
  const ends = s.ends.by === 'count' ? s.ends.count === 1 ? t('sched.ends.one') : t('sched.ends.afterN', { count: String(s.ends.count) }) : t('plan.endsUntil', { date: formatDateLong(s.ends.date) });
  return t('sched.repeat.line', { every: t(`sched.repeat.${s.repeat}`), ends });
}

/** "Now" has to become a day for a repeat: the day the customer opened Review on, never worked out again at the tap. */
export const dayIsDerived = (s: Schedule): boolean => s.date === null && s.repeat !== 'none';

/** The fields a payment request takes for this schedule. A repeat needs the day of its first payment, so "now" becomes `today`, fixed by the caller. */
export function scheduleFields(s: Schedule, today: string = todayIso()): Pick<PaymentRequest, 'requestedExecutionDate' | 'recurrence'> {
  const date = s.date ?? (s.repeat === 'none' ? null : today);
  if (!date) return {};
  if (s.repeat === 'none') return { requestedExecutionDate: date };
  return {
    requestedExecutionDate: date,
    recurrence: { frequency: s.repeat, ...(s.ends.by === 'count' ? { count: s.ends.count } : { endDate: s.ends.date }) },
  };
}

/**
 * The working day a payment waits for, or null when it does not wait. `runsOn` is that day after the bank's calendar moved it. A plan that
 * starts today also carries its day while its first payment is on its way, so a day that has come is not a wait.
 */
export function waitingDay(p: Pick<PaymentStatus, 'status' | 'scheduledFor' | 'runsOn'> | undefined): string | null {
  if (p?.status !== 'PENDING' || !p.scheduledFor) return null;
  const day = p.runsOn ?? p.scheduledFor;
  return day > todayIso() ? day : null;
}

/** The first day of a schedule as the customer reads it, with the day Review was opened on standing in for "now". */
export const firstDayOf = (s: Schedule, today: string): string | null => scheduleFields(s, today).requestedExecutionDate ?? null;

export const isLater = (s: Schedule): boolean => scheduleFields(s).requestedExecutionDate !== undefined;
