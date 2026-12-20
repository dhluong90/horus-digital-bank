import type { Account } from '../../api/types';
import { useReceipt, type ActPayment, type Receipt } from '../../api/activityApi';
import { AppBar, Dock } from '../../components/Chrome';
import { Icon } from '../../components/Icon';
import { MoneyInline } from '../../components/Money';
import { t } from '../../i18n';
import { isMoved, clock, methodLabel } from './format';
import { LoadError } from './LoadError';
import { usePaymentPush } from './usePaymentPush';

const FINAL = new Set(['SETTLED', 'COMPLETED', 'RETURNED', 'REJECTED', 'FAILED', 'BLOCKED', 'EXPIRED']);

/** What the status tile shows: green once the money has moved for good, grey while waiting or when nothing was sent. */
export function StatusHead({ payment }: { payment: ActPayment }) {
  const moved = isMoved(payment);
  return (
    <div className="sthead" role="status">
      <span className={moved ? 'sttile moved' : 'sttile'}>
        <Icon name={moved ? 'check' : 'clock'} />
      </span>
      <div>
        <h2>{payment.progress.headline}</h2>
        <p>{payment.progress.detail}</p>
      </div>
    </div>
  );
}

/** Screens 04 to 10, 13 and 22: where one payment stands, in the bank's words, with the next step. */
export function PaymentDetail({
  paymentId,
  accounts,
  onBack,
  onReceipt,
  onAsk,
  onCase,
  onDone,
}: {
  paymentId: string;
  accounts: Account[];
  onBack: () => void;
  onReceipt: () => void;
  onAsk: () => void;
  onCase: () => void;
  onDone: () => void;
}) {
  const q = useReceipt(paymentId);
  usePaymentPush(paymentId, !q.data || !FINAL.has(q.data.payment.status));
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
        <Loaded receipt={q.data} accounts={accounts} onReceipt={onReceipt} onAsk={onAsk} onCase={onCase} onDone={onDone} />
      )}
    </div>
  );
}

function Loaded({ receipt, accounts, onReceipt, onAsk, onCase, onDone }: { receipt: Receipt; accounts: Account[]; onReceipt: () => void; onAsk: () => void; onCase: () => void; onDone: () => void }) {
  const p = receipt.payment;
  const from = accounts.find((a) => a.accountId === receipt.fromAccountId);
  const settled = p.status === 'SETTLED' || p.status === 'COMPLETED';
  const returned = p.status === 'RETURNED';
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
            <li className="done">
              <b>{t('detail.cameBack')}</b>
              <span>{clock(p.settledAt)}</span>
            </li>
          ) : null}
        </ol>
        {receipt.recall ? (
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
        ) : settled ? (
          <button type="button" className="vst" onClick={onAsk}>
            <span className="tile">
              <Icon name="undo" />
            </span>
            <span className="tx">
              <b>{t('detail.askBack')}</b>
            </span>
            <Icon name="chev" />
          </button>
        ) : null}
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

