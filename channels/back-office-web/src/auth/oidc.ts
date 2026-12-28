import type { AppConfig } from '../config';

// Authorization code flow with PKCE (RFC 7636) against Keycloak. The token is kept in memory only.
const VERIFIER_KEY = 'bo.pkce.verifier';
const STATE_KEY = 'bo.pkce.state';
const RETURN_KEY = 'bo.returnTo';
/** Set after a sign-in so a reload goes back to Keycloak and its session signs the person in again, without a form. */
export const RETURNING_KEY = 'bo.returning';
/** Set before the browser goes to the sign-out address and removed when it comes back from it. */
export const SIGNING_OUT_KEY = 'bo.signingOut';

function randomText(bytes: number): string {
  const buf = new Uint8Array(bytes);
  crypto.getRandomValues(buf);
  return base64Url(buf);
}

function base64Url(bytes: Uint8Array): string {
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

async function challengeOf(verifier: string): Promise<string> {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier));
  return base64Url(new Uint8Array(digest));
}

function endpoint(cfg: AppConfig, name: 'auth' | 'token' | 'logout'): string {
  const base = new URL(cfg.issuer, location.origin).toString().replace(/\/$/, '');
  return `${base}/protocol/openid-connect/${name}`;
}

const redirectUri = () => `${location.origin}/`;

/**
 * `quiet` is only for the reload of a running session: Keycloak signs the same person in again without a form.
 * Every press of the Sign in button asks for the password, whoever Keycloak still knows.
 */
export async function startSignIn(cfg: AppConfig, quiet = false): Promise<void> {
  const verifier = randomText(48);
  const state = randomText(16);
  // A sign-out that never finished must not make the next sign-in look like its return.
  sessionStorage.removeItem(SIGNING_OUT_KEY);
  sessionStorage.setItem(VERIFIER_KEY, verifier);
  sessionStorage.setItem(STATE_KEY, state);
  sessionStorage.setItem(RETURN_KEY, location.pathname + location.search);
  const url = new URL(endpoint(cfg, 'auth'));
  url.search = new URLSearchParams({
    client_id: cfg.clientId,
    response_type: 'code',
    scope: 'openid',
    redirect_uri: redirectUri(),
    state,
    code_challenge: await challengeOf(verifier),
    code_challenge_method: 'S256',
    ...(quiet ? {} : { prompt: 'login' }),
  }).toString();
  location.assign(url.toString());
}

/** Everything this app keeps in the tab about a sign-in; gone at sign-out, expiry and a 401. */
export function forgetSignIn(): void {
  for (const k of [VERIFIER_KEY, STATE_KEY, RETURN_KEY, RETURNING_KEY]) sessionStorage.removeItem(k);
}

export interface TokenResult {
  accessToken: string;
  /** Seconds the token lives, as Keycloak says, so the end of the session is counted on the tab's own clock. */
  expiresIn?: number;
  /** Kept in memory for the sign-out address only; Keycloak ends the person's session on it without asking. */
  idToken?: string;
  /** The screen the person was on before Keycloak, so a reload or a lapsed session lands back there. */
  returnTo: string;
}

/** Called on the way back from Keycloak (`?code=…&state=…`). Returns null when the address carries no code. */
export async function finishSignIn(cfg: AppConfig, search: string, fetcher: typeof fetch = (...a) => fetch(...a)): Promise<TokenResult | null> {
  const params = new URLSearchParams(search);
  const code = params.get('code');
  // Keycloak sent the browser back with an error (for example a silent sign-in it refused): a failed sign-in, not a reason to ask again.
  if (!code && params.get('error')) throw new Error(`Sign-in was refused (${params.get('error')}).`);
  if (!code) return null;
  const verifier = sessionStorage.getItem(VERIFIER_KEY);
  const state = sessionStorage.getItem(STATE_KEY);
  sessionStorage.removeItem(VERIFIER_KEY);
  sessionStorage.removeItem(STATE_KEY);
  if (!verifier || state !== params.get('state')) throw new Error('The sign-in answer does not match this browser.');
  const res = await fetcher(endpoint(cfg, 'token'), {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'authorization_code', client_id: cfg.clientId, code, redirect_uri: redirectUri(), code_verifier: verifier }),
  });
  if (!res.ok) throw new Error(`Sign-in was refused (${res.status}).`);
  const body = (await res.json()) as { access_token?: string; id_token?: string; expires_in?: number };
  if (!body.access_token) throw new Error('Keycloak sent no access token.');
  const returnTo = sessionStorage.getItem(RETURN_KEY) ?? '/';
  sessionStorage.removeItem(RETURN_KEY);
  return { accessToken: body.access_token, ...(body.id_token ? { idToken: body.id_token } : {}), ...(body.expires_in ? { expiresIn: body.expires_in } : {}), returnTo: returnTo.startsWith('/') && !returnTo.startsWith('//') ? returnTo : '/' };
}

export function signOutUrl(cfg: AppConfig, idToken?: string): string {
  const url = new URL(endpoint(cfg, 'logout'));
  url.search = new URLSearchParams({ client_id: cfg.clientId, post_logout_redirect_uri: `${redirectUri()}?signed_out=1`, ...(idToken ? { id_token_hint: idToken } : {}) }).toString();
  return url.toString();
}
