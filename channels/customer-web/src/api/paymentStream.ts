/** One frame of GET /v1/payments/stream, as sent. It is only a signal: whoever needs the facts reads them. */
export interface Follower {
  onFrame: (data: unknown) => void;
  /** The stream does not replay, so what changed before it opened has to be read. */
  onOpen?: () => void;
  onError?: () => void;
}

/** From one screen to the next the stream stays open: opening it counts as a read, and so does catching up. */
const LINGER_MS = 5000;
const REOPEN_MS = 5000;
const REOPEN_MAX_MS = 60_000;
const CLOSED = 2; // EventSource.CLOSED

const followers = new Set<Follower>();
let source: EventSource | null = null;
let closing: ReturnType<typeof setTimeout> | undefined;
let reopening: ReturnType<typeof setTimeout> | undefined;
let failed = 0;
let down = false;
/** When each payment last changed: a screen that starts to listen later can see that what it has is older than that. */
const changed = new Map<string, number>();

/** Whether the stream told of a change since `at`: of this payment, or of any. */
export const changedSince = (at: number, paymentId?: string): boolean =>
  paymentId === undefined ? [...changed.values()].some((t) => t >= at) : (changed.get(paymentId) ?? 0) >= at;

export const hasStream = (): boolean => typeof EventSource !== 'undefined';

function open(): void {
  const s = new EventSource('/v1/payments/stream', { withCredentials: true });
  source = s;
  const onFrame = (e: MessageEvent<string>) => {
    let data: unknown;
    try {
      data = JSON.parse(e.data);
    } catch {
      return; // a malformed frame is ignored
    }
    const id = (data as { paymentId?: unknown } | null)?.paymentId;
    if (typeof id === 'string') changed.set(id, Date.now());
    for (const f of [...followers]) f.onFrame(data);
  };
  s.onmessage = onFrame;
  s.addEventListener('payment.status', onFrame as EventListener);
  s.addEventListener('payment.tracking', onFrame as EventListener);
  s.onopen = () => {
    failed = 0;
    down = false;
    for (const f of [...followers]) f.onOpen?.();
  };
  s.onerror = () => {
    down = true;
    // The browser opens a lost stream again by itself, but not one the bank refused.
    if (s.readyState === CLOSED && source === s) {
      source = null;
      reopening = setTimeout(() => {
        if (followers.size > 0 && !source) open();
      }, Math.min(REOPEN_MS * 2 ** failed++, REOPEN_MAX_MS));
    }
    for (const f of [...followers]) f.onError?.();
  };
}

/** Follows the customer's payments on the one stream the app has open, however many screens listen. Returns how to stop. */
export function followPayments(f: Follower): () => void {
  clearTimeout(closing);
  followers.add(f);
  if (!source) {
    clearTimeout(reopening);
    open();
  }
  if (down) f.onError?.();
  return () => {
    followers.delete(f);
    if (followers.size === 0) closing = setTimeout(closePaymentStream, LINGER_MS);
  };
}

/** Closes it at once. When a session ends nothing of it may go on. */
export function closePaymentStream(): void {
  clearTimeout(closing);
  clearTimeout(reopening);
  followers.clear();
  source?.close();
  source = null;
  failed = 0;
  down = false;
  changed.clear();
}
