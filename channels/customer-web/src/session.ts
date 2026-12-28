import { useCallback, useEffect, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import { useQueryClient, type Query, type QueryClient } from '@tanstack/react-query';
import { isPassing, pauseAfter } from './api/askAgain';
import { ApiError, nextSession, setReadHome, SESSION_CLOSED, SESSION_EXPIRED, sessionEvents } from './api/client';
import { createQueryClient } from './api/queryClient';
import { closePaymentStream } from './api/paymentStream';
import { closeSession, keys } from './api/queries';
import { SESSION_MINUTES } from './config';

/** One signed-in customer, or a first look at whether there is one. */
export interface Session {
  id: number;
  client: QueryClient;
}

/** Tells the other tabs, which share the session cookie. It carries no data. */
const CHANNEL = 'customer-session';
type Message = 'started' | 'ended';

/** A log-out that takes longer than this is told as not done yet. */
const SAY_SO_MS = 5000;
const SESSION_MS = SESSION_MINUTES * 60_000;

function open(base: QueryClient, id: number): Session {
  const client = createQueryClient();
  const own = client.getDefaultOptions();
  const given = base.getDefaultOptions();
  client.setDefaultOptions({ ...own, ...given, queries: { ...own.queries, ...given.queries }, mutations: { ...own.mutations, ...given.mutations } });
  return { id, client };
}

/** On the device, so that a reload knows them: that the customer wants to leave, or their time ran out, and when they signed in. Nothing of the customer. */
const LEAVING = 'sign-out-wanted';
const STARTED = 'session-started';
type Why = 'asked' | 'time';

const stored = (key: string): string | null => {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
};
const store = (key: string, value: string | null): void => {
  try {
    if (value === null) localStorage.removeItem(key);
    else localStorage.setItem(key, value);
  } catch {
    // Without storage it is known until the page is closed.
  }
};
const wanted = (): Why | null => {
  const v = stored(LEAVING);
  return v === null ? null : v === 'time' ? 'time' : 'asked';
};

/** The bank has answered with something of the customer, so the session was open. */
const hasData = (s: Session): boolean => s.client.getQueryCache().getAll().some((q) => q.state.data !== undefined);

const wasRefused = (q: Query): boolean => q.state.status === 'error' && q.state.error instanceof ApiError && q.state.error.problem.status === 401;

export interface SessionState {
  session: Session | null;
  /** Everything is off the screen, but the bank has not ended the session yet. `failed`: it was asked, and could not. */
  leaving: { failed: boolean; tryAgain: () => Promise<void> } | null;
  expired: boolean;
  onSignedIn: () => void;
}

/**
 * The one place that starts and ends a session, however it ends: sign-out, a 401, its time, or another tab. Each session has a cache of
 * its own. When it ends the cache is emptied and never used again, and the screens are unmounted with their streams and state. So
 * nothing of one customer can reach the next one, not even an answer that arrives late.
 *
 * Sign-in is offered only when the bank has really ended the session: until then its cookie would open the account for whoever comes next.
 */
export function useSession(): SessionState {
  const base = useQueryClient();
  const [leaving, setLeaving] = useState<Why | null>(wanted);
  const [failed, setFailed] = useState(false);
  const [session, setSession] = useState<Session | null>(() => (leaving ? null : open(base, 0)));
  const [expired, setExpired] = useState(false);
  const current = useRef(session);
  const lastId = useRef(0);
  const tabs = useRef<BroadcastChannel | null>(null);
  const opened = useRef(Date.now());
  const startedAt = useRef(stored(STARTED));
  const attempt = useRef<() => Promise<void>>(() => Promise.resolve());
  const isLeaving = useRef(false);
  isLeaving.current = leaving !== null;

  const replace = useCallback((next: Session | null) => {
    nextSession();
    closePaymentStream();
    current.current?.client.clear();
    current.current = next;
    setSession(next);
  }, []);
  const start = useCallback(() => {
    setExpired(false);
    setLeaving(null);
    opened.current = Date.now();
    startedAt.current = stored(STARTED);
    replace(open(base, (lastId.current += 1)));
  }, [base, replace]);
  /** Returns whether it left: the other tabs are told only then, as they drop everything too. */
  const leave = useCallback(
    (why: Why): boolean => {
      // This tab slept and did not hear that somebody logged in since: the cookie is of that session, which must not be ended for this one.
      if (why === 'time' && !wanted() && stored(STARTED) !== startedAt.current) {
        start();
        return false;
      }
      store(LEAVING, why);
      setExpired(false);
      setFailed(false);
      setLeaving(why);
      replace(null);
      return true;
    },
    [replace, start],
  );

  useEffect(() => {
    const signOut = () => {
      if (!current.current) return;
      leave('asked');
      tabs.current?.postMessage('ended' satisfies Message);
    };
    const end = () => {
      if (!current.current) return;
      if (hasData(current.current) || stored(STARTED) !== null) {
        // One service refused the call. Another may still know the session, and a reload would open the account: have it closed first.
        if (leave('time')) tabs.current?.postMessage('ended' satisfies Message);
        return;
      }
      // Nothing was read and nobody logged in on this device: a first visit, with nothing to close.
      setExpired(false);
      replace(null);
    };
    // The browser kept the whole page and shows it again: ask the bank who is signed in now.
    const restored = (e: PageTransitionEvent) => {
      if (!e.persisted || !current.current) return;
      const why = wanted();
      // Before the browser paints what it kept.
      flushSync(() => (why ? leave(why) : start()));
    };
    sessionEvents.addEventListener(SESSION_EXPIRED, end);
    sessionEvents.addEventListener(SESSION_CLOSED, signOut);
    window.addEventListener('pageshow', restored);
    const channel = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL);
    tabs.current = channel;
    if (channel) {
      // Another tab signed in or out. Drop what is here, and ask the bank who is signed in now, or help to end the session.
      channel.onmessage = (e: MessageEvent<Message>) => {
        const why = wanted();
        if (why) {
          if (!isLeaving.current) leave(why);
        } else if (e.data === 'started' || current.current || isLeaving.current) start();
      };
    }
    return () => {
      sessionEvents.removeEventListener(SESSION_EXPIRED, end);
      sessionEvents.removeEventListener(SESSION_CLOSED, signOut);
      window.removeEventListener('pageshow', restored);
      channel?.close();
      tabs.current = null;
    };
  }, [leave, replace, start]);

  // Home answers for the session (`unauthorized` in client.ts). `useHome` has to stay mounted as long as the session does.
  useEffect(() => {
    if (!session) return;
    const { client } = session;
    setReadHome(async () => {
      const home = client.getQueryState<unknown, ApiError>(keys.home);
      if (!home) return false;
      // It has just failed: it is read again after its own pause.
      const { status, fetchStatus, error, errorUpdatedAt, dataUpdateCount } = home;
      if (status === 'error' && fetchStatus === 'idle' && isPassing(error) && Date.now() - errorUpdatedAt < pauseAfter(1, error instanceof ApiError ? error.problem.retryAfterSeconds : 0)) return false;
      await client.refetchQueries({ queryKey: keys.home, exact: true }, { cancelRefetch: false });
      return (client.getQueryState(keys.home)?.dataUpdateCount ?? 0) > dataUpdateCount;
    });
    // What stayed refused because Home could not tell is read again once it can.
    const stop = client.getQueryCache().subscribe((e) => {
      if (e.type !== 'updated' || e.action.type !== 'success' || e.query.queryKey[0] !== keys.home[0]) return;
      queueMicrotask(() => void client.invalidateQueries({ predicate: wasRefused }));
    });
    return () => {
      setReadHome(() => Promise.resolve(false));
      stop();
    };
  }, [session]);

  // Nothing on the screen outlives the session, also when no call is made or none can be answered.
  useEffect(() => {
    if (!session) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const now = Date.now();
    const at = Number(stored(STARTED));
    // A time that is over already when the page opens is of an earlier session: the bank says whether there is one now.
    const from = at > 0 && at <= now && now - at < SESSION_MS ? at : opened.current;
    const check = () => {
      clearTimeout(timer);
      const left = from + SESSION_MS - Date.now();
      if (left > 0) {
        timer = setTimeout(check, left);
        return;
      }
      if (!hasData(session)) {
        timer = setTimeout(check, 60_000);
        return;
      }
      if (leave('time')) tabs.current?.postMessage('ended' satisfies Message);
    };
    check();
    document.addEventListener('visibilitychange', check);
    window.addEventListener('focus', check);
    return () => {
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', check);
      window.removeEventListener('focus', check);
    };
  }, [session, leave]);

  useEffect(() => {
    if (!leaving) return;
    let stopped = false;
    let busy: Promise<void> | null = null;
    let failures = 0;
    const marked = wanted() !== null;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const ask = async () => {
      clearTimeout(timer);
      // Another tab finished it while this one slept. The cookie may be of a new session by now.
      if (marked && !wanted()) {
        start();
        return;
      }
      const { ended, retryAfterSeconds } = await closeSession();
      if (stopped) return;
      if (!ended) {
        setFailed(true);
        timer = setTimeout(() => void again(), pauseAfter((failures += 1), retryAfterSeconds));
        return;
      }
      store(LEAVING, null);
      store(STARTED, null);
      setExpired(leaving === 'time');
      setLeaving(null);
      tabs.current?.postMessage('ended' satisfies Message);
    };
    // One at a time: a try that is asked for while one runs waits for that one.
    const again = () =>
      (busy ??= ask().finally(() => {
        busy = null;
      }));
    const online = () => void again();
    attempt.current = again;
    window.addEventListener('online', online);
    void again();
    const slow = setTimeout(() => setFailed(true), SAY_SO_MS);
    return () => {
      stopped = true;
      clearTimeout(timer);
      clearTimeout(slow);
      window.removeEventListener('online', online);
    };
  }, [leaving, start]);

  const onSignedIn = () => {
    store(LEAVING, null);
    store(STARTED, String(Date.now()));
    start();
    tabs.current?.postMessage('started' satisfies Message);
  };
  return { session, leaving: leaving ? { failed, tryAgain: () => attempt.current() } : null, expired, onSignedIn };
}
