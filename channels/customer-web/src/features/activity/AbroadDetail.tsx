import type { ReactNode } from 'react';
import type { Account } from '../../api/types';
import { useReceipt, type Receipt } from '../../api/activityApi';
import { useOverseasPayment, useTracking } from '../../api/overseasApi';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { t } from '../../i18n';
import { formatMoney, type Money } from '../../money';
import { Tracking } from '../overseas/Tracking';
import { WhereItIs } from '../overseas/WhereItIs';
import { routeOfType, whereItIs, type RouteKind } from '../overseas/logic';
import { methodLabel, when } from './format';
import { LoadError } from './LoadError';
import { StatusHead } from './StatusHead';

/** States of the payments order in which the money has left: only then are there steps to follow. */
const LEFT = new Set(['ROUTED', 'SENT', 'UNKNOWN', 'SETTLED', 'COMPLETED']);
const NOT_SENT = new Set(['REJECTED', 'BLOCKED', 'FAILED']);

const Loading = () => (
  <div className="content" role="status" aria-label={t('common.loading')}>
    <div className="skelrow" />
    <div className="skelrow" />
  </div>
);

interface Props {
  receipt: Receipt;
  route: RouteKind;
  accounts: Account[];
  /** The rows every payment has below its timeline: the customer's request to have it back. */
  children: ReactNode;
  onTrack: () => void;
  onReceipt: () => void;
  onDone: () => void;
}

/**
 * One payment abroad. Its order settles within seconds, days before the money is credited, so what it says comes from the tracking and
 * never from the settled state (#658). A refusal is told in the bank's own words, and a hold is never named (D-137).
 */
export function AbroadDetail({ receipt, route, accounts, children, onTrack, onReceipt, onDone }: Props) {
  const p = receipt.payment;
  const left = LEFT.has(p.status);
  const order = useOverseasPayment(p.paymentId);
  const tracking = useTracking(p.paymentId, left);
  if (order.isPending || (left && tracking.isPending && tracking.failureCount === 0)) return <Loading />;

  const from = accounts.find((a) => a.accountId === receipt.fromAccountId);
  const gets = order.data?.creditor?.creditAmount ?? null;
  const name = order.data?.creditor?.nameMasked ?? p.payeeName;
  const where = tracking.data ? whereItIs({ route, tracking: tracking.data, gets, name }) : null;
  const returned = p.status === 'RETURNED';
  const credited = tracking.data?.steps.find((s) => s.step === 'CREDITED');
  return (
    <>
      <div className="content">
        {left ? (
          where ? <WhereItIs where={where} /> : <WhereItIs where={{ title: t('detail.sent'), line: t('os.track.error'), arrived: false }} />
        ) : NOT_SENT.has(p.status) ? (
          <div className="sthead" role="status">
            <span className="sttile">
              <Icon name="info" />
            </span>
            <div>
              <h2>{t('os.rejected.title')}</h2>
              <p>{order.data?.reasonMessage ?? t('os.rejected.default')}</p>
            </div>
          </div>
        ) : (
          <StatusHead payment={p} />
        )}
        <div className="amtcard">
          <div>
            <b>{name ?? methodLabel(p.paymentType)}</b>
            {name ? <span>{methodLabel(p.paymentType)}</span> : null}
          </div>
          {p.amount ? (
            <span className="amtbig">
              <MoneyInline money={returned ? p.amount : { currency: p.amount.currency, amountMinor: -Math.abs(p.amount.amountMinor) }} />
            </span>
          ) : null}
        </div>
        {gets ? (
          <dl className="panelcard facts-card">
            <div className="kv">
              <dt>{t('os.track.rowGets')}</dt>
              <dd>{formatMoney(gets)}</dd>
            </div>
          </dl>
        ) : null}
        {left || returned ? (
          <ol className="tline" aria-label={t('detail.title')}>
            <li className="done">
              <b>{from ? `${t('detail.sent')} · ${from.name}` : t('detail.sent')}</b>
              <span>{when(p.createdAt)}</span>
            </li>
            {where?.arrived ? (
              <li className="done">
                <b>{where.title}</b>
                <span>{when(credited?.trackedAt ?? p.settledAt)}</span>
              </li>
            ) : null}
            {returned ? (
              <li className="done">
                <b>{t('detail.cameBack')}</b>
                <span>{when(p.settledAt)}</span>
              </li>
            ) : null}
          </ol>
        ) : null}
        {children}
        {p.status === 'SETTLED' || p.status === 'COMPLETED' ? (
          <button type="button" className="vst" onClick={onReceipt}>
            <span className="tile">
              <Icon name="bill" />
            </span>
            <span className="tx">
              <b>{t('detail.receipt')}</b>
            </span>
            <Icon name="chev" />
          </button>
        ) : null}
      </div>
      <Dock>
        {left ? (
          <button type="button" className="btn primary" onClick={onTrack}>
            {t('os.sent.track')}
          </button>
        ) : null}
        <button type="button" className={left ? 'btn quiet' : 'btn primary'} onClick={onDone}>
          {t('common.done')}
        </button>
      </Dock>
    </>
  );
}

/** The tracking page opened from Activity. Only the payment's id comes from the screen before; the rest is read from the API. */
export function AbroadTracking({ paymentId, onBack, onDone }: { paymentId: string; onBack: () => void; onDone: () => void }) {
  const receipt = useReceipt(paymentId);
  const order = useOverseasPayment(paymentId);
  const p = receipt.data?.payment;
  const route = routeOfType(p?.paymentType);
  if (!p || !route || order.isPending) {
    return (
      <div className="view">
        <AppBar title={t('os.track.title')} onBack={onBack} />
        {receipt.isPending || (route && order.isPending) ? <Loading /> : <LoadError title={t('detail.error.title')} onRetry={() => void receipt.refetch()} />}
      </div>
    );
  }
  const gets: Money | null = order.data?.creditor?.creditAmount ?? null;
  const who = order.data?.creditor?.nameMasked ?? p.payeeName ?? methodLabel(p.paymentType);
  return <Tracking paymentId={paymentId} who={who} route={route} gets={gets} debit={p.amount ?? null} doneLabel={t('common.done')} onBack={onBack} onDone={onDone} />;
}
