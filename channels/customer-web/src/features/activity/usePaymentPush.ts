import { useEffect } from 'react';
import { useQueryClient, type Query } from '@tanstack/react-query';
import { receiptAskedAt, receiptKey } from '../../api/activityApi';
import { overseasKeys } from '../../api/overseasApi';
import { FRESH_MS, keys } from '../../api/queries';
import { isTerminal, type PaymentState } from '../../api/types';
import { changedSince, followPayments, hasStream } from '../../api/paymentStream';

/** A change often comes as several frames at once: they are read together. */
const TOGETHER_MS = 500;
/** While the stream is down the page is still kept right, slowly: three reads each time. */
const DOWN_MS = 20_000;

/**
 * Follows the customer's payment stream while a payment is on screen and reads it again when it changes: its receipt, the payment and
 * its tracking together, so the page never mixes an old answer with a new one. An update is only a signal, whatever it says. The stream
 * does not replay events, so what was missed before it opened, or while it was down, is read once more.
 */
export function usePaymentPush(paymentId: string, active: boolean): void {
  const qc = useQueryClient();
  useEffect(() => {
    if (!active || !hasStream()) return;
    let last = -Infinity;
    let later: ReturnType<typeof setTimeout> | undefined;
    let down: ReturnType<typeof setInterval> | undefined;
    const reread = (predicate?: (q: Query) => boolean) => {
      last = Date.now();
      for (const queryKey of [receiptKey(paymentId), overseasKeys.payment(paymentId), overseasKeys.tracking(paymentId)]) void qc.invalidateQueries({ queryKey, ...(predicate ? { predicate } : {}) });
    };
    const read = () => {
      later = undefined;
      reread();
    };
    const refresh = () => {
      const wait = last + TOGETHER_MS - Date.now();
      if (wait <= 0) read();
      else later ??= setTimeout(read, wait);
    };
    const stop = followPayments({
      onFrame: (v) => {
        if (!v || typeof v !== 'object' || (v as { paymentId?: unknown }).paymentId !== paymentId) return;
        refresh();
        // Home is behind this page and does not listen itself: its balances may have changed.
        const status = (v as { status?: PaymentState }).status;
        if (status && isTerminal(status)) void qc.invalidateQueries({ queryKey: keys.home });
      },
      onOpen: refresh,
      onUp: () => {
        clearInterval(down);
        down = undefined;
      },
      onError: () => {
        // A read that failed is asked for again by itself, after the pause the bank wants.
        down ??= setInterval(() => reread((q) => q.state.status !== 'error'), DOWN_MS);
      },
    });
    // What the page before had just read is shown without a read. If the payment changed since, it is read now; otherwise a moment later,
    // as not every change is told on the stream (a payment that runs late is not).
    const readAt = () => qc.getQueryState(receiptKey(paymentId))?.dataUpdatedAt ?? 0;
    const known = readAt();
    let soon: ReturnType<typeof setTimeout> | undefined;
    // The change counts from when the read was asked, not when it was answered: a release told meanwhile is not in the answer.
    const asked = receiptAskedAt(paymentId) ?? known;
    if (known > 0 && changedSince(asked, paymentId)) refresh();
    else if (known + FRESH_MS > Date.now()) {
      soon = setTimeout(() => {
        if (readAt() === known) refresh();
      }, known + FRESH_MS - Date.now());
    }
    // A change told while a read was on its way is not in its answer, and a read that has no answer yet is not asked again by a signal:
    // when the answer comes, a change told since it was asked is read once more.
    const key = receiptKey(paymentId);
    const unwatch = qc.getQueryCache().subscribe((e) => {
      if (e.type !== 'updated' || e.action.type !== 'success' || e.query.queryKey[0] !== key[0] || e.query.queryKey[1] !== key[1]) return;
      const at = receiptAskedAt(paymentId);
      if (at !== undefined && changedSince(at, paymentId)) refresh();
    });
    return () => {
      unwatch();
      stop();
      clearTimeout(later);
      clearTimeout(soon);
      clearInterval(down);
    };
  }, [paymentId, active, qc]);
}
