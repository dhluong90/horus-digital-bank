import { useSyncExternalStore } from 'react';

// A small history router: the screens are few and the address is the state (list, case, tab).
const CHANGE = 'bo:navigate';

function subscribe(cb: () => void): () => void {
  window.addEventListener('popstate', cb);
  window.addEventListener(CHANGE, cb);
  return () => {
    window.removeEventListener('popstate', cb);
    window.removeEventListener(CHANGE, cb);
  };
}

const snapshot = () => location.pathname + location.search;

export function useLocation(): { path: string; search: URLSearchParams } {
  const full = useSyncExternalStore(subscribe, snapshot, () => '/');
  const [path = '/', query = ''] = full.split('?');
  return { path, search: new URLSearchParams(query) };
}

/** `state` rides in the history entry, not the address: nothing a person typed ends up in a URL, a proxy log or a Referer. */
export function navigate(to: string, replace = false, state: unknown = null): void {
  if (to === snapshot() && state === null) return;
  if (replace) history.replaceState(state, '', to);
  else history.pushState(state, '', to);
  window.dispatchEvent(new Event(CHANGE));
}

/** The state of the current history entry, or null. Changes with every navigation, including back and forward. */
export function useHistoryState<T>(): T | null {
  return useSyncExternalStore(subscribe, () => history.state as T | null, () => null);
}

/** Splits "/approvals/limit/chg_1" into ["approvals", "limit", "chg_1"]. */
export function segments(path: string): string[] {
  return path.split('/').filter(Boolean).map(decodeURIComponent);
}
