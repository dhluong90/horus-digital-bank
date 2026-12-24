import { fetchPayment } from '../../api/queries';
import { dailyLimitOf, type PaymentStatus } from '../../api/types';
import type { Rejection } from './refusal';

/**
 * The refusal of a REJECTED payment. The pushed update carries the status and reason only, so a daily-limit refusal without its
 * limit position reads it from the payment resource. A failed read still gives the refusal, without the gauge.
 */
export async function rejectionOf(paymentId: string, status: PaymentStatus | null | undefined): Promise<Rejection> {
  const code = status?.reasonCode ?? null;
  const message = status?.reasonMessage ?? null;
  const pushed = dailyLimitOf(status);
  if (code !== 'LIMIT_EXCEEDED' || pushed) return { code, message, limit: pushed };
  try {
    const { payment } = await fetchPayment(paymentId);
    return { code, message, limit: dailyLimitOf(payment) };
  } catch {
    return { code, message, limit: null };
  }
}
