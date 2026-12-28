import { StaleNote } from '../../components/StaleNote';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { BANK_TIME_ZONE } from '../../clock';
import { t } from '../../i18n';
import { formatMoney, type Money } from '../../money';
import { useReceipt } from '../../api/activityApi';
import { methodLabel } from '../activity/format';
import { usePaymentPush } from '../activity/usePaymentPush';
import { useOverseasPayment, useTracking } from '../../api/overseasApi';
import { WhereItIs } from './WhereItIs';
import { currentStep, PAYMENT_TYPE, whereItIs, type RouteKind } from './logic';

const when = (iso: string) => new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' }).format(new Date(iso));

/**
 * The steps the payment has passed, in the bank's words. One read, then the push stream; no polling loop. The payment's own state is
 * read with them: once it was refused, no step and no debit is shown, because nothing was sent.
 */
export function Tracking({
  paymentId,
  who: whoSent,
  route,
  gets: getsSent,
  debit,
  doneLabel = t('os.track.home'),
  onBack,
  onDone,
}: {
  paymentId: string;
  who: string;
  route: RouteKind;
  gets: Money | null;
  debit: Money | null;
  /** Where the last button leads: Home after sending, else what the caller says. */
  doneLabel?: string;
  onBack: () => void;
  onDone: () => void;
}) {
  const q = useTracking(paymentId);
  const order = useOverseasPayment(paymentId);
  const receipt = useReceipt(paymentId);
  // The screen before may no longer know them, for example after Back: the payment itself does.
  const who = whoSent || (order.data?.creditor?.nameMasked ?? '');
  const gets = getsSent ?? order.data?.creditor?.creditAmount ?? null;
  usePaymentPush(paymentId, true);
  const data = q.data;
  const last = data ? currentStep(data.steps) : 0;
  const credited = data?.steps.some((s) => s.step === 'CREDITED') ?? false;
  const where = whereItIs({ route, tracking: data, payment: order.data, receipt: receipt.data?.payment, gets, name: who });
  const refused = where?.state === 'NOT_SENT';
  const stopped = refused || where?.state === 'RETURNED';
  const ended = credited || stopped;
  // What they get is said only while they can get it. After that the amount is the customer's own.
  const amount = stopped ? debit : gets;
  return (
    <div className="view">
      <AppBar title={t('os.track.title')} onBack={onBack} />
      <div className="content">
        {q.isPending && !where ? (
          <p className="muted" role="status">
            {t('os.track.loading')}
          </p>
        ) : null}
        <StaleNote of={[q, order, receipt]} />
        {q.isLoadingError && !refused ? (
          <>
            <p className="banner" role="alert">
              <Icon name="info" />
              <span>{t('os.track.error')}</span>
            </p>
            <button type="button" className="btn outline small" onClick={() => void q.refetch()}>
              {t('common.retry')}
            </button>
          </>
        ) : null}
        {where ? <WhereItIs where={where} /> : null}
        <div className="amtcard">
          <div>
            <b>{who}</b>
            <span>{methodLabel({ paymentType: PAYMENT_TYPE[route] })}</span>
          </div>
          {amount ? <MoneyDisplay money={amount} className="amtbig" /> : null}
        </div>
        {data && data.steps.length > 0 && !refused ? (
          <>
            <div className="caps fieldlbl">{t('os.track.where')}</div>
            <ol className="tline" aria-label={t('os.track.where')}>
              {[...data.steps]
                .sort((a, b) => a.sequence - b.sequence)
                .map((s) => (
                  <li key={s.sequence} className={s.sequence === last && !ended ? 'now' : 'done'}>
                    <b>{s.title}</b>
                    <span>{when(s.trackedAt)}</span>
                  </li>
                ))}
              {where?.state === 'RETURNED' ? (
                // The bank does not say when it came back, so no time is shown.
                <li className="done">
                  <b>{t('detail.cameBack')}</b>
                </li>
              ) : null}
            </ol>
          </>
        ) : null}
        {debit && !stopped ? (
          <dl className="panelcard facts-card">
            <div className="kv">
              <dt>{t('os.track.rowYouPaid')}</dt>
              <dd>{formatMoney(debit)}</dd>
            </div>
          </dl>
        ) : null}
      </div>
      <Dock>
        <button type="button" className="btn outline" onClick={onDone}>
          {doneLabel}
        </button>
      </Dock>
    </div>
  );
}
