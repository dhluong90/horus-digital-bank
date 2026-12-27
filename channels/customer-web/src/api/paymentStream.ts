/** One frame of GET /v1/payments/stream, as sent. It is only a signal: whoever needs the facts reads them. */
export interface Follower {
  onFrame: (data: unknown) => void;
  /** The stream does not replay, so what changed before it opened has to be read. */
  onOpen?: () => void;
  /** The stream is up again. */
  onUp?: () => void;
  onError?: () => void;
}

/** From one screen to the next the stream stays open: opening it counts as a read, and so does catching up. */
const LINGER_MS = 5000;
/** A lost stream is opened again after a pause that grows, until it has stayed open for a while. */
const REOPEN_MS = 3000;
const REOPEN_MAX_MS = 60_000;
const STEADY_MS = 30_000;
/** What was missed while it was down is read once more, but not at every opening of a stream that keeps dropping. */
const CATCH_UP_MS = 20_000;

const followers = new Set<Follower>();
let source: EventSource | null = null;
let closing: ReturnType<typeof setTimeout> | undefined;
let reopening: ReturnType<typeof setTimeout> | undefined;
let steady: ReturnType<typeof setTimeout> | undefined;
let catching: ReturnType<typeof setTimeout> | undefined;
let caughtUp = -Infinity;
let failed = 0;
let down = false;
/** When each payment last changed: a screen that starts to listen later can see that what it has is older than that. */
const changed = new Map<string, number>();

/** Whether the stream told of a change since `at`: of this payment, or of any. */
export const changedSince = (at: number, paymentId?: string): boolean =>
  paymentId === undefined ? [...changed.values()].some((t) => t >= at) : (changed.get(paymentId) ?? 0) >= at;

export const hasStream = (): boolean => typeof EventSource !== 'undefined';

function catchUp(): void {
  catching = undefined;
  caughtUp = Date.now();
  for (const f of [...followers]) f.onOpen?.();
}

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
    down = false;
    clearTimeout(steady);
    steady = setTimeout(() => {
      failed = 0;
    }, STEADY_MS);
    for (const f of [...followers]) f.onUp?.();
    const wait = caughtUp + CATCH_UP_MS - Date.now();
    if (wait <= 0) catchUp();
    else catching ??= setTimeout(catchUp, wait);
  };
  s.onerror = () => {
    if (source !== s) return;
    down = true;
    // The browser would open it again every few seconds, for as long as it drops.
    s.close();
    source = null;
    clearTimeout(steady);
    clearTimeout(reopening);
    reopening = setTimeout(() => {
      reopening = undefined;
      if (followers.size > 0 && !source) open();
    }, Math.min(REOPEN_MS * 2 ** failed++, REOPEN_MAX_MS));
    for (const f of [...followers]) f.onError?.();
  };
}

/** Follows the customer's payments on the one stream the app has open, however many screens listen. Returns how to stop. */
export function followPayments(f: Follower): () => void {
  clearTimeout(closing);
  followers.add(f);
  // While it is down it opens after its pause, whoever listens.
  if (!source && reopening === undefined) open();
  if (down) f.onError?.();
  return () => {
    if (!followers.delete(f)) return;
    clearTimeout(closing);
    if (followers.size === 0) closing = setTimeout(closePaymentStream, LINGER_MS);
  };
}

/** Closes it at once. When a session ends nothing of it may go on. */
export function closePaymentStream(): void {
  clearTimeout(closing);
  clearTimeout(reopening);
  reopening = undefined;
  clearTimeout(steady);
  clearTimeout(catching);
  catching = undefined;
  caughtUp = -Infinity;
  followers.clear();
  source?.close();
  source = null;
  failed = 0;
  down = false;
  changed.clear();
}
