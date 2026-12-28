import type { FxQuote } from '../../api/overseasApi';
import type { Account } from '../../api/types';
import type { RouteKind } from './logic';

/**
 * An order whose answer has not come. It is kept on the device so that closing the app does not lose it: without it the customer could
 * start again and pay twice. It never holds who is paid, nor their account.
 */
export interface Unanswered {
  quoteId: string;
  accountId: string;
  route: RouteKind;
  /** The bank's clock: a payment made before this is not ours. */
  since: string;
  /** This device's clock: from here on the rate has run out for certain, and the bank sends nothing at a rate that ran out. */
  overAt: number;
}

const KEY = 'overseas-unanswered:';
/** Time for an order taken in the last second of the rate to show in the list. */
const MARGIN_MS = 10_000;
/** For a device that lets the app store nothing: closing the screen alone then still keeps it. */
const inMemory = new Map<string, string>();

/** `gotAt` is when the quote arrived here. The hold is measured from it, so a device clock that is wrong does not end it early. */
export function unanswered(quote: FxQuote, gotAt: number, accountId: string, route: RouteKind): Unanswered {
  return { quoteId: quote.quoteId, accountId, route, since: quote.quotedAt, overAt: gotAt + (Date.parse(quote.expiresAt) - Date.parse(quote.quotedAt)) + MARGIN_MS };
}

export function keep(u: Unanswered): void {
  const text = JSON.stringify(u);
  try {
    localStorage.setItem(KEY + u.accountId, text);
  } catch {
    inMemory.set(u.accountId, text);
  }
}

export function forget(accountId: string): void {
  inMemory.delete(accountId);
  try {
    localStorage.removeItem(KEY + accountId);
  } catch {
    /* nothing was stored */
  }
}

function read(accountId: string): string | null {
  try {
    return localStorage.getItem(KEY + accountId) ?? inMemory.get(accountId) ?? null;
  } catch {
    return inMemory.get(accountId) ?? null;
  }
}

/** The open order of one of these accounts. It is kept by account, so another customer on the same device neither sees nor replaces it. */
export function kept(accounts: ReadonlyArray<Account>): Unanswered | null {
  for (const { accountId } of accounts) {
    try {
      const u = JSON.parse(read(accountId) ?? 'null') as Partial<Unanswered> | null;
      if (!u || typeof u.quoteId !== 'string' || typeof u.since !== 'string' || typeof u.overAt !== 'number') continue;
      if (u.accountId === accountId && (u.route === 'SWIFT' || u.route === 'PAYNOW_XB')) return u as Unanswered;
    } catch {
      /* not ours to read */
    }
  }
  return null;
}
