import { t, type MessageKey } from './i18n';
import { en } from './i18n/en';

/** "SG_P2P" becomes "Sg p2p" when no wording is configured. The shell never shows a state code if a table has the word. */
export function humanize(code: string): string {
  const text = code.replace(/[_-]+/g, ' ').toLowerCase();
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/** Looks up a wording table entry `<prefix>.<code>`; falls back to a readable form of the code. */
export function word(prefix: string, code: string | undefined): string {
  if (!code) return '—';
  const key = `${prefix}.${code}`;
  return key in en ? t(key as MessageKey) : humanize(code);
}

/** The person's name when the API sent one; "You" for the caller; otherwise a plain role word. An account id is never shown. */
export function personName(id: string | undefined, name: string | undefined, me: { subject: string }, fallback: string = t('who.colleague')): string {
  if (name) return name;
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

/** Dot colour of an order state: done is green, a person or the hub is awaited amber, a problem red. */
export function orderTone(status: string): Tone {
  if (status === 'COMPLETED') return 'ok';
  if (['UNKNOWN', 'REJECTED', 'FAILED', 'RETURNED', 'BLOCKED', 'EXPIRED'].includes(status)) return 'bad';
  return 'wait';
}
