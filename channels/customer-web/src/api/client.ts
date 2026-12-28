import createClient, { type Middleware } from 'openapi-fetch';
import type { paths as CustomerPaths } from './generated/customer-bff';
import type { paths as PaymentsPaths } from './generated/payments-bff';

/** RFC 9457 problem as returned by every BFF error. */
export interface Problem {
  type?: string;
  title?: string;
  status: number;
  code?: string;
  detail?: string;
  correlationId?: string;
  /** Seconds from the Retry-After header of a 429 or 503, copied into the problem by `retryAfter`. */
  retryAfterSeconds?: number;
  /** When this phone can confirm payments; only with the refusal of a phone that was set up too recently. */
  opensAt?: string;
}

export class ApiError extends Error {
  constructor(readonly problem: Problem) {
    super(problem.title ?? problem.detail ?? `HTTP ${problem.status}`);
  }
  get code(): string | undefined {
    return this.problem.code;
  }
}

/** The device was offline, so the call never left it. The one failure without an answer where we know nothing was sent. */
export class NotSentError extends Error {
  constructor() {
    super('offline');
  }
}

/** Too many calls in a short time (the edge limiter or a service). This call did nothing; an earlier one with the same key may have. */
export const isTooMany = (e: unknown): boolean => e instanceof ApiError && e.problem.status === 429;

/** The bank is still working on it, or could not say how it ended. */
const OPEN_CODES = new Set(['IDEMPOTENCY_IN_FLIGHT', 'MANDATE_RESULT_UNKNOWN', 'PAYMENT_NOT_PENDING', 'IDEMPOTENCY_KEY_REUSE_MISMATCH']);

/** The bank says it could not read the payee's name, so it started nothing. */
const NOT_STARTED_CODES = new Set(['NAME_CHECK_UNAVAILABLE']);

/** No answer we can trust: a command that failed this way may still have been done. The BFF also answers 503 when its own call times out. */
export function isUnknown(e: unknown): boolean {
  if (e instanceof NotSentError) return false;
  if (e instanceof ApiError && NOT_STARTED_CODES.has(e.code ?? '')) return false;
  return !(e instanceof ApiError) || e.problem.status >= 500 || OPEN_CODES.has(e.code ?? '');
}

function randomHex(bytes: number): string {
  const buf = new Uint8Array(bytes);
  crypto.getRandomValues(buf);
  return Array.from(buf, (b) => b.toString(16).padStart(2, '0')).join('');
}

/** W3C traceparent so one trace id follows the request through Edge, Experience, Process and System. */
export const traceparent: Middleware = {
  onRequest({ request }) {
    if (!request.headers.has('traceparent')) {
      request.headers.set('traceparent', `00-${randomHex(16)}-${randomHex(8)}-01`);
    }
    return request;
  },
};

// One origin for the PWA and both BFFs (service catalogue): relative URLs, session cookie included.
const baseUrl = typeof location === 'undefined' ? 'http://localhost' : location.origin;
// fetch is looked up per call so test doubles installed after import are honoured.
const common = { baseUrl, credentials: 'include' as const, fetch: (req: Request) => (navigator.onLine === false ? Promise.reject(new NotSentError()) : globalThis.fetch(req)) };

/** Fired when the bank refused the session (401) and nothing can be renewed: by Home itself, for a command, or for a read refused twice. */
export const sessionEvents = new EventTarget();
export const SESSION_EXPIRED = 'session-expired';
/** Fired when the customer asks to sign out. */
export const SESSION_CLOSED = 'session-closed';

const HOME = '/v1/home';

/** Which session a call was made in, and how often its Home had answered by then. An answer that comes late says nothing about a later session. */
let epoch = 0;
let homeAnswers = 0;
const madeIn = new WeakMap<Request, { epoch: number; homeAnswers: number }>();
export const nextSession = (): void => {
  epoch += 1;
  homeAnswers = 0;
};

/** Reads Home once for whoever asks at the same time, and tells whether it answered. Set by `useSession`, which owns the Home of the session. */
let readHome: () => Promise<boolean> = () => Promise.resolve(false);
export const setReadHome = (read: () => Promise<boolean>): void => {
  readHome = read;
};

/**
 * A 401 from another service than Home may only mean that the token ran out, and only Home renews it. So a refused read asks Home and is
 * made once more. A command is never sent again by the app: the customer does that, with the same key.
 */
export const unauthorized: Middleware = {
  onRequest({ request }) {
    madeIn.set(request, { epoch, homeAnswers });
  },
  async onResponse({ request, response }) {
    const { pathname } = new URL(request.url);
    const made = madeIn.get(request);
    if (made?.epoch !== epoch) return undefined;
    if (response.ok && pathname === HOME) homeAnswers += 1;
    if (response.status !== 401 || pathname.startsWith('/v1/sessions')) return undefined;
    const refused = () => void sessionEvents.dispatchEvent(new Event(SESSION_EXPIRED));
    if (pathname === HOME) {
      refused();
      return undefined;
    }
    if (request.method !== 'GET') {
      // Before Home has answered nobody can say whether the session is over.
      if (homeAnswers > 0) refused();
      return undefined;
    }
    // Home may have answered since the read was sent. If it cannot tell now, `useSession` reads this again after its next answer.
    if (homeAnswers === made.homeAnswers && !(await readHome())) return undefined;
    // The session ended meanwhile: the cookie may be of the next customer.
    if (made.epoch !== epoch) return undefined;
    const second = await common.fetch(new Request(request));
    if (second.status === 401 && made.epoch === epoch) refused();
    return second;
  },
};

/** Copies Retry-After into the problem body so an error carries how long to wait. */
export const retryAfter: Middleware = {
  async onResponse({ response }) {
    const seconds = Number(response.headers.get('Retry-After'));
    if (response.ok || !(seconds > 0) || !response.headers.get('Content-Type')?.includes('json')) return undefined;
    try {
      const body = (await response.clone().json()) as Record<string, unknown>;
      const headers = new Headers(response.headers);
      return new Response(JSON.stringify({ ...body, retryAfterSeconds: seconds }), { status: response.status, statusText: response.statusText, headers });
    } catch {
      return undefined;
    }
  },
};

export const customerApi = createClient<CustomerPaths>(common);
export const paymentsApi = createClient<PaymentsPaths>(common);
customerApi.use(traceparent);
paymentsApi.use(traceparent);
customerApi.use(unauthorized);
paymentsApi.use(unauthorized);
paymentsApi.use(retryAfter);

export function toApiError(error: unknown, status: number): ApiError {
  if (error && typeof error === 'object') {
    const e = error as Partial<Problem>;
    return new ApiError({ ...e, status: e.status ?? status });
  }
  return new ApiError({ status });
}
