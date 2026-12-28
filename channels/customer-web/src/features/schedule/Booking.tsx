import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError } from '../../api/client';
import { askAgain } from '../../api/askAgain';
import { fetchPayment, useRefreshBalances } from '../../api/queries';
import { CODE_POLL_MS, QUICK_POLLS, SLOW_POLL_MS } from '../../api/usePaymentOutcome';
import { duplicateOf, holdOf, type Money, type PaymentStatus } from '../../api/types';
import { Dock } from '../../components/Chrome';
import { Outcome } from '../../components/Outcome';
import { t } from '../../i18n';
import { formatMoney } from '../../money';
import { DuplicateWarning } from '../duplicate/DuplicateWarning';
import { HoldView } from '../hold/HoldView';
import type { Rejection } from '../refusal/refusal';
import { rejectionOf } from '../refusal/resolve';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { coverOf } from '../confirm/cover';
import { formatDate, waitingDay } from './schedule';

interface Props {
  paymentId: string;
  amount: Money;
  who: string;
  /** The payee is a biller of the bank's list, so its name is never masked. */
  biller?: boolean | undefined;
  /** Review said the payee is new to the customer: the code sheet says so in one line. */
  firstPayment?: boolean | undefined;
  /** The payee's account line, shown on the code sheet. */
  account?: string | undefined;
  /** A plan: the day of its first payment and how it repeats, shown with the rest of what the code approves. */
  plan?: { firstDay: string; repeats: string } | undefined;
  /** A yearly plan: its day always shows the year. */
  yearly?: boolean | undefined;
  /** What the booked screen lists under the amount. */
  rows: ReadonlyArray<readonly [string, string]>;
  /** Called once with the working day it runs, when the order waits for its day. */
  onBooked: (day: string) => void;
  onReject: (rejection: Rejection) => void;
  onSeeUpcoming: () => void;
  onExit: () => void;
}

/**
 * A payment for a later day. The server may ask for step-up first (D-122), then holds the order as PENDING with the day it was asked for.
 * A plan that starts today makes its first payment at once, with every check of a payment made now: it can be held, questioned or sent.
 * Nothing here decides which day it runs on.
 */
export function Booking(props: Props) {
  const { paymentId, amount, who } = props;
  const [confirmed, setConfirmed] = useState(false);
  const [dupAnswered, setDupAnswered] = useState(false);
  const refresh = useRefreshBalances();
  const told = useRef(false);
  const qc = useQueryClient();
  const queryKey = ['payment', paymentId, 'booking'];
  const quickUntil = useRef(QUICK_POLLS);
  const q = useQuery<PaymentStatus, ApiError>({
    queryKey,
    queryFn: async () => (await fetchPayment(paymentId)).payment,
    refetchInterval: (query) => {
      if (query.state.status === 'error') return askAgain(undefined, true)(query) || CODE_POLL_MS;
      const s = query.state.data;
      if (s && (s.status === 'REJECTED' || s.status === 'COMPLETED' || waitingDay(s) || holdOf(s))) return false;
      if (s?.status === 'PENDING_AUTH' && !confirmed) return CODE_POLL_MS;
      return query.state.dataUpdateCount < quickUntil.current ? 1200 : SLOW_POLL_MS;
    },
  });
  const status = q.data;
  const state = status?.status;
  const day = waitingDay(status);

  useEffect(() => {
    const left = new AbortController();
    if (state === 'REJECTED') {
      void rejectionOf(paymentId, status, left.signal).then((r) => {
        if (!left.signal.aborted) props.onReject(r);
      });
    }
    if (state === 'COMPLETED') void refresh();
    if (day && !told.current) {
      told.current = true;
      props.onBooked(day);
    }
    return () => left.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state, day]);

  if (state === 'PENDING_AUTH' && !confirmed) {
    return (
      <ConfirmItsYou
        action="PAYMENT_ORDER_SIGN"
        binding={{ paymentId }}
        {...coverOf(status, { to: who, account: props.account, firstDay: props.plan?.firstDay ? formatDate(props.plan.firstDay, props.yearly) : undefined, repeats: props.plan?.repeats, first: props.firstPayment })}
        doing="schedule"
        reading={q.isFetching}
        reread={() => void q.refetch()}
        onToken={async (token, key, left) => {
          await deliverToPayment(paymentId, token, key, left);
          // Quick again: the bank takes the code within seconds.
          quickUntil.current = (qc.getQueryState(queryKey)?.dataUpdateCount ?? 0) + QUICK_POLLS;
          setConfirmed(true);
          await q.refetch();
        }}
        // It may have ended before it asked for this: how it stands is shown instead.
        onNotPending={() => {
          setConfirmed(true);
          void q.refetch();
        }}
        onCancel={props.onExit}
      />
    );
  }

  const hold = state === 'PENDING' ? holdOf(status) : null;
  if (hold) return <HoldView hold={hold} onDone={props.onExit} />;

  const earlier = state === 'PENDING' && !dupAnswered ? duplicateOf(status) : null;
  if (earlier) return <DuplicateWarning paymentId={paymentId} earlier={earlier} amount={amount} name={who} biller={props.biller} onAnswered={() => setDupAnswered(true)} />;

  const dock = (
    <>
      <button type="button" className="btn primary" onClick={props.onSeeUpcoming}>
        {t('sched.booked.see')}
      </button>
      <button type="button" className="btn quiet" onClick={props.onExit}>
        {t('common.done')}
      </button>
    </>
  );
  if (state === 'COMPLETED') {
    return <Outcome kicker={t('sched.first.kicker')} title={t('sched.first.title')} sub={t('sched.first.sub')} amount={amount} rows={props.rows} dock={dock} />;
  }
  if (day) {
    const asked = status?.scheduledFor;
    return (
      <Outcome
        kicker={t('sched.booked.kicker')}
        title={t('sched.booked.title', { date: formatDate(day, props.yearly) })}
        sub={asked && asked !== day ? t('sched.booked.moved', { date: formatDate(asked, props.yearly) }) : t('sched.booked.sub')}
        amount={amount}
        rows={props.rows}
        dock={dock}
      />
    );
  }

  return (
    <div className="view">
      <div className="proc" role="status" aria-live="polite">
        <h2>{t('sched.working', { amount: formatMoney(amount) })}</h2>
        <p>{t('bill.sending.to', { name: who })}</p>
      </div>
      <Dock>{null}</Dock>
    </div>
  );
}
