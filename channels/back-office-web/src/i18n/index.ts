import { en, type MessageKey } from './en';

export type { MessageKey };

/** One language per screen (English first). Every user-facing string lives in en.ts so a second language is one more table. */
export function t(key: MessageKey, params?: Record<string, string | number>): string {
  const text: string = en[key];
  if (!params) return text;
  return text.replace(/\{(\w+)\}/g, (_, name: string) => String(params[name] ?? ''));
}
