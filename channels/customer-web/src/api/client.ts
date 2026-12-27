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

/** Fired when a call other than sign-in answers 401, with the path of the call as `detail`. What it means is decided in `useSession`. */
export const sessionEvents = new EventTarget();
export const SESSION_EXPIRED = 'session-expired';
/** Fired when the customer asks to sign out. */
export const SESSION_CLOSED = 'session-closed';

/** Which session a call was made in. An answer that comes late says nothing about the session after it. */
let epoch = 0;
const madeIn = new WeakMap<Request, number>();
export const nextSession = (): void => {
  epoch += 1;
};

export const unauthorized: Middleware = {
  onRequest({ request }) {
    madeIn.set(request, epoch);
  },
  onResponse({ request, response }) {
    const { pathname } = new URL(request.url);
    if (response.status === 401 && madeIn.get(request) === epoch && !pathname.startsWith('/v1/sessions')) {
      sessionEvents.dispatchEvent(new CustomEvent<string>(SESSION_EXPIRED, { detail: pathname }));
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
