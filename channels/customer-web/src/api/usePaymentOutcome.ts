import { useEffect, useRef, useState } from 'react';
import { fetchPayment } from './queries';
import { isTerminal, type PaymentStatus } from './types';

export type Channel = 'push' | 'polling';

export interface PaymentOutcome {
  status: PaymentStatus | null;
  channel: Channel;
}

const POLL_MS = 1500;
const PUSH_GRACE_MS = 4000;
// After COMPLETED the payment read can lag the push (#619): read again after these waits, then give up silently.
export const REFERENCE_RETRY_MS = [250, 500, 1000, 1500] as const;
const RETRY_AFTER_CAP_MS = 2000;

function parseStatus(raw: string): PaymentStatus | null {
  try {
    const v: unknown = JSON.parse(raw);
    if (v && typeof v === 'object' && 'paymentId' in v && 'status' in v) return v as PaymentStatus;
  } catch {
    /* ignore malformed frames */
  }
  return null;
}

/**
 * Follows one payment until it is COMPLETED or REJECTED. The result arrives by server-sent events
 * (GET /v1/payments/stream). If the stream fails or stays silent, the hook polls GET /v1/payments/{id}.
 */
export function usePaymentOutcome(paymentId: string): PaymentOutcome {
  const [status, setStatus] = useState<PaymentStatus | null>(null);
  const [channel, setChannel] = useState<Channel>('push');
  const done = useRef(false);

  useEffect(() => {
    done.current = false;
    let source: EventSource | null = null;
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
        if (next.status === 'COMPLETED' && !next.hubReference) fetchReference(0);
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
      source?.close();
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
      const tick = () => {
        fetchPayment(paymentId).then(
          ({ payment, retryAfterSeconds }) => {
            accept(payment);
            if (polling && !done.current) pollTimer = setTimeout(tick, (retryAfterSeconds ?? POLL_MS / 1000) * 1000);
          },
          () => {
            if (polling && !done.current) pollTimer = setTimeout(tick, POLL_MS * 2);
          },
        );
      };
      tick();
    };

    if (typeof EventSource === 'undefined') {
      startPolling();
    } else {
      source = new EventSource('/v1/payments/stream', { withCredentials: true });
      const onFrame = (e: MessageEvent<string>) => {
        const next = parseStatus(e.data);
        if (next) accept(next);
      };
      source.onmessage = onFrame;
      source.addEventListener('payment.status', onFrame as EventListener);
      source.onerror = () => {
        source?.close();
        startPolling();
      };
      // Catch an outcome that was published before this stream connected, then fall back if push stays silent.
      graceTimer = setTimeout(startPolling, PUSH_GRACE_MS);
      fetchPayment(paymentId).then(({ payment }) => accept(payment), () => undefined);
    }

    return () => {
      cancelled = true;
      stop();
    };
  }, [paymentId]);

  return { status, channel };
}
