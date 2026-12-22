import { describe, expect, it } from 'vitest';
import { PAY_NOW, monthGrid, repeatReady, scheduleFields, todayIso, type Schedule } from './schedule';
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
});

describe('words for a plan and a calendar page', () => {
  it('words a plan from what the server holds', () => {
    expect(planLine({ frequency: 'MONTHLY', interval: 1, count: 6 })).toBe('Every month, after 6 payments');
    expect(planLine({ frequency: 'WEEKLY', interval: 2 })).toBe('Every 2 weeks');
    expect(planLine({ frequency: 'YEARLY', interval: 1, endDate: '2030-01-05' })).toBe('Every year, until 5 Jan 2030');
    expect(planLine({ frequency: 'FORTNIGHTLY', interval: 1 })).toBe('Repeats');
  });

  it('lays out December 2026 with Monday first', () => {
    const g = monthGrid(2026, 11);
    expect(g.days).toBe(31);
    expect(g.blanks).toBe(1); // 1 Dec 2026 is a Tuesday
  });
});
