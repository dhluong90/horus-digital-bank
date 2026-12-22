import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { loadConfig, type AppConfig } from '../config';
import { configureApi, sessionEvents, SESSION_EXPIRED } from '../api/client';
import { finishSignIn, RETURNING_KEY, signOutUrl, startSignIn } from './oidc';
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

export function AuthProvider({ children }: { children: ReactNode }) {
  const [config, setConfig] = useState<AppConfig | null>(null);
  const [state, setState] = useState<AuthState>({ status: 'loading' });

  useEffect(() => {
    let live = true;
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
          configureApi(cfg.apiBase, () => session.accessToken);
          if (live) setState({ status: 'signedIn', session });
          return;
        }
        if (sessionStorage.getItem(RETURNING_KEY)) {
          await startSignIn(cfg);
          return;
        }
        setState({ status: 'signedOut' });
      } catch (e) {
        sessionStorage.removeItem(RETURNING_KEY);
        history.replaceState(null, '', '/');
        if (live) setState({ status: 'signedOut', message: e instanceof Error ? e.message : String(e) });
      }
    })();
    return () => {
      live = false;
    };
  }, []);

  useEffect(() => {
    const onExpired = () => setState({ status: 'signedOut', message: 'expired' });
    sessionEvents.addEventListener(SESSION_EXPIRED, onExpired);
    return () => sessionEvents.removeEventListener(SESSION_EXPIRED, onExpired);
  }, []);

  const api = useMemo<AuthApi>(
    () => ({
      state,
      config,
      signIn: () => {
        if (config) void startSignIn(config);
      },
      signOut: () => {
        sessionStorage.removeItem(RETURNING_KEY);
        if (config) location.assign(signOutUrl(config));
      },
    }),
    [state, config],
  );
  return <Ctx.Provider value={api}>{children}</Ctx.Provider>;
}
