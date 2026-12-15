// The app's sense of time. Everything that depends on the hour (the painted sky, the greeting,
// "resets in 9 h") reads it here, so tests and screenshots can pin it.
// Override: `?hour=8` in the URL (whole hour, Singapore time, today), or setClock() in unit tests.

export const BANK_TIME_ZONE = 'Asia/Singapore';

export type TimeOfDay = 'morning' | 'day' | 'dusk' | 'night';

let override: (() => Date) | null = null;

/** Pins the clock for tests. Pass null to return to the real time. */
export function setClock(fn: (() => Date) | null): void {
  override = fn;
}

/** Hour and minute on the bank's wall clock. */
export function wallClock(date: Date): { hour: number; minute: number } {
  const parts = new Intl.DateTimeFormat('en-GB', { timeZone: BANK_TIME_ZONE, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).formatToParts(date);
  const pick = (type: string) => Number(parts.find((p) => p.type === type)?.value ?? '0');
  return { hour: pick('hour'), minute: pick('minute') };
}

/** The given whole hour, today, in Singapore. */
export function atHourToday(hour: number, real: Date = new Date()): Date {
  const parts = new Intl.DateTimeFormat('en-CA', { timeZone: BANK_TIME_ZONE, year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(real);
  const pick = (type: string) => Number(parts.find((p) => p.type === type)?.value ?? '0');
  // Singapore has no daylight saving: UTC+8 all year.
  return new Date(Date.UTC(pick('year'), pick('month') - 1, pick('day'), hour - 8, 0, 0));
}

function hourFromUrl(): number | null {
  if (typeof location === 'undefined') return null;
  const raw = new URLSearchParams(location.search).get('hour');
  if (raw === null || !/^\d{1,2}$/.test(raw)) return null;
  const hour = Number(raw);
  return hour <= 23 ? hour : null;
}

export function now(): Date {
  if (override) return override();
  const hour = hourFromUrl();
  return hour === null ? new Date() : atHourToday(hour);
}

/** Which sky to paint. Boundaries follow the approved prototype. */
export function timeOfDay(date: Date): TimeOfDay {
  const { hour, minute } = wallClock(date);
  const h = hour * 60 + minute;
  if (h < 5 * 60) return 'night';
  if (h < 10 * 60) return 'morning';
  if (h < 17 * 60) return 'day';
  if (h < 19 * 60 + 30) return 'dusk';
  return 'night';
}

/** Whole hours and minutes until `later`, never negative. */
export function untilParts(later: Date, from: Date): { hours: number; minutes: number } {
  const ms = Math.max(0, later.getTime() - from.getTime());
  const total = Math.ceil(ms / 60_000);
  return { hours: Math.floor(total / 60), minutes: total % 60 };
}

/** "14 Dec, 8:42 pm": an instant from the server, in the bank's time zone. */
export function formatInstant(iso: string): string {
  return new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit', hour12: true }).format(new Date(iso));
}

/** "14 Dec": the day of an instant from the server, in the bank's time zone. */
export function formatDay(iso: string): string {
  return new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, day: 'numeric', month: 'short' }).format(new Date(iso));
}

/** "11:42 am": the time of day of an instant, in the bank's time zone. */
export function formatTime(iso: string): string {
  return new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, hour: 'numeric', minute: '2-digit', hour12: true }).format(new Date(iso));
}

const dayKey = (d: Date) => new Intl.DateTimeFormat('en-CA', { timeZone: BANK_TIME_ZONE, year: 'numeric', month: '2-digit', day: '2-digit' }).format(d);

/** "11:42 am" today, "tomorrow 11:42 am" the next day, otherwise "16 Dec, 11:42 am". The server picks the instant; this only words it. */
export function formatCallBy(iso: string, from: Date = now()): { day: 'today' | 'tomorrow' | 'later'; text: string } {
  const at = new Date(iso);
  if (dayKey(at) === dayKey(from)) return { day: 'today', text: formatTime(iso) };
  // Singapore has no daylight saving, so the next calendar day is 24 hours on.
  if (dayKey(at) === dayKey(new Date(from.getTime() + 86_400_000))) return { day: 'tomorrow', text: formatTime(iso) };
  return { day: 'later', text: formatInstant(iso) };
}

/** "just now", "4 minutes ago", "2 hours ago", "3 days ago": how long ago an instant from the server was. Only words the distance. */
export function agoLine(iso: string, from: Date = new Date()): string {
  const minutes = Math.max(0, Math.floor((from.getTime() - new Date(iso).getTime()) / 60_000));
  const rtf = new Intl.RelativeTimeFormat('en', { numeric: 'always' });
  if (minutes < 1) return 'just now';
  if (minutes < 60) return rtf.format(-minutes, 'minute');
  if (minutes < 1440) return rtf.format(-Math.floor(minutes / 60), 'hour');
  return rtf.format(-Math.floor(minutes / 1440), 'day');
}
