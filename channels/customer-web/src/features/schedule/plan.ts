import type { StandingInstruction } from '../../api/types';
import { t, type MessageKey } from '../../i18n';
import { formatDateLong } from './schedule';

const KNOWN = ['DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY'];

export const isYearly = (p: Pick<StandingInstruction, 'frequency'>): boolean => p.frequency === 'YEARLY';

/** "Every month" */
export function planRhythm(p: Pick<StandingInstruction, 'frequency' | 'interval'>): string {
  if (!KNOWN.includes(p.frequency)) return t('plan.every.other');
  return p.interval > 1 ? t(`plan.everyN.${p.frequency}` as MessageKey, { n: String(p.interval) }) : t(`plan.every.${p.frequency}` as MessageKey);
}

/** "Every month, 6 payments" from what the server holds for a plan. Words only; the server owns the dates. */
export function planLine(p: Pick<StandingInstruction, 'frequency' | 'interval' | 'count' | 'endDate'>): string {
  const every = planRhythm(p);
  const ends = p.count ? (p.count === 1 ? t('sched.ends.one') : t('sched.ends.afterN', { count: String(p.count) })) : p.endDate ? t('plan.endsUntil', { date: formatDateLong(p.endDate) }) : '';
  return ends ? t('plan.line', { every, ends }) : every;
}
