import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { useQueryClient } from '@tanstack/react-query';
import { loadConfig, type AppConfig } from '../config';
import { configureApi, dropApi, sessionEvents, SESSION_EXPIRED } from '../api/client';
import { finishSignIn, forgetSignIn, RETURNING_KEY, signOutUrl, startSignIn } from './oidc';
import { sessionFromToken, type Session } from './token';

type AuthState =
  | { status: 'loading' }
  | { status: 'signedOut'; message?: string }
  | { status: 'signedIn'; session: Session };

interface AuthApi {
  state: AuthState;
  config: AppConfig | null;
  signIn: () => void;
  signOut: () => void;
}

const Ctx = createContext<AuthApi | null>(null);

export function useAuth(): AuthApi {
  const v = useContext(Ctx);
  if (!v) throw new Error('useAuth outside AuthProvider');
  return v;
}

/** The session of a signed-in person. Only rendered below the sign-in gate. */
export function useSession(): Session {
  const { state } = useAuth();
  if (state.status !== 'signedIn') throw new Error('useSession outside a signed-in screen');
  return state.session;
}

/** Tabs of one browser tell each other when someone signs in or out. */
const CHANNEL = 'bo-session';
type Told = { type: 'out' } | { type: 'in'; subject: string };

/**
 * One place where a session ends. Sign-out, expiry, a 401, a page restored from the back/forward cache and another
 * tab all go through `end`: the token leaves memory, the client and the cache are dropped, the tab's sign-in notes
 * are removed, and the page shows no data before it can be kept.
 */
export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [config, setConfig] = useState<AppConfig | null>(null);
  const [state, setState] = useState<AuthState>({ status: 'loading' });
  const token = useRef<string | null>(null);
  const idToken = useRef<string | undefined>(undefined);
  const subject = useRef<string | null>(null);
  const channel = useRef<BroadcastChannel | null>(null);

  /** The token, the client and the cache. The tab's sign-in notes stay: a page that is only kept needs them to sign in again. */
  const forgetData = useCallback(() => {
    token.current = null;
    idToken.current = undefined;
    subject.current = null;
    dropApi();
    queryClient.clear();
  }, [queryClient]);

  /** The page is changed before this returns, so nothing of the former operator is in it when the browser keeps the page. */
  const end = useCallback(
    (message?: string) => {
      forgetData();
      forgetSignIn();
      flushSync(() => setState({ status: 'signedOut', ...(message ? { message } : {}) }));
    },
    [forgetData],
  );

  useEffect(() => {
    let live = true;
    channel.current = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL);
    void (async () => {
      const cfg = await loadConfig();
      if (!live) return;
      setConfig(cfg);
      try {
        const done = await finishSignIn(cfg, location.search);
        if (done) {
          history.replaceState(null, '', done.returnTo);
          sessionStorage.setItem(RETURNING_KEY, '1');
          const session = sessionFromToken(done.accessToken, cfg);
          token.current = session.accessToken;
          idToken.current = done.idToken;
          subject.current = session.subject;
          configureApi(cfg.apiBase, () => token.current ?? '');
          channel.current?.postMessage({ type: 'in', subject: session.subject } satisfies Told);
          if (live) setState({ status: 'signedIn', session });
          return;
        }
        if (sessionStorage.getItem(RETURNING_KEY)) {
          await startSignIn(cfg);
          return;
        }
        setState({ status: 'signedOut' });
      } catch (e) {
        forgetSignIn();
        history.replaceState(null, '', '/');
        if (live) setState({ status: 'signedOut', message: e instanceof Error ? e.message : String(e) });
      }
    })();
    return () => {
      live = false;
      channel.current?.close();
      channel.current = null;
    };
  }, []);

  // A 401 ends the session, but only for the token that was refused.
  useEffect(() => {
    const onExpired = (e: Event) => {
      if (token.current && (e as CustomEvent<string>).detail === token.current) end('expired');
    };
    sessionEvents.addEventListener(SESSION_EXPIRED, onExpired);
    return () => sessionEvents.removeEventListener(SESSION_EXPIRED, onExpired);
  }, [end]);

  // The token's own end time ends the session on screen, without waiting for a call to be refused. A hidden tab runs
  // timers late, so the time is checked again when the tab shows or gets focus.
  const expiresAt = state.status === 'signedIn' ? state.session.expiresAt : 0;
  useEffect(() => {
    if (!expiresAt) return;
    const check = () => {
      if (Date.now() >= expiresAt) end('expired');
    };
    const timer = window.setTimeout(check, Math.max(0, expiresAt - Date.now()));
    const onVisible = () => document.visibilityState === 'visible' && check();
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('focus', check);
    return () => {
      window.clearTimeout(timer);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('focus', check);
    };
  }, [expiresAt, end]);

  // Another tab signed out, or someone else signed in: this tab no longer belongs to the person it shows.
  useEffect(() => {
    const ch = channel.current;
    if (!ch) return;
    ch.onmessage = (e: MessageEvent<Told>) => {
      if (!subject.current) return;
      if (e.data.type === 'out' || e.data.subject !== subject.current) end('ended');
    };
    return () => {
      ch.onmessage = null;
    };
  }, [end, config]);

  // The browser keeps a page whole when a person leaves it (back/forward cache). Nothing of the operator may be in it,
  // and a restored page asks for the session again, showing nothing until it has the answer.
  useEffect(() => {
    const onHide = (e: PageTransitionEvent) => {
      if (!e.persisted) return;
      forgetData();
      flushSync(() => setState({ status: 'loading' }));
    };
    const onShow = (e: PageTransitionEvent) => {
      if (e.persisted) location.reload();
    };
    window.addEventListener('pagehide', onHide);
    window.addEventListener('pageshow', onShow);
    return () => {
      window.removeEventListener('pagehide', onHide);
      window.removeEventListener('pageshow', onShow);
    };
  }, [forgetData]);

  const api = useMemo<AuthApi>(
    () => ({
      state,
      config,
      signIn: () => {
        if (config) void startSignIn(config);
      },
      signOut: () => {
        const url = config ? signOutUrl(config, idToken.current) : null;
        end();
        channel.current?.postMessage({ type: 'out' } satisfies Told);
        if (url) location.assign(url);
      },
    }),
    [state, config, end],
  );
  return <Ctx.Provider value={api}>{children}</Ctx.Provider>;
}
