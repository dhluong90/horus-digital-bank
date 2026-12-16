import { useEffect } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { receiptKey } from '../../api/activityApi';

/**
 * Follows the customer's payment stream while a payment is on screen and reads its receipt again when it changes. There is no
 * polling loop: the first read is the fallback, and a reconnect reads once more (the stream does not replay events).
 */
export function usePaymentPush(paymentId: string, active: boolean): void {
  const qc = useQueryClient();
  useEffect(() => {
    if (!active || typeof EventSource === 'undefined') return;
    const refresh = () => void qc.invalidateQueries({ queryKey: receiptKey(paymentId) });
    const source = new EventSource('/v1/payments/stream', { withCredentials: true });
    const onFrame = (e: MessageEvent<string>) => {
      try {
        const v: unknown = JSON.parse(e.data);
        if (v && typeof v === 'object' && (v as { paymentId?: unknown }).paymentId === paymentId) refresh();
      } catch {
        /* a malformed frame is ignored */
      }
    };
    source.addEventListener('payment.status', onFrame as EventListener);
    source.onerror = refresh;
    return () => source.close();
  }, [paymentId, active, qc]);
}
