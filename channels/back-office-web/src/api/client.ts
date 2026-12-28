import createClient, { type Middleware } from 'openapi-fetch';
import type { components, paths } from './generated/payments';

/** RFC 9457 problem as `payments` returns it. */
export interface Problem {
  type?: string;
  title?: string;
  status: number;
  code?: string;
  detail?: string;
  correlationId?: string;
  violations?: { field?: string; code?: string; message?: string }[];
}

export class ApiError extends Error {
  constructor(readonly problem: Problem) {
    super(problem.title ?? problem.detail ?? `HTTP ${problem.status}`);
  }
  get status(): number {
    return this.problem.status;
  }
  get code(): string | undefined {
    return this.problem.code;
  }
}

export type Schemas = components['schemas'];

/** Fired when a call answers 401: the token is no longer good, so the app goes back to sign-in. */
export const sessionEvents = new EventTarget();
export const SESSION_EXPIRED = 'session-expired';

function randomHex(bytes: number): string {
  const buf = new Uint8Array(bytes);
  crypto.getRandomValues(buf);
  return Array.from(buf, (b) => b.toString(16).padStart(2, '0')).join('');
}

type Client = ReturnType<typeof createClient<paths>>;
let client: Client | null = null;

/** Called once after sign-in: the operator client calls `payments` directly with scope plus role (D-141). */
export function configureApi(baseUrl: string, token: () => string): void {
  const origin = baseUrl || (typeof location === 'undefined' ? 'http://localhost' : location.origin);
  const c = createClient<paths>({ baseUrl: origin, fetch: (req: Request) => globalThis.fetch(req) });
  const middleware: Middleware = {
    onRequest({ request }) {
      request.headers.set('Authorization', `Bearer ${token()}`);
      if (!request.headers.has('traceparent')) request.headers.set('traceparent', `00-${randomHex(16)}-${randomHex(8)}-01`);
      return request;
    },
    onResponse({ request, response }) {
      // The detail names the token that was sent, so a late 401 for an earlier sign-in does not end the present one.
      if (response.status === 401) sessionEvents.dispatchEvent(new CustomEvent(SESSION_EXPIRED, { detail: request.headers.get('Authorization')?.replace(/^Bearer /, '') ?? '' }));
    },
  };
  c.use(middleware);
  client = c;
}

/** Sign-out, expiry and a 401: no call can be made until the next sign-in configures the client again. */
export function dropApi(): void {
  client = null;
}

export function api(): Client {
  if (!client) throw new Error('The API client is not configured: sign in first.');
  return client;
}

interface Answer<T> {
  data?: T;
  error?: unknown;
  response: Response;
}

/** The body of a successful call, or an ApiError carrying the problem. */
export async function call<T>(pending: Promise<Answer<T>>): Promise<T> {
  const { data, error, response } = await pending;
  if (response.ok && data !== undefined) return data;
  if (response.ok) return undefined as T;
  const body = (error ?? {}) as Partial<Problem>;
  throw new ApiError({ ...body, status: response.status });
}

/** One key per intent: kept while a call may be retried, dropped once it has succeeded. */
export function newKey(): string {
  return crypto.randomUUID();
}
