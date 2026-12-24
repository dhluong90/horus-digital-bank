import { t, type MessageKey } from './i18n';
import { en } from './i18n/en';

/** "SG_P2P" becomes "Sg p2p" when no wording is configured. The shell never shows a state code if a table has the word. */
export function humanize(code: string): string {
  const text = code.replace(/[_-]+/g, ' ').toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/** The wording of a limit type: its own entry where a limit covers more than one payment type, else the payment type's. */
export function limitTypeWord(code: string): string {
  return `limitType.${code}` in en ? t(`limitType.${code}` as MessageKey) : word('paymentType', code);
}

/** Looks up a wording table entry `<prefix>.<code>`; falls back to a readable form of the code. */
export function word(prefix: string, code: string | undefined): string {
  if (!code) return '—';
  const key = `${prefix}.${code}`;
  return key in en ? t(key as MessageKey) : humanize(code);
}

/**
 * The person's name when the API sent one; "You" for the caller; otherwise a plain role word. An account id is never shown:
 * a "name" that is the id itself (an account without a name claim) counts as no name.
 */
export function personName(id: string | undefined, name: string | undefined, me: { subject: string }, fallback: string = t('who.colleague')): string {
  if (name && name !== id) return name;
  if (!id) return '—';
  return id === me.subject ? t('who.you') : fallback;
}

/** "Aisha Tan" becomes "A. T."; a one-word label such as "System" stays as it is. */
export function maskPerson(name: string): string {
  const words = name.split(/\s+/).filter(Boolean);
  return words.length < 2 ? name : words.map((w) => `${w[0]?.toUpperCase() ?? ''}.`).join(' ');
}

/** A customer is shown by the last characters of the party id, never the whole id: "Customer ••••siti". */
export function customerLabel(partyId: string | undefined): string {
  if (!partyId) return '—';
  const tail = partyId.replace(/^party[_-]/i, '').slice(-4);
  return t('who.customer', { tail });
}

export type Tone = 'ok' | 'wait' | 'bad' | 'idle';

/** Dot colour of an order state: done is green, a person or the hub is awaited amber, a problem red. SETTLED is the payments contract's finished state; COMPLETED is the old v1 name for it. */
export function orderTone(status: string): Tone {
  if (status === 'SETTLED' || status === 'COMPLETED') return 'ok';
  if (['UNKNOWN', 'REJECTED', 'FAILED', 'RETURNED', 'BLOCKED', 'EXPIRED'].includes(status)) return 'bad';
  return 'wait';
}
