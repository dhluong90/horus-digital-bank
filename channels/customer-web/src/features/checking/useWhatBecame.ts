import { useEffect, useRef, useState } from 'react';
import { fetchPayment, useCreatePayment } from '../../api/queries';
import { readRequest } from '../../api/requestApi';
import type { PaymentRequest, PaymentStatus } from '../../api/types';
import { retryAfterOf } from '../payacct/problems';
import { KEPT_MS, type OpenOrder } from './openOrder';

/** The order as it was sent. Known only until the app is closed, because it names who is paid. */
export interface SentOrder {
  idempotencyKey: string;
  body: PaymentRequest;
}

const WAITS_MS = [2000, 3000, 5000, 10_000] as const;
const LONG_WAIT_MS = 30_000;
const LONG_MS = 5 * 60_000;

export interface Progress {
  /** It takes longer than the few minutes the customer was told. */
  long: boolean;
  /** The last question got no usable answer. */
  unreached: boolean;
}

interface Options {
  order: OpenOrder;
  sent: SentOrder | null;
  /** However long the bank may take the order after it was sent. Waited out on this page when the bank does not tell the time. */
  longestMs: number;
  onStarted: (payment: PaymentStatus) => void;
  /** The bank never received it and no longer takes it. Only this is "not sent". */
  onNone: () => void;
  /** Still not known when the note has reached its age. */
  onGivenUp: () => void;
}

/**
 * Finds out what became of an order whose answer was lost. It asks the bank by the key of the order; while the bank has not received it
 * and still takes it, the same order goes out again under the same key. The device's clock decides nothing.
 */
export function useWhatBecame({ order, sent, longestMs, ...on }: Options): Progress {
  const create = useCreatePayment();
  const latest = useRef({ ...on, create: create.mutateAsync });
  latest.current = { ...on, create: create.mutateAsync };
  const [progress, setProgress] = useState<Progress>({ long: false, unreached: false });

  useEffect(() => {
    const opened = performance.now();
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;

    const round = async (n: number) => {
      const here = performance.now() - opened;
      const read = await readRequest(order.requestKey);
      if (stopped) return;
      const { answer, bankNow } = read;
      let unreached = !answer;
      let wait = (read.retryAfterSeconds ?? 0) * 1000;
      let paymentId = answer?.state === 'STARTED' ? answer.paymentId : null;
      if (answer?.state === 'NONE') {
        // By then the bank may no longer know the key, so "never received" is not certain any more.
        if ((bankNow ?? Date.now()) - Date.parse(order.startedAt) >= KEPT_MS) return latest.current.onGivenUp();
        if ((bankNow !== null && bankNow >= Date.parse(order.overAt)) || here >= longestMs) return latest.current.onNone();
        try {
          if (sent) paymentId = (await latest.current.create(sent)).paymentId;
        } catch (e) {
          // Even a refusal proves nothing about the first try, which may still be on its way.
          wait = (retryAfterOf(e) ?? 0) * 1000;
        }
      }
      if (paymentId && !stopped) {
        try {
          const { payment } = await fetchPayment(paymentId);
          if (!stopped) latest.current.onStarted(payment);
          return;
        } catch (e) {
          unreached = true;
          wait = (retryAfterOf(e) ?? 0) * 1000;
        }
      }
      if (stopped) return;
      const age = bankNow === null ? here : Math.max(here, bankNow - Date.parse(order.startedAt));
      if (bankNow !== null && age >= KEPT_MS) return latest.current.onGivenUp();
      const long = age >= LONG_MS;
      setProgress((old) => (old.long === long && old.unreached === unreached ? old : { long, unreached }));
      timer = setTimeout(() => void round(n + 1), Math.max(wait, long ? LONG_WAIT_MS : (WAITS_MS[n] ?? 10_000)));
    };
    // Straight after a lost answer the line is given a moment; an order found on opening is asked about at once.
    timer = setTimeout(() => void round(0), sent ? WAITS_MS[0] : 0);
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, [order, sent, longestMs]);

  return progress;
}
