import { useQueries } from '@tanstack/react-query';
import { scheduledStatusQuery, useListedScheduled, useStandingInstructions, type OnceScheduled } from '../../api/scheduledApi';
import type { Biller, Money, StandingInstruction } from '../../api/types';
import { t } from '../../i18n';
import { formatMoney } from '../../money';
import { maskedName } from '../duplicate/DuplicateWarning';
import { isYearly } from './plan';
import { usePlanName } from './planName';
import { formatDayMonth } from './schedule';

/** Who the payment on Review goes to: an account with the name the customer sees, or a biller of the bank's list. */
export type To = { name: string; accountNumber: string } | { biller: Biller };

const same = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();
const sameMoney = (a: Money, b: Money) => a.currency === b.currency && a.amountMinor === b.amountMinor;

/** A plan carries the last digits of the account, or the biller's code. */
const planTo = (p: StandingInstruction, to: To) =>
  'biller' in to ? p.payeeLabel === to.biller.billerCode : !!p.payeeLabel?.startsWith('•') && p.payeeLabel.slice(-4) === to.accountNumber.slice(-4);
/** A single payment carries the payee's name only: a person masked, a biller in full. */
const onceTo = (o: OnceScheduled, to: To) => same(o.who, 'biller' in to ? to.biller.billerName : maskedName(to.name));

const DAY = 86_400_000;
/** The bank moves a payment forward to a working day. Only one that runs soon after the asked day can have been moved from it. */
const mayBeMovedFrom = (asked: string, runs: string) => runs > asked && Date.parse(runs) - Date.parse(asked) <= 7 * DAY;

/**
 * Says that the same payment is already scheduled. It never blocks, and says nothing when the bank's lists cannot be read. A single
 * payment is the same with this payee, amount and day; a plan with this payee and amount.
 */
export function useAlreadyScheduled(to: To, amount: Money, day: string): string | null {
  const plans = useStandingInstructions();
  const listed = useListedScheduled();
  const nameOf = usePlanName();
  const alike = listed.isSuccess ? listed.data.filter((o) => sameMoney(o.amount, amount) && onceTo(o, to)) : [];
  // The list gives the day a payment runs, not the day that was asked for. The payment itself says it, so no calendar is guessed here.
  const moved = alike.filter((o) => mayBeMovedFrom(day, o.day));
  const asked = useQueries({ queries: moved.map((o) => scheduledStatusQuery(o.paymentId)) });
  if (!plans.isSuccess || !listed.isSuccess) return null;

  const found = [
    ...plans.data.flatMap((p) => (p.status === 'ACTIVE' && p.nextRun && sameMoney(p.amount, amount) && planTo(p, to) ? [{ day: p.nextRun, who: nameOf(p), yearly: isYearly(p) }] : [])),
    ...alike.filter((o) => o.day === day || asked[moved.indexOf(o)]?.data?.scheduledFor === day).map((o) => ({ day: o.day, who: o.who, yearly: false })),
  ].sort((a, b) => a.day.localeCompare(b.day))[0];
  return found ? t('sched.already', { amount: formatMoney(amount), name: found.who, date: formatDayMonth(found.day, found.yearly) }) : null;
}

/** The hint on Review. */
export function AlreadyScheduled({ to, amount, day }: { to: To; amount: Money; day: string }) {
  const words = useAlreadyScheduled(to, amount, day);
  return words ? (
    <p className="hint" role="status">
      {words}
    </p>
  ) : null;
}
