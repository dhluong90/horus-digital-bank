import createClient, { type Middleware } from 'openapi-fetch';
import type { paths as CustomerPaths } from './generated/customer-bff';
import type { paths as PaymentsPaths } from './generated/payments-bff';
import type { paths as GiroPaths } from './generated/payments-bff-giro';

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
const OPEN_CODES = new Set(['IDEMPOTENCY_IN_FLIGHT', 'MANDATE_RESULT_UNKNOWN', 'PAYMENT_NOT_PENDING']);

/** No answer we can trust: a command that failed this way may still have been done. The BFF also answers 503 when its own call times out. */
export function isUnknown(e: unknown): boolean {
  if (e instanceof NotSentError) return false;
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

/** Fired when a call other than sign-in answers 401: the session is over, so the app goes back to sign-in. */
export const sessionEvents = new EventTarget();
export const SESSION_EXPIRED = 'session-expired';

export const unauthorized: Middleware = {
  onResponse({ request, response }) {
    if (response.status === 401 && !new URL(request.url).pathname.startsWith('/v1/sessions')) {
      sessionEvents.dispatchEvent(new Event(SESSION_EXPIRED));
    }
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
/** Direct-debit routes, typed from the #509 contract until it is merged into the payments contract. */
export const giroApi = createClient<GiroPaths>(common);
customerApi.use(traceparent);
giroApi.use(traceparent);
giroApi.use(unauthorized);
giroApi.use(retryAfter);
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
