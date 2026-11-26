import { en, type MessageKey } from './en';

export type { MessageKey };

export function t(key: MessageKey, params?: Record<string, string>): string {
  const text: string = en[key];
  if (!params) return text;
  return text.replace(/\{(\w+)\}/g, (_, name: string) => params[name] ?? '');
}

export function greetingKey(hour: number): MessageKey {
  if (hour < 12) return 'greeting.morning';
  if (hour < 18) return 'greeting.afternoon';
  return 'greeting.evening';
}
