import { useEffect, useSyncExternalStore } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { paymentsApi, toApiError } from './client';
import { askAgain } from './askAgain';
import { changedSince, followPayments, hasStream } from './paymentStream';
import { FRESH_MS, keys } from './queries';
import { toConfirmList, type ToConfirm } from './toConfirm';
import { heldList, isTerminal, type HeldPayment, type PaymentState } from './types';

export const heldKey = ['held-payments'] as const;

export interface HeldPayments {
  /** Held for a call-back (screens 26 and 27). */
  held: HeldPayment[];
  /** Waiting for the customer's code, then the ones that ran out of time, in the bank's order. */
  toConfirm: ToConfirm[];
  /** A payment left the list as its time ran out, and the bank has yet to say how it ended: read on until this moment. */
  followUntil: number;
}

/** How often the bank is asked once a time limit has passed here: the bank, not this device's clock, says that it is over. */
const AFTER_LIMIT_MS = 4000;
/** A timer takes no longer wait than this. */
const DAY_MS = 86_400_000;

/** With this device's clock far ahead of the bank's, a limit seems long past: the reads are then this far apart. */
const AFTER_LIMIT_MAX_MS = 60_000;
/** The bank writes the end of a payment a few seconds after its limit; until then it may be in neither list. */
const END_WITHIN_MS = 30_000;

/**
 * How often a list that holds nothing to wait for is read: a payment the bank lets go later has to show without a reload, and there
 * is no stream to say so. Two reads a minute for one customer, where the edge allows 60.
 */
export const IDLE_MS = 30_000;

/**
 * When to read the list again by itself: at the next time limit, and every few seconds from then on until the bank has ended it.
 * With nothing to wait for, every IDLE_MS, unless `quiet`: Home and Activity are not what the customer sees. A list not yet read is not asked.
 */
export function nextRead(list: HeldPayments | undefined, at: number = Date.now(), quiet = false): number | false {
  const first = list?.toConfirm.find((p) => !p.timedOut);
  if (!first) {
    if (!list) return false;
    if (list.followUntil > at) return AFTER_LIMIT_MS;
    return quiet ? false : IDLE_MS;
  }
  const left = Date.parse(first.confirmBy) - at;
  return left > 0 ? Math.min(Math.max(left, AFTER_LIMIT_MS), DAY_MS) : Math.min(Math.max(-left / 4, AFTER_LIMIT_MS), AFTER_LIMIT_MAX_MS);
}

/** Until when to read on: for the payments that were waiting before, are in no list now, and whose limit has just passed. */
export function followUntil(before: HeldPayments | undefined, now: ToConfirm[], at: number = Date.now()): number {
  const gone = (before?.toConfirm ?? []).filter((b) => !b.timedOut && !now.some((p) => p.paymentId === b.paymentId)).map((b) => Date.parse(b.confirmBy));
  return Math.max(before?.followUntil ?? 0, ...gone.filter((by) => by <= at + AFTER_LIMIT_MS).map((by) => by + END_WITHIN_MS));
}

/**
 * The customer's payments that wait: for a call from the bank, or for the code. A read that failed is not an empty list: what was read
 * last stays, and the bank is asked again by itself. `watch`: this is the one place that reads on a timer; `seen` is whether Home or
 * Activity is on screen.
 */
export function useHeldPayments(watch?: { seen: boolean }) {
  const qc = useQueryClient();
  return useQuery<HeldPayments>({
    queryKey: heldKey,
    retry: false,
    staleTime: FRESH_MS,
    refetchOnWindowFocus: 'always',
    // No screen has an error for this list, so it is asked for again even when nothing was ever read.
    // Only the screen that passes `watch` reads on a timer, so the components that share the list make one read, not one each.
    // The timers of the query stop in the background (refetchIntervalInBackground stays off).
    refetchInterval: watch ? askAgain((q) => nextRead(q.state.data as HeldPayments | undefined, Date.now(), !watch.seen), true) : false,
    queryFn: async () => {
      const { data, error, response } = await paymentsApi.GET('/v1/payments/held');
      if (!data) throw toApiError(error, response.status);
      const toConfirm = toConfirmList(data);
      return { held: heldList(data), toConfirm, followUntil: followUntil(qc.getQueryData<HeldPayments>(heldKey), toConfirm) };
    },
  });
}

const onVisibility = (changed: () => void) => {
  document.addEventListener('visibilitychange', changed);
  return () => document.removeEventListener('visibilitychange', changed);
};
/** False while the app is in the background, where nobody sees a change. */
const useVisible = () => useSyncExternalStore(onVisibility, () => document.visibilityState !== 'hidden');

/**
 * Keeps Home and Activity right without a reload, on every device the customer has open: any change of a payment is a signal to read
 * the lists again, and the balances too when the payment has ended.
 */
export function useHeldPush(wanted: boolean): void {
  const qc = useQueryClient();
  const visible = useVisible();
  const active = wanted && visible;
  useEffect(() => {
    if (!active || !hasStream()) return;
    const refresh = () => {
      void qc.invalidateQueries({ queryKey: heldKey });
      void qc.invalidateQueries({ queryKey: ['activity'] });
    };
    // The stream was open already, for a page that has just closed, and something changed meanwhile.
    if (changedSince(qc.getQueryState(heldKey)?.dataUpdatedAt ?? 0)) refresh();
    return followPayments({
      onFrame: (v) => {
        refresh();
        const status = (v as { status?: PaymentState } | null)?.status;
        if (status && isTerminal(status)) void qc.invalidateQueries({ queryKey: keys.home });
      },
      // What changed before it opened, or while it was down, is read once more.
      onOpen: refresh,
    });
  }, [active, qc]);
}
