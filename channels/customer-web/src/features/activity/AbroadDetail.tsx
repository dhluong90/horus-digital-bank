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
  onAgain?: (() => void) | undefined;
}

/**
 * One payment abroad. Its order settles within seconds, days before the money is credited, so what it says comes from the tracking and
 * never from the settled state (#658). A refusal is told in the bank's own words, and a hold is never named (D-137).
 */
export function AbroadDetail({ receipt, route, accounts, children, onTrack, onReceipt, onDone, onAgain }: Props) {
  const p = receipt.payment;
  const sent = LEFT.has(p.status);
  const order = useOverseasPayment(p.paymentId);
  const tracking = useTracking(p.paymentId, sent);
  if (order.isPending || (sent && tracking.isPending && tracking.failureCount === 0)) return <Loading />;

  const from = accounts.find((a) => a.accountId === receipt.fromAccountId);
  const gets = order.data?.creditor?.creditAmount ?? null;
  const name = order.data?.creditor?.nameMasked ?? p.payeeName;
  // The receipt, the payment and the tracking are three reads: the first to say that it was refused or came back is right.
  // The only refusal that offers a new start is a rate that ran out, and the button for it is on this page.
  const payment = order.data && p.status === 'REJECTED' && onAgain ? { ...order.data, reasonMessage: t('waiting.rateGone') } : order.data;
  const where = p.status === 'EXPIRED' ? null : whereItIs({ route, tracking: sent ? tracking.data : undefined, payment, receipt: p, gets, name });
  const returned = where?.state === 'RETURNED';
  const stopped = returned || where?.state === 'NOT_SENT';
  const left = sent && !stopped;
  const arrived = where?.state === 'ARRIVED';
  const settled = p.status === 'SETTLED' || p.status === 'COMPLETED';
  // The same steps as on the tracking page. "Sent" is the first line already, and the instant route has only its arrival.
  const passed = left ? [...(tracking.data?.steps ?? [])].sort((a, b) => a.sequence - b.sequence).filter((s) => s.step !== 'SENT').map((s) => ({ title: s.title, at: s.trackedAt })) : [];
  if (arrived && passed.length === 0) passed.push({ title: where.title, at: p.settledAt ?? '' });
  return (
    <>
      <div className="content">
        {where ? (
          <WhereItIs where={where} />
        ) : sent ? (
          <>
            <WhereItIs where={{ state: 'MOVING', title: t('detail.sent'), line: t('os.track.error'), ...(p.status === 'UNKNOWN' ? { note: p.progress.detail } : {}) }} />
            <button type="button" className="btn outline small" onClick={() => void tracking.refetch()}>
              {t('common.retry')}
            </button>
          </>
        ) : (
          <StatusHead payment={p} />
        )}
        <div className="amtcard">
          <div>
            <b>{name ?? methodLabel(p)}</b>
            {name ? <span>{methodLabel(p)}</span> : null}
          </div>
          {p.amount ? (
            <span className="amtbig">
              <MoneyInline money={left ? { currency: p.amount.currency, amountMinor: -Math.abs(p.amount.amountMinor) } : p.amount} />
            </span>
          ) : null}
        </div>
        {gets && !stopped && p.status !== 'EXPIRED' ? (
          <dl className="panelcard facts-card">
            <div className="kv">
              <dt>{t('os.track.rowGets')}</dt>
              <dd>{formatMoney(gets)}</dd>
            </div>
          </dl>
        ) : null}
        {left || returned ? (
          <ol className="tline" aria-label={t('detail.title')}>
            <li className={left && !arrived && passed.length === 0 ? 'now' : 'done'}>
              <b>{from ? `${t('detail.sent')} · ${from.name}` : t('detail.sent')}</b>
              <span>{when(p.createdAt)}</span>
            </li>
            {passed.map((s, i) => (
              <li key={i} className={!arrived && i === passed.length - 1 ? 'now' : 'done'}>
                <b>{s.title}</b>
                <span>{when(s.at)}</span>
              </li>
            ))}
            {returned ? (
              // `settledAt` is when it left for good, not when it came back: the bank does not say that, so no time is shown.
              <li className="done">
                <b>{t('detail.cameBack')}</b>
              </li>
            ) : null}
          </ol>
        ) : null}
        {children}
        {settled && left ? (
          <button type="button" className="vst" onClick={arrived ? onTrack : onReceipt}>
            <span className="tile">
              <Icon name={arrived ? 'plane' : 'bill'} />
            </span>
            <span className="tx">
              <b>{arrived ? t('os.sent.track') : t('detail.receipt')}</b>
            </span>
            <Icon name="chev" />
          </button>
        ) : null}
      </div>
      <Dock>
        {left ? (
          <button type="button" className="btn primary" onClick={arrived ? onReceipt : onTrack}>
            {arrived ? t('detail.receipt') : t('os.sent.track')}
          </button>
        ) : null}
        {onAgain ? (
          <button type="button" className="btn primary" onClick={onAgain}>
            {t('waiting.again')}
          </button>
        ) : null}
        <button type="button" className={left || onAgain ? 'btn quiet' : 'btn primary'} onClick={onDone}>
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
  const who = order.data?.creditor?.nameMasked ?? p.payeeName ?? methodLabel(p);
  return <Tracking paymentId={paymentId} who={who} route={route} gets={gets} debit={p.amount ?? null} doneLabel={t('common.done')} onBack={onBack} onDone={onDone} />;
}
