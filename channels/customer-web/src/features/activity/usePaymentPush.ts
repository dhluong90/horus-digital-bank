import { useEffect } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { receiptKey } from '../../api/activityApi';
import { overseasKeys } from '../../api/overseasApi';

/**
 * Follows the customer's payment stream while a payment is on screen and reads it again when it changes: its receipt, the payment and
 * its tracking together, so the page never mixes an old answer with a new one. An update is only a signal, whatever it says. There is no
 * polling loop: the stream does not replay events, so what was missed before it opened, or while it was down, is read once more.
 */
export function usePaymentPush(paymentId: string, active: boolean): void {
  const qc = useQueryClient();
  useEffect(() => {
    if (!active || typeof EventSource === 'undefined') return;
    const refresh = () => {
      for (const queryKey of [receiptKey(paymentId), overseasKeys.payment(paymentId), overseasKeys.tracking(paymentId)]) void qc.invalidateQueries({ queryKey });
    };
    const source = new EventSource('/v1/payments/stream', { withCredentials: true });
    const onFrame = (e: MessageEvent<string>) => {
      try {
        const v: unknown = JSON.parse(e.data);
        if (v && typeof v === 'object' && (v as { paymentId?: unknown }).paymentId === paymentId) refresh();
      } catch {
        /* a malformed frame is ignored */
      }
    };
    source.onmessage = onFrame;
    source.addEventListener('payment.status', onFrame as EventListener);
    source.addEventListener('payment.tracking', onFrame as EventListener);
    source.onopen = refresh;
    source.onerror = refresh;
    return () => source.close();
  }, [paymentId, active, qc]);
}
