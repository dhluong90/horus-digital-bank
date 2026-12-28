import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { readRequest, type RequestAnswer } from '../../api/requestApi';
import { useWhatBecame } from './useWhatBecame';

vi.mock('../../api/requestApi', () => ({ readRequest: vi.fn() }));
const T0 = Date.parse('2026-12-28T04:00:00Z');
const at = (ms: number) => new Date(T0 + ms).toISOString();
const order = { requestKey: 'k1', form: 'overseas' as const, startedAt: at(0), overAt: at(120_000), owner: 'a1' };
const none = (bankNow: number | null): RequestAnswer => ({ answer: { state: 'NONE' }, bankNow, retryAfterSeconds: null });

beforeEach(() => void vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'performance', 'Date'] }));
afterEach(() => void vi.useRealTimers());

function check(answer: RequestAnswer) {
  vi.mocked(readRequest).mockResolvedValue(answer);
  const on = { onStarted: vi.fn(), onNone: vi.fn(), onGivenUp: vi.fn() };
  const Probe = () => (useWhatBecame({ order, sent: null, longestMs: 190_000, ...on }), null);
  render(<QueryClientProvider client={new QueryClient()}><Probe /></QueryClientProvider>);
  return on;
}
const pass = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms));

it('a device clock that is days ahead does not make an order "not sent" while the bank still takes it', async () => {
  vi.setSystemTime(T0 + 3 * 86_400_000);
  const on = check(none(T0 + 60_000));
  await pass(30_000);
  expect(on.onNone).not.toHaveBeenCalled();
});

it('a device clock that is days behind does not hold back "not sent" once the bank says the time is over', async () => {
  vi.setSystemTime(T0 - 3 * 86_400_000);
  const on = check(none(T0 + 120_000));
  await pass(10);
  expect(on.onNone).toHaveBeenCalledTimes(1);
});

it('without the time of the bank, the longest hold is waited out on the page', async () => {
  const on = check(none(null));
  await pass(180_000);
  expect(on.onNone).not.toHaveBeenCalled();
  await pass(20_000);
  expect(on.onNone).toHaveBeenCalledTimes(1);
});

it('after seven days even an order the bank does not know is not called not sent', async () => {
  const on = check(none(T0 + 7 * 86_400_000));
  await pass(10);
  expect(on.onGivenUp).toHaveBeenCalledTimes(1);
  expect(on.onNone).not.toHaveBeenCalled();
});

it('an order that is still being taken in is given up after seven days, and never called not sent', async () => {
  const on = check({ answer: { state: 'IN_PROGRESS' }, bankNow: T0 + 7 * 86_400_000, retryAfterSeconds: null });
  await pass(10);
  expect(on.onGivenUp).toHaveBeenCalledTimes(1);
  expect(on.onNone).not.toHaveBeenCalled();
});
