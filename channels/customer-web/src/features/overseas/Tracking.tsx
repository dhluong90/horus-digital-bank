import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { BANK_TIME_ZONE } from '../../clock';
import { t } from '../../i18n';
import { formatMoney, type Money } from '../../money';
import { usePaymentPush } from '../activity/usePaymentPush';
import { overseasKeys, useTracking } from '../../api/overseasApi';
import { WhereItIs } from './WhereItIs';
import { currentStep, whereItIs, type RouteKind } from './logic';

const when = (iso: string) => new Intl.DateTimeFormat('en-SG', { timeZone: BANK_TIME_ZONE, weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' }).format(new Date(iso));

/** The steps the payment has passed, in the bank's words. One read, then the push stream; no polling loop. */
export function Tracking({
  paymentId,
  who,
  route,
  gets,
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
  usePaymentPush(paymentId, true, overseasKeys.tracking(paymentId));
  const data = q.data;
  const last = data ? currentStep(data.steps) : 0;
  const credited = data?.steps.some((s) => s.step === 'CREDITED') ?? false;
  return (
    <div className="view">
      <AppBar title={t('os.track.title')} onBack={onBack} />
      <div className="content">
        {q.isPending ? (
          <p className="muted" role="status">
            {t('os.track.loading')}
          </p>
        ) : null}
        {q.isError ? (
          <p className="banner" role="alert">
            <Icon name="info" />
            <span>{t('os.track.error')}</span>
          </p>
        ) : null}
        {data ? <WhereItIs where={whereItIs({ route, tracking: data, gets, name: who })} /> : null}
        <div className="amtcard">
          <div>
            <b>{who}</b>
            <span>{t(`os.route.${route}`)}</span>
          </div>
          {gets ? <MoneyDisplay money={gets} className="amtbig" /> : null}
        </div>
        {data && data.steps.length > 0 ? (
          <>
            <div className="caps fieldlbl">{t('os.track.where')}</div>
            <ol className="tline" aria-label={t('os.track.where')}>
              {[...data.steps]
                .sort((a, b) => a.sequence - b.sequence)
                .map((s) => (
                  <li key={s.sequence} className={s.sequence === last && !credited ? 'now' : 'done'}>
                    <b>{s.title}</b>
                    <span>{when(s.trackedAt)}</span>
                  </li>
                ))}
            </ol>
          </>
        ) : null}
        {debit ? (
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
