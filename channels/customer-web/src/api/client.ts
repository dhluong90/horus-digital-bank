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
}

export class ApiError extends Error {
  constructor(readonly problem: Problem) {
    super(problem.title ?? problem.detail ?? `HTTP ${problem.status}`);
  }
  get code(): string | undefined {
    return this.problem.code;
  }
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
const common = { baseUrl, credentials: 'include' as const, fetch: (req: Request) => globalThis.fetch(req) };

export const customerApi = createClient<CustomerPaths>(common);
export const paymentsApi = createClient<PaymentsPaths>(common);
customerApi.use(traceparent);
paymentsApi.use(traceparent);

export function toApiError(error: unknown, status: number): ApiError {
  if (error && typeof error === 'object') {
    const e = error as Partial<Problem>;
    return new ApiError({ ...e, status: e.status ?? status });
  }
  return new ApiError({ status });
}
