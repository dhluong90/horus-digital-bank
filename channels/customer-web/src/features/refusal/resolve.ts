import { fetchPayment } from '../../api/queries';
import { dailyLimitOf, type PaymentStatus } from '../../api/types';
import type { Rejection } from './refusal';

/** The refusals that come with a limit position. */
const LIMIT_CODES: ReadonlySet<string> = new Set(['LIMIT_EXCEEDED', 'PER_PAYMENT_LIMIT_EXCEEDED']);

// The push can overtake the payment read (#635): read again after these waits, and never keep the customer longer than the deadline.
const REFUSAL_RETRY_MS = [250, 500, 1000, 1500] as const;
const RETRY_AFTER_CAP_MS = 2000;
export const REFUSAL_DEADLINE_MS = 6000;

/**
 * The refusal of a REJECTED payment, the same whether it was pushed or read. The pushed update carries the status and reason only,
 * so a limit refusal without its position takes it from the payment read, once that read is REJECTED too. When no such read comes
 * in time the refusal is given without figures. Once `signal` is aborted nothing more is read.
 */
export async function rejectionOf(paymentId: string, status: PaymentStatus | null | undefined, signal?: AbortSignal): Promise<Rejection> {
  const known: Rejection = { code: status?.reasonCode ?? null, message: status?.reasonMessage ?? null, limit: dailyLimitOf(status) };
  if (known.code === null || !LIMIT_CODES.has(known.code) || known.limit) return known;
  return new Promise((resolve) => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let over = false;
    const settle = (rejection: Rejection) => {
      over = true;
      clearTimeout(timer);
      clearTimeout(deadline);
      signal?.removeEventListener('abort', giveUp);
      resolve(rejection);
    };
    const giveUp = () => settle(known);
    const deadline = setTimeout(giveUp, REFUSAL_DEADLINE_MS);
    signal?.addEventListener('abort', giveUp);

    const readAgain = (attempt: number, retryAfterSeconds: number | null) => {
      if (over) return;
      const wait = REFUSAL_RETRY_MS[attempt];
      if (wait === undefined) return giveUp();
      timer = setTimeout(() => read(attempt + 1), Math.max(wait, Math.min((retryAfterSeconds ?? 0) * 1000, RETRY_AFTER_CAP_MS)));
    };
    const read = (attempt: number) => {
      fetchPayment(paymentId).then(
        ({ payment, retryAfterSeconds }) => {
          if (payment.status !== 'REJECTED') return readAgain(attempt, retryAfterSeconds);
          settle({ code: payment.reasonCode ?? known.code, message: payment.reasonMessage ?? known.message, limit: dailyLimitOf(payment) });
        },
        () => readAgain(attempt, null),
      );
    };
    if (signal?.aborted) giveUp();
    else read(0);
  });
}
