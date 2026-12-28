import { useEffect, useRef, useState } from 'react';
import { ApiError } from './client';
import { followPayments, hasStream } from './paymentStream';
import { fetchPayment } from './queries';
import { isTerminal, type PaymentStatus } from './types';

export type Channel = 'push' | 'polling';

export interface PaymentOutcome {
  status: PaymentStatus | null;
  channel: Channel;
}

const POLL_MS = 1500;
/** While the bank waits for the customer's code nothing changes by itself, and every read counts towards what this address may send. */
export const CODE_POLL_MS = 10_000;
/** The first reads are quick, as most payments end within seconds. After them the reads are this far apart. */
export const QUICK_POLLS = 5;
export const SLOW_POLL_MS = 5000;
const PUSH_GRACE_MS = 4000;
// After COMPLETED the payment read can lag the push (#619): read again after these waits, then give up silently.
export const REFERENCE_RETRY_MS = [250, 500, 1000, 1500] as const;
const RETRY_AFTER_CAP_MS = 2000;

/**
 * Follows one payment until it is COMPLETED or REJECTED. The result arrives by server-sent events
 * (GET /v1/payments/stream). If the stream fails or stays silent, the hook polls GET /v1/payments/{id}. `wantsReference`: the screen
 * shows the hub's reference, so it is read once more when the result came without it.
 */
export function usePaymentOutcome(paymentId: string, wantsReference = true): PaymentOutcome {
  const [status, setStatus] = useState<PaymentStatus | null>(null);
  const [channel, setChannel] = useState<Channel>('push');
  const done = useRef(false);

  useEffect(() => {
    done.current = false;
    let unfollow: (() => void) | undefined;
    let polls = 0;
    let pollTimer: ReturnType<typeof setTimeout> | undefined;
    let polling = false;
    let graceTimer: ReturnType<typeof setTimeout> | undefined;
    let referenceTimer: ReturnType<typeof setTimeout> | undefined;
    let cancelled = false;
    let retryAfter: number | null = null;

    const accept = (next: PaymentStatus) => {
      if (next.paymentId !== paymentId || done.current) return;
      setStatus(next);
      if (isTerminal(next.status)) {
        done.current = true;
        stop();
        // The pushed update may leave out the hub's reference (#597, #619): read again a few times until it shows.
        if (wantsReference && next.status === 'COMPLETED' && !next.hubReference) fetchReference(0);
      }
    };

    const fetchReference = (attempt: number) => {
      const wait = REFERENCE_RETRY_MS[attempt];
      if (wait === undefined) return;
      referenceTimer = setTimeout(() => {
        fetchPayment(paymentId).then(
          ({ payment, retryAfterSeconds }) => {
            if (cancelled) return;
            const ref = payment.hubReference;
            if (ref) {
              setStatus((s) => (s && s.paymentId === paymentId ? { ...s, hubReference: ref } : s));
            } else {
              retryAfter = retryAfterSeconds;
              fetchReference(attempt + 1);
            }
          },
          () => {
            if (!cancelled) fetchReference(attempt + 1);
          },
        );
      }, Math.max(wait, Math.min((retryAfter ?? 0) * 1000, RETRY_AFTER_CAP_MS)));
      retryAfter = null;
    };

    const stop = () => {
      unfollow?.();
      clearTimeout(referenceTimer);
      polling = false;
      clearTimeout(pollTimer);
      clearTimeout(graceTimer);
    };

    // Polling honours Retry-After: wait as long as the server asks before the next read.
    const startPolling = () => {
      if (polling || done.current) return;
      polling = true;
      setChannel('polling');
      const pause = (state?: PaymentStatus['status']) => (state === 'PENDING_AUTH' ? CODE_POLL_MS : (polls += 1) > QUICK_POLLS ? SLOW_POLL_MS : 0);
      const tick = () => {
        fetchPayment(paymentId).then(
          ({ payment, retryAfterSeconds }) => {
            accept(payment);
            if (polling && !done.current) pollTimer = setTimeout(tick, Math.max((retryAfterSeconds ?? POLL_MS / 1000) * 1000, pause(payment.status)));
          },
          (e: unknown) => {
            const asked = e instanceof ApiError ? (e.problem.retryAfterSeconds ?? 0) * 1000 : 0;
            if (polling && !done.current) pollTimer = setTimeout(tick, Math.max(POLL_MS * 2, asked, pause()));
          },
        );
      };
      tick();
    };

    if (!hasStream()) {
      startPolling();
    } else {
      unfollow = followPayments({
        onFrame: (v) => {
          if (v && typeof v === 'object' && 'paymentId' in v && 'status' in v) accept(v as PaymentStatus);
        },
        onError: startPolling,
      });
      // Catch an outcome that was published before this stream connected, then fall back if push stays silent.
      graceTimer = setTimeout(startPolling, PUSH_GRACE_MS);
      fetchPayment(paymentId).then(({ payment }) => accept(payment), () => undefined);
    }

    return () => {
      cancelled = true;
      stop();
    };
  }, [paymentId, wantsReference]);

  return { status, channel };
}
