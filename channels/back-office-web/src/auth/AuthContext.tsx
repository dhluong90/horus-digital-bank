import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { useQueryClient } from '@tanstack/react-query';
import { loadConfig, type AppConfig } from '../config';
import { configureApi, dropApi, sessionEvents, SESSION_EXPIRED } from '../api/client';
import { finishSignIn, forgetSignIn, RETURNING_KEY, SIGNING_OUT_KEY, signOutUrl, startSignIn } from './oidc';
import { lifeFromToken, sessionFromToken, type Session } from './token';

/** The words on the sign-in page are ours, picked by this name; text from an address or an error never gets there. */
export type SignInMessage = 'expired' | 'expiredTyped' | 'pending' | 'out' | 'outTyped' | 'in' | 'inTyped' | 'failed' | 'signoutFailed';
type EndKind = 'expired' | 'out' | 'in';

type AuthState =
  | { status: 'loading' }
  | { status: 'signedOut'; message?: SignInMessage }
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

/** Text typed into a form and not sent. The search box is not a form. */
function unsentText(): boolean {
  return Array.from(document.querySelectorAll<HTMLInputElement | HTMLTextAreaElement>('textarea, input:not([type]), input[type="text"], input[type="number"]')).some(
    (el) => !el.hasAttribute('data-no-unsent') && el.value.trim() !== '',
  );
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
  /**
   * How long the token lives, and both clocks of this computer when it arrived. Only differences count, so a computer
   * set wrong still signs in. The tab's clock can stand still while the computer sleeps and the wall clock can jump:
   * the session ends when either says the life has passed.
   */
  const [life, setLife] = useState<{ tab: number; wall: number; ms: number } | null>(null);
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
    (kind?: EndKind) => {
      // Said first, while the form is still on the page: was text typed, and was a request on its way.
      const typed = unsentText();
      const pending = queryClient.isMutating() > 0;
      const message: SignInMessage | undefined = kind ? (pending ? 'pending' : (`${kind}${typed ? 'Typed' : ''}` as SignInMessage)) : undefined;
      forgetData();
      forgetSignIn();
      flushSync(() => {
        setLife(null);
        setState({ status: 'signedOut', ...(message ? { message } : {}) });
      });
    },
    [forgetData, queryClient],
  );

  useEffect(() => {
    let live = true;
    channel.current = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL);
    void (async () => {
      const cfg = await loadConfig();
      if (!live) return;
      setConfig(cfg);
      // The browser went to the sign-out address and is back. With `signed_out` in the address it worked; without it the
      // sign-out did not finish and the sign-in service may still hold the session. The page never claims a sign-out then.
      if (sessionStorage.getItem(SIGNING_OUT_KEY)) {
        sessionStorage.removeItem(SIGNING_OUT_KEY);
        const worked = new URLSearchParams(location.search).get('signed_out') === '1';
        history.replaceState(null, '', '/');
        setState(worked ? { status: 'signedOut' } : { status: 'signedOut', message: 'signoutFailed' });
        return;
      }
      try {
        const done = await finishSignIn(cfg, location.search);
        if (done) {
          history.replaceState(null, '', done.returnTo);
          sessionStorage.setItem(RETURNING_KEY, '1');
          const session = sessionFromToken(done.accessToken, cfg);
          token.current = done.accessToken;
          idToken.current = done.idToken;
          subject.current = session.subject;
          configureApi(cfg.apiBase, () => token.current ?? '');
          channel.current?.postMessage({ type: 'in', subject: session.subject } satisfies Told);
          setLife({ tab: performance.now(), wall: Date.now(), ms: (done.expiresIn ?? lifeFromToken(done.accessToken)) * 1000 });
          if (live) setState({ status: 'signedIn', session });
          return;
        }
        if (sessionStorage.getItem(RETURNING_KEY)) {
          // One quiet try: a refusal comes back without a code and must not start another round.
          sessionStorage.removeItem(RETURNING_KEY);
          await startSignIn(cfg, true);
          return;
        }
        setState({ status: 'signedOut' });
      } catch (e) {
        console.warn('sign-in failed:', e instanceof Error ? e.message : 'unknown');
        forgetSignIn();
        history.replaceState(null, '', '/');
        // The reason stays out of the page: it may come from the address. One sentence of ours says it.
        if (live) setState({ status: 'signedOut', message: 'failed' });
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
  useEffect(() => {
    if (!life) return;
    const over = () => performance.now() - life.tab >= life.ms || Date.now() - life.wall >= life.ms;
    const check = () => {
      if (over()) end('expired');
    };
    const timer = window.setTimeout(check, Math.max(0, life.ms - (performance.now() - life.tab)));
    // A computer that slept can leave the page on screen with no event: look at both clocks every few seconds.
    const poll = window.setInterval(check, 5_000);
    const onVisible = () => document.visibilityState === 'visible' && check();
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('focus', check);
    return () => {
      window.clearTimeout(timer);
      window.clearInterval(poll);
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('focus', check);
    };
  }, [life, end]);

  // Text typed and not sent is lost when the page goes: ask first. Sign-out and the session's own end clear the page before they leave.
  useEffect(() => {
    if (state.status !== 'signedIn') return;
    const ask = (e: BeforeUnloadEvent) => {
      if (!unsentText()) return;
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', ask);
    return () => window.removeEventListener('beforeunload', ask);
  }, [state.status]);

  // Another tab signed out, or someone else signed in: this tab no longer belongs to the person it shows.
  useEffect(() => {
    const ch = channel.current;
    if (!ch) return;
    ch.onmessage = (e: MessageEvent<Told>) => {
      if (!subject.current) return;
      if (e.data.type === 'out') end('out');
      else if (e.data.subject !== subject.current) end('in');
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
        if (url) {
          sessionStorage.setItem(SIGNING_OUT_KEY, '1');
          location.assign(url);
        }
      },
    }),
    [state, config, end],
  );
  return <Ctx.Provider value={api}>{children}</Ctx.Provider>;
}
