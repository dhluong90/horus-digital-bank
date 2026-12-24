import { useEffect, useRef, useState } from 'react';
import { ApiError, isTooMany, isUnknown } from '../../api/client';
import { noticeFor, retryAfterOf, type Doing, type Notice } from './problems';

type Failed = { error: unknown; unsure: boolean; words: string | null };

/**
 * One thing the customer is trying to do: what to say when a try fails, and how long its button stays off.
 * It remembers a try whose answer never came, so a later failure never claims that nothing happened.
 */
export function useAttempt(doing: Doing) {
  const [failed, setFailed] = useState<Failed | null>(null);
  const [until, setUntil] = useState(0);
  const [, tick] = useState(0);
  const unsure = useRef(false);

  useEffect(() => {
    const left = until - Date.now();
    if (left <= 0) return;
    // A little late on purpose: a timer that fires a millisecond early would leave the button off.
    const id = setTimeout(() => tick((n) => n + 1), left + 50);
    return () => clearTimeout(id);
  }, [until]);

  const waiting = until > Date.now();
  const clear = () => {
    // While the button is off, the reason stays on the screen.
    if (!waiting) setFailed(null);
  };

  let notice: Notice | null = null;
  if (failed?.words) notice = { title: '', body: failed.words, tone: 'error' };
  else if (failed) notice = noticeFor(failed.error, doing, { unsure: failed.unsure, waited: retryAfterOf(failed.error) !== null && !waiting });

  return {
    /** What to show, in words that change once when a wait is over; null when there is nothing to say. */
    notice,
    /** Keep the button off while true. */
    waiting,
    /** A try failed. `words` are the screen's own for a plain refusal; a wait or an unknown result keeps the shared ones. */
    fail(error: unknown, words?: string | null) {
      const wait = retryAfterOf(error);
      if (wait) setUntil(Date.now() + wait * 1000);
      const refusal = error instanceof ApiError && !isTooMany(error) && !isUnknown(error);
      setFailed({ error, unsure: unsure.current, words: refusal ? (words ?? null) : null });
      if (isUnknown(error)) unsure.current = true;
    },
    /** Before the next try. */
    clear,
    /** The customer changed what they want, so the past tries no longer matter. */
    fresh() {
      unsure.current = false;
      clear();
    },
    /** Leaves a full-screen notice. */
    dismiss: () => setFailed(null),
  };
}

export type Attempt = ReturnType<typeof useAttempt>;
