import type { Account } from '../../api/types';
import { useReceipt, type Receipt } from '../../api/activityApi';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { t } from '../../i18n';
import { AbroadDetail } from './AbroadDetail';
import { routeOfType } from '../overseas/logic';
import { clock, methodLabel } from './format';
import { LoadError } from './LoadError';
import { StatusHead } from './StatusHead';
import { usePaymentPush } from './usePaymentPush';

const SETTLED = new Set(['SETTLED', 'COMPLETED']);
const FINAL = new Set(['SETTLED', 'COMPLETED', 'RETURNED', 'REJECTED', 'FAILED', 'BLOCKED', 'EXPIRED']);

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
}) {
  const q = useReceipt(paymentId);
  // A settled payment abroad still moves for days: it is credited later, or comes back.
  const p = q.data?.payment;
  usePaymentPush(paymentId, !p || !FINAL.has(p.status) || (SETTLED.has(p.status) && routeOfType(p.paymentType) !== null));
  return (
    <div className="view">
      <AppBar title={t('detail.title')} onBack={onBack} />
      {q.isPending ? (
        <div className="content" role="status" aria-label={t('common.loading')}>
          <div className="skelrow" />
          <div className="skelrow" />
        </div>
      ) : q.isError ? (
        <LoadError title={t('detail.error.title')} onRetry={() => void q.refetch()} />
      ) : (
        <Loaded receipt={q.data} accounts={accounts} onTrack={onTrack} onReceipt={onReceipt} onAsk={onAsk} onCase={onCase} onDone={onDone} />
      )}
    </div>
  );
}

function Loaded({ receipt, accounts, onTrack, onReceipt, onAsk, onCase, onDone }: { receipt: Receipt; accounts: Account[]; onTrack: () => void; onReceipt: () => void; onAsk: () => void; onCase: () => void; onDone: () => void }) {
  const p = receipt.payment;
  const from = accounts.find((a) => a.accountId === receipt.fromAccountId);
  const settled = p.status === 'SETTLED' || p.status === 'COMPLETED';
  const returned = p.status === 'RETURNED';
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
      <AbroadDetail receipt={receipt} route={route} accounts={accounts} onTrack={onTrack} onReceipt={onReceipt} onDone={onDone}>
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
            <b>{p.payeeName ?? methodLabel(p.paymentType)}</b>
            <span>{methodLabel(p.paymentType)}</span>
          </div>
          {p.amount ? (
            <span className="amtbig">
              <MoneyInline money={p.status === 'RETURNED' ? p.amount : { currency: p.amount.currency, amountMinor: -Math.abs(p.amount.amountMinor) }} />
            </span>
          ) : null}
        </div>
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
        {request}
      </div>
      <Dock>
        {settled ? (
          <button type="button" className="btn primary" onClick={onReceipt}>
            {t('detail.receipt')}
          </button>
        ) : null}
        <button type="button" className={settled ? 'btn quiet' : 'btn primary'} onClick={onDone}>
          {t('common.done')}
        </button>
      </Dock>
    </>
  );
}

