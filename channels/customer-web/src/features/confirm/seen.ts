/**
 * The payments that ran out of time and whose details the customer has opened on this device: they leave Home and stay in Activity.
 * Only payment ids are kept, each for a day at most, and all are dropped at sign-out. An id belongs to one payment of one customer, so
 * another customer on the same device never matches one.
 */
const KEY = 'seen-not-confirmed';
const KEEP_MS = 24 * 3_600_000;

type Seen = Record<string, number>;

function read(at: number): Seen {
  try {
    const raw: unknown = JSON.parse(localStorage.getItem(KEY) ?? '{}');
    if (!raw || typeof raw !== 'object') return {};
    return Object.fromEntries(Object.entries(raw).filter((e): e is [string, number] => typeof e[1] === 'number' && at - e[1] < KEEP_MS));
  } catch {
    return {}; // no storage on this device, or not ours: the news is then shown until the bank drops it
  }
}

function write(seen: Seen): void {
  try {
    if (Object.keys(seen).length === 0) localStorage.removeItem(KEY);
    else localStorage.setItem(KEY, JSON.stringify(seen));
  } catch {
    /* as above */
  }
}

export function markSeen(paymentId: string, at: number = Date.now()): void {
  write({ ...read(at), [paymentId]: at });
}

/** The ids seen in the last day. Older ones are removed from the device here. */
export function seenPayments(at: number = Date.now()): ReadonlySet<string> {
  const seen = read(at);
  write(seen);
  return new Set(Object.keys(seen));
}

export function forgetSeen(): void {
  write({});
}
