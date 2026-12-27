import { useCallback, useEffect, useRef, useState } from 'react';
import { useQueryClient, type QueryClient } from '@tanstack/react-query';
import { SESSION_CLOSED, SESSION_EXPIRED, sessionEvents } from './api/client';
import { createQueryClient } from './api/queryClient';
import { closePaymentStream } from './api/paymentStream';
import { keys } from './api/queries';

/** One signed-in customer, or a first look at whether there is one. */
export interface Session {
  id: number;
  client: QueryClient;
}

/** Tells the other tabs, which share the session cookie. It carries no data. */
const CHANNEL = 'customer-session';
type Message = 'started' | 'ended';

function open(base: QueryClient, id: number): Session {
  const client = createQueryClient();
  const own = client.getDefaultOptions();
  const given = base.getDefaultOptions();
  client.setDefaultOptions({ ...own, ...given, queries: { ...own.queries, ...given.queries }, mutations: { ...own.mutations, ...given.mutations } });
  return { id, client };
}

/**
 * The one place that starts and ends a session, however it ends: sign-out, a 401, or another tab. Each session has a cache of its own.
 * When it ends the cache is emptied and never used again, and the screens are unmounted with their streams and state. So nothing of one
 * customer can reach the next one, not even an answer that arrives late.
 */
export function useSession(): { session: Session | null; expired: boolean; onSignedIn: () => void } {
  const base = useQueryClient();
  const [session, setSession] = useState<Session | null>(() => open(base, 0));
  const [expired, setExpired] = useState(false);
  const current = useRef(session);
  const lastId = useRef(0);
  const tabs = useRef<BroadcastChannel | null>(null);

  const replace = useCallback((next: Session | null) => {
    closePaymentStream();
    current.current?.client.clear();
    current.current = next;
    setSession(next);
  }, []);
  const start = useCallback(() => {
    setExpired(false);
    replace(open(base, (lastId.current += 1)));
  }, [base, replace]);

  useEffect(() => {
    const end = (e: Event) => {
      if (!current.current) return;
      // Only a session that was open can end: a first visit's 401 is not an expiry.
      const wasOpen = current.current.client.getQueryData(keys.home) !== undefined;
      setExpired(wasOpen && e.type === SESSION_EXPIRED);
      replace(null);
      if (wasOpen) tabs.current?.postMessage('ended' satisfies Message);
    };
    sessionEvents.addEventListener(SESSION_EXPIRED, end);
    sessionEvents.addEventListener(SESSION_CLOSED, end);
    const channel = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL);
    tabs.current = channel;
    if (channel) {
      // Another tab signed in or out. Drop what is here and ask the bank who is signed in now.
      channel.onmessage = (e: MessageEvent<Message>) => {
        if (e.data === 'started' || current.current) start();
      };
    }
    return () => {
      sessionEvents.removeEventListener(SESSION_EXPIRED, end);
      sessionEvents.removeEventListener(SESSION_CLOSED, end);
      channel?.close();
      tabs.current = null;
    };
  }, [replace, start]);

  const onSignedIn = () => {
    start();
    tabs.current?.postMessage('started' satisfies Message);
  };
  return { session, expired, onSignedIn };
}
