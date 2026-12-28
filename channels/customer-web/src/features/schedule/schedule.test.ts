import { afterEach, describe, expect, it, vi } from 'vitest';
import { PAY_NOW, dateTile, endsTooEarly, formatDate, formatDayMonth, monthGrid, repeatLine, repeatReady, scheduleFields, todayIso, type Schedule } from './schedule';
import { planLine } from './plan';

describe('what a payment request carries', () => {
  it('sends nothing extra for a payment today', () => {
    expect(scheduleFields(PAY_NOW)).toEqual({});
  });

  it('sends the asked day for a single later payment', () => {
    expect(scheduleFields({ ...PAY_NOW, date: '2026-12-20' })).toEqual({ requestedExecutionDate: '2026-12-20' });
  });

  it('sends the count or the end day, never both, and a start day', () => {
    const monthly: Schedule = { date: '2026-12-21', repeat: 'MONTHLY', ends: { by: 'count', count: 6 } };
    expect(scheduleFields(monthly)).toEqual({ requestedExecutionDate: '2026-12-21', recurrence: { frequency: 'MONTHLY', count: 6 } });
    expect(scheduleFields({ ...monthly, ends: { by: 'date', date: '2027-06-01' } })).toEqual({
      requestedExecutionDate: '2026-12-21',
      recurrence: { frequency: 'MONTHLY', endDate: '2027-06-01' },
    });
  });

  it('starts a repeat today when no day was chosen', () => {
    const f = scheduleFields({ ...PAY_NOW, repeat: 'WEEKLY' });
    expect(f.requestedExecutionDate).toBe(todayIso());
    expect(f.recurrence?.frequency).toBe('WEEKLY');
  });

  it('is not ready to review a repeat that ends on a day nobody picked', () => {
    expect(repeatReady({ date: null, repeat: 'WEEKLY', ends: { by: 'date', date: '' } })).toBe(false);
    expect(repeatReady({ date: null, repeat: 'none', ends: { by: 'date', date: '' } })).toBe(true);
  });

  it.each([
    ['the day before the first payment', '2027-01-12', '2027-01-11', false],
    ['the day of the first payment', '2027-01-12', '2027-01-12', true],
    ['yesterday, starting today', null, '2026-12-27', false],
    ['today, starting today', null, '2026-12-28', true],
  ])('a repeat that ends on %s', (_what, date, end, ready) => {
    vi.useFakeTimers({ now: new Date('2026-12-28T03:00:00Z') });
    const s: Schedule = { date, repeat: 'WEEKLY', ends: { by: 'date', date: end } };
    expect(repeatReady(s)).toBe(ready);
    expect(endsTooEarly(s)).toBe(!ready);
    vi.useRealTimers();
  });
});

describe('words for a plan and a calendar page', () => {
  it('words a plan from what the server holds', () => {
    expect(planLine({ frequency: 'MONTHLY', interval: 1, count: 6 })).toBe('Every month, 6 payments');
    expect(planLine({ frequency: 'WEEKLY', interval: 2 })).toBe('Every 2 weeks');
    expect(planLine({ frequency: 'YEARLY', interval: 1, endDate: '2030-01-05' })).toBe('Every year, until 5 Jan 2030');
    expect(planLine({ frequency: 'FORTNIGHTLY', interval: 1 })).toBe('Repeats');
  });

  it('words the end day of a repeat with its month as written', () => {
    expect(repeatLine({ date: '2026-12-21', repeat: 'WEEKLY', ends: { by: 'date', date: '2027-06-01' } })).toBe('Every week, until 1 Jun 2027');
  });

  it('lays out December 2026 with Monday first', () => {
    const g = monthGrid(2026, 11);
    expect(g.days).toBe(31);
    expect(g.blanks).toBe(1); // 1 Dec 2026 is a Tuesday
  });
});

describe('the year on a day', () => {
  afterEach(() => void vi.useRealTimers());

  it('shows when the day is in another year, and always for a yearly plan', () => {
    vi.useFakeTimers({ now: new Date('2026-12-28T03:00:00Z') });
    expect(formatDate('2026-12-31')).toBe('Thu, 31 Dec');
    expect(formatDate('2027-01-13')).toBe('Wed, 13 Jan 2027');
    expect(formatDayMonth('2027-01-13')).toBe('13 Jan 2027');
    expect(dateTile('2026-12-31')).toEqual(['Dec', '31', '']);
    expect(dateTile('2027-01-13')).toEqual(['Jan', '13', '2027']);
    expect(formatDate('2026-12-31', true)).toBe('Thu, 31 Dec 2026');
    expect(dateTile('2026-12-31', true)).toEqual(['Dec', '31', '2026']);
  });

  it('goes by the bank\'s calendar on New Year\'s Eve', () => {
    vi.useFakeTimers({ now: new Date('2026-12-31T17:00:00Z') }); // 1 January in Singapore
    expect(formatDate('2027-01-13')).toBe('Wed, 13 Jan');
  });
});
