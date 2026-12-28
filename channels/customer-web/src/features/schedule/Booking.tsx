import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError } from '../../api/client';
import { askAgain } from '../../api/askAgain';
import { fetchPayment } from '../../api/queries';
import { CODE_POLL_MS, QUICK_POLLS, SLOW_POLL_MS } from '../../api/usePaymentOutcome';
import type { Money, PaymentStatus } from '../../api/types';
import { Dock } from '../../components/Chrome';
import { Outcome } from '../../components/Outcome';
import { t } from '../../i18n';
import { formatMoney } from '../../money';
import { ConfirmItsYou, deliverToPayment } from '../stepup/ConfirmItsYou';
import { formatDate } from './schedule';

interface Props {
  paymentId: string;
  amount: Money;
  who: string;
  /** What the booked screen lists under the amount. */
  rows: ReadonlyArray<readonly [string, string]>;
  /** Called once with the day the server holds, when the order waits for its day. */
  onBooked: (scheduledFor: string) => void;
  onReject: (code: string | null, message: string | null) => void;
  onSeeUpcoming: () => void;
  onExit: () => void;
}

/**
 * A payment for a later day. The server may ask for step-up first (D-122), then holds the order as PENDING with the day it was asked for.
 * Nothing here decides which day it runs on.
 */
export function Booking(props: Props) {
  const { paymentId, amount, who } = props;
  const [confirmed, setConfirmed] = useState(false);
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
      if (s && (s.status === 'REJECTED' || s.status === 'COMPLETED' || (s.status === 'PENDING' && s.scheduledFor))) return false;
      if (s?.status === 'PENDING_AUTH' && !confirmed) return CODE_POLL_MS;
      return query.state.dataUpdateCount < quickUntil.current ? 1200 : SLOW_POLL_MS;
    },
  });
  const status = q.data;
  const state = status?.status;
  const day = status?.scheduledFor;

  useEffect(() => {
    if (state === 'REJECTED') props.onReject(status?.reasonCode ?? null, status?.reasonMessage ?? null);
    if (state === 'PENDING' && day && !told.current) {
      told.current = true;
      props.onBooked(day);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state, day]);

  if (state === 'PENDING_AUTH' && !confirmed) {
    return (
      <ConfirmItsYou
        action="PAYMENT_ORDER_SIGN"
        binding={{ paymentId }}
        {...(status?.authentication?.kind === 'SIGNING' ? { signing: { amount, to: who } } : {})}
        doing="schedule"
        onToken={async (token, key, left) => {
          await deliverToPayment(paymentId, token, key, left);
          // Quick again: the bank takes the code within seconds.
          quickUntil.current = (qc.getQueryState(queryKey)?.dataUpdateCount ?? 0) + QUICK_POLLS;
          setConfirmed(true);
          await q.refetch();
        }}
        onCancel={props.onExit}
      />
    );
  }

  if (state === 'PENDING' && day) {
    return (
      <Outcome
        kicker={t('sched.booked.kicker')}
        title={t('sched.booked.title', { date: formatDate(day) })}
        sub={t('sched.booked.sub')}
        amount={amount}
        rows={props.rows}
        dock={
          <>
            <button type="button" className="btn primary" onClick={props.onSeeUpcoming}>
              {t('sched.booked.see')}
            </button>
            <button type="button" className="btn quiet" onClick={props.onExit}>
              {t('common.done')}
            </button>
          </>
        }
      />
    );
  }

  return (
    <div className="view">
      <div className="proc" role="status" aria-live="polite">
        <div className="caps accent">{t('bill.sending.kicker')}</div>
        <h2>{t('bill.sending', { amount: formatMoney(amount) })}</h2>
        <p>{t('bill.sending.to', { name: who })}</p>
      </div>
      <Dock>{null}</Dock>
    </div>
  );
}
