import { fetchPayment } from '../../api/queries';
import { dailyLimitOf, type PaymentStatus } from '../../api/types';
import type { Rejection } from './refusal';

/** The refusals that come with a limit position. */
const LIMIT_CODES: ReadonlySet<string> = new Set(['LIMIT_EXCEEDED', 'PER_PAYMENT_LIMIT_EXCEEDED']);

/**
 * The refusal of a REJECTED payment. The pushed update carries the status and reason only, so a limit refusal without its position
 * reads it from the payment resource. A failed read still gives the refusal, without figures.
 */
export async function rejectionOf(paymentId: string, status: PaymentStatus | null | undefined): Promise<Rejection> {
  const code = status?.reasonCode ?? null;
  const message = status?.reasonMessage ?? null;
  const pushed = dailyLimitOf(status);
  if (code === null || !LIMIT_CODES.has(code) || pushed) return { code, message, limit: pushed };
  try {
    const { payment } = await fetchPayment(paymentId);
    return { code, message, limit: dailyLimitOf(payment) };
  } catch {
    return { code, message, limit: null };
  }
}
