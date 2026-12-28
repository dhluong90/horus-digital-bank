import { StaleNote } from '../../components/StaleNote';
import type { Account } from '../../api/types';
import { useAlerts, useEntryDetail, type Alert } from '../../api/activityApi';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon, type IconName } from '../../components/Icon';
import { MoneyDisplay } from '../../components/Money';
import { agoLine } from '../../clock';
import { t } from '../../i18n';
import { LoadError } from './LoadError';
import { entryInstant, methodLabel, signed, when } from './format';

/** Screens 24 and 30: one entry from the core. Money in reads as "Money received"; anything else is a plain bank entry. The payer's note is plain text. */
export function EntryView({ accountId, reference, accounts, onBack, onDone }: { accountId: string; reference: string; accounts: Account[]; onBack: () => void; onDone: () => void }) {
  const q = useEntryDetail(accountId, reference);
  const account = accounts.find((a) => a.accountId === accountId);
  const e = q.data?.entry;
  const into = account ? `${account.name} ••• ${account.maskedNumber}` : '';
  const received = e?.direction === 'CREDIT';
  return (
    <div className="view">
      <AppBar title={received ? '' : t('entry.title')} onBack={onBack} />
      <StaleNote of={[q]} />
      {q.isPending ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
        </div>
      ) : !e ? (
        <LoadError title={t('entry.error.title')} onRetry={() => void q.refetch()} />
      ) : (
        <>
          <div className="content">
            {received ? (
              <div className="oc recv">
                <div className="terminus">
                  <Icon name="down" />
                </div>
                <p className="caps accent">{t('money.received')}</p>
                <MoneyDisplay money={e.amount} className="amt disp" />
                {e.counterpartyNameMasked ? <p className="to">{t('money.from', { name: e.counterpartyNameMasked })}</p> : null}
              </div>
            ) : (
              <>
                <div className="sthead">
                  <span className="sttile soft">
                    <Icon name="bank" />
                  </span>
                  <div>
                    <h2>{e.description ?? t('activity.bank')}</h2>
                    <p>{when(entryInstant(e))}</p>
                  </div>
                </div>
                <div className="amtcard">
                  <div>
                    <b>{t('app.name')}</b>
                    <span>{into}</span>
                  </div>
                  <span className="amtbig">{signed(e.amount, e.direction)}</span>
                </div>
              </>
            )}
            <dl className="panelcard facts-card">
              {into ? (
                <div className="kv">
                  <dt>{t('money.into')}</dt>
                  <dd>{into}</dd>
                </div>
              ) : null}
              <div className="kv">
                <dt>{received ? t('money.time') : t('entry.date')}</dt>
                <dd>{when(entryInstant(e))}</dd>
              </div>
              {e.payment ? (
                <div className="kv">
                  <dt>{t('money.method')}</dt>
                  <dd>{methodLabel(e.payment)}</dd>
                </div>
              ) : null}
              {!received && e.entryType ? (
                <div className="kv">
                  <dt>{t('entry.type')}</dt>
                  <dd>{e.description ?? e.entryType}</dd>
                </div>
              ) : null}
              {q.data?.payerNote ? (
                <div className="kv">
                  <dt>{t('money.note')}</dt>
                  <dd>{q.data?.payerNote}</dd>
                </div>
              ) : null}
            </dl>
          </div>
          <Dock>
            <button type="button" className="btn primary" onClick={onDone}>
              {t('common.done')}
            </button>
          </Dock>
        </>
      )}
    </div>
  );
}

/** The screen an alert is about, when it is not a payment or money received. */
export type AlertScreen = 'upcoming' | 'limits' | 'moneylock' | 'giro';

const SCREEN_OF: Partial<Record<string, AlertScreen>> = { PLAN_PAYMENT_MISSED: 'upcoming', LIMIT_RAISED: 'limits', MONEY_LOCK_RELEASED: 'moneylock', LIMIT_RAISE_REQUESTED: 'limits', MONEY_LOCK_UNLOCK_REQUESTED: 'moneylock', MANDATE_REQUESTED: 'giro', PLAN_STOPPED: 'upcoming', PLAN_PAYMENT_SKIPPED: 'upcoming', SCHEDULED_PAYMENT_CANCELLED: 'upcoming', PLAN_NOT_SET_UP: 'upcoming' };
const ICON_OF: Partial<Record<string, IconName>> = { PAYMENT_RETURNED: 'undo', PLAN_PAYMENT_MISSED: 'clock', PLAN_PAYMENT_FAILED: 'clock', LIMIT_RAISED: 'gauge', MONEY_LOCK_RELEASED: 'lock', LIMIT_RAISE_REQUESTED: 'gauge', MONEY_LOCK_UNLOCK_REQUESTED: 'lock', RECALL_REFUSED: 'undo', MANDATE_REQUESTED: 'bill', PLAN_STOPPED: 'clock', PLAN_PAYMENT_SKIPPED: 'clock', SCHEDULED_PAYMENT_CANCELLED: 'clock', PLAN_NOT_SET_UP: 'clock' };
const ABOUT_A_PAYMENT = ['PAYMENT_RETURNED', 'PLAN_PAYMENT_FAILED', 'RECALL_REFUSED'];

/** Screen 12: what the bank tells the customer, newest first, in the bank's words. A payer's note never appears here (D-115). */
export function AlertsView({ onBack, onOpenPayment, onOpenAlert, onOpenScreen }: { onBack: () => void; onOpenPayment: (paymentId: string) => void; onOpenAlert: (alert: Alert) => void; onOpenScreen: (screen: AlertScreen) => void }) {
  const open = (a: Alert) => {
    const screen = SCREEN_OF[a.kind];
    if (screen) onOpenScreen(screen);
    else if (ABOUT_A_PAYMENT.includes(a.kind) && a.paymentId) onOpenPayment(a.paymentId);
    else onOpenAlert(a);
  };
  const q = useAlerts();
  const alerts = q.data?.pages.flatMap((p) => p.alerts) ?? [];
  return (
    <div className="view">
      <AppBar title={t('alerts.title')} onBack={onBack} />
      <StaleNote of={[q]} />
      {q.isPending ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
          <div className="skelrow" />
        </div>
      ) : q.data === undefined ? (
        <LoadError title={t('activity.error.title')} onRetry={() => void q.refetch()} />
      ) : alerts.length === 0 ? (
        <div className="content">
          <div className="emptyst">
            <h2>{t('alerts.empty.title')}</h2>
            <p>{t('alerts.empty.body')}</p>
          </div>
        </div>
      ) : (
        <div className="content">
          <ul className="panelcard alertlist" aria-label={t('alerts.list')}>
            {alerts.map((a) => (
              <li key={a.alertId}>
                <button type="button" className="alertrow" onClick={() => open(a)}>
                  <span className="ic-arch tone-in">
                    <Icon name={ICON_OF[a.kind] ?? 'down'} />
                  </span>
                  <span className="m">
                    <b>{a.title}</b>
                    <span className="s">{a.body}</span>
                    <span className="s">{agoLine(a.createdAt)}</span>
                  </span>
                  <Icon name="chev" />
                </button>
              </li>
            ))}
          </ul>
          {q.hasNextPage ? (
            <button type="button" className="link more" disabled={q.isFetchingNextPage} onClick={() => void q.fetchNextPage()}>
              {t('alerts.more')}
            </button>
          ) : null}
        </div>
      )}
    </div>
  );
}

/** Money received, from an alert: the alert has no entry reference, so there is no payer note here (it is on the Activity entry). */
export function AlertMoney({ alert, accounts, onBack, onDone }: { alert: Alert; accounts: Account[]; onBack: () => void; onDone: () => void }) {
  const account = accounts.find((a) => a.accountId === alert.accountId);
  return (
    <div className="view">
      <AppBar title="" onBack={onBack} />
      <div className="content">
        <div className="oc recv">
          <div className="terminus">
            <Icon name="down" />
          </div>
          <p className="caps accent">{alert.title || t('money.received')}</p>
          {alert.amount ? <MoneyDisplay money={alert.amount} className="amt disp" /> : null}
          {alert.counterpartyNameMasked ? <p className="to">{t('money.from', { name: alert.counterpartyNameMasked })}</p> : null}
        </div>
        <dl className="panelcard facts-card">
          {account ? (
            <div className="kv">
              <dt>{t('money.into')}</dt>
              <dd>
                {account.name} ••• {account.maskedNumber}
              </dd>
            </div>
          ) : null}
          <div className="kv">
            <dt>{t('money.time')}</dt>
            <dd>{when(alert.createdAt)}</dd>
          </div>
        </dl>
      </div>
      <Dock>
        <button type="button" className="btn primary" onClick={onDone}>
          {t('common.done')}
        </button>
      </Dock>
    </div>
  );
}

