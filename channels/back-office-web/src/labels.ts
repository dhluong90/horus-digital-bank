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

/** The person's name when the API sent one; "You" for the caller; otherwise the id the API holds. */
export function personName(id: string | undefined, name: string | undefined, me: { subject: string }): string {
  if (name) return name;
  if (!id) return '—';
  return id === me.subject ? t('who.you') : id;
}

export type Tone = 'ok' | 'wait' | 'bad' | 'idle';

/** Dot colour of an order state: done is green, a person or the hub is awaited amber, a problem red. */
export function orderTone(status: string): Tone {
  if (status === 'COMPLETED') return 'ok';
  if (['UNKNOWN', 'REJECTED', 'FAILED', 'RETURNED', 'BLOCKED', 'EXPIRED'].includes(status)) return 'bad';
  return 'wait';
}
