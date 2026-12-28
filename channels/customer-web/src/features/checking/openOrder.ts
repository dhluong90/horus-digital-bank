import type { Account } from '../../api/types';
import type { AgainForm } from '../confirm/again';

/**
 * An order whose result the app does not know. It is noted on the device before the order goes out, so that closing the app does not lose
 * it: without it the customer could start again and pay twice. It never holds who is paid or the amount.
 */
export interface OpenOrder {
  /** The key it was sent with. The bank tells by it what became of the order. */
  requestKey: string;
  form: AgainForm;
  /** The way it goes, where a form has more than one. */
  route?: string;
  /** Both by the bank's clock: when it was sent, and from when on the bank no longer takes it. */
  startedAt: string;
  overAt: string;
  /** Whose note it is: `ownerOf` the account it is paid from. It only hides the number from view; it is no protection against guessing. */
  owner: string;
}

const KEY = 'open-order:';
/** Seven days: over any weekend and public holiday there is time to call the bank, and by then a payment that went shows in Activity. */
export const KEPT_MS = 7 * 86_400_000;
/** Notes of an earlier form. They hold an account in plain and no request key, so the bank cannot be asked about them. */
const EARLIER = 'overseas-unanswered:';
/** For a device that lets the app store nothing: the note then lasts until the app is closed. */
const inMemory = new Map<string, string>();

/** Tells whose note it is without the account in plain; another value for every order. */
export async function ownerOf(requestKey: string, accountId: string): Promise<string> {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(`${requestKey}:${accountId}`));
  return Array.from(new Uint8Array(hash), (b) => b.toString(16).padStart(2, '0')).join('');
}
const HASHED = /^[0-9a-f]{64}$/;

export function keep(order: OpenOrder): void {
  const text = JSON.stringify(order);
  try {
    localStorage.setItem(KEY + order.requestKey, text);
  } catch {
    inMemory.set(KEY + order.requestKey, text);
  }
}

export function forget(requestKey: string): void {
  inMemory.delete(KEY + requestKey);
  try {
    localStorage.removeItem(KEY + requestKey);
  } catch {
    /* nothing was stored */
  }
}

function notes(): Array<[string, string]> {
  try {
    for (const k of Object.keys(localStorage).filter((x) => x.startsWith(EARLIER))) localStorage.removeItem(k);
    return [...inMemory, ...Object.keys(localStorage).filter((k) => k.startsWith(KEY)).map((k): [string, string] => [k, localStorage.getItem(k) ?? ''])];
  } catch {
    return [...inMemory];
  }
}

function parse(text: string): OpenOrder | null {
  try {
    const o = JSON.parse(text) as Partial<OpenOrder> | null;
    const whole = o && typeof o.requestKey === 'string' && typeof o.form === 'string' && typeof o.owner === 'string';
    return whole && !Number.isNaN(Date.parse(o.startedAt ?? '')) && !Number.isNaN(Date.parse(o.overAt ?? '')) ? (o as OpenOrder) : null;
  } catch {
    return null;
  }
}

/**
 * The open order of this customer on one form. Another customer's on the same device is neither shown nor asked about, and goes after
 * seven days. The customer's own stays until the app has told them how it ended. It throws when it cannot tell whose a note is, and
 * leaves that note as it is: then no new order may go out.
 */
export async function openOrder(form: AgainForm, accounts: ReadonlyArray<Account>): Promise<OpenOrder | null> {
  let mine: OpenOrder | null = null;
  for (const [key, text] of notes()) {
    let o = parse(text);
    if (o && !HASHED.test(o.owner)) {
      o = { ...o, owner: await ownerOf(o.requestKey, o.owner) };
      // It may have been settled in another window meanwhile.
      if (notes().some(([k, now]) => k === key && now === text)) keep(o);
    }
    const owners = o ? await Promise.all(accounts.map((a) => ownerOf(o.requestKey, a.accountId))) : [];
    if (o && owners.includes(o.owner)) {
      if (o.form === form) mine ??= o;
    } else if (!o || Date.now() - Date.parse(o.startedAt) > KEPT_MS) {
      forget(key.slice(KEY.length));
    }
  }
  return mine;
}
