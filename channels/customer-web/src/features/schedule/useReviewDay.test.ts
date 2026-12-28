import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { PAY_NOW, scheduleFields, type Schedule } from './schedule';
import { useReviewDay } from './useReviewDay';

const monthly: Schedule = { date: null, repeat: 'MONTHLY', ends: { by: 'count', count: 12 } };
const none = { key: null, day: null };
// 23:50 on 28 Dec in Singapore is 15:50 UTC.
beforeEach(() => void vi.useFakeTimers({ now: new Date('2026-12-28T15:50:00Z') }));
afterEach(() => vi.useRealTimers());
const midnight = () => vi.setSystemTime(new Date('2026-12-28T16:05:00Z'));

it('fixes the day when Review opens and sends it while that day still stands', () => {
  const { result } = renderHook(() => useReviewDay(none));
  expect(result.current.day).toBe('2026-12-28');
  expect(result.current.allow(monthly)).toBe(true);
  expect(scheduleFields(monthly, result.current.day).requestedExecutionDate).toBe('2026-12-28');
});

it('across the bank midnight shows the new day and sends nothing, then sends it on the next tap', () => {
  const { result } = renderHook(() => useReviewDay(none));
  midnight();
  let ok = true;
  act(() => void (ok = result.current.allow(monthly)));
  expect(ok).toBe(false);
  expect(result.current.day).toBe('2026-12-29');
  expect(result.current.moved).toBe(true);
  act(() => void (ok = result.current.allow(monthly)));
  expect(ok).toBe(true);
  expect(result.current.moved).toBe(false);
  expect(scheduleFields(monthly, result.current.day).requestedExecutionDate).toBe('2026-12-29');
});

it('after a try, a retry across midnight keeps the same day, so the body matches the key', () => {
  const { result } = renderHook(() => useReviewDay(none));
  act(() => void result.current.allow(monthly));
  midnight();
  let ok = false;
  act(() => void (ok = result.current.allow(monthly)));
  expect(ok).toBe(true);
  expect(result.current.day).toBe('2026-12-28');
});

it('a Review opened again with a kept key keeps the day of that key', () => {
  midnight();
  const { result } = renderHook(() => useReviewDay({ key: 'k1', day: '2026-12-28' }));
  expect(result.current.day).toBe('2026-12-28');
  expect(result.current.allow(monthly)).toBe(true);
});

it('a day the customer chose, or a payment now, never depends on the clock', () => {
  const { result } = renderHook(() => useReviewDay(none));
  midnight();
  expect(result.current.allow({ ...monthly, date: '2027-01-13' })).toBe(true);
  expect(result.current.allow(PAY_NOW)).toBe(true);
  expect(result.current.moved).toBe(false);
});
