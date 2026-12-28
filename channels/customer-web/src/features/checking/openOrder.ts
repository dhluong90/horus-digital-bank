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
  /** Whose note it is: the account it is paid from, until the bank gives the app a reference of the customer. */
  owner: string;
}

const KEY = 'open-order:';
/** Another customer's note on a shared device. Their own is kept until the app has told them how it ended. */
const FORGOTTEN_MS = 30 * 86_400_000;
/** For a device that lets the app store nothing: the note then lasts until the app is closed. */
const inMemory = new Map<string, string>();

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

/** The open order of this customer on one form. Another customer's on the same device is neither shown nor replaced. */
export function openOrder(form: AgainForm, accounts: ReadonlyArray<Account>): OpenOrder | null {
  let mine: OpenOrder | null = null;
  for (const [key, text] of notes()) {
    const o = parse(text);
    if (o && accounts.some((a) => a.accountId === o.owner)) {
      if (o.form === form) mine ??= o;
    } else if (!o || Date.now() - Date.parse(o.startedAt) > FORGOTTEN_MS) {
      forget(key.slice(KEY.length));
    }
  }
  return mine;
}
