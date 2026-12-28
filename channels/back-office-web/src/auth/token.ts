import { appConfig, type AppConfig, type AreaId } from '../config';

/** What the screens read from the access token. The API reads the same token and decides; this only shapes the screen. */
export interface Session {
  subject: string;
  name: string;
  roleLabel: string;
  scopes: ReadonlySet<string>;
  /** The customer ids the token links to this person (`linked_customer_id`); `NONE` and an absent claim both give an empty list. */
  linkedCustomers: readonly string[];
}

interface Claims {
  sub?: string;
  name?: string;
  preferred_username?: string;
  scope?: string;
  exp?: number;
  realm_access?: { roles?: string[] };
  linked_customer_id?: string | string[];
}

function decodeBase64Url(part: string): string {
  const b64 = part.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(part.length / 4) * 4, '=');
  const bytes = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  return new TextDecoder().decode(bytes);
}

/** The claim is a list, or one string; the marker `NONE` says the person is no customer. */
export function linkedCustomers(claim: string | string[] | undefined): string[] {
  const list = Array.isArray(claim) ? claim : claim ? [claim] : [];
  return list.filter((id) => id !== 'NONE');
}

export function sessionFromToken(accessToken: string, cfg: AppConfig): Session {
  const [, payload] = accessToken.split('.');
  if (!payload) throw new Error('The access token is not a JWT.');
  const claims = JSON.parse(decodeBase64Url(payload)) as Claims;
  const roles = claims.realm_access?.roles ?? [];
  const role = cfg.roles.find((r) => roles.includes(r.id));
  return {
    subject: claims.sub ?? '',
    name: claims.name ?? claims.preferred_username ?? claims.sub ?? '',
    roleLabel: role?.label ?? '',
    scopes: new Set((claims.scope ?? '').split(' ').filter(Boolean)),
    linkedCustomers: linkedCustomers(claims.linked_customer_id),
  };
}

export function hasAnyScope(session: Session, anyScope: readonly string[]): boolean {
  return anyScope.length === 0 || anyScope.some((s) => session.scopes.has(s));
}

/** Whether the person may read an area; without it a count or an empty list would be untrue. */
export function opensArea(session: Session, id: AreaId): boolean {
  return hasAnyScope(session, appConfig().areas.find((a) => a.id === id)?.anyScope ?? []);
}

/** Seconds left in a token by its own `exp`, for a sign-in answer that does not say `expires_in`. */
export function lifeFromToken(accessToken: string, nowMs: number = Date.now()): number {
  const [, payload] = accessToken.split('.');
  const exp = payload ? (JSON.parse(decodeBase64Url(payload)) as Claims).exp : undefined;
  return exp ? Math.max(0, exp - nowMs / 1000) : 0;
}
