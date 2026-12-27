import { appConfig } from './config';

const LOCALE = 'en-GB';

function parts(iso: string, opts: Intl.DateTimeFormatOptions): string {
  return new Intl.DateTimeFormat(LOCALE, { timeZone: appConfig().timeZone, ...opts }).format(new Date(iso));
}

/** "9:36 am" */
export function formatClock(iso: string): string {
  return parts(iso, { hour: 'numeric', minute: '2-digit', hour12: true }).replace(/\s?([ap])m/i, (_, c: string) => ` ${c.toLowerCase()}m`);
}

/** "15 Dec" */
export function formatDay(iso: string): string {
  return parts(iso, { day: 'numeric', month: 'short' });
}

/** "Tue 15 Dec" */
export function formatDayLong(iso: string): string {
  return parts(iso, { weekday: 'short', day: 'numeric', month: 'short' });
}

/** "Today, 9:36 am", "Yesterday, 4:10 pm" or "15 Dec, 9:36 am". `now` is the current instant, passed in for tests. */
export function formatWhen(iso: string, now: Date = new Date()): string {
  const key = (d: Date) => new Intl.DateTimeFormat('en-CA', { timeZone: appConfig().timeZone }).format(d);
  const day = key(new Date(iso));
  const prefix = day === key(now) ? 'Today' : day === key(new Date(now.getTime() - 86_400_000)) ? 'Yesterday' : formatDay(iso);
  return `${prefix}, ${formatClock(iso)}`;
}

/** Same as `formatWhen`, for the middle of a sentence: "today, 9:36 am". */
export function formatWhenInline(iso: string, now: Date = new Date()): string {
  return formatWhen(iso, now).replace(/^(Today|Yesterday)/, (w) => w.toLowerCase());
}

/** "10h 32m", "1h 05m", "4m", "2d 3h". Whole seconds in, text out. */
export function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.floor(seconds));
  const d = Math.floor(s / 86_400);
  const h = Math.floor((s % 86_400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (d > 0) return `${d}d ${h}h`;
  if (h > 0) return `${h}h ${String(m).padStart(2, '0')}m`;
  return `${m}m`;
}

/** Whole seconds from `now` until `iso` (negative once past). */
export function secondsUntil(iso: string, now: Date = new Date()): number {
  return Math.round((new Date(iso).getTime() - now.getTime()) / 1000);
}

/** A business date ("2026-12-15") is a calendar day, not an instant: shown as "Tue 15 Dec" whatever the time zone. */
export function formatBusinessDate(date: string): string {
  return new Intl.DateTimeFormat(LOCALE, { timeZone: 'UTC', weekday: 'short', day: 'numeric', month: 'short' }).format(new Date(`${date}T12:00:00Z`));
}
