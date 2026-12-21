import type { Schemas } from '../../api/client';
import { word } from '../../labels';
import { formatDayLong, formatWhen } from '../../time';

export type Step = Schemas['TraceStep'];
export type StepKind = Step['kind'];
export const KINDS: readonly StepKind[] = ['PROCESS', 'RULE', 'HUB', 'AUDIT'];

export function countByKind(steps: readonly Step[]): Record<StepKind, number> {
  const out: Record<StepKind, number> = { PROCESS: 0, RULE: 0, HUB: 0, AUDIT: 0 };
  for (const s of steps) out[s.kind] += 1;
  return out;
}

export function dayOf(step: Step): string {
  return formatDayLong(step.at);
}

function show(key: string, value: unknown): string | null {
  if (value === null || value === undefined || typeof value === 'object') return null;
  if (typeof value === 'boolean') return value ? 'Yes' : 'No';
  const text = String(value);
  if (/At$/.test(key) && /^\d{4}-\d\d-\d\dT/.test(text)) return formatWhen(text);
  if (key === 'status' || key === 'previousStatus') return word('order.status', text);
  if (key === 'hubStatus') return word('hub.status', text);
  if (key === 'outcome') return word('trace.outcome', text);
  if (key === 'paymentType') return word('paymentType', text);
  return text;
}

/** The facts of one step as label and value pairs. Nothing nested or raw: an unknown key reads as a plain label. */
export function detailRows(step: Step): { label: string; value: string }[] {
  const rows: { label: string; value: string }[] = [];
  // A rule step shows its rule set, version and publish date in the card above, so the list does not repeat them.
  const skip = step.kind === 'RULE' ? new Set(['ruleSet', 'ruleSetVersion', 'publishedAt']) : new Set<string>();
  for (const [key, value] of Object.entries(step.detail ?? {})) {
    if (skip.has(key)) continue;
    const text = show(key, value);
    if (text !== null) rows.push({ label: word('trace.key', key), value: text });
  }
  return rows;
}

/** "Pay Anyone limits, version 14, published 2 Dec 2026" for a rule step; null for any other step. */
export function ruleVersion(step: Step): { ruleSet: string; version: string; published: string | null } | null {
  if (step.kind !== 'RULE') return null;
  const d = step.detail ?? {};
  const ruleSet = typeof d['ruleSet'] === 'string' ? d['ruleSet'] : null;
  if (!ruleSet) return null;
  const published = typeof d['publishedAt'] === 'string' ? formatWhen(d['publishedAt']).replace(/^.*?, /, '') : null;
  return { ruleSet: word('ruleSet', ruleSet), version: String(d['ruleSetVersion'] ?? '—'), published };
}
