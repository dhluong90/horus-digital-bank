import { StaleNote } from '../../components/StaleNote';
import { useEffect, useRef } from 'react';
import type { Account } from '../../api/types';
import { useReceipt, type Receipt } from '../../api/activityApi';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { t } from '../../i18n';
import { AbroadDetail } from './AbroadDetail';
import { useQueryClient } from '@tanstack/react-query';
import { heldKey, useHeldPayments } from '../../api/heldApi';
import { useOverseasPayment, useTracking } from '../../api/overseasApi';
import { markSeen } from '../confirm/seen';
import { againOf, type Again } from '../confirm/again';
import { WaitingDetail } from '../confirm/WaitingDetail';
import { routeOfType } from '../overseas/logic';
import { HoldView } from '../hold/HoldView';
import { holdOf } from '../../api/types';
import { clock, isNotSent, methodLabel } from './format';
import { LoadError } from './LoadError';
import { StatusHead } from './StatusHead';
import { usePaymentPush } from './usePaymentPush';

const SETTLED = new Set(['SETTLED', 'COMPLETED']);
const FINAL = new Set(['SETTLED', 'COMPLETED', 'RETURNED', 'REJECTED', 'FAILED', 'BLOCKED', 'EXPIRED']);

/** Refusals that only a new rate can answer. */
const RATE_GONE: ReadonlySet<string> = new Set(['FX_QUOTE_EXPIRED', 'FX_QUOTE_USED', 'FX_QUOTE_MISMATCH', 'FX_QUOTE_UNKNOWN']);

/** Screens 04 to 10, 13 and 22: where one payment stands, in the bank's words, with the next step. */
export function PaymentDetail({
  paymentId,
  accounts,
  onBack,
  onTrack,
  onReceipt,
  onAsk,
  onCase,
  onDone,
  onAgain,
}: {
  paymentId: string;
  accounts: Account[];
  onBack: () => void;
  /** Follows a payment abroad. */
  onTrack: () => void;
  onReceipt: () => void;
  onAsk: () => void;
  onCase: () => void;
  onDone: () => void;
  /** Opens the form for a new payment like one that ran out of time. */
  onAgain?: ((again: Again) => void) | undefined;
}) {
  const q = useReceipt(paymentId);
  // A settled payment abroad still moves for days: it is credited later, or comes back.
  const p = q.data?.payment;
  usePaymentPush(paymentId, !p || !FINAL.has(p.status) || (SETTLED.has(p.status) && routeOfType(p.paymentType) !== null));
  const listed = useHeldPayments().data?.toConfirm.find((x) => x.paymentId === paymentId);
  const abroad = routeOfType(p?.paymentType) !== null;
  const over = p?.status === 'EXPIRED';
  // The payment itself has the reason it ended, which its receipt does not say.
  const read = useOverseasPayment(paymentId, abroad || over);
  const order = read.data;
  // Read by the page abroad, only looked at here: one line speaks for all three.
  const tracking = useTracking(paymentId, false);
  const newLike = q.data ? againOf(q.data, { type: listed?.type, channelType: listed?.channelType, payeeId: listed?.payeeId, creditAmount: order?.creditor?.creditAmount }) : null;
  const startNew = newLike && onAgain ? () => onAgain(newLike) : undefined;
  // Nothing was sent because the time or the rate ran out: the same payment can be made anew.
  const ended = over || (p?.status === 'REJECTED' && RATE_GONE.has(order?.reasonCode ?? ''));
  // Opened, so Home need not tell of it any more.
  useEffect(() => {
    if (over) markSeen(paymentId);
  }, [over, paymentId]);
  // It waited for the customer on this screen and now it does not: the news takes the focus, as the button that had it is gone.
  const waits = p?.status === 'PENDING_AUTH';
  const waited = useRef(false);
  const view = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (waited.current && !waits) {
      const news = view.current?.querySelector<HTMLElement>('.content h2');
      news?.setAttribute('tabindex', '-1');
      news?.focus();
    }
    waited.current = waits;
  }, [waits]);
  // The list of held payments is cached and nothing else refreshes it here: when the payment says it changed, it is read once more.
  const qc = useQueryClient();
  const said = p ? `${p.status}|${order?.status ?? ''}` : null;
  const saidBefore = useRef(said);
  useEffect(() => {
    if (said === null || saidBefore.current === said) return;
    const first = saidBefore.current === null;
    saidBefore.current = said;
    if (first) return;
    void qc.invalidateQueries({ queryKey: heldKey });
  }, [said, qc]);
  // Held for a check: the same page as when it was sent. The list of held payments says so first; the payment itself, for one abroad.
  const heldHere = useHeldPayments().data?.held.find((x) => x.paymentId === paymentId)?.hold ?? (abroad && order?.status === 'PENDING' ? holdOf(order) : null);
  if (heldHere && !(p && FINAL.has(p.status))) return <HoldView hold={heldHere} onDone={onDone} />;
  // Before the error below: a failed read must not take the code step away from under the customer.
  if (q.data && waits) return <WaitingDetail receipt={q.data} accounts={accounts} onBack={onBack} onTrack={onTrack} onDone={onDone} onAgain={startNew ?? onDone} />;
  // The bank gives every such ending the words for a time that passed. After too many wrong codes, or when the reason is not known, say
  // only what is true in every case.
  const timePassed = order?.reasonCode !== undefined && order.reasonCode !== 'STEP_UP_ATTEMPTS_EXCEEDED';
  const receipt = q.data && over && !timePassed ? { ...q.data, payment: { ...q.data.payment, progress: { ...q.data.payment.progress, headline: t('waiting.unconfirmed'), detail: t('waiting.unconfirmed.line') } } } : q.data;
  return (
    <div className="view" ref={view}>
      <AppBar title={t('detail.title')} onBack={onBack} />
      <StaleNote of={[q, read, tracking]} />
      {q.isPending || (over && read.isPending) ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
          <div className="skelrow" />
        </div>
      ) : !receipt ? (
        <LoadError title={t('detail.error.title')} onRetry={() => void q.refetch()} />
      ) : (
        <Loaded receipt={receipt} accounts={accounts} onTrack={onTrack} onReceipt={onReceipt} onAsk={onAsk} onCase={onCase} onDone={onDone} onAgain={ended ? startNew : undefined} />
      )}
    </div>
  );
}

function Loaded({ receipt, accounts, onTrack, onReceipt, onAsk, onCase, onDone, onAgain }: { receipt: Receipt; accounts: Account[]; onTrack: () => void; onReceipt: () => void; onAsk: () => void; onCase: () => void; onDone: () => void; onAgain?: (() => void) | undefined }) {
  const p = receipt.payment;
  const from = accounts.find((a) => a.accountId === receipt.fromAccountId);
  const settled = p.status === 'SETTLED' || p.status === 'COMPLETED';
  const returned = p.status === 'RETURNED';
  const unsent = isNotSent(p.status);
  const route = routeOfType(p.paymentType);
  // Abroad it is offered only when the server says so: a bank may not take back what it sent abroad.
  const request = receipt.recall ? (
    <button type="button" className="vst" onClick={onCase}>
      <span className="tile">
        <Icon name="undo" />
      </span>
      <span className="tx">
        <b>{t('detail.yourRequest')}</b>
        <span>{t('detail.requestSub')}</span>
      </span>
      <Icon name="chev" />
    </button>
  ) : settled && (!route || receipt.recallAllowed) ? (
    <button type="button" className="vst" onClick={onAsk}>
      <span className="tile">
        <Icon name="undo" />
      </span>
      <span className="tx">
        <b>{t('detail.askBack')}</b>
      </span>
      <Icon name="chev" />
    </button>
  ) : null;
  if (route) {
    return (
      <AbroadDetail receipt={receipt} route={route} accounts={accounts} onTrack={onTrack} onReceipt={onReceipt} onDone={onDone} onAgain={onAgain}>
        {request}
      </AbroadDetail>
    );
  }
  return (
    <>
      <div className="content">
        <StatusHead payment={p} />
        <div className="amtcard">
          <div>
            {p.payeeName ? <b>{p.payeeName}</b> : null}
            <span>{methodLabel(p)}</span>
          </div>
          {p.amount ? (
            <span className="amtbig">
              <MoneyInline money={returned || unsent ? p.amount : { currency: p.amount.currency, amountMinor: -Math.abs(p.amount.amountMinor) }} />
            </span>
          ) : null}
        </div>
        {/* It never left, so there is nothing to follow. */}
        {unsent ? null : (
        <ol className="tline" aria-label={t('detail.title')}>
          <li className="done">
            <b>{from ? `${t('detail.sent')} · ${from.name}` : t('detail.sent')}</b>
            <span>{clock(p.createdAt)}</span>
          </li>
          {p.settledAt || returned ? (
            <li className="done">
              <b>{t('detail.reached')}</b>
              <span>{returned ? '' : clock(p.settledAt)}</span>
            </li>
          ) : null}
          {returned ? (
            // `settledAt` is when it reached the other bank, not when it came back: the bank does not say that, so no time is shown.
            <li className="done">
              <b>{t('detail.cameBack')}</b>
            </li>
          ) : null}
        </ol>
        )}
        {request}
      </div>
      <Dock>
        {settled ? (
          <button type="button" className="btn primary" onClick={onReceipt}>
            {t('detail.receipt')}
          </button>
        ) : null}
        {onAgain ? (
          <button type="button" className="btn primary" onClick={onAgain}>
            {t('waiting.again')}
          </button>
        ) : null}
        <button type="button" className={settled || onAgain ? 'btn quiet' : 'btn primary'} onClick={onDone}>
          {t('common.done')}
        </button>
      </Dock>
    </>
  );
}

