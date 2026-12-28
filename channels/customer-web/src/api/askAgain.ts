import type { Query } from '@tanstack/react-query';
import { ApiError } from './client';

/** Pauses after a refresh that failed: each twice the one before, or longer when the bank asks for it. */
const FIRST_MS = 5000;
const MAX_MS = 120_000;

/** How long to wait after the n-th failure in a row. */
export const pauseAfter = (n: number, askedSeconds = 0): number => Math.max(Math.min(FIRST_MS * 2 ** (n - 1), MAX_MS), askedSeconds * 1000);

type AnyQuery = Query<any, any, any, any>; // eslint-disable-line @typescript-eslint/no-explicit-any

/** A failure that passes by itself: no connection, a busy bank or too many reads. Any other answer stays the same if asked again. */
export const isPassing = (e: unknown): boolean => !(e instanceof ApiError) || e.problem.status === 429 || e.problem.status >= 500;

/** The first reads of a page. Not after "too many": that would only make it worse. */
export const retryRead = (n: number, e: unknown): boolean => n < 2 && isPassing(e) && !(e instanceof ApiError && e.problem.status === 429);

/** Where the count of failures stood at the last good answer. React Query counts them all and never starts again. */
const base = new WeakMap<AnyQuery, { data: number; errors: number }>();
function failuresInARow(q: AnyQuery): number {
  const { dataUpdateCount, errorUpdateCount, status } = q.state;
  let b = base.get(q);
  if (b?.data !== dataUpdateCount) {
    b = { data: dataUpdateCount, errors: errorUpdateCount - (status === 'error' ? 1 : 0) };
    base.set(q, b);
  }
  return errorUpdateCount - (b?.errors ?? 0);
}

/**
 * When a read is made again by itself. After a refresh that failed: after a growing pause, while the page keeps what it had. Otherwise
 * `next` decides. A page with nothing to show has its own error and button, unless `always`.
 */
export const askAgain =
  (next?: (q: AnyQuery) => number | false, always = false) =>
  (q: AnyQuery): number | false => {
    const n = failuresInARow(q);
    const { status, data, error } = q.state;
    if (status !== 'error') return next?.(q) ?? false;
    if (!isPassing(error) || (data === undefined && !always)) return false;
    return pauseAfter(n, error instanceof ApiError ? error.problem.retryAfterSeconds : 0);
  };
