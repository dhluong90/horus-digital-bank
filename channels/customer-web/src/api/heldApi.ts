import { useEffect } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { paymentsApi } from './client';
import { keys } from './queries';
import { toConfirmList, type ToConfirm } from './toConfirm';
import { heldList, isTerminal, type HeldPayment, type PaymentState } from './types';

export const heldKey = ['held-payments'] as const;

export interface HeldPayments {
  /** Held for a call-back (screens 26 and 27). */
  held: HeldPayment[];
  /** Waiting for the customer's code, then the ones that ran out of time, in the bank's order. */
  toConfirm: ToConfirm[];
}

/** How often the bank is asked once a time limit has passed here: the bank, not this device's clock, says that it is over. */
const AFTER_LIMIT_MS = 4000;
/** A timer takes no longer wait than this. */
const DAY_MS = 86_400_000;

/** When to read the list again by itself: at the next time limit, and every few seconds from then on until the bank has ended it. */
function nextRead(list: ToConfirm[] | undefined): number | false {
  const first = list?.find((p) => !p.timedOut);
  return first ? Math.min(Math.max(Date.parse(first.confirmBy) - Date.now(), AFTER_LIMIT_MS), DAY_MS) : false;
}

/**
 * The customer's payments that wait: for a call from the bank, or for the code. A failed read lists nothing new: the banner is a
 * convenience, and the payment itself is not lost. The list is read again whenever Home or Activity opens.
 */
export function useHeldPayments() {
  return useQuery<HeldPayments>({
    queryKey: heldKey,
    retry: false,
    refetchInterval: (q) => nextRead(q.state.data?.toConfirm),
    queryFn: async () => {
      const { data } = await paymentsApi.GET('/v1/payments/held');
      return { held: heldList(data), toConfirm: toConfirmList(data) };
    },
  });
}

/**
 * Keeps Home and Activity right without a reload, on every device the customer has open: any change of a payment is a signal to read
 * the lists again, and the balances too when the payment has ended.
 */
export function useHeldPush(active: boolean): void {
  const qc = useQueryClient();
  useEffect(() => {
    if (!active || typeof EventSource === 'undefined') return;
    const refresh = () => {
      void qc.invalidateQueries({ queryKey: heldKey });
      void qc.invalidateQueries({ queryKey: ['activity'] });
    };
    const source = new EventSource('/v1/payments/stream', { withCredentials: true });
    const onFrame = (e: MessageEvent<string>) => {
      refresh();
      try {
        const v = JSON.parse(e.data) as { status?: PaymentState } | null;
        if (v?.status && isTerminal(v.status)) void qc.invalidateQueries({ queryKey: keys.home });
      } catch {
        /* a malformed frame is only a signal */
      }
    };
    source.addEventListener('payment.status', onFrame as EventListener);
    // The stream does not replay: what changed before it opened, or while it was down, is read once more.
    source.onopen = refresh;
    return () => source.close();
  }, [active, qc]);
}
