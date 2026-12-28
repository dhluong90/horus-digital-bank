import { paymentsApi } from './client';
import type { components } from './generated/payments-bff';

/** What the bank says of an order by the key it was sent with: made, still being taken in, or never received. */
export type RequestState = { state: 'STARTED'; paymentId: string } | { state: 'IN_PROGRESS' } | { state: 'NONE' };

export interface RequestAnswer {
  /** Null when the bank gave no answer that can be used. */
  answer: RequestState | null;
  /** The bank's clock when it answered, at the earliest. Null when it did not say. */
  bankNow: number | null;
  retryAfterSeconds: number | null;
}

/** Asks once what became of an order. It never throws: no answer is an answer here. */
export async function readRequest(requestKey: string): Promise<RequestAnswer> {
  const asked = performance.now();
  try {
    const { data, response } = await paymentsApi.GET('/v1/payments/requests/{requestKey}', { params: { path: { requestKey } } });
    const date = Date.parse(response.headers.get('Date') ?? '');
    const retry = Number(response.headers.get('Retry-After'));
    return {
      answer: parse(data),
      // What it says was true when it looked, which can be as early as when we asked.
      bankNow: Number.isNaN(date) ? null : date - (performance.now() - asked),
      retryAfterSeconds: retry > 0 ? retry : null,
    };
  } catch {
    return { answer: null, bankNow: null, retryAfterSeconds: null };
  }
}

function parse(r: components['schemas']['PaymentRequestState'] | undefined): RequestState | null {
  if (r?.state === 'STARTED') return r.paymentId ? { state: 'STARTED', paymentId: r.paymentId } : null;
  return r?.state === 'IN_PROGRESS' || r?.state === 'NONE' ? { state: r.state } : null;
}
