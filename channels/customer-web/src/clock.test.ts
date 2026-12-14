import { describe, expect, it } from 'vitest';
import { atHourToday, formatInstant, timeOfDay, untilParts, wallClock } from './clock';

const sg = (hhmm: string) => new Date(`2026-11-27T${hhmm}:00+08:00`);

describe('clock', () => {
  it('paints the sky by Singapore time', () => {
    expect(timeOfDay(sg('04:59'))).toBe('night');
    expect(timeOfDay(sg('05:00'))).toBe('morning');
    expect(timeOfDay(sg('09:59'))).toBe('morning');
    expect(timeOfDay(sg('10:00'))).toBe('day');
    expect(timeOfDay(sg('17:00'))).toBe('dusk');
    expect(timeOfDay(sg('19:29'))).toBe('dusk');
    expect(timeOfDay(sg('19:30'))).toBe('night');
  });

  it('pins a whole hour today in Singapore', () => {
    const d = atHourToday(8, sg('23:30'));
    expect(d.toISOString()).toBe('2026-11-27T00:00:00.000Z');
    expect(wallClock(d)).toEqual({ hour: 8, minute: 0 });
  });

  it('counts down to the reset in whole minutes, never below zero', () => {
    expect(untilParts(new Date('2026-11-27T16:00:00Z'), sg('14:19'))).toEqual({ hours: 9, minutes: 41 });
    expect(untilParts(sg('10:00'), sg('11:00'))).toEqual({ hours: 0, minutes: 0 });
  });

  it('formats a server instant in Singapore time', () => {
    expect(formatInstant('2026-12-14T12:42:00Z')).toBe('14 Dec, 8:42 pm');
    expect(formatInstant('2026-12-14T16:30:00Z')).toBe('15 Dec, 12:30 am');
  });
});
