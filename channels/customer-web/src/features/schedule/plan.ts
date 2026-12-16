import type { StandingInstruction } from '../../api/types';
import { t, type MessageKey } from '../../i18n';
import { formatDateLong } from './schedule';

const KNOWN = ['DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY'];

/** "Every month, after 6 payments" from what the server holds for a plan. Words only; the server owns the dates. */
export function planLine(p: Pick<StandingInstruction, 'frequency' | 'interval' | 'count' | 'endDate'>): string {
  const known = KNOWN.includes(p.frequency);
  const every = !known
    ? t('plan.every.other')
    : p.interval > 1
      ? t(`plan.everyN.${p.frequency}` as MessageKey, { n: String(p.interval) })
      : t(`plan.every.${p.frequency}` as MessageKey);
  const ends = p.count ? t('plan.endsAfter', { n: String(p.count) }) : p.endDate ? t('plan.endsUntil', { date: formatDateLong(p.endDate) }) : '';
  return ends ? t('plan.line', { every, ends }) : every;
}
